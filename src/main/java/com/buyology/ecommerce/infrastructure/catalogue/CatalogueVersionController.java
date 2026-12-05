package com.buyology.ecommerce.infrastructure.catalogue;

import com.buyology.ecommerce.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;

/**
 * The catalogue version, for clients that cache catalogue pages themselves.
 *
 * <p>The website polls {@code GET /api/catalogue/version} and refetches what it shows when
 * {@code version} differs from the one it last saw. Compare for inequality only: the number grows, but
 * after a Redis data loss it restarts from a larger value, and nothing promises it grows by one.
 *
 * <p>Cheap on purpose: the answer is this replica's last read of Redis (at most a second old), held
 * here for up to a second more, so a poll touches neither Redis nor the database. Unauthenticated, not
 * rate limited, and {@code no-store} so no browser or proxy keeps a copy.
 */
@RestController
@Tag(name = "Catalogue", description = "Catalogue version for client-side caches")
public class CatalogueVersionController {

    /** The version and when it last changed. */
    public record CatalogueVersion(long version, Instant changedAt) {}

    private static final long MEMO_MILLIS = 1_000;

    private final CatalogueVersionService versions;
    private final Clock clock;
    private volatile Memo memo;

    private record Memo(CatalogueVersion value, long until) {}

    /**
     * The constructor Spring uses. {@code @Autowired} is required: with two constructors and neither
     * marked, Spring looks for a no-argument one, finds none, and the application does not start
     * (release 3f4b982 failed its deploy health gate on exactly that).
     */
    @Autowired
    public CatalogueVersionController(CatalogueVersionService versions) {
        this(versions, Clock.systemUTC());
    }

    CatalogueVersionController(CatalogueVersionService versions, Clock clock) {
        this.versions = versions;
        this.clock = clock;
    }

    @Operation(summary = "Current catalogue version; changes whenever catalogue data changes")
    @GetMapping("/api/catalogue/version")
    public ResponseEntity<ApiResponse<CatalogueVersion>> version() {
        long now = clock.millis();
        Memo current = memo;
        if (current == null || now >= current.until()) {
            // The shared version only. A replica's local epoch (its own changes while Redis is
            // unreachable) is left out: the replicas would disagree, and a client balanced between them
            // would see the number flap and refetch on every poll. The change is announced once Redis
            // answers and the owed bump is written.
            CatalogueVersionView.Snapshot snapshot = versions.snapshot();
            current = new Memo(new CatalogueVersion(snapshot.version(), snapshot.changedAt()), now + MEMO_MILLIS);
            memo = current;
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>(200, "Catalogue version", current.value()));
    }

    /**
     * Announces a change made where no write path could see it, such as a manual edit in the
     * database: every replica reloads the hottest pages and clients refetch.
     */
    @Operation(summary = "Mark the catalogue as changed (admin)")
    @PreAuthorize("hasRole('SUPERADMIN') or hasAuthority('product:update') or @rbacPolicy.legacyAdmin()")
    @PostMapping("/api/admin/catalogue/refresh")
    public ResponseEntity<ApiResponse<Void>> refresh() {
        versions.requestBump("manual refresh");
        return ApiResponse.success(null, "Catalogue refresh requested");
    }
}
