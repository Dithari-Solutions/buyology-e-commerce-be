package com.buyology.ecommerce.distributor.catalog;

import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.erpnext.config.ErpNextProperties;
import com.buyology.ecommerce.erpnext.dto.ErpProduct;
import com.buyology.ecommerce.erpnext.service.ErpNextClient;
import com.buyology.ecommerce.erpnext.service.ErpNextClient.ItemPrice;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Refreshes the distributor catalog mirror from ERPNext: every Item, its rate on the distributor price
 * list, and its stock in the distributor warehouses. Scheduled (when switched on) and on demand from the
 * admin dashboard. Reuses {@link ErpNextClient}; only reads from ERPNext.
 *
 * <p>No database transaction is held across an ERPNext call: the whole list is fetched first, then
 * written in short chunks. One run at a time across both servers (see {@link DistributorCatalogSyncRepository#claim}).
 * Items a complete run did not see are marked removed; a run that stopped early removes nothing.
 */
@Service
public class DistributorCatalogSyncService {

    private static final Logger log = LoggerFactory.getLogger(DistributorCatalogSyncService.class);

    private static final int PAGE_SIZE = 200;
    private static final int MAX_ITEMS = 20_000;
    private static final int LOOKUP_CHUNK = 100;
    private static final int WRITE_CHUNK = 200;
    /** A RUNNING row older than this belongs to a server that died; it no longer blocks new runs. */
    private static final Duration ABANDONED_AFTER = Duration.ofMinutes(60);

    private final ErpNextProperties erpProps;
    private final DistributorProperties props;
    private final ErpNextClient client;
    private final DistributorCatalogItemRepository items;
    private final DistributorCatalogSyncRepository runs;
    private final DistributorAudit audit;
    private final TransactionTemplate tx;
    private final ExecutorService background = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "distributor-catalog-sync");
        thread.setDaemon(true);
        return thread;
    });

    public DistributorCatalogSyncService(ErpNextProperties erpProps, DistributorProperties props, ErpNextClient client,
                                         DistributorCatalogItemRepository items, DistributorCatalogSyncRepository runs,
                                         DistributorAudit audit, PlatformTransactionManager transactionManager) {
        this.erpProps = erpProps;
        this.props = props;
        this.client = client;
        this.items = items;
        this.runs = runs;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @PreDestroy
    void stop() {
        background.shutdownNow();
    }

    /** True when the scheduled sync would run: switched on, and ERPNext itself switched on. */
    public boolean scheduledSyncEnabled() {
        return props.getErp().isCatalogSyncEnabled() && erpProps.isEnabled();
    }

    @Scheduled(fixedDelayString = "${distributor.erp.catalog-sync-interval-ms:1800000}",
            initialDelayString = "${distributor.erp.catalog-sync-initial-delay-ms:300000}")
    public void scheduledSync() {
        if (!scheduledSyncEnabled()) return;
        UUID runId = claim(DistributorCatalogSync.Trigger.SCHEDULED, null);
        if (runId == null) {
            log.debug("[DISTRIBUTOR] catalog sync already running elsewhere, skipping this round");
            return;
        }
        execute(runId);
    }

    /** Starts a sync now in the background and returns its run; 409 when ERPNext is off or one is running. */
    public DistributorCatalogSync startManualSync(UUID adminUserId) {
        if (!erpProps.isEnabled()) {
            throw DistributorException.conflict("erp_disabled",
                    "ERPNext is switched off. Set ERPNEXT_ENABLED=true (and its URL and keys) first.");
        }
        UUID runId = claim(DistributorCatalogSync.Trigger.MANUAL, adminUserId);
        if (runId == null) {
            throw DistributorException.conflict("sync_running", "A catalog sync is already running.");
        }
        audit.success("DISTRIBUTOR_CATALOG_SYNC_START", DistributorAudit.CATALOG_SYNC, runId);
        background.submit(() -> execute(runId));
        return runs.findById(runId).orElseThrow();
    }

    public List<DistributorCatalogSync> recentRuns(int limit) {
        return runs.findRecent(PageRequest.of(0, Math.max(1, Math.min(limit, 50))));
    }

    /** Claims the single RUNNING slot; null when another run holds it. */
    UUID claim(DistributorCatalogSync.Trigger trigger, UUID triggeredBy) {
        return tx.execute(status -> {
            Instant now = Instant.now();
            runs.failAbandoned(now.minus(ABANDONED_AFTER), now);
            UUID id = UUID.randomUUID();
            return runs.claim(id, trigger.name(), now, triggeredBy) == 1 ? id : null;
        });
    }

    /** Runs a claimed sync to the end and records how it went. Never throws. */
    void execute(UUID runId) {
        DistributorCatalogSync run = runs.findById(runId).orElse(null);
        if (run == null) return;
        Instant startedAt = run.getStartedAt();
        int seen = 0;
        try {
            FetchResult fetched = fetchAllItems();
            List<String> codes = new ArrayList<>(fetched.items().keySet());
            seen = codes.size();

            Map<String, ItemPrice> prices = new HashMap<>();
            Map<String, Double> stock = new HashMap<>();
            String priceList = props.getErp().getPriceList();
            List<String> warehouses = props.getErp().getWarehouses();
            for (List<String> chunk : chunks(codes, LOOKUP_CHUNK)) {
                prices.putAll(client.itemPrices(priceList, chunk));
                stock.putAll(client.stockByItemCode(chunk, warehouses));
            }

            int[] counts = new int[2]; // created, updated
            Instant syncedAt = Instant.now();
            for (List<String> chunk : chunks(codes, WRITE_CHUNK)) {
                tx.executeWithoutResult(status ->
                        upsert(chunk, fetched.items(), prices, stock, startedAt, syncedAt, counts));
            }

            int removed = 0;
            if (fetched.complete()) {
                Integer marked = tx.execute(status -> items.markRemovedNotSeenSince(startedAt, Instant.now()));
                removed = marked == null ? 0 : marked;
            } else {
                log.warn("[DISTRIBUTOR] catalog sync stopped at {} items; nothing is marked removed this run", MAX_ITEMS);
            }
            finish(runId, DistributorCatalogSync.Status.SUCCEEDED, seen, counts[0], counts[1], removed, null);
            log.info("[DISTRIBUTOR] catalog sync {}: {} items, {} new, {} updated, {} removed",
                    runId, seen, counts[0], counts[1], removed);
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            log.error("[DISTRIBUTOR] catalog sync {} failed: {}", runId, message);
            finish(runId, DistributorCatalogSync.Status.FAILED, seen, 0, 0, 0, message);
        }
    }

    record FetchResult(Map<String, ErpProduct> items, boolean complete) {}

    private FetchResult fetchAllItems() {
        Map<String, ErpProduct> out = new LinkedHashMap<>();
        int offset = 0;
        while (offset < MAX_ITEMS) {
            List<ErpProduct> page = client.listProducts(PAGE_SIZE, offset);
            for (ErpProduct product : page) {
                String code = codeOf(product);
                if (code != null) out.putIfAbsent(code, product);
            }
            if (page.size() < PAGE_SIZE) {
                return new FetchResult(out, true);
            }
            offset += PAGE_SIZE;
        }
        return new FetchResult(out, false);
    }

    private void upsert(List<String> codes, Map<String, ErpProduct> erpItems, Map<String, ItemPrice> prices,
                        Map<String, Double> stock, Instant runStartedAt, Instant syncedAt, int[] counts) {
        Map<String, DistributorCatalogItem> existing = items.findByItemCodeIn(codes).stream()
                .collect(Collectors.toMap(DistributorCatalogItem::getItemCode, Function.identity()));
        List<DistributorCatalogItem> changed = new ArrayList<>(codes.size());
        for (String code : codes) {
            ErpProduct product = erpItems.get(code);
            DistributorCatalogItem row = existing.get(code);
            if (row == null) {
                row = new DistributorCatalogItem();
                row.setItemCode(code);
                counts[0]++;
            } else {
                counts[1]++;
            }
            apply(row, product, prices.get(code), stock.getOrDefault(code, 0d), runStartedAt, syncedAt);
            changed.add(row);
        }
        items.saveAll(changed);
    }

    /** Copies ERPNext's view of one item onto its mirror row; Dithari's own controls are left alone. */
    static void apply(DistributorCatalogItem row, ErpProduct product, ItemPrice price, double stock,
                      Instant runStartedAt, Instant syncedAt) {
        String name = product.itemName() != null && !product.itemName().isBlank() ? product.itemName() : row.getItemCode();
        row.setName(cut(name.trim(), 255));
        row.setItemGroup(cut(product.itemGroup(), 140));
        row.setBrand(cut(product.brand(), 140));
        row.setImageUrl(product.image());
        row.setDescription(cut(plainText(product.description()), 4000));
        row.setStockUom(cut(product.stockUom(), 40));
        row.setErpDisabled(Boolean.TRUE.equals(product.disabled()));
        if (price != null && price.rate() != null && price.rate() > 0) {
            row.setErpPrice(Money.of(BigDecimal.valueOf(price.rate())));
            row.setErpPriceCurrency(cut(price.currency() == null ? null : price.currency().trim().toUpperCase(), 3));
        } else {
            row.setErpPrice(null);
            row.setErpPriceCurrency(null);
        }
        row.setStandardRate(product.standardRate() != null && product.standardRate() > 0
                ? Money.of(BigDecimal.valueOf(product.standardRate())) : null);
        row.setErpStock((int) Math.max(0, Math.min(Integer.MAX_VALUE, Math.floor(stock))));
        row.setRemovedFromErp(false);
        row.setLastSeenAt(runStartedAt);
        row.setSyncedAt(syncedAt);
    }

    private void finish(UUID runId, DistributorCatalogSync.Status status, int seen, int created, int updated,
                        int removed, String error) {
        try {
            tx.executeWithoutResult(s -> runs.findById(runId).ifPresent(run -> {
                run.setStatus(status);
                run.setFinishedAt(Instant.now());
                run.setItemsSeen(seen);
                run.setItemsCreated(created);
                run.setItemsUpdated(updated);
                run.setItemsRemoved(removed);
                run.setError(cut(error, 1000));
                runs.save(run);
            }));
        } catch (RuntimeException e) {
            log.error("[DISTRIBUTOR] could not record the end of catalog sync {}: {}", runId, e.toString());
        }
    }

    private static String codeOf(ErpProduct product) {
        if (product == null) return null;
        if (product.itemCode() != null && !product.itemCode().isBlank()) return cut(product.itemCode().trim(), 140);
        return product.name() != null && !product.name().isBlank() ? cut(product.name().trim(), 140) : null;
    }

    static String plainText(String html) {
        if (html == null || html.isBlank()) return null;
        String text = html.replaceAll("<[^>]*>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replaceAll("\\s+", " ")
                .trim();
        return text.isBlank() ? null : text;
    }

    private static String cut(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static <T> List<List<T>> chunks(List<T> values, int size) {
        List<List<T>> out = new ArrayList<>();
        for (int i = 0; i < values.size(); i += size) {
            out.add(values.subList(i, Math.min(values.size(), i + size)));
        }
        return out;
    }
}
