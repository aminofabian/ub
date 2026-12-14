package zelisline.ub.transport.application;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.web.SetupRequirement;
import zelisline.ub.transport.repository.FareRuleRepository;
import zelisline.ub.transport.repository.RouteStageRepository;
import zelisline.ub.transport.repository.RouteRepository;
import zelisline.ub.transport.repository.TripCrewRepository;
import zelisline.ub.transport.repository.VehicleRepository;
import zelisline.ub.transport.api.dto.TransportDtos.TransportSetupStatusResponse;
import zelisline.ub.transport.api.dto.TransportDtos.TransportSetupStep;

/**
 * What a transport tenant still has to set up before it can run a service day, in the order the
 * work is done: a vehicle, a route with stages, the fares between them, then the crew.
 *
 * <p>The keys are stable (they travel in the problem+json {@code hint} of
 * {@link SetupRequirement#TRANSPORT_SETUP}) and the list is ordered: the screen shows the first
 * unfinished step.
 *
 * <p>M2 adds the fleet, M3 the routes and fares, and M4 the crew, so all four steps clear as the
 * records are made. Collections arrive in M5. Nothing here is stored, so it cannot drift.
 */
@Service
@RequiredArgsConstructor
public class TransportSetupService {

    /** Stable step keys. The frontend routes each one to the screen that finishes it. */
    public static final String STEP_FLEET = "fleet";
    public static final String STEP_ROUTES = "routes";
    public static final String STEP_FARES = "fares";
    public static final String STEP_CREW = "crew";

    private final TransportGate gate;
    private final VehicleRepository vehicles;
    private final RouteRepository routes;
    private final RouteStageRepository routeStages;
    private final FareRuleRepository fares;
    private final TripCrewRepository tripCrew;

    @Transactional(readOnly = true)
    public TransportSetupStatusResponse status(String businessId) {
        gate.requireEnabled(businessId);
        // M2 adds `vehicles`, M3 adds `routes`/`fare_rules`, M5 adds the crew-and-collection loop.
        List<TransportSetupStep> steps = List.of(
                new TransportSetupStep(STEP_FLEET, "Add your first vehicle",
                        "A registration, an approved passenger capacity and the documents that let it work.",
                        false),
                new TransportSetupStep(STEP_ROUTES, "Draw a route and its stages",
                        "The stages a vehicle stops at, in order, from the first to the last.",
                        false),
                new TransportSetupStep(STEP_FARES, "Set the fares",
                        "What a passenger pays from one stage to another. A missing pair is refused, never zero.",
                        false),
                new TransportSetupStep(STEP_CREW, "Name the crew",
                        "A driver and a conductor per trip. Many conductors never sign in, so the phone can carry them.",
                        false));
        return new TransportSetupStatusResponse(steps.stream().allMatch(TransportSetupStep::done), steps);
    }
}
