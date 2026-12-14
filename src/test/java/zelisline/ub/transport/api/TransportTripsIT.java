package zelisline.ub.transport.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;

import zelisline.ub.payroll.domain.StaffProfile;
import zelisline.ub.payroll.repository.StaffProfileRepository;
import zelisline.ub.transport.repository.FareRuleRepository;
import zelisline.ub.transport.repository.RouteRepository;
import zelisline.ub.transport.repository.RouteStageRepository;
import zelisline.ub.transport.repository.TripCrewRepository;
import zelisline.ub.transport.repository.TripRepository;

/**
 * Trips and dispatch (milestone M4): a trip is a window on a vehicle and a crew, the odometer only
 * moves forward, a replayed create is not a second trip, and nothing lands in another tenant.
 */
class TransportTripsIT extends TransportTestSupport {

    @Autowired
    private TripRepository tripRepository;
    @Autowired
    private TripCrewRepository tripCrewRepository;
    @Autowired
    private RouteRepository routeRepository;
    @Autowired
    private RouteStageRepository stageRepository;
    @Autowired
    private FareRuleRepository fareRepository;
    @Autowired
    private StaffProfileRepository staffProfileRepository;

    private String routeId;
    private String vehicleId;
    private String driverId;
    private String conductorId;

    @BeforeEach
    void seedTrips() throws Exception {
        seedFleetWorld();
        tripCrewRepository.deleteAll();
        tripRepository.deleteAll();
        fareRepository.deleteAll();
        stageRepository.deleteAll();
        routeRepository.deleteAll();
        vehicleRepository.deleteAll();
        staffProfileRepository.deleteAll();

        routeId = createRouteWithStages();
        vehicleId = createVehicle("KDA 100A");
        driverId = staff("Peter Kamau", "Driver");
        conductorId = staff("Mercy Wanjiru", "Conductor");
    }

    @Test
    void aTripRunsFromPlannedToCompleted() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        assertThat(trip.get("status").asText()).isEqualTo("PLANNED");

        JsonNode assigned = assign(trip.get("id").asText(), trip.get("version").asLong(), vehicleId,
                driverId, conductorId);
        assertThat(assigned.get("status").asText()).isEqualTo("ASSIGNED");
        assertThat(assigned.get("crew")).hasSize(2);
        assertThat(assigned.get("registration").asText()).isEqualTo("KDA 100A");

        JsonNode departed = depart(assigned.get("id").asText(), assigned.get("version").asLong(), 120000);
        assertThat(departed.get("status").asText()).isEqualTo("DEPARTED");
        assertThat(departed.get("odometerOpenKm").asInt()).isEqualTo(120000);

        // The vehicle is out with this trip.
        mockMvc.perform(as(get("/api/v1/transport/vehicles/" + vehicleId), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ON_TRIP"))
                .andExpect(jsonPath("$.odometerKm").value(120000));

        JsonNode completed = complete(departed.get("id").asText(), departed.get("version").asLong(), 120145);
        assertThat(completed.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(completed.get("odometerCloseKm").asInt()).isEqualTo(120145);

        // And it is back in service, at the reading it came home with.
        mockMvc.perform(as(get("/api/v1/transport/vehicles/" + vehicleId), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.odometerKm").value(120145));
    }

    @Test
    void aVehicleCannotBeOnTwoTripsAtOnce() throws Exception {
        JsonNode first = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        assign(first.get("id").asText(), first.get("version").asLong(), vehicleId, driverId, conductorId);

        mockMvc.perform(as(post("/api/v1/transport/trips"), TENANT, manager)
                        .content(tripBody(routeId, "2026-12-14T06:30:00Z", "2026-12-14T08:00:00Z", vehicleId,
                                driverId, conductorId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("KDA 100A")));
    }

    @Test
    void aCrewMemberCannotBeOnTwoTripsAtOnce() throws Exception {
        String secondVehicle = createVehicle("KDA 200A");
        String secondDriver = staff("Ali Hassan", "Driver");
        String secondConductor = staff("Grace Achieng", "Conductor");

        JsonNode first = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        assign(first.get("id").asText(), first.get("version").asLong(), vehicleId, driverId, conductorId);

        mockMvc.perform(as(post("/api/v1/transport/trips"), TENANT, manager)
                        .content(tripBody(routeId, "2026-12-14T06:30:00Z", "2026-12-14T08:00:00Z", secondVehicle,
                                driverId, secondConductor)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Peter Kamau")));

        // With different people it is fine.
        mockMvc.perform(as(post("/api/v1/transport/trips"), TENANT, manager)
                        .content(tripBody(routeId, "2026-12-14T06:30:00Z", "2026-12-14T08:00:00Z", secondVehicle,
                                secondDriver, secondConductor)))
                .andExpect(status().isOk());
    }

    @Test
    void aTripCrossingMidnightBlocksTheEarlyMorningOne() throws Exception {
        // 23:00 on the 14th Nairobi → 01:00 on the 15th.
        JsonNode night = createTrip(routeId, "2026-12-14T20:00:00Z", "2026-12-14T22:00:00Z", null, null);
        assign(night.get("id").asText(), night.get("version").asLong(), vehicleId, driverId, conductorId);

        mockMvc.perform(as(post("/api/v1/transport/trips"), TENANT, manager)
                        .content(tripBody(routeId, "2026-12-14T21:30:00Z", "2026-12-14T23:30:00Z", vehicleId,
                                null, null)))
                .andExpect(status().isConflict());
    }

    @Test
    void aReplayedCreateDoesNotMakeASecondTrip() throws Exception {
        String key = "trip-outbox-1";
        JsonNode first = createTripWithKey(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", key);
        JsonNode again = createTripWithKey(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", key);

        assertThat(again.get("id").asText()).isEqualTo(first.get("id").asText());
        assertThat(tripRepository.count()).isEqualTo(1);
    }

    @Test
    void aTripCannotLeaveBeforeItHasAVehicleAndCrew() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        mockMvc.perform(as(post("/api/v1/transport/trips/" + trip.get("id").asText() + "/depart"), TENANT, manager)
                        .content("{\"odometerKm\":120000,\"version\":" + trip.get("version").asLong() + "}"))
                .andExpect(status().isConflict());
    }

    @Test
    void theOdometerOnlyMovesForward() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        JsonNode assigned = assign(trip.get("id").asText(), trip.get("version").asLong(), vehicleId, driverId, null);
        // The vehicle was created at 0 km; a negative reading is refused by validation, so set a floor first.
        mockMvc.perform(as(post("/api/v1/transport/trips/" + assigned.get("id").asText() + "/depart"), TENANT, manager)
                        .content("{\"odometerKm\":-5,\"version\":" + assigned.get("version").asLong() + "}"))
                .andExpect(status().isBadRequest());

        JsonNode departed = depart(assigned.get("id").asText(), assigned.get("version").asLong(), 500);
        mockMvc.perform(as(post("/api/v1/transport/trips/" + departed.get("id").asText() + "/complete"), TENANT, manager)
                        .content("{\"odometerKm\":400,\"version\":" + departed.get("version").asLong() + "}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anImplausibleDistanceIsAWarningNotARefusal() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        JsonNode assigned = assign(trip.get("id").asText(), trip.get("version").asLong(), vehicleId, driverId, null);
        JsonNode departed = depart(assigned.get("id").asText(), assigned.get("version").asLong(), 100);
        JsonNode completed = complete(departed.get("id").asText(), departed.get("version").asLong(), 3000);

        assertThat(completed.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(completed.get("warning").asText()).contains("2900");
    }

    @Test
    void abortingNeedsAReasonAndPutsTheVehicleBack() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        JsonNode assigned = assign(trip.get("id").asText(), trip.get("version").asLong(), vehicleId, driverId, null);
        JsonNode departed = depart(assigned.get("id").asText(), assigned.get("version").asLong(), 200);

        mockMvc.perform(as(post("/api/v1/transport/trips/" + departed.get("id").asText() + "/abort"), TENANT, manager)
                        .content("{\"version\":" + departed.get("version").asLong() + "}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(as(post("/api/v1/transport/trips/" + departed.get("id").asText() + "/abort"), TENANT, manager)
                        .content("{\"reason\":\"Broke down at Karuri\",\"version\":" + departed.get("version").asLong() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ABORTED"))
                .andExpect(jsonPath("$.abortReason").value("Broke down at Karuri"));

        mockMvc.perform(as(get("/api/v1/transport/vehicles/" + vehicleId), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"));
    }

    @Test
    void aStaleActionIsRefused() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        JsonNode assigned = assign(trip.get("id").asText(), trip.get("version").asLong(), vehicleId, driverId, null);
        long staleVersion = assigned.get("version").asLong();
        depart(assigned.get("id").asText(), staleVersion, 100);

        mockMvc.perform(as(post("/api/v1/transport/trips/" + assigned.get("id").asText() + "/complete"), TENANT, manager)
                        .content("{\"odometerKm\":150,\"version\":" + staleVersion + "}"))
                .andExpect(status().isConflict());
    }

    @Test
    void closingBeforeReconciliationIsRefusedWithTheReason() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        JsonNode assigned = assign(trip.get("id").asText(), trip.get("version").asLong(), vehicleId, driverId, null);
        JsonNode departed = depart(assigned.get("id").asText(), assigned.get("version").asLong(), 100);
        JsonNode completed = complete(departed.get("id").asText(), departed.get("version").asLong(), 120);

        mockMvc.perform(as(post("/api/v1/transport/trips/" + completed.get("id").asText() + "/close"), TENANT, manager)
                        .content("{\"version\":" + completed.get("version").asLong() + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Reconcile")));
    }

    @Test
    void aVehicleWithAnOpenTripCannotBeRetiredAndARouteCannotBeDeactivated() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        assign(trip.get("id").asText(), trip.get("version").asLong(), vehicleId, driverId, null);

        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + vehicleId + "/retire"), TENANT, manager))
                .andExpect(status().isConflict());
        mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/deactivate"), TENANT, manager))
                .andExpect(status().isConflict());
    }

    @Test
    void movingAWindowCannotPutACrewMemberOnTwoTripsAtOnce() throws Exception {
        String secondVehicle = createVehicle("KDB 300A");
        JsonNode morning = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        assign(morning.get("id").asText(), morning.get("version").asLong(), vehicleId, driverId, null);

        // The same driver later in the morning is fine; nothing overlaps yet.
        JsonNode later = createTrip(routeId, "2026-12-14T08:00:00Z", "2026-12-14T10:00:00Z",
                secondVehicle, driverId);
        long version = later.get("version").asLong();

        // Moving it back onto the first trip's window is not.
        mockMvc.perform(as(put("/api/v1/transport/trips/" + later.get("id").asText()), TENANT, manager)
                        .content("{\"routeId\":\"" + routeId + "\",\"vehicleId\":\"" + secondVehicle + "\","
                                + "\"scheduledDeparture\":\"2026-12-14T06:00:00Z\","
                                + "\"scheduledArrival\":\"2026-12-14T08:00:00Z\",\"version\":" + version + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Peter Kamau")));
    }

    @Test
    void theBoardReturnsTheDayInOneRead() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);
        assign(trip.get("id").asText(), trip.get("version").asLong(), vehicleId, driverId, conductorId);

        mockMvc.perform(as(get("/api/v1/transport/trips/board").param("date", "2026-12-14"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.date").value("2026-12-14"))
                .andExpect(jsonPath("$.vehicles.length()").value(1))
                .andExpect(jsonPath("$.trips.length()").value(1))
                .andExpect(jsonPath("$.trips[0].routeName").value("R46 Town"))
                .andExpect(jsonPath("$.trips[0].crew.length()").value(2))
                .andExpect(jsonPath("$.crew.length()").value(2));
    }

    @Test
    void anotherBusinessCannotSeeOrChangeATrip() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);

        mockMvc.perform(as(get("/api/v1/transport/trips/" + trip.get("id").asText()), OTHER, otherManager))
                .andExpect(status().isNotFound());
        mockMvc.perform(as(post("/api/v1/transport/trips/" + trip.get("id").asText() + "/depart"), OTHER, otherManager)
                        .content("{\"odometerKm\":10,\"version\":0}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void crewRolesAreValidated() throws Exception {
        JsonNode trip = createTrip(routeId, "2026-12-14T05:00:00Z", "2026-12-14T07:00:00Z", null, null);

        // Two drivers on one trip.
        mockMvc.perform(as(post("/api/v1/transport/trips/" + trip.get("id").asText() + "/assign"), TENANT, manager)
                        .content(assignBody(vehicleId, trip.get("version").asLong(),
                                new String[]{driverId, "DRIVER"}, new String[]{staff("Another Driver", "Driver"), "DRIVER"})))
                .andExpect(status().isBadRequest());

        // A person who is not on the staff.
        mockMvc.perform(as(post("/api/v1/transport/trips/" + trip.get("id").asText() + "/assign"), TENANT, manager)
                        .content(assignBody(vehicleId, trip.get("version").asLong(),
                                new String[]{"00000000-0000-4000-8000-000000000000"}, new String[]{"DRIVER"})))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ helpers

    private String createRouteWithStages() throws Exception {
        MvcResult created = mockMvc.perform(as(post("/api/v1/transport/routes"), TENANT, manager)
                        .content("{\"name\":\"R46 Town\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String id = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
        for (String stage : new String[]{"Odeon", "Kikuyu"}) {
            mockMvc.perform(as(post("/api/v1/transport/routes/" + id + "/stages"), TENANT, manager)
                            .content("{\"name\":\"" + stage + "\"}"))
                    .andExpect(status().isOk());
        }
        return id;
    }

    private String createVehicle(String registration) throws Exception {
        MvcResult created = mockMvc.perform(as(post("/api/v1/transport/vehicles"), TENANT, manager)
                        .content("{\"registration\":\"" + registration + "\",\"approvedCapacity\":14}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
    }

    private String staff(String name, String title) {
        StaffProfile profile = new StaffProfile();
        profile.setBusinessId(TENANT);
        profile.setDisplayName(name);
        profile.setTitle(title);
        profile.setEmploymentStatus("ACTIVE");
        profile.setIncludeInPayroll(false);
        return staffProfileRepository.save(profile).getId();
    }

    private JsonNode createTrip(String route, String departure, String arrival, String vehicle, String driver) throws Exception {
        return createTripWithKey(route, departure, arrival, null, vehicle, driver, null);
    }

    private JsonNode createTripWithKey(String route, String departure, String arrival, String clientTripId) throws Exception {
        return createTripWithKey(route, departure, arrival, clientTripId, null, null, null);
    }

    private JsonNode createTripWithKey(String route, String departure, String arrival, String clientTripId,
                                       String vehicle, String driver, String conductor) throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/trips"), TENANT, manager)
                        .content(tripBody(route, departure, arrival, vehicle, driver, conductor, clientTripId)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private String tripBody(String route, String departure, String arrival, String vehicle,
                            String driver, String conductor) {
        return tripBody(route, departure, arrival, vehicle, driver, conductor, null);
    }

    private String tripBody(String route, String departure, String arrival, String vehicle,
                            String driver, String conductor, String clientTripId) {
        StringBuilder crew = new StringBuilder("[");
        if (driver != null) {
            crew.append("{\"staffProfileId\":\"").append(driver).append("\",\"role\":\"DRIVER\"}");
        }
        if (conductor != null) {
            if (driver != null) crew.append(",");
            crew.append("{\"staffProfileId\":\"").append(conductor).append("\",\"role\":\"CONDUCTOR\"}");
        }
        crew.append("]");
        return "{\"routeId\":\"" + route + "\","
                + (vehicle == null ? "" : "\"vehicleId\":\"" + vehicle + "\",")
                + "\"scheduledDeparture\":\"" + departure + "\","
                + "\"scheduledArrival\":\"" + arrival + "\","
                + (clientTripId == null ? "" : "\"clientTripId\":\"" + clientTripId + "\",")
                + "\"crew\":" + crew + "}";
    }

    private JsonNode assign(String tripId, long version, String vehicle, String driver, String conductor) throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/trips/" + tripId + "/assign"), TENANT, manager)
                        .content(assignBody(vehicle, version,
                                new String[]{driver, conductor},
                                new String[]{"DRIVER", "CONDUCTOR"})))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private String assignBody(String vehicle, long version, String[] people, String[] roles) {
        StringBuilder crew = new StringBuilder("[");
        for (int i = 0; i < people.length; i++) {
            if (people[i] == null) continue;
            if (crew.length() > 1) crew.append(",");
            crew.append("{\"staffProfileId\":\"").append(people[i]).append("\",\"role\":\"").append(roles[i]).append("\"}");
        }
        crew.append("]");
        return "{\"vehicleId\":\"" + vehicle + "\",\"version\":" + version + ",\"crew\":" + crew + "}";
    }

    private JsonNode depart(String tripId, long version, int odometer) throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/trips/" + tripId + "/depart"), TENANT, manager)
                        .content("{\"odometerKm\":" + odometer + ",\"version\":" + version + "}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode complete(String tripId, long version, int odometer) throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/trips/" + tripId + "/complete"), TENANT, manager)
                        .content("{\"odometerKm\":" + odometer + ",\"version\":" + version + "}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
