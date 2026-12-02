package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.distributor.common.AfterCommit;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderUnit;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderUnitRepository;
import com.buyology.ecommerce.erpnext.config.ErpNextProperties;
import com.buyology.ecommerce.erpnext.service.ErpNextClient;
import com.buyology.ecommerce.erpnext.service.ErpNextClient.ErpNextException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sends a placed distributor order to ERPNext as a Sales Order, the same way ErpOrderSyncService sends
 * storefront orders: in the background after commit, with the outcome recorded on the order and never
 * affecting it. Off unless {@code DISTRIBUTOR_ERP_SYNC_ORDERS=true} and ERPNext is on. Idempotent: an order
 * that already has a Sales Order is left alone, so the admin re-sync can be pressed again safely.
 */
@Service
public class DistributorErpSyncService {

    private static final Logger log = LoggerFactory.getLogger(DistributorErpSyncService.class);

    private final ErpNextProperties erpProps;
    private final DistributorProperties props;
    private final ErpNextClient client;
    private final DistributorOrderRepository orders;
    private final DistributorOrderUnitRepository units;
    private final DistributorCompanyRepository companies;
    private final DistributorAudit audit;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate tx;
    private final ExecutorService background = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "distributor-erp-sync");
        thread.setDaemon(true);
        return thread;
    });

    public DistributorErpSyncService(ErpNextProperties erpProps, DistributorProperties props, ErpNextClient client,
                                     DistributorOrderRepository orders, DistributorOrderUnitRepository units,
                                     DistributorCompanyRepository companies, DistributorAudit audit,
                                     ObjectMapper objectMapper, PlatformTransactionManager transactionManager) {
        this.erpProps = erpProps;
        this.props = props;
        this.client = client;
        this.orders = orders;
        this.units = units;
        this.companies = companies;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @PreDestroy
    void stop() {
        background.shutdownNow();
    }

    public boolean enabled() {
        return erpProps.isEnabled() && props.getErp().isSyncOrders();
    }

    /** Queues the push for when the current transaction commits. Does nothing when the push is off. */
    public void syncAfterCommit(UUID orderId) {
        if (!enabled()) return;
        AfterCommit.run(() -> background.submit(() -> sync(orderId)));
    }

    private record Snapshot(DistributorOrder order, DistributorCompany company, List<DistributorOrderUnit> units) {}

    /** Pushes one order now. Returns a short outcome for the admin UI; never throws. */
    public String sync(UUID orderId) {
        if (!enabled()) return "ERPNext order sync is off";
        try {
            Snapshot snap = tx.execute(status -> orders.findById(orderId).map(order -> new Snapshot(order,
                    companies.findById(order.getCompanyId()).orElse(null),
                    units.findByOrderIdOrderByItemCodeAsc(orderId))).orElse(null));
            if (snap == null || snap.company() == null) return "Order not found";
            if (snap.order().getErpSalesOrder() != null && !snap.order().getErpSalesOrder().isBlank()) {
                return "Already synced (" + snap.order().getErpSalesOrder() + ")";
            }
            if (snap.units().isEmpty()) throw new ErpNextException("The order has no items");

            String customer = ensureCustomer(snap.company());
            String salesOrder = createSalesOrder(snap, customer);
            tx.executeWithoutResult(status -> orders.findById(orderId).ifPresent(order -> {
                order.setErpSalesOrder(salesOrder);
                order.setErpSyncedAt(Instant.now());
                order.setErpSyncError(null);
                orders.save(order);
            }));
            audit.success("DISTRIBUTOR_ORDER_ERP_SYNC", DistributorAudit.ORDER, orderId, "salesOrder", salesOrder);
            log.info("[DISTRIBUTOR] order {} pushed to ERPNext as Sales Order {}", snap.order().getNumber(), salesOrder);
            return "Synced: " + salesOrder;
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            log.error("[DISTRIBUTOR] ERPNext push of order {} failed: {}", orderId, message);
            try {
                tx.executeWithoutResult(status -> orders.findById(orderId).ifPresent(order -> {
                    order.setErpSyncError(message.length() > 1000 ? message.substring(0, 1000) : message);
                    orders.save(order);
                }));
            } catch (RuntimeException recordFailure) {
                log.error("[DISTRIBUTOR] could not record the ERPNext failure on {}: {}", orderId, recordFailure.toString());
            }
            return "Failed: " + message;
        }
    }

    /** The company's ERPNext Customer: the one set on the company, else found by name, else created. */
    private String ensureCustomer(DistributorCompany company) {
        if (company.getErpCustomer() != null && !company.getErpCustomer().isBlank()) {
            return company.getErpCustomer().trim();
        }
        String name = company.getName();
        String existing = client.findDocumentName("Customer",
                "[[\"customer_name\",\"=\"," + ErpNextClient.quote(name) + "]]");
        if (existing != null) return existing;
        ObjectNode body = objectMapper.createObjectNode();
        body.put("doctype", "Customer");
        body.put("customer_name", name);
        body.put("customer_type", "Company");
        body.put("customer_group", erpProps.getCustomerGroup());
        body.put("territory", erpProps.getTerritory());
        if (company.getTaxId() != null && !company.getTaxId().isBlank()) body.put("tax_id", company.getTaxId());
        JsonNode created = client.createDocument("Customer", body);
        JsonNode docName = created == null ? null : created.get("name");
        if (docName == null || docName.isNull()) throw new ErpNextException("ERPNext did not return the new Customer's name");
        return docName.asText();
    }

    private String createSalesOrder(Snapshot snap, String customer) {
        DistributorOrder order = snap.order();
        Instant placed = order.getPlacedAt() != null ? order.getPlacedAt() : order.getCreatedAt();
        LocalDate date = placed.atOffset(ZoneOffset.UTC).toLocalDate();
        LocalDate delivery = order.getRequestedDeliveryDate() != null && order.getRequestedDeliveryDate().isAfter(date)
                ? order.getRequestedDeliveryDate() : date.plusDays(7);
        String warehouse = props.getErp().getWarehouses().isEmpty() ? erpProps.getDefaultWarehouse()
                : props.getErp().getWarehouses().get(0);
        if (warehouse == null || warehouse.isBlank()) {
            throw new ErpNextException("No ERPNext warehouse to sell from: set DISTRIBUTOR_ERP_WAREHOUSES or ERPNEXT_DEFAULT_WAREHOUSE");
        }

        ObjectNode body = objectMapper.createObjectNode();
        body.put("doctype", "Sales Order");
        body.put("customer", customer);
        body.put("transaction_date", date.toString());
        body.put("delivery_date", delivery.toString());
        body.put("po_no", order.getNumber());
        if (erpProps.getCompany() != null && !erpProps.getCompany().isBlank()) body.put("company", erpProps.getCompany());
        body.put("currency", order.getCurrency());
        body.put("set_warehouse", warehouse);
        ArrayNode items = body.putArray("items");
        for (DistributorOrderUnit unit : snap.units()) {
            ObjectNode row = items.addObject();
            row.put("item_code", unit.getItemCode());
            row.put("qty", unit.getUnits());
            row.put("rate", unit.getRate() == null ? BigDecimal.ZERO : unit.getRate());
            row.put("warehouse", warehouse);
            row.put("delivery_date", delivery.toString());
        }
        if (props.getErp().isSubmitSalesOrders()) body.put("docstatus", 1);
        JsonNode created = client.createDocument("Sales Order", body);
        JsonNode name = created == null ? null : created.get("name");
        if (name == null || name.isNull()) throw new ErpNextException("ERPNext did not return the Sales Order's name");
        return name.asText();
    }
}
