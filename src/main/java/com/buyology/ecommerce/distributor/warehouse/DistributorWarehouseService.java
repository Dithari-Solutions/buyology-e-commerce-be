package com.buyology.ecommerce.distributor.warehouse;

import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.warehouse.WarehouseDtos.AddressInput;
import com.buyology.ecommerce.distributor.warehouse.WarehouseDtos.WarehouseInput;
import com.buyology.ecommerce.distributor.warehouse.WarehouseDtos.WarehouseView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** A distributor's ship-to warehouses, with the rules of the dashboard's {@code warehouses/schema.ts}. */
@Service
public class DistributorWarehouseService {

    private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("[A-Za-z0-9-]{2,16}");
    private static final java.util.regex.Pattern PHONE = java.util.regex.Pattern.compile("\\+?[0-9 ()-]{7,20}");

    private final DistributorWarehouseRepository warehouses;
    private final DistributorOrderRepository orders;
    private final DistributorAudit audit;

    public DistributorWarehouseService(DistributorWarehouseRepository warehouses, DistributorOrderRepository orders,
                                       DistributorAudit audit) {
        this.warehouses = warehouses;
        this.orders = orders;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<WarehouseView> list(UUID companyId) {
        return warehouses.findByCompanyIdAndDeletedAtIsNullOrderByCreatedAtAsc(companyId).stream()
                .sorted(Comparator.comparing((DistributorWarehouse w) -> !w.isDefault()))
                .map(WarehouseView::of).toList();
    }

    @Transactional(readOnly = true)
    public WarehouseView get(UUID companyId, UUID id) {
        return WarehouseView.of(find(companyId, id));
    }

    @Transactional
    public WarehouseView create(UUID companyId, WarehouseInput input) {
        DistributorWarehouse warehouse = new DistributorWarehouse();
        warehouse.setCompanyId(companyId);
        apply(warehouse, input);
        if (warehouses.existsByCompanyIdAndCodeIgnoreCaseAndDeletedAtIsNull(companyId, warehouse.getCode())) {
            throw DistributorException.conflict("warehouse_code_taken", "Another warehouse uses this code");
        }
        List<DistributorWarehouse> existing = warehouses.findByCompanyIdAndDeletedAtIsNullOrderByCreatedAtAsc(companyId);
        boolean makeDefault = existing.isEmpty() || Boolean.TRUE.equals(input.isDefault());
        if (makeDefault) clearDefault(existing);
        warehouse.setDefault(makeDefault);
        DistributorWarehouse saved = warehouses.save(warehouse);
        audit.success("DISTRIBUTOR_WAREHOUSE_CREATE", DistributorAudit.WAREHOUSE, saved.getId());
        return WarehouseView.of(saved);
    }

    @Transactional
    public WarehouseView update(UUID companyId, UUID id, WarehouseInput input) {
        DistributorWarehouse warehouse = find(companyId, id);
        apply(warehouse, input);
        if (warehouses.existsByCompanyIdAndCodeIgnoreCaseAndDeletedAtIsNullAndIdNot(companyId, warehouse.getCode(), id)) {
            throw DistributorException.conflict("warehouse_code_taken", "Another warehouse uses this code");
        }
        // Exactly one default: setting it moves it here; unsetting the current default is ignored.
        if (Boolean.TRUE.equals(input.isDefault()) && !warehouse.isDefault()) {
            clearDefault(warehouses.findByCompanyIdAndDeletedAtIsNullOrderByCreatedAtAsc(companyId));
            warehouse.setDefault(true);
        }
        DistributorWarehouse saved = warehouses.save(warehouse);
        audit.success("DISTRIBUTOR_WAREHOUSE_UPDATE", DistributorAudit.WAREHOUSE, saved.getId());
        return WarehouseView.of(saved);
    }

    @Transactional
    public WarehouseView makeDefault(UUID companyId, UUID id) {
        DistributorWarehouse warehouse = find(companyId, id);
        if (!warehouse.isDefault()) {
            clearDefault(warehouses.findByCompanyIdAndDeletedAtIsNullOrderByCreatedAtAsc(companyId));
            warehouse.setDefault(true);
            warehouses.save(warehouse);
            audit.success("DISTRIBUTOR_WAREHOUSE_DEFAULT", DistributorAudit.WAREHOUSE, warehouse.getId());
        }
        return WarehouseView.of(warehouse);
    }

    @Transactional
    public void delete(UUID companyId, UUID id) {
        DistributorWarehouse warehouse = find(companyId, id);
        boolean inUse = orders.existsByShipToWarehouseIdAndStatusIn(id, EnumSet.of(DistributorOrderStatus.AWAITING_PAYMENT,
                DistributorOrderStatus.PLACED, DistributorOrderStatus.PROCESSING, DistributorOrderStatus.SHIPPED));
        if (inUse) {
            throw DistributorException.conflict("warehouse_in_use", "An open order ships to this warehouse");
        }
        boolean wasDefault = warehouse.isDefault();
        warehouse.setDeletedAt(Instant.now());
        warehouse.setDefault(false);
        warehouses.save(warehouse);
        if (wasDefault) {
            warehouses.findByCompanyIdAndDeletedAtIsNullOrderByCreatedAtAsc(companyId).stream()
                    .filter(w -> !w.getId().equals(id)).findFirst().ifPresent(next -> {
                        next.setDefault(true);
                        warehouses.save(next);
                    });
        }
        audit.success("DISTRIBUTOR_WAREHOUSE_DELETE", DistributorAudit.WAREHOUSE, id);
    }

    private DistributorWarehouse find(UUID companyId, UUID id) {
        return warehouses.findByIdAndCompanyIdAndDeletedAtIsNull(id, companyId).orElseThrow(DistributorException::notFound);
    }

    private void clearDefault(List<DistributorWarehouse> list) {
        for (DistributorWarehouse other : list) {
            if (other.isDefault()) {
                other.setDefault(false);
                warehouses.save(other);
            }
        }
        warehouses.flush();
    }

    /** Copies the form onto the entity, refusing with {@code warehouse_invalid} and the field. */
    static void apply(DistributorWarehouse w, WarehouseInput input) {
        if (input == null) throw invalid("body");
        w.setName(required(input.name(), 80, "name"));
        String code = input.code() == null ? "" : input.code().trim();
        if (!CODE.matcher(code).matches()) throw invalid("code");
        w.setCode(code.toUpperCase(Locale.ROOT));
        AddressInput address = input.address();
        if (address == null) throw invalid("address");
        w.setAddressLine1(required(address.line1(), 120, "address.line1"));
        w.setAddressLine2(optional(address.line2(), 120, "address.line2"));
        w.setCity(required(address.city(), 80, "address.city"));
        w.setRegion(required(address.region(), 80, "address.region"));
        w.setPostalCode(optional(address.postalCode(), 20, "address.postalCode"));
        w.setCountry(required(address.country(), 80, "address.country"));
        w.setContactName(required(input.contactName(), 80, "contactName"));
        String phone = input.contactPhone() == null ? "" : input.contactPhone().trim();
        if (!PHONE.matcher(phone).matches()) throw invalid("contactPhone");
        w.setContactPhone(phone);
        w.setReceivingHours(required(input.receivingHours(), 80, "receivingHours"));
        w.setNotes(optional(input.notes(), 300, "notes"));
    }

    private static String required(String value, int max, String field) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > max) throw invalid(field);
        return trimmed;
    }

    private static String optional(String value, int max, String field) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        if (trimmed.length() > max) throw invalid(field);
        return trimmed;
    }

    private static DistributorException invalid(String field) {
        return DistributorException.badRequest("warehouse_invalid", "Check the warehouse " + field).with("field", field);
    }
}
