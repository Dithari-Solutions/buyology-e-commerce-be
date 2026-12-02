package com.buyology.ecommerce.cart.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.cart.domain.Cart;
import com.buyology.ecommerce.cart.domain.CartItem;
import com.buyology.ecommerce.cart.dto.AddToCartRequest;
import com.buyology.ecommerce.cart.dto.UpdateCartItemRequest;
import com.buyology.ecommerce.cart.repository.CartItemRepository;
import com.buyology.ecommerce.cart.repository.CartItemSpecSelectionRepository;
import com.buyology.ecommerce.cart.repository.CartRepository;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.order.service.DeliveryFeePolicy;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductSpecOptionRepository;
import com.buyology.ecommerce.product.repository.ProductVariantRepository;
import com.buyology.ecommerce.store.domain.Country;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.repository.StoreLocationRepository;
import com.buyology.ecommerce.store.repository.StoreOperatingHoursRepository;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.store.repository.StoreProductVariantRepository;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.buyology.ecommerce.user.service.AccountStatusValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/**
 * Proves, with two real threads through the real {@link CartService}, that parallel edits cannot lose
 * each other's change and leave the stored total below the lines.
 *
 * <p>The lost update the audit traced: a laptop sits unticked next to a ticked cable. One request ticks
 * the laptop, another raises the cable, and each adds up the lines without seeing the other's change.
 * Whichever commits last wins. If that is the cable, the basket shows a total with no laptop in it
 * while the laptop line is ticked, and the order was built on that figure.
 *
 * <p>The repositories are backed by {@link InMemoryDb}, a small model of what matters here and nothing
 * else: each transaction sees committed rows plus its own changes (READ COMMITTED), a managed entity
 * is not overwritten by a later query, a row lock blocks until the holder commits, and a stale version
 * fails at commit. What it does NOT prove is that Postgres behaves that way: that is
 * {@code CartConcurrentEditIT}, against a real database. What it does prove, and fail on, is whether
 * the service takes the lock early enough.
 *
 * <p>A barrier sits on the read inside {@code recalculateCartTotal}, which makes the bad interleaving
 * happen every time rather than occasionally: without the lock both threads meet there with their
 * reads about to go stale. With the lock the second thread is still queued, so the first gives up on
 * the barrier and finishes alone.
 */
class CartConcurrentEditTest {

    private static final BigDecimal LAPTOP_PRICE = new BigDecimal("20000.00");
    private static final BigDecimal CABLE_PRICE = new BigDecimal("10.00");

    private final UUID userId = UUID.randomUUID();
    private final UUID credentialId = UUID.randomUUID();

    private InMemoryDb db;
    private CartService service;
    private UUID cartId;
    private UUID laptopLine;
    private UUID cableLine;
    private Product cable;
    private UUID storeId;
    private StoreProduct cableListing;

    @BeforeEach
    void setUp() {
        db = new InMemoryDb();
        cartId = UUID.randomUUID();
        storeId = UUID.randomUUID();

        AuthCredentials credentials = new AuthCredentials();
        credentials.setId(credentialId);
        credentials.setUserId(userId);

        Store store = new Store();
        store.setId(storeId);
        Country country = new Country();
        country.setCode("UAE");
        country.setCurrency("AED");
        store.setCountry(country);

        Product laptop = product("LAPTOP");
        cable = product("CABLE");
        StoreProduct laptopListing = listing(store, laptop, LAPTOP_PRICE);
        cableListing = listing(store, cable, CABLE_PRICE);

        db.cart = new InMemoryDb.CartRow(cartId, credentials, Cart.CartStatus.ACTIVE, CABLE_PRICE, 0L);
        laptopLine = db.addLine(laptop, LAPTOP_PRICE, 1, false, storeId);
        cableLine = db.addLine(cable, CABLE_PRICE, 1, true, storeId);

        CartRepository cartRepository = db.cartRepository();
        CartItemRepository cartItemRepository = db.cartItemRepository();
        AuthCredentialRepository authCredentialRepository = mock(AuthCredentialRepository.class);
        when(authCredentialRepository.findById(credentialId)).thenReturn(Optional.of(credentials));
        when(authCredentialRepository.findByIdForUpdate(credentialId)).thenReturn(Optional.of(credentials));

        ProductRepository productRepository = mock(ProductRepository.class);
        when(productRepository.findById(cable.getId())).thenReturn(Optional.of(cable));

        StoreProductRepository storeProductRepository = mock(StoreProductRepository.class);
        when(storeProductRepository.findActiveByStoreIdsAndProductIds(anyList(), anyList()))
                .thenReturn(List.of(laptopListing, cableListing));
        when(storeProductRepository.findByStore_IdAndProduct_IdAndIsActiveTrue(storeId, cable.getId()))
                .thenReturn(Optional.of(cableListing));

        DeliveryFeePolicy deliveryFeePolicy = mock(DeliveryFeePolicy.class);
        when(deliveryFeePolicy.freeShippingThresholdAed()).thenReturn(new BigDecimal("100"));
        when(deliveryFeePolicy.cartPreviewFeeAed(any(), any())).thenReturn(BigDecimal.ZERO);
        when(deliveryFeePolicy.expressFeeAedForSubtotal(any())).thenReturn(BigDecimal.ZERO);

        service = new CartService(
                cartRepository,
                cartItemRepository,
                mock(CartItemSpecSelectionRepository.class),
                authCredentialRepository,
                productRepository,
                mock(ProductVariantRepository.class),
                mock(ProductSpecOptionRepository.class),
                storeProductRepository,
                false,
                false,
                mock(StoreProductVariantRepository.class),
                mock(StoreLocationRepository.class),
                mock(StoreOperatingHoursRepository.class),
                mock(UserProfilesRepository.class),
                mock(AccountStatusValidator.class),
                mock(CurrencyExchangeService.class),
                deliveryFeePolicy,
                new com.buyology.ecommerce.order.service.VatPolicy(new BigDecimal("5"), ""));
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private static Product product(String sku) {
        Product product = new Product();
        product.setId(UUID.randomUUID());
        product.setSku(sku);
        return product;
    }

    private static StoreProduct listing(Store store, Product product, BigDecimal price) {
        StoreProduct listing = new StoreProduct(store, product, price);
        listing.setId(UUID.randomUUID());
        return listing;
    }

    /** Runs one request on its own thread, in its own modelled transaction, as its owner. */
    private Callable<Void> request(Runnable body) {
        return () -> {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(userId, null, List.of()));
            try {
                db.inTransaction(body);
            } finally {
                SecurityContextHolder.clearContext();
            }
            return null;
        };
    }

    private void runTogether(Runnable first, Runnable second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Void>> requests = pool.invokeAll(List.of(request(first), request(second)));
            for (Future<Void> outcome : requests) {
                outcome.get(10, TimeUnit.SECONDS);   // rethrows a conflict as a failed test
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private Runnable tickTheLaptop() {
        return () -> service.setItemSelection(credentialId, laptopLine, true);
    }

    private Runnable setCableQuantity(int quantity) {
        UpdateCartItemRequest update = new UpdateCartItemRequest();
        update.setQuantity(quantity);
        return () -> service.updateItemQuantity(credentialId, cableLine, update);
    }

    private BigDecimal sumOfSelectedLines() {
        return db.committedLines().stream()
                .filter(CartItem::isSelected)
                .map(CartItem::getTotalPrice)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    @Timeout(30)
    void twoParallelEditsCannotLowerTheTotalBelowTheLines() throws Exception {
        db.raceAtTheTotalRead(2);

        runTogether(tickTheLaptop(), setCableQuantity(2));

        BigDecimal expected = LAPTOP_PRICE.add(CABLE_PRICE.multiply(BigDecimal.valueOf(2)));
        assertEquals(0, expected.compareTo(sumOfSelectedLines()), "both edits must have landed on the lines");
        assertEquals(0, expected.compareTo(db.cart.total),
                "the stored total was " + db.cart.total + ": one edit added up the lines without seeing "
                        + "the other's change, and the last commit won");
    }

    @Test
    @Timeout(30)
    void withNeitherGuardTheReportedBugHappensSoThisTestIsNotVacuous() throws Exception {
        // The world before the fix: no lock and no version. The model must reproduce the audit's
        // finding here, or the passing test above proves nothing.
        db.withoutGuards(true, true);
        db.raceAtTheTotalRead(2);

        runTogether(tickTheLaptop(), setCableQuantity(2));

        assertNotEquals(0, sumOfSelectedLines().compareTo(db.cart.total),
                "both edits landed on the lines but the stored total missed one of them");
    }

    @Test
    @Timeout(30)
    void aWriterThatForgetsTheLockGetsAConflictInsteadOfAWrongTotal() throws Exception {
        // @Version is the net under the lock: a future writer that skips it must fail loudly.
        db.withoutGuards(true, false);
        db.raceAtTheTotalRead(2);

        ExecutionException conflict = assertThrows(ExecutionException.class,
                () -> runTogether(tickTheLaptop(), setCableQuantity(2)));

        assertInstanceOf(ObjectOptimisticLockingFailureException.class, conflict.getCause());
        assertEquals(0, sumOfSelectedLines().compareTo(db.cart.total),
                "the refused edit changed nothing, so what was committed still adds up");
    }

    @Test
    @Timeout(60)
    void itHoldsAcrossManyRounds() throws Exception {
        // Without the barrier, so the two threads meet wherever the scheduler puts them.
        for (int round = 2; round < 40; round++) {
            db.cart.total = CABLE_PRICE;
            db.setSelected(laptopLine, false);
            db.setQuantity(cableLine, 1);

            runTogether(tickTheLaptop(), setCableQuantity(round));

            assertEquals(0, sumOfSelectedLines().compareTo(db.cart.total), "round " + round);
        }
    }

    @Test
    @Timeout(30)
    void aDoubleClickOnAddIsOneLineWithBothUnitsAndNoError() throws Exception {
        // The second click must wait for the first and then carry on from its result. Without the
        // lock it either inserts a second line or dies on a version conflict.
        db.removeLine(cableLine);
        db.cart.total = BigDecimal.ZERO;
        db.setSelected(laptopLine, false);
        AddToCartRequest add = new AddToCartRequest();
        add.setProductId(cable.getId());
        add.setStoreId(storeId);
        add.setQuantity(1);
        db.raceAtTheLineLookup(2);

        Runnable click = () -> service.addItem(credentialId, add);
        runTogether(click, click);

        List<CartItem> cables = db.committedLines().stream()
                .filter(line -> line.getProduct().getId().equals(cable.getId()))
                .toList();
        assertEquals(1, cables.size(), "a double-click must not leave two lines for one product");
        assertEquals(2, cables.get(0).getQuantity());
        assertEquals(0, new BigDecimal("20.00").compareTo(db.cart.total));
    }

    @Test
    @Timeout(30)
    void anEditThatQueuedBehindACheckoutResumesTheCartFromItsRealStatus() throws Exception {
        // The lookup saw ACTIVE, but by the time the lock is held the checkout has committed. The
        // status has to be judged under the lock, or this edit writes over a cart it no longer knows.
        db.raceAtTheCartLock(2);

        runTogether(() -> service.checkout(credentialId), setCableQuantity(2));

        assertEquals(0, sumOfSelectedLines().compareTo(db.cart.total));
    }

    /**
     * The smallest model of the database that the lost update can be observed in. See the class comment
     * for what it does and does not stand for.
     */
    private static final class InMemoryDb {

        static final class CartRow {
            final UUID id;
            final AuthCredentials owner;
            Cart.CartStatus status;
            BigDecimal total;
            long version;

            CartRow(UUID id, AuthCredentials owner, Cart.CartStatus status, BigDecimal total, long version) {
                this.id = id;
                this.owner = owner;
                this.status = status;
                this.total = total;
                this.version = version;
            }
        }

        record LineRow(UUID id, Product product, BigDecimal unitPrice, int quantity, boolean selected,
                       UUID storeId) {
            BigDecimal total() {
                return unitPrice.multiply(BigDecimal.valueOf(quantity));
            }
        }

        /** One transaction's persistence context: the entities it has loaded and changed. */
        private static final class Tx {
            Cart cart;
            final Map<UUID, CartItem> lines = new LinkedHashMap<>();
            /** Only these reach the row at commit: a line merely read is not written back. */
            final Map<UUID, CartItem> changed = new LinkedHashMap<>();
            final List<UUID> removed = new ArrayList<>();
            boolean holdsLock;
        }

        volatile CartRow cart;
        private final Map<UUID, LineRow> lines = new LinkedHashMap<>();
        private final ReentrantLock rowLock = new ReentrantLock(true);
        private final Object commits = new Object();
        private final ThreadLocal<Tx> current = new ThreadLocal<>();

        private volatile CyclicBarrier totalReadBarrier;
        private volatile CyclicBarrier lineLookupBarrier;
        private volatile CyclicBarrier cartLockBarrier;
        private volatile boolean locksIgnored;
        private volatile boolean versionsIgnored;

        void withoutGuards(boolean ignoreLocks, boolean ignoreVersions) {
            locksIgnored = ignoreLocks;
            versionsIgnored = ignoreVersions;
        }

        UUID addLine(Product product, BigDecimal unitPrice, int quantity, boolean selected, UUID storeId) {
            UUID id = UUID.randomUUID();
            lines.put(id, new LineRow(id, product, unitPrice, quantity, selected, storeId));
            return id;
        }

        void removeLine(UUID id) {
            lines.remove(id);
        }

        void setSelected(UUID id, boolean selected) {
            LineRow row = lines.get(id);
            lines.put(id, new LineRow(id, row.product(), row.unitPrice(), row.quantity(), selected, row.storeId()));
        }

        void setQuantity(UUID id, int quantity) {
            LineRow row = lines.get(id);
            lines.put(id, new LineRow(id, row.product(), row.unitPrice(), quantity, row.selected(), row.storeId()));
        }

        void raceAtTheTotalRead(int parties) {
            totalReadBarrier = new CyclicBarrier(parties);
        }

        void raceAtTheLineLookup(int parties) {
            lineLookupBarrier = new CyclicBarrier(parties);
        }

        void raceAtTheCartLock(int parties) {
            cartLockBarrier = new CyclicBarrier(parties);
        }

        /** Both requests meet here if they can; a request whose partner is queued goes on alone. */
        private static void meetAt(CyclicBarrier barrier) {
            if (barrier == null) return;
            try {
                barrier.await(250, TimeUnit.MILLISECONDS);
            } catch (TimeoutException | BrokenBarrierException e) {
                // The partner is blocked on the row lock, which is the point of the lock.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        void inTransaction(Runnable body) {
            Tx tx = new Tx();
            current.set(tx);
            try {
                body.run();
                commit(tx);
            } finally {
                current.remove();
                if (tx.holdsLock) rowLock.unlock();
            }
        }

        private void commit(Tx tx) {
            synchronized (commits) {
                if (tx.cart != null && cartIsDirty(tx.cart)) {
                    long held = tx.cart.getVersion();
                    if (!versionsIgnored && held != cart.version) {
                        throw new ObjectOptimisticLockingFailureException(Cart.class, cart.id);
                    }
                    cart.status = tx.cart.getStatus();
                    cart.total = tx.cart.getTotalPrice();
                    cart.version = cart.version + 1;
                }
                tx.removed.forEach(lines::remove);
                tx.changed.forEach((id, entity) -> {
                    if (tx.removed.contains(id)) return;
                    lines.put(id, new LineRow(id, entity.getProduct(), entity.getUnitPrice(),
                            entity.getQuantity(), entity.isSelected(), entity.getStoreId()));
                });
            }
        }

        private boolean cartIsDirty(Cart entity) {
            return entity.getStatus() != cart.status || entity.getTotalPrice().compareTo(cart.total) != 0;
        }

        private Cart loadCart() {
            Tx tx = current.get();
            if (tx.cart == null) {
                tx.cart = new Cart();
                copyRowInto(tx.cart);
            }
            return tx.cart;
        }

        private void copyRowInto(Cart entity) {
            synchronized (commits) {
                entity.setId(cart.id);
                entity.setAuthCredential(cart.owner);
                entity.setStatus(cart.status);
                entity.setTotalPrice(cart.total);
                entity.setCurrency("AED");
                entity.setCountryCode("UAE");
                ReflectionTestUtils.setField(entity, "version", cart.version);
            }
        }

        private CartItem loadLine(LineRow row) {
            Tx tx = current.get();
            return tx.lines.computeIfAbsent(row.id(), id -> {
                CartItem entity = new CartItem();
                entity.setId(id);
                entity.setCart(loadCart());
                entity.setProduct(row.product());
                entity.setStoreId(row.storeId());
                entity.setQuantity(row.quantity());
                entity.setSelected(row.selected());
                entity.setUnitPrice(row.unitPrice());
                entity.setTotalPrice(row.total());
                return entity;
            });
        }

        /** READ COMMITTED: what is committed now, with this transaction's own changes on top. */
        private List<CartItem> visibleLines() {
            Tx tx = current.get();
            List<LineRow> committed;
            synchronized (commits) {
                committed = new ArrayList<>(lines.values());
            }
            Map<UUID, CartItem> visible = new LinkedHashMap<>();
            for (LineRow row : committed) {
                if (!tx.removed.contains(row.id())) visible.put(row.id(), loadLine(row));
            }
            tx.lines.forEach((id, entity) -> {
                if (!tx.removed.contains(id)) visible.putIfAbsent(id, entity);
            });
            return new ArrayList<>(visible.values());
        }

        CartRepository cartRepository() {
            CartRepository repository = mock(CartRepository.class);
            when(repository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(any(), any()))
                    .thenAnswer(call -> {
                        Cart.CartStatus wanted = call.getArgument(1);
                        Cart.CartStatus seen;
                        synchronized (commits) {
                            seen = cart.status;
                        }
                        Cart entity = seen == wanted ? loadCart() : null;
                        meetAt(cartLockBarrier);
                        return Optional.ofNullable(entity);
                    });
            doAnswer(call -> {
                if (locksIgnored) return null;
                Tx tx = current.get();
                if (!tx.holdsLock) {
                    rowLock.lock();
                    tx.holdsLock = true;
                }
                copyRowInto(call.getArgument(0));
                return null;
            }).when(repository).lockForEdit(any(Cart.class));
            when(repository.save(any(Cart.class))).thenAnswer(call -> call.getArgument(0));
            return repository;
        }

        CartItemRepository cartItemRepository() {
            CartItemRepository repository = mock(CartItemRepository.class);
            when(repository.findById(any())).thenAnswer(call -> {
                LineRow row;
                synchronized (commits) {
                    row = lines.get(call.<UUID>getArgument(0));
                }
                return row == null ? Optional.empty() : Optional.of(loadLine(row));
            });
            when(repository.findByCartId(any())).thenAnswer(call -> visibleLines());
            when(repository.findByCartIdAndSelectedTrue(any())).thenAnswer(call -> {
                // Read first, then wait: both requests leave here holding what they saw.
                List<CartItem> selected = visibleLines().stream().filter(CartItem::isSelected).toList();
                meetAt(totalReadBarrier);
                return selected;
            });
            when(repository.findByCartIdAndProductIdAndVariantIdIsNull(any(), any())).thenAnswer(call -> {
                UUID productId = call.getArgument(1);
                Optional<CartItem> line = visibleLines().stream()
                        .filter(l -> l.getProduct().getId().equals(productId))
                        .findFirst();
                meetAt(lineLookupBarrier);
                return line;
            });
            when(repository.save(any(CartItem.class))).thenAnswer(call -> {
                CartItem entity = call.getArgument(0);
                if (entity.getId() == null) entity.setId(UUID.randomUUID());
                current.get().lines.put(entity.getId(), entity);
                current.get().changed.put(entity.getId(), entity);
                return entity;
            });
            return repository;
        }

        /** Rows as committed, as line entities, for assertions after the requests have finished. */
        List<CartItem> committedLines() {
            synchronized (commits) {
                return lines.values().stream()
                        .sorted(Comparator.comparing(row -> row.id().toString()))
                        .map(row -> {
                            CartItem entity = new CartItem();
                            entity.setProduct(row.product());
                            entity.setQuantity(row.quantity());
                            entity.setSelected(row.selected());
                            entity.setTotalPrice(row.total());
                            return entity;
                        })
                        .toList();
            }
        }
    }
}
