package zelisline.ub.transport.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;

import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.transport.repository.FareRuleRepository;
import zelisline.ub.transport.repository.RouteRepository;
import zelisline.ub.transport.repository.RouteStageRepository;

import org.springframework.beans.factory.annotation.Autowired;

/**
 * Routes, stages and the fare matrix (milestone M3): a fare is priced by stage identity, only one
 * rule may cover a pair at a time, a missing pair is named rather than sold at zero, and a CSV can
 * bring the whole route in.
 */
class TransportRoutesIT extends TransportTestSupport {

    @Autowired
    private RouteRepository routeRepository;
    @Autowired
    private RouteStageRepository stageRepository;
    @Autowired
    private FareRuleRepository fareRepository;

    @BeforeEach
    void seed() {
        seedFleetWorld();
        fareRepository.deleteAll();
        stageRepository.deleteAll();
        routeRepository.deleteAll();
    }

    @Test
    void aRouteIsCreatedWithItsStagesInOrder() throws Exception {
        String routeId = createRoute("R46 Town");
        addStage(routeId, "Odeon");
        addStage(routeId, "Kencom");
        addStage(routeId, "Kikuyu");

        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("R46 Town"))
                .andExpect(jsonPath("$.stages[0].name").value("Odeon"))
                .andExpect(jsonPath("$.stages[1].name").value("Kencom"))
                .andExpect(jsonPath("$.stages[2].name").value("Kikuyu"))
                .andExpect(jsonPath("$.stages[2].sequence").value(3));
    }

    @Test
    void aStageNameIsUniqueOnARoute() throws Exception {
        String routeId = createRoute("R46 Town");
        addStage(routeId, "Odeon");

        mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/stages"), TENANT, manager)
                        .content("{\"name\":\"odeon\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void aFareIsPricedFromStageIdsAndResolvedByDate() throws Exception {
        String routeId = createRoute("R46 Town");
        String odeon = addStage(routeId, "Odeon");
        String kikuyu = addStage(routeId, "Kikuyu");
        addFare(routeId, odeon, kikuyu, "50", "2026-01-01", "2026-12-31", false);

        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/fare")
                        .param("from", odeon)
                        .param("to", kikuyu)
                        .param("at", "2026-06-01"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(50))
                .andExpect(jsonPath("$.fromStage").value("Odeon"))
                .andExpect(jsonPath("$.toStage").value("Kikuyu"));

        // Next year's fare is a new window, not a second answer for this one.
        addFare(routeId, odeon, kikuyu, "70", "2027-01-01", null, false);
        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/fare")
                        .param("from", odeon)
                        .param("to", kikuyu)
                        .param("at", "2026-12-31"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(50));
        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/fare")
                        .param("from", odeon)
                        .param("to", kikuyu)
                        .param("at", "2027-02-01"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(70));
    }

    @Test
    void aMissingPairNamesBothStagesAndIsNeverZero() throws Exception {
        String routeId = createRoute("R46 Town");
        String odeon = addStage(routeId, "Odeon");
        String kikuyu = addStage(routeId, "Kikuyu");

        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/fare")
                        .param("from", odeon)
                        .param("to", kikuyu)
                        .param("at", "2026-06-01"), TENANT, manager))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Odeon")))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Kikuyu")));
    }

    @Test
    void aFareIsDirectionalUntilBothWaysIsAskedFor() throws Exception {
        String routeId = createRoute("R46 Town");
        String odeon = addStage(routeId, "Odeon");
        String kikuyu = addStage(routeId, "Kikuyu");
        // The morning fare runs until the end of June.
        addFare(routeId, odeon, kikuyu, "50", "2026-01-01", "2026-06-30", false);

        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/fare")
                        .param("from", kikuyu)
                        .param("to", odeon)
                        .param("at", "2026-06-01"), TENANT, manager))
                .andExpect(status().isNotFound());

        // The evening return, written both ways from July: it writes the reverse pair too.
        addFare(routeId, kikuyu, odeon, "60", "2026-07-01", null, true);

        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/fare")
                        .param("from", odeon)
                        .param("to", kikuyu)
                        .param("at", "2026-08-01"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(60));
        // And the morning fare still answers for its own window.
        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/fare")
                        .param("from", odeon)
                        .param("to", kikuyu)
                        .param("at", "2026-03-01"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(50));
    }

    @Test
    void aPairCannotHaveTwoOverlappingWindows() throws Exception {
        String routeId = createRoute("R46 Town");
        String odeon = addStage(routeId, "Odeon");
        String kikuyu = addStage(routeId, "Kikuyu");
        addFare(routeId, odeon, kikuyu, "50", "2026-01-01", "2026-06-30", false);

        mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/fares"), TENANT, manager)
                        .content("{\"fromStageId\":\"" + odeon + "\",\"toStageId\":\"" + kikuyu + "\","
                                + "\"amount\":60,\"validFrom\":\"2026-06-01\"}"))
                .andExpect(status().isConflict());

        // A window that starts the day after the first ends is fine.
        mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/fares"), TENANT, manager)
                        .content("{\"fromStageId\":\"" + odeon + "\",\"toStageId\":\"" + kikuyu + "\","
                                + "\"amount\":60,\"validFrom\":\"2026-07-01\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void aFareToTheSameStageOrInFractionalShillingsIsRefused() throws Exception {
        String routeId = createRoute("R46 Town");
        String odeon = addStage(routeId, "Odeon");
        String kikuyu = addStage(routeId, "Kikuyu");

        mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/fares"), TENANT, manager)
                        .content("{\"fromStageId\":\"" + odeon + "\",\"toStageId\":\"" + odeon + "\","
                                + "\"amount\":50,\"validFrom\":\"2026-01-01\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/fares"), TENANT, manager)
                        .content("{\"fromStageId\":\"" + odeon + "\",\"toStageId\":\"" + kikuyu + "\","
                                + "\"amount\":50.50,\"validFrom\":\"2026-01-01\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void reorderingStagesKeepsTheFaresOnTheSamePairs() throws Exception {
        String routeId = createRoute("R46 Town");
        String odeon = addStage(routeId, "Odeon");
        String kencom = addStage(routeId, "Kencom");
        String kikuyu = addStage(routeId, "Kikuyu");
        addFare(routeId, odeon, kikuyu, "50", "2026-01-01", null, false);

        mockMvc.perform(as(put("/api/v1/transport/routes/" + routeId + "/stages/order"), TENANT, manager)
                        .content("{\"stageIds\":[\"" + kikuyu + "\",\"" + kencom + "\",\"" + odeon + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stages[0].name").value("Kikuyu"))
                .andExpect(jsonPath("$.stages[2].name").value("Odeon"));

        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/fare")
                        .param("from", odeon)
                        .param("to", kikuyu)
                        .param("at", "2026-06-01"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(50));
    }

    @Test
    void aStageWithAFareCannotBeRemovedAndDeletingOneClosesTheGap() throws Exception {
        String routeId = createRoute("R46 Town");
        String odeon = addStage(routeId, "Odeon");
        String kencom = addStage(routeId, "Kencom");
        String kikuyu = addStage(routeId, "Kikuyu");
        addFare(routeId, odeon, kikuyu, "50", "2026-01-01", null, false);

        mockMvc.perform(as(delete("/api/v1/transport/routes/" + routeId + "/stages/" + kikuyu), TENANT, manager))
                .andExpect(status().isConflict());
        mockMvc.perform(as(delete("/api/v1/transport/routes/" + routeId + "/stages/" + kencom), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stages.length()").value(2))
                .andExpect(jsonPath("$.stages[1].name").value("Kikuyu"))
                .andExpect(jsonPath("$.stages[1].sequence").value(2));
    }

    @Test
    void aCategoryFareDoesNotHideTheOrdinaryOne() throws Exception {
        String routeId = createRoute("R46 Town");
        String odeon = addStage(routeId, "Odeon");
        String kikuyu = addStage(routeId, "Kikuyu");
        addFare(routeId, odeon, kikuyu, "50", "2026-01-01", null, false);
        mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/fares"), TENANT, manager)
                        .content("{\"fromStageId\":\"" + odeon + "\",\"toStageId\":\"" + kikuyu + "\","
                                + "\"amount\":30,\"validFrom\":\"2026-01-01\",\"category\":\"SCHOOL\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/fare")
                        .param("from", odeon)
                        .param("to", kikuyu)
                        .param("at", "2026-06-01"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(50));
    }

    @Test
    void theMatrixShowsOnlyTheRulesInForce() throws Exception {
        String routeId = createRoute("R46 Town");
        String odeon = addStage(routeId, "Odeon");
        String kikuyu = addStage(routeId, "Kikuyu");
        addFare(routeId, odeon, kikuyu, "50", "2026-01-01", "2026-06-30", false);
        addFare(routeId, odeon, kikuyu, "70", "2026-07-01", null, false);

        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/matrix")
                        .param("on", "2026-03-01"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fares.length()").value(1))
                .andExpect(jsonPath("$.fares[0].amount").value(50));

        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId + "/matrix")
                        .param("on", "2026-08-01"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fares[0].amount").value(70));
    }

    @Test
    void aReaderMaySeeRoutesButNotChangeThem() throws Exception {
        String routeId = createRoute("R46 Town");
        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId), TENANT, reader))
                .andExpect(status().isOk());
        mockMvc.perform(as(post("/api/v1/transport/routes"), TENANT, reader)
                        .content("{\"name\":\"R99\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void anotherBusinessCannotSeeOrChangeARoute() throws Exception {
        String routeId = createRoute("R46 Town");
        mockMvc.perform(as(get("/api/v1/transport/routes/" + routeId), OTHER, otherManager))
                .andExpect(status().isNotFound());
        mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/stages"), OTHER, otherManager)
                        .content("{\"name\":\"Theirs\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void aShopHasNoRoutes() throws Exception {
        mockMvc.perform(as(get("/api/v1/transport/routes"), RETAIL, retailManager))
                .andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ import

    @Test
    void aDryRunReportsWhatItWouldDoAndWritesNothing() throws Exception {
        String csv = String.join("\n",
                "route,code,stage,sequence,from_stage,to_stage,fare,valid_from,valid_to",
                "R46 Town,R46,Odeon,1,,,,",
                "R46 Town,R46,Kencom,2,,,,",
                "R46 Town,R46,Kikuyu,3,,,,",
                "R46 Town,R46,,,Odeon,Kikuyu,50,2026-01-01,",
                "R46 Town,R46,,,Kencom,Kikuyu,30,2026-01-01,",
                "R46 Town,R46,,,Odeon,Nowhere,40,2026-01-01,");
        JsonNode result = importRoutes(csv, true);

        assertThat(result.get("dryRun").asBoolean()).isTrue();
        assertThat(result.get("routesCreated").asInt()).isEqualTo(1);
        assertThat(result.get("stagesCreated").asInt()).isEqualTo(3);
        assertThat(result.get("faresCreated").asInt()).isEqualTo(2);
        assertThat(result.get("errors")).hasSize(1);
        assertThat(routeRepository.count()).isZero();
    }

    @Test
    void importingThenReImportingTheSameFileIsSafe() throws Exception {
        String csv = String.join("\n",
                "route,stage,sequence,from_stage,to_stage,fare,valid_from",
                "R46 Town,Odeon,1,,,,",
                "R46 Town,Kikuyu,2,,,,",
                "R46 Town,,,Odeon,Kikuyu,50,2026-01-01");

        JsonNode first = importRoutes(csv, false);
        assertThat(first.get("faresCreated").asInt()).isEqualTo(1);
        assertThat(routeRepository.count()).isEqualTo(1);
        assertThat(stageRepository.count()).isEqualTo(2);
        assertThat(fareRepository.count()).isEqualTo(1);

        JsonNode second = importRoutes(csv, false);
        assertThat(second.get("routesCreated").asInt()).isZero();
        assertThat(second.get("stagesCreated").asInt()).isZero();
        assertThat(second.get("faresCreated").asInt()).isZero();
        assertThat(routeRepository.count()).isEqualTo(1);
    }

    @Test
    void aFareRowBeforeItsStageRowsIsReportedNotGuessed() throws Exception {
        String csv = String.join("\n",
                "route,stage,from_stage,to_stage,fare,valid_from",
                "R46 Town,,Odeon,Kikuyu,50,2026-01-01",
                "R46 Town,Odeon,,,,",
                "R46 Town,Kikuyu,,,,");
        JsonNode result = importRoutes(csv, false);

        assertThat(result.get("errors")).hasSize(1);
        assertThat(result.get("errors").get(0).get("row").asInt()).isEqualTo(2);
        assertThat(result.get("stagesCreated").asInt()).isEqualTo(2);
        assertThat(fareRepository.count()).isZero();
    }

    // ------------------------------------------------------------------ helpers

    private String createRoute(String name) throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/routes"), TENANT, manager)
                        .content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private String addStage(String routeId, String name) throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/stages"), TENANT, manager)
                        .content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode detail = objectMapper.readTree(result.getResponse().getContentAsString());
        List<String> ids = new ArrayList<>();
        detail.get("stages").forEach(stage -> ids.add(stage.get("id").asText()));
        return ids.get(ids.size() - 1);
    }

    private void addFare(String routeId, String from, String to, String amount,
                         String validFrom, String validTo, boolean bothWays) throws Exception {
        String body = "{\"fromStageId\":\"" + from + "\",\"toStageId\":\"" + to + "\",\"amount\":" + amount
                + ",\"validFrom\":\"" + validFrom + "\""
                + (validTo == null ? "" : ",\"validTo\":\"" + validTo + "\"")
                + ",\"bothWays\":" + bothWays + "}";
        mockMvc.perform(as(post("/api/v1/transport/routes/" + routeId + "/fares"), TENANT, manager).content(body))
                .andExpect(status().isOk());
    }

    private JsonNode importRoutes(String csv, boolean dryRun) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "routes.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8));
        MvcResult result = mockMvc.perform(multipart("/api/v1/transport/routes/import")
                        .file(file)
                        .param("dryRun", String.valueOf(dryRun))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, manager.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, manager.getRoleId()))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
