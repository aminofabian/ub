package zelisline.ub.transport.application;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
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
import zelisline.ub.transport.api.dto.TransportRouteDtos.FareLookupResponse;
import zelisline.ub.transport.api.dto.TransportRouteDtos.FareRequest;
import zelisline.ub.transport.api.dto.TransportRouteDtos.FareResponse;
import zelisline.ub.transport.api.dto.TransportRouteDtos.FareUpdateRequest;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteDetail;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteMatrixResponse;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteImportResponse;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteRequest;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteSummary;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteStageRequest;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteStageResponse;
import zelisline.ub.transport.api.dto.TransportFleetDtos.ImportRowError;
import zelisline.ub.transport.domain.FareRule;
import zelisline.ub.transport.domain.Route;
import zelisline.ub.transport.domain.RouteStage;
import zelisline.ub.transport.repository.FareRuleRepository;
import zelisline.ub.transport.repository.RouteRepository;
import zelisline.ub.transport.repository.RouteStageRepository;

/**
 * Routes, their stages, and the fare between any two of them (transport scope §4, milestone M3).
 *
 * <p>The three rules that make this safe to price from:
 * <ul>
 *   <li><b>Stages are identity, not position.</b> A fare points at two stage ids, so reordering the
 *       stops never repoints a fare.</li>
 *   <li><b>One live rule per pair and category.</b> A window that overlaps an existing one is
 *       refused with the existing window named. There is no "latest wins" tie-break to remember.</li>
 *   <li><b>A missing pair is an error, never zero.</b> The lookup names the two stages it could not
 *       price, and the sale path (M8) will surface that as a setup gate.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class TransportRouteService {

    private static final Logger log = LoggerFactory.getLogger(TransportRouteService.class);

    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");
    private static final BigDecimal MAX_FARE = new BigDecimal("10000000");
    /** Used while reordering, so temporary rows never collide with a real sequence. */
    private static final int REORDER_OFFSET = 1000;

    private final RouteRepository routes;
    private final RouteStageRepository stages;
    private final FareRuleRepository fares;
    private final zelisline.ub.transport.repository.TripRepository trips;
    private final TransportGate gate;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;

    // ------------------------------------------------------------------ routes

    @Transactional(readOnly = true)
    public List<RouteSummary> list(String businessId, String branchId) {
        gate.requireEnabled(businessId);
        List<Route> found = isBlank(branchId)
                ? routes.findByBusinessIdAndActiveTrueOrderByNameAsc(businessId)
                : routes.findByBusinessIdAndBranchIdAndActiveTrueOrderByNameAsc(businessId, branchId);
        List<RouteSummary> out = new ArrayList<>(found.size());
        for (Route route : found) {
            out.add(summary(route));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public RouteDetail get(String businessId, String routeId) {
        gate.requireEnabled(businessId);
        Route route = requireRoute(businessId, routeId);
        return detail(route);
    }

    @Transactional
    public RouteDetail create(String businessId, String userId, RouteRequest request) {
        gate.requireEnabled(businessId);
        Route route = new Route();
        route.setBusinessId(businessId);
        apply(route, request);
        Route saved = saveRoute(route);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_ROUTE_CREATED, "route", saved.getId(),
                saved.getName(), null, detail(saved));
        return detail(saved);
    }

    @Transactional
    public RouteDetail update(String businessId, String userId, String routeId, RouteRequest request) {
        gate.requireEnabled(businessId);
        Route route = requireActiveRoute(businessId, routeId);
        RouteDetail before = detail(route);
        apply(route, request);
        Route saved = routes.save(route);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_ROUTE_UPDATED, "route", saved.getId(),
                saved.getName(), before, detail(saved));
        return detail(saved);
    }

    /** Routes are deactivated, never deleted: fares and (from M4) trips point at them. */
    @Transactional
    public RouteDetail deactivate(String businessId, String userId, String routeId) {
        gate.requireEnabled(businessId);
        Route route = requireRoute(businessId, routeId);
        if (!route.isActive()) {
            return detail(route);
        }
        if (trips.countOpenForRoute(businessId, route.getId()) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This route has a trip that has not closed. Close it, then deactivate the route.");
        }
        RouteDetail before = detail(route);
        route.setActive(false);
        Route saved = routes.save(route);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_ROUTE_DEACTIVATED, "route", saved.getId(),
                saved.getName(), before, detail(saved));
        return detail(saved);
    }

    // ------------------------------------------------------------------ stages

    @Transactional
    public RouteDetail addStage(String businessId, String userId, String routeId, RouteStageRequest request) {
        gate.requireEnabled(businessId);
        Route route = requireActiveRoute(businessId, routeId);
        String name = requireName(request.name());
        List<RouteStage> current = stages.findByBusinessIdAndRouteIdOrderBySequenceAsc(businessId, routeId);
        if (current.stream().anyMatch(stage -> stage.getName().equalsIgnoreCase(name))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This route already has a stage called " + name + ".");
        }
        RouteStage stage = new RouteStage();
        stage.setBusinessId(businessId);
        stage.setRouteId(routeId);
        stage.setSequence(current.stream().mapToInt(RouteStage::getSequence).max().orElse(0) + 1);
        stage.setName(name);
        stage.setTerminal(Boolean.TRUE.equals(request.terminal()) || current.isEmpty() || current.size() == 1);
        RouteStage saved = saveStage(stage);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_STAGE_CREATED, "route", routeId,
                route.getName() + " / " + saved.getName(), null, stageResponse(saved));
        return detail(route);
    }

    @Transactional
    public RouteDetail updateStage(String businessId, String userId, String routeId, String stageId, RouteStageRequest request) {
        gate.requireEnabled(businessId);
        Route route = requireActiveRoute(businessId, routeId);
        RouteStage stage = requireStage(businessId, routeId, stageId);
        String name = requireName(request.name());
        stages.findByBusinessIdAndRouteIdOrderBySequenceAsc(businessId, routeId).stream()
                .filter(other -> !other.getId().equals(stageId))
                .filter(other -> other.getName().equalsIgnoreCase(name))
                .findFirst()
                .ifPresent(other -> {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "This route already has a stage called " + name + ".");
                });
        RouteStageResponse before = stageResponse(stage);
        stage.setName(name);
        if (request.terminal() != null) {
            stage.setTerminal(request.terminal());
        }
        RouteStage saved = saveStage(stage);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_STAGE_UPDATED, "route", routeId,
                route.getName() + " / " + saved.getName(), before, stageResponse(saved));
        return detail(route);
    }

    /** A stage with a fare on it cannot be removed: the fare would price a stop that does not exist. */
    @Transactional
    public RouteDetail deleteStage(String businessId, String userId, String routeId, String stageId) {
        gate.requireEnabled(businessId);
        Route route = requireActiveRoute(businessId, routeId);
        RouteStage stage = requireStage(businessId, routeId, stageId);
        if (stages.countByRouteId(routeId) <= 2) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A route needs at least two stages: where passengers board and where they get off.");
        }
        if (fares.existsByFromStageIdOrToStageId(stageId, stageId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "There is a fare from or to " + stage.getName() + ". Remove that fare first.");
        }
        RouteStageResponse before = stageResponse(stage);
        stages.delete(stage);
        closeGaps(businessId, routeId);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_STAGE_DELETED, "route", routeId,
                route.getName() + " / " + before.name(), before, null);
        return detail(route);
    }

    /**
     * Sets the full order. Because {@code sequence} is unique per route, every stage is first moved
     * out of the way (+1000) and then written to its new slot, all inside one transaction.
     */
    @Transactional
    public RouteDetail reorderStages(String businessId, String userId, String routeId, List<String> stageIds) {
        gate.requireEnabled(businessId);
        Route route = requireActiveRoute(businessId, routeId);
        List<RouteStage> current = stages.findByBusinessIdAndRouteIdOrderBySequenceAsc(businessId, routeId);
        Set<String> asked = new LinkedHashSet<>(stageIds == null ? List.of() : stageIds);
        Set<String> existing = new HashSet<>(current.stream().map(RouteStage::getId).toList());
        if (asked.size() != current.size() || !asked.equals(existing)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Send every stage of this route exactly once, in the order you want them.");
        }
        List<RouteStageResponse> before = current.stream().map(TransportRouteService::stageResponse).toList();

        for (RouteStage stage : current) {
            stage.setSequence(stage.getSequence() + REORDER_OFFSET);
        }
        stages.saveAll(current);
        stages.flush();

        Map<String, RouteStage> byId = current.stream()
                .collect(java.util.stream.Collectors.toMap(RouteStage::getId, stage -> stage));
        int sequence = 1;
        for (String stageId : asked) {
            RouteStage stage = byId.get(stageId);
            stage.setSequence(sequence++);
        }
        stages.saveAll(current);

        audit(businessId, userId, AuditEventTypes.TRANSPORT_STAGE_REORDERED, "route", routeId,
                route.getName(), before, current.stream().map(TransportRouteService::stageResponse).toList());
        return detail(route);
    }

    // ------------------------------------------------------------------ fares

    @Transactional
    public RouteDetail addFare(String businessId, String userId, String routeId, FareRequest request) {
        gate.requireEnabled(businessId);
        Route route = requireActiveRoute(businessId, routeId);
        List<RouteStage> routeStages = stages.findByBusinessIdAndRouteIdOrderBySequenceAsc(businessId, routeId);
        RouteStage from = requireStageOf(routeStages, request.fromStageId(), "boarding");
        RouteStage to = requireStageOf(routeStages, request.toStageId(), "alighting");
        if (from.getId().equals(to.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A fare is between two different stages; " + from.getName() + " to itself is not a journey.");
        }
        BigDecimal amount = requireWholeShillings(request.amount());
        LocalDate validFrom = request.validFrom();
        LocalDate validTo = request.validTo();
        requireWindow(validFrom, validTo);
        String category = blank(request.category());

        requireNoOverlap(businessId, routeId, from.getId(), to.getId(), category, validFrom, validTo, null);
        FareRule rule = newFare(businessId, routeId, from.getId(), to.getId(), amount, category, validFrom, validTo);
        FareRule saved = fares.save(rule);

        if (Boolean.TRUE.equals(request.bothWays())) {
            requireNoOverlap(businessId, routeId, to.getId(), from.getId(), category, validFrom, validTo, null);
            FareRule mirror = newFare(businessId, routeId, to.getId(), from.getId(), amount, category, validFrom, validTo);
            fares.save(mirror);
        }
        audit(businessId, userId, AuditEventTypes.TRANSPORT_FARE_CREATED, "route", routeId,
                from.getName() + " → " + to.getName(), null, fareResponse(saved));
        return detail(route);
    }

    @Transactional
    public RouteDetail updateFare(String businessId, String userId, String routeId, String fareId, FareUpdateRequest request) {
        gate.requireEnabled(businessId);
        Route route = requireActiveRoute(businessId, routeId);
        FareRule rule = fares.findByIdAndBusinessId(fareId, businessId)
                .filter(found -> routeId.equals(found.getRouteId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such fare on this route."));
        BigDecimal amount = request.amount() == null ? rule.getAmount() : requireWholeShillings(request.amount());
        LocalDate validFrom = request.validFrom() == null ? rule.getValidFrom() : request.validFrom();
        LocalDate validTo = request.validTo() == null ? rule.getValidTo() : request.validTo();
        String category = request.category() == null ? rule.getCategory() : blank(request.category());
        requireWindow(validFrom, validTo);
        requireNoOverlap(businessId, routeId, rule.getFromStageId(), rule.getToStageId(), category,
                validFrom, validTo, rule.getId());

        FareResponse before = fareResponse(rule);
        rule.setAmount(amount);
        rule.setValidFrom(validFrom);
        rule.setValidTo(validTo);
        rule.setCategory(category);
        FareRule saved = fares.save(rule);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_FARE_UPDATED, "route", routeId,
                fareLabel(saved), before, fareResponse(saved));
        return detail(route);
    }

    /**
     * Deletes a rule. Fares are not history: from M8 a ticket keeps its own fare snapshot, so the
     * rule behind it stops mattering once the money is on the sale.
     */
    @Transactional
    public RouteDetail deleteFare(String businessId, String userId, String routeId, String fareId) {
        gate.requireEnabled(businessId);
        Route route = requireActiveRoute(businessId, routeId);
        FareRule rule = fares.findByIdAndBusinessId(fareId, businessId)
                .filter(found -> routeId.equals(found.getRouteId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such fare on this route."));
        FareResponse before = fareResponse(rule);
        fares.delete(rule);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_FARE_DELETED, "route", routeId,
                fareLabel(before), before, null);
        return detail(route);
    }

    /** The matrix for one date: only the rules in force that day. */
    @Transactional(readOnly = true)
    public RouteMatrixResponse matrix(String businessId, String routeId, LocalDate on) {
        gate.requireEnabled(businessId);
        Route route = requireRoute(businessId, routeId);
        LocalDate date = on == null ? LocalDate.now(NAIROBI) : on;
        List<FareResponse> live = fares.findByBusinessIdAndRouteIdAndActiveTrue(businessId, routeId).stream()
                .filter(rule -> rule.isLiveOn(date))
                .map(TransportRouteService::fareResponse)
                .toList();
        return new RouteMatrixResponse(route.getId(), date, stagesOf(businessId, routeId), live);
    }

    /**
     * One answer for the conductor screen (M8). With no category asked for, the ordinary fare wins
     * over a fare class; a pair with no live rule is a 404 that names both stages.
     */
    @Transactional(readOnly = true)
    public FareLookupResponse lookup(String businessId, String routeId, String fromStageId, String toStageId, LocalDate at) {
        gate.requireEnabled(businessId);
        Route route = requireRoute(businessId, routeId);
        LocalDate date = at == null ? LocalDate.now(NAIROBI) : at;
        List<RouteStage> routeStages = stages.findByBusinessIdAndRouteIdOrderBySequenceAsc(businessId, routeId);
        RouteStage from = requireStageOf(routeStages, fromStageId, "boarding");
        RouteStage to = requireStageOf(routeStages, toStageId, "alighting");

        List<FareRule> live = fares.findLiveForPair(businessId, routeId, from.getId(), to.getId(), date);
        if (live.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No fare from " + from.getName() + " to " + to.getName() + " on " + date + ".");
        }
        FareRule chosen = live.stream()
                .filter(rule -> rule.getCategory() == null)
                .findFirst()
                .orElse(live.getFirst());
        return new FareLookupResponse(
                route.getId(), from.getId(), from.getName(), to.getId(), to.getName(),
                chosen.getAmount(), chosen.getCategory(), chosen.getValidFrom(), chosen.getValidTo());
    }

    // ------------------------------------------------------------------ import (T14, route half)

    /** Header names accepted for a route/stage/fare row. Anything else is ignored with one warning. */
    private static final Map<String, String> IMPORT_HEADERS = Map.ofEntries(
            Map.entry("route", "route"),
            Map.entry("routename", "route"),
            Map.entry("routecode", "code"),
            Map.entry("code", "code"),
            Map.entry("direction", "direction"),
            Map.entry("stage", "stage"),
            Map.entry("stagename", "stage"),
            Map.entry("sequence", "sequence"),
            Map.entry("fromstage", "fromStage"),
            Map.entry("from", "fromStage"),
            Map.entry("tostage", "toStage"),
            Map.entry("to", "toStage"),
            Map.entry("fare", "fare"),
            Map.entry("amount", "fare"),
            Map.entry("validfrom", "validFrom"),
            Map.entry("validto", "validTo"),
            Map.entry("category", "category"));

    /**
     * The route half of T14: one long-format CSV holding stage rows and fare rows for one or more
     * routes. A stage row has a {@code stage}; a fare row has {@code from_stage}, {@code to_stage} and
     * {@code fare}, and the stages it names must already exist (earlier in the file or in the system).
     *
     * <p>A dry run validates and reports, writing nothing. A real run imports what it can and reports
     * the rest by row number. Re-running is safe: a stage or fare that already exists is skipped.
     */
    @Transactional
    public RouteImportResponse importCsv(String businessId, String userId, byte[] bytes, boolean dryRun) {
        gate.requireEnabled(businessId);
        if (bytes == null || bytes.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a CSV file first.");
        }
        if (bytes.length > 2L * 1024 * 1024) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Keep the file under 2 MB.");
        }
        List<List<String>> rows = TransportCsvReader.parse(new String(bytes, StandardCharsets.UTF_8));
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The file has no header row.");
        }
        if (rows.size() > 2001) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "That is more than 2000 rows. Split the file.");
        }

        List<String> header = rows.getFirst();
        Map<Integer, String> columns = new HashMap<>();
        List<String> unknown = new ArrayList<>();
        for (int i = 0; i < header.size(); i++) {
            String mapped = IMPORT_HEADERS.get(TransportCsvReader.normaliseHeader(header.get(i)));
            if (mapped == null) {
                if (!header.get(i).isBlank()) {
                    unknown.add(header.get(i).trim());
                }
                continue;
            }
            columns.put(i, mapped);
        }
        if (!columns.containsValue("route")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The file needs a 'route' column.");
        }
        List<String> warnings = new ArrayList<>();
        if (!unknown.isEmpty()) {
            warnings.add("Ignored columns that are not part of a route: " + String.join(", ", unknown) + ".");
        }

        Map<String, Route> byName = new HashMap<>();
        for (Route route : routes.findByBusinessIdAndActiveTrueOrderByNameAsc(businessId)) {
            byName.put(route.getName().toLowerCase(Locale.ROOT), route);
        }
        Map<String, List<RouteStage>> stagesByRoute = new HashMap<>();
        Map<String, List<FareRule>> faresByRoute = new HashMap<>();

        int total = 0;
        int routesCreated = 0;
        int stagesCreated = 0;
        int faresCreated = 0;
        int skipped = 0;
        List<ImportRowError> errors = new ArrayList<>();

        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (row.stream().allMatch(String::isBlank)) {
                continue;
            }
            total++;
            int rowNumber = r + 1;
            Map<String, String> values = new LinkedHashMap<>();
            for (Map.Entry<Integer, String> column : columns.entrySet()) {
                if (column.getKey() < row.size()) {
                    values.put(column.getValue(), row.get(column.getKey()).trim());
                }
            }

            String routeName = TransportCsvReader.blankToNull(values.get("route"));
            if (routeName == null) {
                errors.add(new ImportRowError(rowNumber, "A row needs a route name."));
                skipped++;
                continue;
            }
            String routeKey = routeName.toLowerCase(Locale.ROOT);
            Route route = byName.get(routeKey);
            if (route == null) {
                route = new Route();
                route.setId(UUID.randomUUID().toString());
                route.setBusinessId(businessId);
                route.setName(routeName);
                route.setCode(blank(values.get("code")));
                route.setDirection(blankDirection(values.get("direction")));
                if (!dryRun) {
                    route = saveRoute(route);
                }
                byName.put(routeKey, route);
                routesCreated++;
            }

            List<RouteStage> routeStages = stagesByRoute.computeIfAbsent(route.getId(),
                    id -> new ArrayList<>(stages.findByBusinessIdAndRouteIdOrderBySequenceAsc(businessId, id)));
            List<FareRule> routeFares = faresByRoute.computeIfAbsent(route.getId(),
                    id -> new ArrayList<>(fares.findByBusinessIdAndRouteIdAndActiveTrue(businessId, id)));

            String stageName = TransportCsvReader.blankToNull(values.get("stage"));
            if (stageName != null) {
                boolean exists = routeStages.stream().anyMatch(stage -> stage.getName().equalsIgnoreCase(stageName));
                if (exists) {
                    skipped++;
                    continue;
                }
                Integer sequence = TransportCsvReader.parseInteger(values.get("sequence"));
                int slot = sequence == null ? routeStages.stream().mapToInt(RouteStage::getSequence).max().orElse(0) + 1
                        : sequence;
                boolean slotTaken = routeStages.stream().anyMatch(stage -> stage.getSequence() == slot);
                if (slotTaken) {
                    errors.add(new ImportRowError(rowNumber,
                            "Position " + slot + " on this route is already used by another stage."));
                    skipped++;
                    continue;
                }
                RouteStage stage = new RouteStage();
                stage.setId(UUID.randomUUID().toString());
                stage.setBusinessId(businessId);
                stage.setRouteId(route.getId());
                stage.setSequence(slot);
                stage.setName(stageName);
                stage.setTerminal(routeStages.isEmpty());
                if (!dryRun) {
                    stage = saveStage(stage);
                }
                routeStages.add(stage);
                routeStages.sort(Comparator.comparingInt(RouteStage::getSequence));
                stagesCreated++;
                continue;
            }

            String fromName = TransportCsvReader.blankToNull(values.get("fromStage"));
            String toName = TransportCsvReader.blankToNull(values.get("toStage"));
            String fareValue = TransportCsvReader.blankToNull(values.get("fare"));
            if (fromName == null || toName == null || fareValue == null) {
                errors.add(new ImportRowError(rowNumber,
                        "A row needs a stage, or a from_stage, a to_stage and a fare."));
                skipped++;
                continue;
            }
            RouteStage from = findStage(routeStages, fromName);
            RouteStage to = findStage(routeStages, toName);
            if (from == null || to == null) {
                errors.add(new ImportRowError(rowNumber,
                        "Add the stage rows for " + (from == null ? fromName : toName) + " before the fares that use it."));
                skipped++;
                continue;
            }
            if (from.getId().equals(to.getId())) {
                errors.add(new ImportRowError(rowNumber, "A fare is between two different stages."));
                skipped++;
                continue;
            }
            BigDecimal amount;
            try {
                amount = requireWholeShillings(new BigDecimal(fareValue.replace(",", "").trim()));
            } catch (RuntimeException ex) {
                errors.add(new ImportRowError(rowNumber, "The fare must be a whole number of shillings, like 50."));
                skipped++;
                continue;
            }
            LocalDate validFrom;
            LocalDate validTo;
            try {
                validFrom = parseDate(values.get("validFrom"));
                validTo = parseDate(values.get("validTo"));
            } catch (RuntimeException ex) {
                errors.add(new ImportRowError(rowNumber, "Dates must be written as 2026-12-31."));
                skipped++;
                continue;
            }
            if (validFrom == null) {
                validFrom = LocalDate.now(NAIROBI);
            }
            if (validTo != null && validTo.isBefore(validFrom)) {
                errors.add(new ImportRowError(rowNumber, "A fare cannot end before it starts."));
                skipped++;
                continue;
            }
            String category = blank(values.get("category"));
            java.util.Optional<FareRule> clash = overlap(routeFares, from.getId(), to.getId(), category,
                    validFrom, validTo, null);
            if (clash.isPresent()) {
                errors.add(new ImportRowError(rowNumber, overlapMessage(clash.get())));
                skipped++;
                continue;
            }
            final LocalDate windowFrom = validFrom;
            final LocalDate windowTo = validTo;
            boolean samePairExists = routeFares.stream()
                    .anyMatch(rule -> rule.getFromStageId().equals(from.getId())
                            && rule.getToStageId().equals(to.getId())
                            && java.util.Objects.equals(rule.getCategory(), category)
                            && rule.getValidFrom().equals(windowFrom)
                            && java.util.Objects.equals(rule.getValidTo(), windowTo));
            if (samePairExists) {
                skipped++;
                continue;
            }
            FareRule rule = newFare(businessId, route.getId(), from.getId(), to.getId(), amount, category,
                    validFrom, validTo);
            rule.setId(UUID.randomUUID().toString());
            if (!dryRun) {
                rule = fares.save(rule);
            }
            routeFares.add(rule);
            faresCreated++;
        }

        if (!dryRun) {
            audit(businessId, userId, AuditEventTypes.TRANSPORT_ROUTES_IMPORTED, "routes", businessId,
                    "Routes import", null,
                    Map.of("total", total, "routesCreated", routesCreated, "stagesCreated", stagesCreated,
                            "faresCreated", faresCreated, "skipped", skipped, "errors", errors.size()));
        }
        return new RouteImportResponse(dryRun, total, routesCreated, stagesCreated, faresCreated, skipped,
                errors, warnings);
    }

    private static RouteStage findStage(List<RouteStage> routeStages, String name) {
        return routeStages.stream()
                .filter(stage -> stage.getName().equalsIgnoreCase(name.trim()))
                .findFirst()
                .orElse(null);
    }

    private static LocalDate parseDate(String raw) {
        String value = TransportCsvReader.blankToNull(raw);
        return value == null ? null : LocalDate.parse(value);
    }

    private static String blankDirection(String raw) {
        String value = TransportCsvReader.blankToNull(raw);
        if (value == null) {
            return null;
        }
        String upper = value.toUpperCase(Locale.ROOT);
        return Route.DIRECTIONS.contains(upper) ? upper : null;
    }

    // ------------------------------------------------------------------ helpers

    private Route requireRoute(String businessId, String routeId) {
        return routes.findByIdAndBusinessId(routeId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such route."));
    }

    private Route requireActiveRoute(String businessId, String routeId) {
        Route route = requireRoute(businessId, routeId);
        if (!route.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This route is deactivated. Reactivate it before changing its stages or fares.");
        }
        return route;
    }

    private RouteStage requireStage(String businessId, String routeId, String stageId) {
        return stages.findByIdAndBusinessId(stageId, businessId)
                .filter(stage -> routeId.equals(stage.getRouteId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such stage on this route."));
    }

    /** A stage named by a fare request must be one of this route's own. */
    private static RouteStage requireStageOf(List<RouteStage> routeStages, String stageId, String role) {
        return routeStages.stream()
                .filter(stage -> stage.getId().equals(stageId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "The " + role + " stage is not one of this route's stages."));
    }

    private List<RouteStageResponse> stagesOf(String businessId, String routeId) {
        return stages.findByBusinessIdAndRouteIdOrderBySequenceAsc(businessId, routeId).stream()
                .map(TransportRouteService::stageResponse)
                .toList();
    }

    private RouteSummary summary(Route route) {
        int stageCount = (int) stages.countByRouteId(route.getId());
        int fareCount = fares.findByBusinessIdAndRouteIdAndActiveTrue(route.getBusinessId(), route.getId()).size();
        return new RouteSummary(route.getId(), route.getName(), route.getCode(), route.getDirection(),
                route.getBranchId(), route.isActive(), stageCount, fareCount, route.getCreatedAt());
    }

    private RouteDetail detail(Route route) {
        return new RouteDetail(
                route.getId(), route.getName(), route.getCode(), route.getDirection(), route.getBranchId(),
                route.getNotes(), route.isActive(),
                stagesOf(route.getBusinessId(), route.getId()),
                fares.findByBusinessIdAndRouteIdOrderByFromStageIdAscToStageIdAsc(route.getBusinessId(), route.getId())
                        .stream().map(TransportRouteService::fareResponse).toList());
    }

    private void apply(Route route, RouteRequest request) {
        route.setName(requireName(request.name()));
        route.setCode(blank(request.code()));
        route.setDirection(blank(request.direction()));
        route.setBranchId(blank(request.branchId()));
        route.setNotes(blank(request.notes()));
    }

    private Route saveRoute(Route route) {
        try {
            return routes.save(route);
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That route could not be saved.");
        }
    }

    private RouteStage saveStage(RouteStage stage) {
        try {
            return stages.save(stage);
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "That stage name or position is already used on this route.");
        }
    }

    /** After deleting a stage, the remaining ones keep their order but close the gap in the sequence. */
    private void closeGaps(String businessId, String routeId) {
        List<RouteStage> remaining = stages.findByBusinessIdAndRouteIdOrderBySequenceAsc(businessId, routeId);
        if (remaining.isEmpty()) {
            return;
        }
        for (RouteStage stage : remaining) {
            stage.setSequence(stage.getSequence() + REORDER_OFFSET);
        }
        stages.saveAll(remaining);
        stages.flush();
        int sequence = 1;
        for (RouteStage stage : remaining) {
            stage.setSequence(sequence++);
        }
        stages.saveAll(remaining);
    }

    /** The rule already covering this pair and category, if any. Used by the import to name a row. */
    private java.util.Optional<FareRule> overlap(List<FareRule> candidates, String fromStageId, String toStageId,
                                                 String category, LocalDate validFrom, LocalDate validTo,
                                                 String excludeId) {
        return candidates.stream()
                .filter(rule -> !java.util.Objects.equals(rule.getId(), excludeId))
                .filter(rule -> rule.getFromStageId().equals(fromStageId) && rule.getToStageId().equals(toStageId))
                .filter(rule -> java.util.Objects.equals(rule.getCategory(), category))
                .filter(rule -> rule.overlaps(validFrom, validTo))
                .findFirst();
    }

    private void requireNoOverlap(String businessId, String routeId, String fromStageId, String toStageId,
                                  String category, LocalDate validFrom, LocalDate validTo, String excludeId) {
        overlap(fares.findByBusinessIdAndRouteIdAndActiveTrue(businessId, routeId), fromStageId, toStageId,
                category, validFrom, validTo, excludeId)
                .ifPresent(rule -> {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            overlapMessage(rule));
                });
    }

    private static String overlapMessage(FareRule rule) {
        return "A fare for this pair already covers " + rule.getValidFrom()
                + (rule.getValidTo() == null ? " onwards" : " to " + rule.getValidTo())
                + ". Change that window instead of adding a second one.";
    }

    private static FareRule newFare(String businessId, String routeId, String fromStageId, String toStageId,
                                    BigDecimal amount, String category, LocalDate validFrom, LocalDate validTo) {
        FareRule rule = new FareRule();
        rule.setBusinessId(businessId);
        rule.setRouteId(routeId);
        rule.setFromStageId(fromStageId);
        rule.setToStageId(toStageId);
        rule.setAmount(amount);
        rule.setCategory(category);
        rule.setValidFrom(validFrom);
        rule.setValidTo(validTo);
        return rule;
    }

    private static BigDecimal requireWholeShillings(BigDecimal amount) {
        if (amount == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A fare needs an amount.");
        }
        if (amount.stripTrailingZeros().scale() > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Fares are whole shillings: 50, not 50.50.");
        }
        if (amount.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A fare cannot be negative.");
        }
        if (amount.compareTo(MAX_FARE) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Check the fare amount.");
        }
        return amount.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    private static void requireWindow(LocalDate validFrom, LocalDate validTo) {
        if (validFrom == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A fare needs a date it starts.");
        }
        if (validTo != null && validTo.isBefore(validFrom)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A fare cannot end before it starts.");
        }
    }

    private static String requireName(String name) {
        String value = name == null ? "" : name.trim().replaceAll("\\s+", " ");
        if (value.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A stage needs a name.");
        }
        if (value.length() > 120) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That stage name is too long.");
        }
        return value;
    }

    private static RouteStageResponse stageResponse(RouteStage stage) {
        return new RouteStageResponse(stage.getId(), stage.getSequence(), stage.getName(), stage.isTerminal());
    }

    private static FareResponse fareResponse(FareRule rule) {
        return new FareResponse(rule.getId(), rule.getFromStageId(), rule.getToStageId(), rule.getAmount(),
                rule.getCategory(), rule.getValidFrom(), rule.getValidTo());
    }

    private static String fareLabel(FareRule rule) {
        return rule.getAmount().stripTrailingZeros().toPlainString() + " (" + rule.getFromStageId()
                + " → " + rule.getToStageId() + ")";
    }

    private static String fareLabel(FareResponse rule) {
        return rule.amount().stripTrailingZeros().toPlainString();
    }

    private void audit(String businessId, String userId, String eventType, String targetType, String targetId,
                       String label, Object before, Object after) {
        try {
            auditEventPublisher.publish(auditEventBuilder
                    .builder(AuditEventCategory.SYSTEM, eventType, AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .actor(userId, AuditEventActorType.USER)
                    .target(targetType, targetId)
                    .targetLabel(label)
                    .source("transport")
                    .oldState(before)
                    .newState(after)
                    .build());
        } catch (Exception ex) {
            log.warn("Failed to audit {} business={} {}={}: {}", eventType, businessId, targetType, targetId, ex.toString());
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
