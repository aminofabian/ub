package zelisline.ub.transport.application;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import zelisline.ub.transport.api.dto.TransportFleetDtos.FleetImportResponse;
import zelisline.ub.transport.api.dto.TransportFleetDtos.ImportRowError;
import zelisline.ub.transport.domain.Vehicle;
import zelisline.ub.transport.domain.VehicleOwner;
import zelisline.ub.transport.repository.VehicleOwnerRepository;
import zelisline.ub.transport.repository.VehicleRepository;

/**
 * The fleet CSV: a 40-vehicle Sacco onboards in one afternoon rather than forty forms (T14).
 *
 * <p>A dry run validates and reports exactly what a real run would do, and nothing is written. A
 * real run imports the rows it can and reports the rest by row number — a half-valid file is not a
 * failed file. Re-running the same file updates the vehicles it already made, so a retry after a
 * dropped connection is safe.
 *
 * <p>Routes, stages and fares are not part of this import: they arrive with the routes milestone.
 */
@Service
@RequiredArgsConstructor
public class TransportVehicleImportService {

    private static final Logger log = LoggerFactory.getLogger(TransportVehicleImportService.class);

    private static final int MAX_ROWS = 2000;
    private static final long MAX_BYTES = 2L * 1024 * 1024;

    /** Header names accepted for each field. Anything else is ignored with one warning. */
    private static final Map<String, String> HEADERS = new LinkedHashMap<>();

    static {
        HEADERS.put("registration", "registration");
        HEADERS.put("plate", "registration");
        HEADERS.put("category", "category");
        HEADERS.put("capacity", "capacity");
        HEADERS.put("approvedcapacity", "capacity");
        HEADERS.put("seats", "capacity");
        HEADERS.put("make", "make");
        HEADERS.put("model", "model");
        HEADERS.put("year", "year");
        HEADERS.put("modelyear", "year");
        HEADERS.put("chassis", "chassis");
        HEADERS.put("chassisno", "chassis");
        HEADERS.put("engine", "engine");
        HEADERS.put("engineno", "engine");
        HEADERS.put("fuel", "fuel");
        HEADERS.put("fueltype", "fuel");
        HEADERS.put("ownership", "ownership");
        HEADERS.put("owner", "owner");
        HEADERS.put("ownername", "owner");
        HEADERS.put("ownerphone", "ownerPhone");
        HEADERS.put("odometer", "odometer");
        HEADERS.put("odometerkm", "odometer");
    }

    private final VehicleRepository vehicles;
    private final VehicleOwnerRepository owners;
    private final TransportGate gate;
    private final TransportSettingsService settingsService;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;

    @Transactional
    public FleetImportResponse importCsv(String businessId, String userId, byte[] bytes, boolean dryRun) {
        gate.requireEnabled(businessId);
        if (bytes == null || bytes.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a CSV file first.");
        }
        if (bytes.length > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Keep the file under 2 MB.");
        }
        List<List<String>> rows = parse(new String(bytes, StandardCharsets.UTF_8));
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The file has no header row.");
        }
        if (rows.size() > MAX_ROWS + 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "That is more than " + MAX_ROWS + " vehicles. Split the file.");
        }

        List<String> header = rows.getFirst();
        Map<Integer, String> columns = new HashMap<>();
        List<String> warnings = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (int i = 0; i < header.size(); i++) {
            String mapped = HEADERS.get(normaliseHeader(header.get(i)));
            if (mapped == null) {
                if (!header.get(i).isBlank()) {
                    unknown.add(header.get(i).trim());
                }
                continue;
            }
            columns.put(i, mapped);
        }
        if (!columns.containsValue("registration")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The file needs a 'registration' column.");
        }
        if (!unknown.isEmpty()) {
            warnings.add("Ignored columns that are not part of a vehicle: " + String.join(", ", unknown) + ".");
        }

        String configuredCategory = settingsService.get(businessId).getDefaultTransportCategory();
        String defaultCategory = configuredCategory == null ? "MATATU" : configuredCategory;

        int total = 0;
        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<ImportRowError> errors = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();

        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (row.stream().allMatch(String::isBlank)) {
                continue;
            }
            total++;
            int rowNumber = r + 1; // 1-based, counting the header
            Map<String, String> values = new LinkedHashMap<>();
            for (Map.Entry<Integer, String> column : columns.entrySet()) {
                if (column.getKey() < row.size()) {
                    values.put(column.getValue(), row.get(column.getKey()).trim());
                }
            }

            String registration = values.getOrDefault("registration", "");
            String key = Vehicle.registrationKey(registration);
            if (key == null) {
                errors.add(new ImportRowError(rowNumber, "A row needs a registration."));
                skipped++;
                continue;
            }
            Integer previous = seen.put(key, rowNumber);
            if (previous != null) {
                errors.add(new ImportRowError(rowNumber,
                        "The plate " + registration + " appears twice (first on row " + previous + ")."));
                skipped++;
                continue;
            }

            Integer capacity = parseInteger(values.get("capacity"));
            if (capacity == null || capacity < 1 || capacity > 100) {
                errors.add(new ImportRowError(rowNumber,
                        "The approved capacity must be a whole number of passengers from 1 to 100."));
                skipped++;
                continue;
            }
            Integer year = parseInteger(values.get("year"));
            if (year != null && (year < 1950 || year > 2100)) {
                errors.add(new ImportRowError(rowNumber, "That model year does not look right."));
                skipped++;
                continue;
            }
            String ownership = upper(values.get("ownership"));
            if (ownership != null && !Vehicle.OWNERSHIPS.contains(ownership)) {
                errors.add(new ImportRowError(rowNumber, "Ownership must be OWNED, LEASED or THIRD_PARTY."));
                skipped++;
                continue;
            }
            String category = upper(values.get("category"));
            if (category == null) {
                category = defaultCategory;
            } else if (!zelisline.ub.transport.domain.TransportSettings.CATEGORIES.contains(category)) {
                errors.add(new ImportRowError(rowNumber,
                        "Category must be one of MATATU, TUK_TUK, COACH, SCHOOL, TOUR or TAXI."));
                skipped++;
                continue;
            }

            Vehicle existing = vehicles.findByBusinessIdAndRegistrationKey(businessId, key).orElse(null);
            if (existing != null && existing.isRetired()) {
                errors.add(new ImportRowError(rowNumber,
                        "The plate " + existing.getRegistration() + " belongs to a retired vehicle; add a new one."));
                skipped++;
                continue;
            }

            String ownerId = null;
            String ownerName = blankToNull(values.get("owner"));
            if (ownerName != null) {
                ownerId = ownerId(businessId, ownerName, values.get("ownerPhone"), dryRun);
            }

            if (dryRun) {
                if (existing == null) {
                    created++;
                } else {
                    updated++;
                }
                continue;
            }

            Vehicle vehicle = existing == null ? new Vehicle() : existing;
            if (existing == null) {
                vehicle.setBusinessId(businessId);
                vehicle.setRegistrationKey(key);
                vehicle.setStatus(Vehicle.STATUS_AVAILABLE);
                vehicle.setRevenueModel(Vehicle.REVENUE_OWNER_OPERATOR);
                vehicle.setActive(true);
            }
            vehicle.setRegistration(registration.trim().replaceAll("\\s+", " "));
            vehicle.setCategory(category);
            vehicle.setApprovedCapacity(capacity);
            vehicle.setMake(blankToNull(values.get("make")));
            vehicle.setModel(blankToNull(values.get("model")));
            vehicle.setModelYear(year);
            vehicle.setChassisNo(blankToNull(values.get("chassis")));
            vehicle.setEngineNo(blankToNull(values.get("engine")));
            vehicle.setFuelType(upper(values.get("fuel")));
            vehicle.setOwnership(ownership == null ? Vehicle.OWNED : ownership);
            vehicle.setOwnerId(ownerId);
            Integer odometer = parseInteger(values.get("odometer"));
            if (odometer != null && odometer >= 0 && odometer >= vehicle.getOdometerKm()) {
                vehicle.setOdometerKm(odometer);
            }
            // Validation above is what makes a row skippable. A database failure here is not a bad
            // row but a broken import, so it aborts the file and rolls the whole thing back.
            vehicles.save(vehicle);
            if (existing == null) {
                created++;
            } else {
                updated++;
            }
        }

        if (!dryRun) {
            auditImport(businessId, userId, total, created, updated, skipped, errors.size());
        }
        return new FleetImportResponse(dryRun, total, created, updated, skipped, errors, warnings);
    }

    /**
     * Finds the owner by name, or creates one. In a dry run nothing is written, so a row that would
     * create an owner still counts as importable and the owner is looked up again on the real run.
     */
    private String ownerId(String businessId, String name, String phone, boolean dryRun) {
        String target = name.trim().toLowerCase(Locale.ROOT);
        VehicleOwner found = owners.findByBusinessIdAndActiveTrueOrderByNameAsc(businessId).stream()
                .filter(owner -> owner.getName().trim().toLowerCase(Locale.ROOT).equals(target))
                .findFirst()
                .orElse(null);
        if (found != null) {
            return found.getId();
        }
        if (dryRun) {
            return "dry-run:" + target;
        }
        VehicleOwner owner = new VehicleOwner();
        owner.setBusinessId(businessId);
        owner.setName(name.trim());
        owner.setPhone(StkPhoneNormalizer.normalize(phone));
        return owners.save(owner).getId();
    }

    private void auditImport(String businessId, String userId, int total, int created, int updated,
                             int skipped, int errors) {
        try {
            auditEventPublisher.publish(auditEventBuilder
                    .builder(AuditEventCategory.SYSTEM, AuditEventTypes.TRANSPORT_VEHICLES_IMPORTED,
                            AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .actor(userId, AuditEventActorType.USER)
                    .target("fleet", businessId)
                    .source("transport")
                    .metadata(Map.of("total", total, "created", created, "updated", updated,
                            "skipped", skipped, "errors", errors))
                    .build());
        } catch (Exception ex) {
            log.warn("Failed to audit fleet import business={}: {}", businessId, ex.toString());
        }
    }

    // ------------------------------------------------------------------ csv

    /** A small RFC-4180 reader: quoted fields, escaped quotes, CRLF, no dependency. */
    static List<List<String>> parse(String csv) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        String text = csv.startsWith("\uFEFF") ? csv.substring(1) : csv;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(field.toString());
                field.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                field.append(c);
            }
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }

    private static String normaliseHeader(String header) {
        return header == null ? "" : header.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static Integer parseInteger(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim().replace(",", ""));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String upper(String raw) {
        String value = blankToNull(raw);
        return value == null ? null : value.toUpperCase(Locale.ROOT).replace(' ', '_');
    }

    private static String blankToNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim();
    }
}
