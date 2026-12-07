package com.buyology.ecommerce.store.service;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreLocation;
import com.buyology.ecommerce.store.dto.CreateStoreLocationRequest;
import com.buyology.ecommerce.store.dto.DeliveryInfoResponse;
import com.buyology.ecommerce.store.dto.ExpressStoresResponse;
import com.buyology.ecommerce.store.dto.StoreLocationResponse;
import com.buyology.ecommerce.store.dto.UpdateStoreLocationRequest;
import com.buyology.ecommerce.store.repository.StoreLocationRepository;
import com.buyology.ecommerce.store.repository.StoreRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class StoreLocationService {

    private final StoreLocationRepository locationRepository;
    private final StoreRepository storeRepository;

    /** Whether 30-minute delivery may be offered. Off — see OrderService.resolveDeliveryMethod. */
    private final boolean expressEnabled;

    public StoreLocationService(StoreLocationRepository locationRepository,
                                StoreRepository storeRepository,
                                @org.springframework.beans.factory.annotation.Value(
                                        "${delivery.express-enabled:false}") boolean expressEnabled) {
        this.locationRepository = locationRepository;
        this.storeRepository = storeRepository;
        this.expressEnabled = expressEnabled;
    }

    /** Puts changes in the activity history; absent where a test builds this service by hand. */
    private StoreActivityRecorder storeActivity;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setStoreActivityRecorder(StoreActivityRecorder storeActivity) {
        this.storeActivity = storeActivity;
    }

    /** A location's details as the history compares them. Store addresses are business details. */
    private static com.buyology.ecommerce.activity.service.ActivityChanges locationChanges(java.util.Map<String, Object> before, StoreLocation l) {
        java.util.Map<String, Object> after = locationFields(l);
        com.buyology.ecommerce.activity.service.ActivityChanges c = com.buyology.ecommerce.activity.service.ActivityChanges.of();
        for (java.util.Map.Entry<String, Object> e : after.entrySet()) {
            c.change(e.getKey(), before == null ? null : before.get(e.getKey()), e.getValue());
        }
        return c;
    }

    private static java.util.Map<String, Object> locationFields(StoreLocation l) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("address", l.getAddress());
        m.put("city", l.getCity());
        m.put("state", l.getState());
        m.put("country", l.getCountry());
        m.put("postalCode", l.getPostalCode());
        m.put("pin", l.getLatitude() == null || l.getLongitude() == null ? null : l.getLatitude() + ", " + l.getLongitude());
        m.put("primary", l.getIsPrimary() == null ? null : (l.getIsPrimary() ? "Yes" : "No"));
        m.put("status", l.getIsActive() == null ? null : (l.getIsActive() ? "ACTIVE" : "INACTIVE"));
        return m;
    }

    /** "changed a location": which one (by its name before the edit), then what changed. */
    private void recordLocation(StoreLocation l, String nameBefore, com.buyology.ecommerce.activity.service.ActivityChanges changes) {
        if (storeActivity == null || l == null) return;
        com.buyology.ecommerce.activity.service.ActivityChanges all = com.buyology.ecommerce.activity.service.ActivityChanges.of();
        if (nameBefore != null) all.change("name", nameBefore, l.getBranchName());
        all.addAll(changes);
        if (all.isEmpty()) return;
        storeActivity.store(com.buyology.ecommerce.activity.service.ActivityActions.STORE_LOCATION_CHANGE, l.getStore(), com.buyology.ecommerce.activity.service.ActivityChanges.of()
                .set("location", nameBefore != null ? nameBefore : l.getBranchName())
                .addAll(all));
    }

    @Transactional
    public ResponseEntity<ApiResponse<StoreLocationResponse>> createLocation(
            UUID storeId, CreateStoreLocationRequest request) {

        Store store = storeRepository.findByIdAndDeletedAtIsNull(storeId).orElse(null);
        if (store == null) {
            return ApiResponse.failure(HttpStatus.NOT_FOUND, "Store not found with id: " + storeId);
        }

        // Enforce single-primary constraint: clear existing primary if the new one is primary
        if (Boolean.TRUE.equals(request.getIsPrimary())) {
            locationRepository.findByStoreIdAndIsPrimary(storeId, true).ifPresent(existing -> {
                existing.setIsPrimary(false);
                locationRepository.save(existing);
            });
        }

        StoreLocation location = new StoreLocation(
                store,
                request.getBranchName(),
                request.getAddress(),
                request.getCity(),
                request.getCountry(),
                request.getLatitude(),
                request.getLongitude());

        location.setState(request.getState());
        location.setPostalCode(request.getPostalCode());
        location.setIsPrimary(Boolean.TRUE.equals(request.getIsPrimary()));

        StoreLocation saved = locationRepository.save(location);
        recordLocation(saved, null, locationChanges(null, saved));
        return ApiResponse.created(toResponse(saved), "Store location created successfully");
    }

    public ResponseEntity<ApiResponse<List<StoreLocationResponse>>> getLocationsByStore(UUID storeId) {
        if (!storeRepository.findByIdAndDeletedAtIsNull(storeId).isPresent()) {
            return ApiResponse.failure(HttpStatus.NOT_FOUND, "Store not found with id: " + storeId);
        }
        List<StoreLocationResponse> locations = locationRepository.findAllByStoreId(storeId).stream()
                .map(this::toResponse)
                .toList();
        return ApiResponse.success(locations, "Store locations fetched successfully");
    }

    public ResponseEntity<ApiResponse<StoreLocationResponse>> getLocationById(UUID locationId) {
        StoreLocation location = locationRepository.findById(locationId).orElse(null);
        if (location == null) {
            return ApiResponse.failure(HttpStatus.NOT_FOUND, "Location not found with id: " + locationId);
        }
        return ApiResponse.success(toResponse(location), "Location fetched successfully");
    }

    @Transactional
    public ResponseEntity<ApiResponse<StoreLocationResponse>> updateLocation(
            UUID locationId, UpdateStoreLocationRequest request) {

        StoreLocation location = locationRepository.findById(locationId).orElse(null);
        if (location == null) {
            return ApiResponse.failure(HttpStatus.NOT_FOUND, "Location not found with id: " + locationId);
        }

        String nameBefore = location.getBranchName();
        java.util.Map<String, Object> before = locationFields(location);

        // If promoting to primary, demote the existing primary
        if (Boolean.TRUE.equals(request.getIsPrimary()) && !Boolean.TRUE.equals(location.getIsPrimary())) {
            UUID storeId = location.getStore().getId();
            locationRepository.findByStoreIdAndIsPrimary(storeId, true).ifPresent(existing -> {
                if (!existing.getId().equals(locationId)) {
                    existing.setIsPrimary(false);
                    locationRepository.save(existing);
                }
            });
        }

        if (request.getBranchName() != null) location.setBranchName(request.getBranchName());
        if (request.getAddress() != null) location.setAddress(request.getAddress());
        if (request.getCity() != null) location.setCity(request.getCity());
        if (request.getState() != null) location.setState(request.getState());
        if (request.getCountry() != null) location.setCountry(request.getCountry());
        if (request.getPostalCode() != null) location.setPostalCode(request.getPostalCode());
        if (request.getLatitude() != null) location.setLatitude(request.getLatitude());
        if (request.getLongitude() != null) location.setLongitude(request.getLongitude());
        if (request.getIsPrimary() != null) location.setIsPrimary(request.getIsPrimary());
        if (request.getIsActive() != null) location.setIsActive(request.getIsActive());

        StoreLocation saved = locationRepository.save(location);
        recordLocation(saved, nameBefore, locationChanges(before, saved));
        return ApiResponse.success(toResponse(saved), "Location updated successfully");
    }

    @Transactional
    public ResponseEntity<ApiResponse<Void>> deleteLocation(UUID locationId) {
        StoreLocation location = locationRepository.findById(locationId).orElse(null);
        if (location == null) {
            return ApiResponse.failure(HttpStatus.NOT_FOUND, "Location not found with id: " + locationId);
        }
        java.util.Map<String, Object> before = locationFields(location);
        location.setIsActive(false);
        locationRepository.save(location);
        recordLocation(location, location.getBranchName(), locationChanges(before, location));
        return ApiResponse.success(null, "Location deactivated successfully");
    }

    /**
     * The store-id set the ORDER uses to decide EXPRESS vs REGULAR, for arbitrary coordinates.
     *
     * <p>Pass the DELIVERY ADDRESS's coordinates, not the device's: OrderService resolves express
     * against where the parcel is going, and the storefront asking about the wrong point is
     * exactly how a customer was quoted express and charged a downgrade. Deliberately the same
     * query and radius as OrderService.resolveDeliveryMethod, and deliberately WITHOUT the cart's
     * open-hours filter — this mirrors what the order will actually decide.
     */
    public ResponseEntity<ApiResponse<ExpressStoresResponse>> getExpressStoreIds(double lat, double lng) {
        // Empty while 30-minute delivery is switched off, rather than the honest geographic answer.
        // This endpoint is what a checkout page reads to decide whether to show the express option, so
        // answering "none" is how an already-published mobile build and any cached web bundle stop
        // offering a method the order pipeline would refuse — without waiting for a client release.
        // The radius is still reported, so the response shape is unchanged.
        if (!expressEnabled) {
            return ApiResponse.success(new ExpressStoresResponse(ExpressDeliveryRadius.KM, List.of()),
                    "30-minute delivery is currently unavailable");
        }
        List<UUID> ids = locationRepository.findStoreIdsWithinRadius(
                lat, lng, ExpressDeliveryRadius.KM);
        return ApiResponse.success(new ExpressStoresResponse(ExpressDeliveryRadius.KM, ids),
                "Express-capable stores");
    }

    /** Shared with the cart and the express-stores endpoint — see ExpressDeliveryRadius. */
    private static final double EXPRESS_RADIUS_KM = com.buyology.ecommerce.store.service.ExpressDeliveryRadius.KM;

    public ResponseEntity<ApiResponse<DeliveryInfoResponse>> getDeliveryInfo(
            String country, double lat, double lng) {

        List<String> cities = locationRepository.findActiveCitiesByCountry(country);

        // Native query columns: id(0), store_id(1), branch_name(2), address(3), city(4),
        // state(5), country(6), postal_code(7), latitude(8), longitude(9),
        // is_primary(10), is_active(11), created_at(12), updated_at(13), distance_km(14)
        List<Object[]> rows = locationRepository.findLocationsWithDistanceByCountry(country, lat, lng);
        List<DeliveryInfoResponse.StoreDeliveryInfo> stores = rows.stream().map(row -> {
            DeliveryInfoResponse.StoreDeliveryInfo info = new DeliveryInfoResponse.StoreDeliveryInfo();
            info.setLocationId(UUID.fromString(row[0].toString()));
            info.setStoreId(UUID.fromString(row[1].toString()));
            info.setBranchName(row[2] != null ? row[2].toString() : null);
            info.setAddress(row[3] != null ? row[3].toString() : null);
            info.setCity(row[4] != null ? row[4].toString() : null);
            info.setLatitude(row[8] != null ? Double.parseDouble(row[8].toString()) : null);
            info.setLongitude(row[9] != null ? Double.parseDouble(row[9].toString()) : null);
            double distanceKm = row[14] != null
                    ? Double.parseDouble(row[14].toString()) : Double.MAX_VALUE;
            info.setDistanceKm(Math.round(distanceKm * 10.0) / 10.0);
            info.setExpressDelivery(distanceKm <= EXPRESS_RADIUS_KM);
            return info;
        }).toList();

        DeliveryInfoResponse response = new DeliveryInfoResponse();
        response.setCities(cities);
        response.setStores(stores);
        return ApiResponse.success(response, "Delivery info fetched successfully");
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    private StoreLocationResponse toResponse(StoreLocation l) {
        StoreLocationResponse r = new StoreLocationResponse();
        r.setId(l.getId());
        r.setStoreId(l.getStore().getId());
        r.setBranchName(l.getBranchName());
        r.setAddress(l.getAddress());
        r.setCity(l.getCity());
        r.setState(l.getState());
        r.setCountry(l.getCountry());
        r.setPostalCode(l.getPostalCode());
        r.setLatitude(l.getLatitude());
        r.setLongitude(l.getLongitude());
        r.setIsPrimary(l.getIsPrimary());
        r.setIsActive(l.getIsActive());
        r.setCreatedAt(l.getCreatedAt());
        r.setUpdatedAt(l.getUpdatedAt());
        return r;
    }
}
