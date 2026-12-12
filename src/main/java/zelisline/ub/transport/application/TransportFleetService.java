package zelisline.ub.transport.application;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.payments.application.StkPhoneNormalizer;
import zelisline.ub.transport.api.dto.TransportFleetDtos.RetireVehicleRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleOwnerRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleOwnerResponse;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleResponse;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleStatusRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleUpdateRequest;
import zelisline.ub.transport.domain.TransportSettings;
import zelisline.ub.transport.domain.Vehicle;
import zelisline.ub.transport.domain.VehicleOwner;
import zelisline.ub.transport.repository.VehicleOwnerRepository;
import zelisline.ub.transport.repository.VehicleRepository;

/**
 * The fleet: vehicles, their owners, and the status changes that matter (transport scope §4, M2).
 *
 * <p>The plate is the identity a person uses and the key is what uniqueness is checked on, so
 * "kda 123a" cannot be a second vehicle. A retired vehicle keeps its history, loses its key (the
 * plate may be reused) and is never deleted.
 */
@Service
@RequiredArgsConstructor
public class TransportFleetService {

    private static final Logger log = LoggerFactory.getLogger(TransportFleetService.class);

    private static final int MAX_PAGE = 200;

    private final VehicleRepository vehicles;
    private final VehicleOwnerRepository owners;
    private final TransportGate gate;
    private final TransportSettingsService settingsService;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;

    // ------------------------------------------------------------------ vehicles

    @Transactional(readOnly = true)
    public Page<VehicleResponse> list(
            String businessId, String status, String category, String q, int page, int size) {
        gate.requireEnabled(businessId);
        String normalisedStatus = normaliseStatusFilter(status);
        String normalisedCategory = blankToNull(category);
        String like = blankToNull(q) == null ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE);
        Page<Vehicle> found = vehicles.search(
                businessId,
                normalisedStatus,
                normalisedCategory,
                like,
                PageRequest.of(Math.max(page, 0), safeSize, Sort.by("registration").ascending()));
        Map<String, VehicleOwner> byId = ownersOf(businessId, found.getContent());
        return found.map(vehicle -> toResponse(
                vehicle, vehicle.getOwnerId() == null ? null : byId.get(vehicle.getOwnerId())));
    }

    @Transactional(readOnly = true)
    public VehicleResponse get(String businessId, String vehicleId) {
        Vehicle vehicle = requireVehicle(businessId, vehicleId);
        return toResponse(vehicle, ownerOf(businessId, vehicle.getOwnerId()));
    }

    @Transactional
    public VehicleResponse create(String businessId, String userId, VehicleRequest request) {
        gate.requireEnabled(businessId);
        String registration = requireRegistration(request.registration());
        String key = Vehicle.registrationKey(registration);
        vehicles.findByBusinessIdAndRegistrationKey(businessId, key).ifPresent(existing -> {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A vehicle with plate " + existing.getRegistration() + " is already in the fleet.");
        });

        Vehicle vehicle = new Vehicle();
        vehicle.setBusinessId(businessId);
        vehicle.setRegistration(registration);
        vehicle.setRegistrationKey(key);
        vehicle.setCategory(categoryOrBusinessDefault(businessId, request.category()));
        vehicle.setApprovedCapacity(request.approvedCapacity());
        vehicle.setMake(trimToNull(request.make()));
        vehicle.setModel(trimToNull(request.model()));
        vehicle.setModelYear(request.modelYear());
        vehicle.setChassisNo(trimToNull(request.chassisNo()));
        vehicle.setEngineNo(trimToNull(request.engineNo()));
        vehicle.setFuelType(blankToNull(request.fuelType()));
        vehicle.setOwnership(request.ownership() == null ? Vehicle.OWNED : request.ownership());
        vehicle.setOwnerId(requireOwner(businessId, request.ownerId(), vehicle.getOwnership()));
        vehicle.setRevenueModel(Vehicle.REVENUE_OWNER_OPERATOR);
        vehicle.setOdometerKm(request.odometerKm() == null ? 0 : request.odometerKm());
        Vehicle saved = saveVehicle(vehicle, registration);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_VEHICLE_CREATED, saved.getId(),
                saved.getRegistration(), null, toResponse(saved, ownerOf(businessId, saved.getOwnerId())));
        return toResponse(saved, ownerOf(businessId, saved.getOwnerId()));
    }

    @Transactional
    public VehicleResponse update(String businessId, String userId, String vehicleId, VehicleUpdateRequest request) {
        gate.requireEnabled(businessId);
        Vehicle vehicle = requireVehicle(businessId, vehicleId);
        if (vehicle.isRetired()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A retired vehicle cannot be changed.");
        }
        if (request.version() == null || request.version() != vehicle.getVersion()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This vehicle was changed elsewhere. Reload it and try again.");
        }
        String registration = requireRegistration(request.registration());
        String key = Vehicle.registrationKey(registration);
        if (!key.equals(vehicle.getRegistrationKey())) {
            vehicles.findByBusinessIdAndRegistrationKey(businessId, key).ifPresent(existing -> {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "A vehicle with plate " + existing.getRegistration() + " is already in the fleet.");
            });
        }
        VehicleResponse before = toResponse(vehicle, ownerOf(businessId, vehicle.getOwnerId()));
        vehicle.setRegistration(registration);
        vehicle.setRegistrationKey(key);
        vehicle.setCategory(categoryOrBusinessDefault(businessId, request.category()));
        vehicle.setApprovedCapacity(request.approvedCapacity());
        vehicle.setMake(trimToNull(request.make()));
        vehicle.setModel(trimToNull(request.model()));
        vehicle.setModelYear(request.modelYear());
        vehicle.setChassisNo(trimToNull(request.chassisNo()));
        vehicle.setEngineNo(trimToNull(request.engineNo()));
        vehicle.setFuelType(blankToNull(request.fuelType()));
        vehicle.setOwnership(request.ownership() == null ? Vehicle.OWNED : request.ownership());
        vehicle.setOwnerId(requireOwner(businessId, request.ownerId(), vehicle.getOwnership()));
        if (request.odometerKm() != null) {
            if (request.odometerKm() < vehicle.getOdometerKm()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "The odometer cannot go backwards: this vehicle is at " + vehicle.getOdometerKm() + " km.");
            }
            vehicle.setOdometerKm(request.odometerKm());
        }
        Vehicle saved = saveVehicle(vehicle, registration);
        VehicleResponse after = toResponse(saved, ownerOf(businessId, saved.getOwnerId()));
        audit(businessId, userId, AuditEventTypes.TRANSPORT_VEHICLE_UPDATED, saved.getId(),
                saved.getRegistration(), before, after);
        return after;
    }

    /**
     * MAINTENANCE, GROUNDED or back to AVAILABLE, with a reason. ON_TRIP is not a status a person
     * sets: a trip sets it (M4) and clears it when the trip ends.
     */
    @Transactional
    public VehicleResponse changeStatus(String businessId, String userId, String vehicleId, VehicleStatusRequest request) {
        gate.requireEnabled(businessId);
        Vehicle vehicle = requireVehicle(businessId, vehicleId);
        if (vehicle.isRetired()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A retired vehicle has no status to change.");
        }
        VehicleResponse before = toResponse(vehicle, ownerOf(businessId, vehicle.getOwnerId()));
        if (Vehicle.STATUS_ON_TRIP.equals(vehicle.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This vehicle is on a trip. End the trip before changing its status.");
        }
        String reason = trimToNull(request.reason());
        if (!Vehicle.STATUS_AVAILABLE.equals(request.status()) && reason == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Say why the vehicle is out of service.");
        }
        vehicle.setStatus(request.status());
        Vehicle saved = vehicles.save(vehicle);
        VehicleResponse after = toResponse(saved, ownerOf(businessId, saved.getOwnerId()));
        audit(businessId, userId, AuditEventTypes.TRANSPORT_VEHICLE_STATUS_CHANGED, saved.getId(),
                saved.getRegistration(), before, after);
        return after;
    }

    /**
     * Takes a vehicle out of the fleet for good. Refused while a trip is open; the plate's key is
     * released so the same plate can be registered again as a different vehicle.
     */
    @Transactional
    public VehicleResponse retire(String businessId, String userId, String vehicleId, RetireVehicleRequest request) {
        gate.requireEnabled(businessId);
        Vehicle vehicle = requireVehicle(businessId, vehicleId);
        if (vehicle.isRetired()) {
            return toResponse(vehicle, ownerOf(businessId, vehicle.getOwnerId()));
        }
        // Trips arrive in M4; when they do, this is the check that refuses a vehicle with one open.
        boolean openTrip = false;
        if (openTrip) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This vehicle has a trip that has not closed. Close it, then retire the vehicle.");
        }
        VehicleResponse before = toResponse(vehicle, ownerOf(businessId, vehicle.getOwnerId()));
        vehicle.setStatus(Vehicle.STATUS_RETIRED);
        vehicle.setActive(false);
        vehicle.setRegistrationKey(null);
        Vehicle saved = vehicles.save(vehicle);
        VehicleResponse after = toResponse(saved, ownerOf(businessId, saved.getOwnerId()));
        audit(businessId, userId, AuditEventTypes.TRANSPORT_VEHICLE_RETIRED, saved.getId(),
                saved.getRegistration(), before, after);
        return after;
    }

    // ------------------------------------------------------------------ owners

    @Transactional(readOnly = true)
    public List<VehicleOwnerResponse> listOwners(String businessId) {
        gate.requireEnabled(businessId);
        Map<String, Long> counts = vehicleCounts(businessId);
        return owners.findByBusinessIdAndActiveTrueOrderByNameAsc(businessId).stream()
                .map(owner -> toResponse(owner, counts.getOrDefault(owner.getId(), 0L)))
                .toList();
    }

    @Transactional
    public VehicleOwnerResponse createOwner(String businessId, VehicleOwnerRequest request) {
        gate.requireEnabled(businessId);
        VehicleOwner owner = new VehicleOwner();
        owner.setBusinessId(businessId);
        applyOwner(owner, request);
        VehicleOwner saved = owners.save(owner);
        return toResponse(saved, 0L);
    }

    @Transactional
    public VehicleOwnerResponse updateOwner(String businessId, String ownerId, VehicleOwnerRequest request) {
        gate.requireEnabled(businessId);
        VehicleOwner owner = owners.findByIdAndBusinessId(ownerId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such vehicle owner."));
        applyOwner(owner, request);
        VehicleOwner saved = owners.save(owner);
        return toResponse(saved, vehicleCounts(businessId).getOrDefault(saved.getId(), 0L));
    }

    // ------------------------------------------------------------------ helpers

    private void applyOwner(VehicleOwner owner, VehicleOwnerRequest request) {
        owner.setName(request.name().trim());
        // Normalised on the way in; the number is PII and never logged or audited.
        owner.setPhone(StkPhoneNormalizer.normalize(request.phone()));
        owner.setCustomerId(blankToNull(request.customerId()));
        owner.setPayoutNotes(trimToNull(request.payoutNotes()));
        owner.setNotes(trimToNull(request.notes()));
    }

    private Vehicle requireVehicle(String businessId, String vehicleId) {
        return vehicles.findByIdAndBusinessId(vehicleId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such vehicle."));
    }

    /** A plate the fleet can actually use: something left after trimming, under 32 characters. */
    private static String requireRegistration(String registration) {
        String value = registration == null ? "" : registration.trim().replaceAll("\\s+", " ");
        if (value.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A vehicle needs a registration.");
        }
        if (value.length() > 32) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That registration is too long.");
        }
        return value;
    }

    /** The vehicle's category, or the business's default, or matatu — the catalogue's first market. */
    private String categoryOrBusinessDefault(String businessId, String category) {
        if (category != null && !category.isBlank()) {
            return category;
        }
        String fromSettings = settingsService.get(businessId).getDefaultTransportCategory();
        return fromSettings == null ? "MATATU" : fromSettings;
    }

    private String requireOwner(String businessId, String ownerId, String ownership) {
        if (ownerId == null || ownerId.isBlank()) {
            if (Vehicle.THIRD_PARTY.equals(ownership)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "A third-party vehicle needs its owner recorded.");
            }
            return null;
        }
        owners.findByIdAndBusinessId(ownerId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "That owner is not one of this business's."));
        return ownerId;
    }

    /** Saves, turning a lost race on the plate's unique key into the same 409 a duplicate gets. */
    private Vehicle saveVehicle(Vehicle vehicle, String registration) {
        try {
            return vehicles.save(vehicle);
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A vehicle with plate " + registration + " is already in the fleet.");
        }
    }

    private Map<String, VehicleOwner> ownersOf(String businessId, Collection<Vehicle> list) {
        List<String> ids = list.stream().map(Vehicle::getOwnerId).filter(id -> id != null).distinct().toList();
        if (ids.isEmpty()) {
            return new HashMap<>();
        }
        Map<String, VehicleOwner> byId = new HashMap<>();
        owners.findAllById(ids).forEach(owner -> {
            if (businessId.equals(owner.getBusinessId())) {
                byId.put(owner.getId(), owner);
            }
        });
        return byId;
    }

    private VehicleOwner ownerOf(String businessId, String ownerId) {
        return ownerId == null ? null : owners.findByIdAndBusinessId(ownerId, businessId).orElse(null);
    }

    private Map<String, Long> vehicleCounts(String businessId) {
        Map<String, Long> counts = new HashMap<>();
        for (Vehicle vehicle : vehicles.findByBusinessIdOrderByRegistrationAsc(businessId)) {
            if (vehicle.getOwnerId() != null && !vehicle.isRetired()) {
                counts.merge(vehicle.getOwnerId(), 1L, Long::sum);
            }
        }
        return counts;
    }

    private static VehicleResponse toResponse(Vehicle vehicle, VehicleOwner owner) {
        return new VehicleResponse(
                vehicle.getId(),
                vehicle.getRegistration(),
                vehicle.getCategory(),
                vehicle.getApprovedCapacity(),
                vehicle.getMake(),
                vehicle.getModel(),
                vehicle.getModelYear(),
                vehicle.getChassisNo(),
                vehicle.getEngineNo(),
                vehicle.getFuelType(),
                vehicle.getOwnership(),
                vehicle.getOwnerId(),
                owner == null ? null : owner.getName(),
                owner == null ? null : owner.getPhone(),
                vehicle.getRevenueModel(),
                vehicle.getStatus(),
                vehicle.getOdometerKm(),
                vehicle.isActive(),
                vehicle.getVersion(),
                vehicle.getCreatedAt());
    }

    private static VehicleOwnerResponse toResponse(VehicleOwner owner, long vehicleCount) {
        return new VehicleOwnerResponse(
                owner.getId(),
                owner.getName(),
                owner.getPhone(),
                owner.getCustomerId(),
                owner.getPayoutNotes(),
                owner.getNotes(),
                owner.isActive(),
                vehicleCount);
    }

    private void audit(String businessId, String userId, String eventType, String vehicleId,
                       String label, Object before, Object after) {
        try {
            auditEventPublisher.publish(auditEventBuilder
                    .builder(AuditEventCategory.SYSTEM, eventType, AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .actor(userId, AuditEventActorType.USER)
                    .target("vehicle", vehicleId)
                    .targetLabel(label)
                    .source("transport")
                    .oldState(before)
                    .newState(after)
                    .build());
        } catch (Exception ex) {
            log.warn("Failed to audit {} business={} vehicle={}: {}", eventType, businessId, vehicleId, ex.toString());
        }
    }

    private static String normaliseStatusFilter(String status) {
        String value = blankToNull(status);
        if (value == null) {
            return null;
        }
        String upper = value.toUpperCase(Locale.ROOT);
        if (!Vehicle.STATUSES.contains(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown vehicle status: " + status);
        }
        return upper;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
