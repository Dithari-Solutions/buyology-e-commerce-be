package com.buyology.ecommerce.distributor.warehouse;

import com.buyology.ecommerce.distributor.order.OrderDtos.AddressView;

import java.time.Instant;
import java.util.UUID;

/** The dashboard's {@code Warehouse} and {@code WarehouseInput} ({@code src/lib/warehouses/types.ts}). */
public final class WarehouseDtos {

    private WarehouseDtos() {
    }

    public record AddressInput(String line1, String line2, String city, String region, String postalCode, String country) {}

    public record WarehouseInput(String name, String code, AddressInput address, String contactName, String contactPhone,
                                 String receivingHours, String notes, Boolean isDefault) {}

    public record WarehouseView(UUID id, String name, String code, AddressView address, String contactName,
                                String contactPhone, String receivingHours, String notes, boolean isDefault,
                                Instant createdAt, Instant updatedAt) {

        public static WarehouseView of(DistributorWarehouse w) {
            return new WarehouseView(w.getId(), w.getName(), w.getCode(), new AddressView(w.getAddressLine1(),
                    w.getAddressLine2(), w.getCity(), w.getRegion(), w.getPostalCode(), w.getCountry()), w.getContactName(),
                    w.getContactPhone(), w.getReceivingHours(), w.getNotes(), w.isDefault(), w.getCreatedAt(), w.getUpdatedAt());
        }
    }
}
