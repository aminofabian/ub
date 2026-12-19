package zelisline.ub.inventory.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.identity.domain.Permission;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.RolePermission;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.inventory.domain.SupplyBatch;
import zelisline.ub.inventory.domain.SupplyBatchExpense;
import zelisline.ub.inventory.repository.SupplyBatchExpenseRepository;
import zelisline.ub.inventory.repository.SupplyBatchRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class SupplyBatchListPagingIT {

    private static final String TENANT = "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee";
    private static final String OTHER_TENANT = "ffffffff-ffff-ffff-ffff-ffffffffffff";
    private static final String P_INV_R = "11111111-0000-0000-0000-000000000154";
    private static final String ROLE_OWNER = "22222222-0000-0000-0000-000000000199";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private BranchRepository branchRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private SupplyBatchRepository supplyBatchRepository;
    @Autowired private SupplyBatchExpenseRepository supplyBatchExpenseRepository;
    @Autowired private InventoryBatchRepository inventoryBatchRepository;
    @Autowired private SaleItemRepository saleItemRepository;
    @Autowired private SupplierRepository supplierRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User owner;
    private String branchId;

    @BeforeEach
    void seed() {
        saleItemRepository.deleteAll();
        supplyBatchExpenseRepository.deleteAll();
        inventoryBatchRepository.deleteAll();
        supplyBatchRepository.deleteAll();
        supplierRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        seedBusiness(TENANT, "Batch Shop", "batch-shop");
        seedBusiness(OTHER_TENANT, "Other Batch Shop", "other-batch-shop");

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Main");
        branchRepository.save(br);
        branchId = br.getId();

        Permission read = new Permission();
        read.setId(P_INV_R);
        read.setPermissionKey("inventory.read");
        read.setDescription("Read inventory");
        permissionRepository.save(read);

        Role role = new Role();
        role.setId(ROLE_OWNER);
        role.setBusinessId(null);
        role.setRoleKey("owner");
        role.setName("Owner");
        role.setSystem(true);
        roleRepository.save(role);

        RolePermission rp = new RolePermission();
        rp.setId(new RolePermission.Id(ROLE_OWNER, P_INV_R));
        rolePermissionRepository.save(rp);

        owner = new User();
        owner.setBusinessId(TENANT);
        owner.setEmail("owner-batches@test");
        owner.setName("Owner");
        owner.setRoleId(ROLE_OWNER);
        owner.setStatus(UserStatus.ACTIVE);
        owner.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(owner);
    }

    @Test
    void pageSlicesNewestFirstAndCountsEveryStatusForTheTenant() throws Exception {
        Instant base = Instant.parse("2026-11-01T08:00:00Z");
        seedBatch(TENANT, "SB-1001", "Alpha", null, base.plusSeconds(100), "active", "10", "5", "2");
        seedBatch(TENANT, "SB-1002", "Bravo", null, base.plusSeconds(200), "active", "10", "10", "3");
        seedBatch(TENANT, "SB-1003", "Charlie", null, base.plusSeconds(300), "soldout", "10", "0", "4");
        seedBatch(TENANT, "SB-1004", "Delta", null, base.plusSeconds(400), "closed", "10", "2", "5");
        seedBatch(TENANT, "SB-1005", "Echo", null, base.plusSeconds(500), "closed", "10", "8", "6");
        seedBatch(OTHER_TENANT, "SB-9001", "Other shop", null, base.plusSeconds(600), "active", "10", "5", "2");

        JsonNode first = getPage("page=0&size=2");
        assertThat(first.get("page").asInt()).isZero();
        assertThat(first.get("size").asInt()).isEqualTo(2);
        assertThat(first.get("totalElements").asLong()).isEqualTo(5);
        assertThat(first.get("totalPages").asInt()).isEqualTo(3);
        assertThat(first.get("hasMore").asBoolean()).isTrue();
        assertThat(batchNumbers(first)).containsExactly("SB-1005", "SB-1004");
        assertThat(first.get("statusCounts").get("total").asLong()).isEqualTo(5);
        assertThat(first.get("statusCounts").get("active").asLong()).isEqualTo(2);
        assertThat(first.get("statusCounts").get("soldout").asLong()).isEqualTo(1);
        assertThat(first.get("statusCounts").get("closed").asLong()).isEqualTo(2);

        JsonNode last = getPage("page=2&size=2");
        assertThat(batchNumbers(last)).containsExactly("SB-1001");
        assertThat(last.get("hasMore").asBoolean()).isFalse();

        JsonNode pastEnd = getPage("page=9&size=2");
        assertThat(pastEnd.get("content")).isEmpty();
        assertThat(pastEnd.get("hasMore").asBoolean()).isFalse();
        assertThat(pastEnd.get("totalElements").asLong()).isEqualTo(5);

        JsonNode active = getPage("page=0&size=10&status=active");
        assertThat(batchNumbers(active)).containsExactly("SB-1002", "SB-1001");
        assertThat(active.get("totalElements").asLong()).isEqualTo(2);
        // The chips still describe every status, not only the filtered rows.
        assertThat(active.get("statusCounts").get("total").asLong()).isEqualTo(5);
        assertThat(active.get("statusCounts").get("active").asLong()).isEqualTo(2);

        JsonNode found = getPage("page=0&size=10&search=CHARLIE");
        assertThat(batchNumbers(found)).containsExactly("SB-1003");
        assertThat(found.get("totalElements").asLong()).isEqualTo(1);

        // The original endpoint still returns the plain array the mobile stock app reads.
        MvcResult legacy = mockMvc.perform(get("/api/v1/inventory/supply-batches")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode legacyArray = objectMapper.readTree(legacy.getResponse().getContentAsString());
        assertThat(legacyArray.isArray()).isTrue();
        assertThat(legacyArray).hasSize(5);
    }

    @Test
    void pageSortsOnFinancialColumnsAndFindsSuppliersByName() throws Exception {
        Supplier acme = seedSupplier(TENANT, "Acme Supplies");
        Supplier zed = seedSupplier(TENANT, "Zed Supplies");
        Instant base = Instant.parse("2026-11-02T08:00:00Z");

        String one = seedBatch(TENANT, "SB-2001", "One", zed.getId(), base.plusSeconds(100), "active", "10", "3", "2");
        String two = seedBatch(TENANT, "SB-2002", "Two", acme.getId(), base.plusSeconds(200), "active", "10", "8", "5");
        String three = seedBatch(TENANT, "SB-2003", "Three", null, base.plusSeconds(300), "soldout", "10", "0", "9");

        addSale(one, "15");
        addSale(two, "40");
        addExpense(three, "30");
        addExpense(two, "7");

        assertThat(batchNumbers(getPage("sortBy=totalCost&sortDir=desc"))).containsExactly("SB-2003", "SB-2002", "SB-2001");
        assertThat(batchNumbers(getPage("sortBy=soldPercentage&sortDir=desc")))
                .containsExactly("SB-2003", "SB-2001", "SB-2002");
        assertThat(batchNumbers(getPage("sortBy=totalRevenue&sortDir=desc")))
                .containsExactly("SB-2002", "SB-2001", "SB-2003");
        assertThat(batchNumbers(getPage("sortBy=totalAssociatedCosts&sortDir=desc")))
                .containsExactly("SB-2003", "SB-2002", "SB-2001");

        JsonNode bySupplier = getPage("sortBy=supplierName&sortDir=asc");
        assertThat(batchNumbers(bySupplier)).containsExactly("SB-2003", "SB-2002", "SB-2001");

        JsonNode search = getPage("search=acme");
        assertThat(batchNumbers(search)).containsExactly("SB-2002");

        JsonNode supplierFiltered = getPage("supplierId=" + acme.getId());
        assertThat(batchNumbers(supplierFiltered)).containsExactly("SB-2002");
        assertThat(supplierFiltered.get("totalElements").asLong()).isEqualTo(1);

        JsonNode revenues = getPage("sortBy=totalRevenue&sortDir=desc");
        assertThat(revenues.get("content").get(0).get("totalRevenue").decimalValue()).isEqualByComparingTo("40");
        assertThat(revenues.get("content").get(1).get("totalRevenue").decimalValue()).isEqualByComparingTo("15");

        JsonNode fallback = getPage("sortBy=not-a-column&sortDir=asc");
        assertThat(batchNumbers(fallback)).containsExactly("SB-2001", "SB-2002", "SB-2003");

        // Absurd page inputs are clamped rather than becoming an error page.
        JsonNode clamped = getPage("page=-5&size=0");
        assertThat(clamped.get("page").asInt()).isZero();
        assertThat(clamped.get("size").asInt()).isEqualTo(1);
        assertThat(batchNumbers(clamped)).containsExactly("SB-2003");
    }

    private JsonNode getPage(String query) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/inventory/supply-batches/page?" + query)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static List<String> batchNumbers(JsonNode page) {
        List<String> numbers = new ArrayList<>();
        for (JsonNode row : page.get("content")) {
            numbers.add(row.get("batchNumber").asText());
        }
        return numbers;
    }

    private void seedBusiness(String id, String name, String slug) {
        Business business = new Business();
        business.setId(id);
        business.setName(name);
        business.setSlug(slug);
        businessRepository.save(business);
    }

    private Supplier seedSupplier(String businessId, String name) {
        Supplier supplier = new Supplier();
        supplier.setBusinessId(businessId);
        supplier.setName(name);
        return supplierRepository.save(supplier);
    }

    private String seedBatch(
            String businessId,
            String batchNumber,
            String batchName,
            String supplierId,
            Instant receivedAt,
            String status,
            String initial,
            String remaining,
            String unitCost
    ) {
        BigDecimal initialQty = new BigDecimal(initial);
        BigDecimal remainingQty = new BigDecimal(remaining);

        SupplyBatch sb = new SupplyBatch();
        sb.setBusinessId(businessId);
        sb.setBranchId(branchId);
        sb.setSupplierId(supplierId);
        sb.setBatchNumber(batchNumber);
        sb.setBatchName(batchName);
        sb.setSourceType("grn");
        sb.setSourceId("src-" + batchNumber);
        sb.setItemCount(1);
        sb.setTotalInitialQuantity(initialQty);
        sb.setTotalRemainingQuantity(remainingQty);
        sb.setReceivedAt(receivedAt);
        sb.setStatus(status);
        supplyBatchRepository.save(sb);

        InventoryBatch line = new InventoryBatch();
        line.setBusinessId(businessId);
        line.setBranchId(branchId);
        line.setItemId("item-" + batchNumber);
        line.setSupplyBatchId(sb.getId());
        line.setBatchNumber("IB-" + batchNumber);
        line.setSourceType("grn");
        line.setSourceId("src-" + batchNumber);
        line.setInitialQuantity(initialQty);
        line.setQuantityRemaining(remainingQty);
        line.setUnitCost(new BigDecimal(unitCost));
        line.setReceivedAt(receivedAt);
        line.setStatus("active");
        inventoryBatchRepository.save(line);

        return sb.getId();
    }

    private void addSale(String supplyBatchId, String lineTotal) {
        InventoryBatch line = inventoryBatchRepository.findBySupplyBatchId(supplyBatchId).getFirst();
        BigDecimal total = new BigDecimal(lineTotal);

        SaleItem item = new SaleItem();
        item.setBusinessId(line.getBusinessId());
        item.setSaleId(UUID.randomUUID().toString());
        item.setBatchId(line.getId());
        item.setQuantity(BigDecimal.ONE);
        item.setUnitPrice(total);
        item.setLineTotal(total);
        item.setUnitCost(total);
        item.setCostTotal(total);
        item.setProfit(BigDecimal.ZERO);
        saleItemRepository.save(item);
    }

    private void addExpense(String supplyBatchId, String amount) {
        SupplyBatchExpense expense = new SupplyBatchExpense();
        expense.setBusinessId(TENANT);
        expense.setSupplyBatchId(supplyBatchId);
        expense.setCategory("transport");
        expense.setAmount(new BigDecimal(amount));
        supplyBatchExpenseRepository.save(expense);
    }
}
