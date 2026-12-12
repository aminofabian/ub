package zelisline.ub.transport.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;

import zelisline.ub.platform.media.CloudinaryImageService;
import zelisline.ub.platform.media.CloudinaryUploadResult;
import zelisline.ub.platform.security.TestAuthenticationFilter;

/**
 * Vehicle papers and the fleet import (milestone M2): a paper expiring today still counts today, a
 * replaced paper keeps its history, an expired one makes the vehicle not road-legal, and a fleet
 * CSV can be previewed, partially imported and re-run safely.
 */
class TransportDocumentsIT extends TransportTestSupport {

    @MockitoBean
    private CloudinaryImageService mediaStore;

    @BeforeEach
    void seed() {
        seedFleetWorld();
        when(mediaStore.isConfigured()).thenReturn(true);
        when(mediaStore.uploadImageToFolder(any(byte[].class), anyString(), anyString(), anyBoolean()))
                .thenReturn(new CloudinaryUploadResult(
                        "transport/doc-1", "https://cdn.example.test/doc-1.jpg",
                        100, 100, 1000L, "jpg", "image/jpeg", null, null, null));
    }

    // ------------------------------------------------------------------ documents

    @Test
    void aPaperThatExpiresTodayIsStillValidToday() throws Exception {
        String vehicleId = createSimpleVehicle("KDA 111A");
        addDocument(vehicleId, "INSURANCE", nairobiToday());

        mockMvc.perform(as(get("/api/v1/transport/vehicles/road-worthiness"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].roadLegal").value(true))
                // It counts today, but it is inside the warning window, so the screen says so.
                .andExpect(jsonPath("$[0].issues[0].state").value("EXPIRING"));
    }

    @Test
    void anExpiredPaperMakesTheVehicleNotRoadLegal() throws Exception {
        String vehicleId = createSimpleVehicle("KDA 222A");
        addDocument(vehicleId, "PSV", nairobiToday().minusDays(1));

        mockMvc.perform(as(get("/api/v1/transport/vehicles/road-worthiness"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].roadLegal").value(false))
                .andExpect(jsonPath("$[0].issues[0].state").value("EXPIRED"))
                // Blocking is off until the owner turns it on (scope §9.8).
                .andExpect(jsonPath("$[0].blocking").value(false));
    }

    @Test
    void aVehicleWithNoPapersAtAllIsNotRoadLegal() throws Exception {
        createSimpleVehicle("KDA 333A");

        mockMvc.perform(as(get("/api/v1/transport/vehicles/road-worthiness"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].roadLegal").value(false));
    }

    @Test
    void replacingAPaperKeepsTheOldOneForHistory() throws Exception {
        String vehicleId = createSimpleVehicle("KDA 444A");
        JsonNode old = addDocument(vehicleId, "INSURANCE", LocalDate.now().plusYears(1));

        mockMvc.perform(as(post("/api/v1/transport/documents/" + old.get("id").asText() + "/replace"), TENANT, manager)
                        .content("{\"docType\":\"INSURANCE\",\"number\":\"INS-2\","
                                + "\"expiresOn\":\"" + LocalDate.now().plusYears(2) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number").value("INS-2"));

        // The list shows one current paper; the old row is still there, inactive.
        mockMvc.perform(as(get("/api/v1/transport/vehicles/" + vehicleId + "/documents"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].number").value("INS-2"));
        assertThat(documentRepository.findAll()).hasSize(2);
        assertThat(documentRepository.findAll().stream().filter(d -> !d.isActive())).hasSize(1);
    }

    @Test
    void aPhotoCanBeAttachedToAPaper() throws Exception {
        String vehicleId = createSimpleVehicle("KDA 555A");
        JsonNode doc = addDocument(vehicleId, "INSPECTION", LocalDate.now().plusMonths(6));

        MockMultipartFile file = new MockMultipartFile("file", "inspection.jpg", "image/jpeg",
                new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 1, 2, 3});

        mockMvc.perform(multipart("/api/v1/transport/documents/" + doc.get("id").asText() + "/file")
                        .file(file)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, manager.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, manager.getRoleId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileUrl").value("https://cdn.example.test/doc-1.jpg"));
    }

    @Test
    void aRetiredVehiclesPapersAreReadOnly() throws Exception {
        String vehicleId = createSimpleVehicle("KDA 666A");
        addDocument(vehicleId, "INSURANCE", LocalDate.now().plusYears(1));
        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + vehicleId + "/retire"), TENANT, manager))
                .andExpect(status().isOk());

        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + vehicleId + "/documents"), TENANT, manager)
                        .content("{\"docType\":\"PSV\",\"expiresOn\":\"2028-01-01\"}"))
                .andExpect(status().isConflict());

        // Reading them still works: they are the vehicle's history.
        mockMvc.perform(as(get("/api/v1/transport/vehicles/" + vehicleId + "/documents"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void anotherBusinessCannotSeeOrAddPapers() throws Exception {
        String vehicleId = createSimpleVehicle("KDA 777A");
        addDocument(vehicleId, "INSURANCE", LocalDate.now().plusYears(1));

        mockMvc.perform(as(get("/api/v1/transport/vehicles/" + vehicleId + "/documents"), OTHER, otherManager))
                .andExpect(status().isNotFound());
        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + vehicleId + "/documents"), OTHER, otherManager)
                        .content("{\"docType\":\"PSV\",\"expiresOn\":\"2028-01-01\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void theExpiryQueueOnlyHasPapersInsideTheWindow() throws Exception {
        String vehicleId = createSimpleVehicle("KDA 888A");
        addDocument(vehicleId, "INSURANCE", LocalDate.now().plusDays(10));
        addDocument(vehicleId, "INSPECTION", LocalDate.now().plusDays(200));

        mockMvc.perform(as(get("/api/v1/transport/documents/expiring"), TENANT, manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].docType").value("INSURANCE"));
    }

    @Test
    void anExpiryBeforeTheIssueDateIsRefused() throws Exception {
        String vehicleId = createSimpleVehicle("KDA 999A");
        mockMvc.perform(as(post("/api/v1/transport/vehicles/" + vehicleId + "/documents"), TENANT, manager)
                        .content("{\"docType\":\"INSURANCE\",\"issuedOn\":\"2027-06-01\",\"expiresOn\":\"2027-01-01\"}"))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ import

    @Test
    void aDryRunReportsWhatItWouldDoAndWritesNothing() throws Exception {
        String csv = """
                registration,capacity,make,model,owner,ownerPhone
                KCA 001A,14,Toyota,Hiace,Njeri,0712 345 678
                KCA 002A,33,Toyota,Coaster,,
                KCA 003A,0,Broken,Row,,
                """;
        JsonNode result = importCsv(csv, true);

        assertThat(result.get("dryRun").asBoolean()).isTrue();
        assertThat(result.get("total").asInt()).isEqualTo(3);
        assertThat(result.get("created").asInt()).isEqualTo(2);
        assertThat(result.get("skipped").asInt()).isEqualTo(1);
        assertThat(result.get("errors")).hasSize(1);
        assertThat(vehicleRepository.count()).isZero();
    }

    @Test
    void importingThenReImportingTheSameFileIsSafe() throws Exception {
        String csv = """
                registration,capacity,make,model
                KCB 001A,14,Toyota,Hiace
                KCB 002A,33,Toyota,Coaster
                """;
        JsonNode first = importCsv(csv, false);
        assertThat(first.get("created").asInt()).isEqualTo(2);
        assertThat(vehicleRepository.count()).isEqualTo(2);

        JsonNode second = importCsv(csv, false);
        assertThat(second.get("created").asInt()).isZero();
        assertThat(second.get("updated").asInt()).isEqualTo(2);
        assertThat(vehicleRepository.count()).isEqualTo(2);
    }

    @Test
    void aDuplicatePlateInsideOneFileIsReportedNotImportedTwice() throws Exception {
        String csv = """
                registration,capacity
                KCC 001A,14
                kcc 001a,33
                """;
        JsonNode result = importCsv(csv, false);

        assertThat(result.get("created").asInt()).isEqualTo(1);
        assertThat(result.get("errors")).hasSize(1);
        assertThat(vehicleRepository.count()).isEqualTo(1);
    }

    @Test
    void unknownColumnsAreIgnoredWithAWarning() throws Exception {
        String csv = """
                registration,capacity,colour
                KCD 001A,14,White
                """;
        JsonNode result = importCsv(csv, true);

        assertThat(result.get("warnings")).hasSize(1);
        assertThat(result.get("warnings").get(0).asText()).contains("colour");
    }

    // ------------------------------------------------------------------ helpers

    private String createSimpleVehicle(String registration) throws Exception {
        return createVehicle(TENANT, manager,
                "{\"registration\":\"" + registration + "\",\"approvedCapacity\":14}", 200)
                .get("id").asText();
    }

    private JsonNode addDocument(String vehicleId, String type, LocalDate expiresOn) throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/vehicles/" + vehicleId + "/documents"),
                        TENANT, manager)
                        .content("{\"docType\":\"" + type + "\",\"number\":\"" + type + "-1\","
                                + "\"expiresOn\":\"" + expiresOn + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode importCsv(String csv, boolean dryRun) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "fleet.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8));
        MvcResult result = mockMvc.perform(multipart("/api/v1/transport/vehicles/import")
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
