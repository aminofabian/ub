package zelisline.ub.transport.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Vehicles and their owners (milestone M2): a plate is unique however it is typed, a vehicle is
 * retired rather than deleted, a stale edit is refused, and no tenant can see another's fleet.
 */
class TransportFleetIT extends TransportTestSupport {

    @BeforeEach
    void seed() {
        seedFleetWorld();
    }

    @Test
    void aVehicleIsCreatedWithTheBusinessDefaultCategory() throws Exception {
        JsonNode created = createVehicle(TENANT, manager,
                "{\"registration\":\"KDA 123A\",\"approvedCapacity\":14,\"make\":\"Toyota\",\"model\":\"Hiace\","
                        + "\"ownership\":\"OWNED\",\"odometerKm\":120000}", 200);

        assertThat(created.get("registration").asText()).isEqualTo("KDA 123A");
        // No category was given, so the business default (none set) falls back to matatu.
        assertThat(created.get("category").asText()).isEqualTo("MATATU");
        assertThat(created.get("status").asText()).isEqualTo("AVAILABLE");
        assertThat(created.get("revenueModel").asText()).isEqualTo("OWNER_OPERATOR");
        assertThat(created.get("odometerKm").asInt()).isEqualTo(120000);
    }

    @Test
    void aPlateIsUniqueHoweverItIsTyped() throws Exception {
        createVehicle(TENANT, manager, "{\"registration\":\"KDA 123A\",\"approvedCapacity\":14}", 200);

        mockMvc.perform(as(post("/api/v1/transport/vehicles"), TENANT, manager)
                        .content("{\"registration\":\"kda  123a\",\"approvedCapacity\":33}"))
                .andExpect(status().isConflict());
    }

    @Test
    void capacityMustBeBetweenOneAndOneHundred() throws Exception {
        mockMvc.perform(as(post("/api/v1/transport/vehicles"), TENANT, manager)
                        .content("{\"registration\":\"KDB 1\",\"approvedCapacity\":0}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(post("/api/v1/transport/vehicles"), TENANT, manager)
                        .content("{\"registration\":\"KDB 2\",\"approvedCapacity\":101}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aThirdPartyVehicleNeedsItsOwner() throws Exception {
        mockMvc.perform(as(post("/api/v1/transport/vehicles"), TENANT, manager)
                        .content("{\"registration\":\"KDC 1\",\"approvedCapacity\":14,\"ownership\":\"THIRD_PARTY\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anOwnerIsRecordedInlineWithANormalisedPhone() throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/owners"), TENANT, manager)
                        .content("{\"name\":\"Njeri Wambui\",\"phone\":\"0712 345 678\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode owner = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(owner.get("phone").asText()).isEqualTo("254712345678");

        createVehicle(TENANT, manager, "{\"registration\":\"KDD 1\",\"approvedCapacity\":14,"
                + "\"ownership\":\"THIRD_PARTY\",\"ownerId\":\"" + owner.get("id").asText() + "\"}", 200);

        mockMvc.perform(as(get("/api/v1/transport/owners"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Njeri Wambui"))
                .andExpect(jsonPath("$[0].vehicleCount").value(1));
    }

    @Test
    void anOwnerFromAnotherBusinessCannotBeAttached() throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/owners"), OTHER, otherManager)
                        .content("{\"name\":\"Their owner\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String ownerId = objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(as(post("/api/v1/transport/vehicles"), TENANT, manager)
                        .content("{\"registration\":\"KDE 1\",\"approvedCapacity\":14,"
                                + "\"ownership\":\"THIRD_PARTY\",\"ownerId\":\"" + ownerId + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aStaleEditIsRefusedWithConflict() throws Exception {
        JsonNode created = createVehicle(TENANT, manager,
                "{\"registration\":\"KDF 1\",\"approvedCapacity\":14}", 200);
        String id = created.get("id").asText();
        long version = created.get("version").asLong();

        mockMvc.perform(as(put("/api/v1/transport/vehicles/" + id), TENANT, manager)
                        .content("{\"registration\":\"KDF 1\",\"approvedCapacity\":18,\"version\":" + version + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvedCapacity").value(18));

        // The editor still holds the old version.
        mockMvc.perform(as(put("/api/v1/transport/vehicles/" + id), TENANT, manager)
                        .content("{\"registration\":\"KDF 1\",\"approvedCapacity\":33,\"version\":" + version + "}"))
                .andExpect(status().isConflict());
    }

    @Test
    void theOdometerCannotRunBackwards() throws Exception {
        JsonNode created = createVehicle(TENANT, manager,
                "{\"registration\":\"KDG 1\",\"approvedCapacity\":14,\"odometerKm\":90000}", 200);
        String id = created.get("id").asText();
        long version = created.get("version").asLong();

        mockMvc.perform(as(put("/api/v1/transport/vehicles/" + id), TENANT, manager)
                        .content("{\"registration\":\"KDG 1\",\"approvedCapacity\":14,\"odometerKm\":80000,"
                                + "\"version\":" + version + "}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aRetiredVehicleKeepsItsHistoryAndFreesItsPlate() throws Exception {
        JsonNode created = createVehicle(TENANT, manager,
                "{\"registration\":\"KDH 1\",\"approvedCapacity\":14}", 200);
        String id = created.get("id").asText();

        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + id + "/retire"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RETIRED"))
                .andExpect(jsonPath("$.active").value(false));

        // The plate can be registered again as a different vehicle.
        createVehicle(TENANT, manager, "{\"registration\":\"KDH 1\",\"approvedCapacity\":14}", 200);

        // And the retired one is still readable, but not editable.
        mockMvc.perform(as(get("/api/v1/transport/vehicles/" + id), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RETIRED"));
        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + id + "/status"), TENANT, manager)
                        .content("{\"status\":\"AVAILABLE\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void aStatusChangeNeedsAReasonWhenTheVehicleIsOutOfService() throws Exception {
        JsonNode created = createVehicle(TENANT, manager,
                "{\"registration\":\"KDI 1\",\"approvedCapacity\":14}", 200);
        String id = created.get("id").asText();

        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + id + "/status"), TENANT, manager)
                        .content("{\"status\":\"MAINTENANCE\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + id + "/status"), TENANT, manager)
                        .content("{\"status\":\"MAINTENANCE\",\"reason\":\"Brakes\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("MAINTENANCE"));
    }

    @Test
    void aReaderSeesTheFleetButCannotChangeIt() throws Exception {
        createVehicle(TENANT, manager, "{\"registration\":\"KDJ 1\",\"approvedCapacity\":14}", 200);

        mockMvc.perform(as(get("/api/v1/transport/vehicles"), TENANT, reader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].registration").value("KDJ 1"));
        mockMvc.perform(as(post("/api/v1/transport/vehicles"), TENANT, reader)
                        .content("{\"registration\":\"KDK 1\",\"approvedCapacity\":14}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void anotherBusinessSeesNoneOfIt() throws Exception {
        JsonNode created = createVehicle(TENANT, manager,
                "{\"registration\":\"KDL 1\",\"approvedCapacity\":14}", 200);
        String id = created.get("id").asText();

        mockMvc.perform(as(get("/api/v1/transport/vehicles/" + id), OTHER, otherManager))
                .andExpect(status().isNotFound());
        mockMvc.perform(as(get("/api/v1/transport/vehicles"), OTHER, otherManager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void aShopHasNoFleet() throws Exception {
        mockMvc.perform(as(get("/api/v1/transport/vehicles"), RETAIL, retailManager))
                .andExpect(status().isForbidden());
    }

    @Test
    void retiredVehiclesStayOutOfTheDefaultList() throws Exception {
        JsonNode created = createVehicle(TENANT, manager,
                "{\"registration\":\"KDM 1\",\"approvedCapacity\":14}", 200);
        String id = created.get("id").asText();
        createVehicle(TENANT, manager, "{\"registration\":\"KDM 2\",\"approvedCapacity\":14}", 200);
        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + id + "/retire"), TENANT, manager))
                .andExpect(status().isOk());

        mockMvc.perform(as(get("/api/v1/transport/vehicles"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].registration").value("KDM 2"));

        mockMvc.perform(as(get("/api/v1/transport/vehicles").param("status", "RETIRED"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].registration").value("KDM 1"));
    }
}
