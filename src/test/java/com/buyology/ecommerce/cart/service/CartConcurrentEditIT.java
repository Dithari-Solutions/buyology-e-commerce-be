package com.buyology.ecommerce.cart.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.cart.domain.Cart;
import com.buyology.ecommerce.cart.domain.CartItem;
import com.buyology.ecommerce.cart.dto.AddToCartRequest;
import com.buyology.ecommerce.cart.dto.UpdateCartItemRequest;
import com.buyology.ecommerce.cart.repository.CartItemRepository;
import com.buyology.ecommerce.cart.repository.CartRepository;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.order.service.DeliveryFeePolicy;
import com.buyology.ecommerce.order.service.VatPolicy;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductCategory;
import com.buyology.ecommerce.product.repository.ProductCategoryRepository;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.store.domain.Country;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.store.repository.StoreRepository;
import com.buyology.ecommerce.user.service.AccountStatusValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The lost update, against a real Postgres at READ COMMITTED, through the real transaction proxy.
 *
 * <p>{@link CartConcurrentEditTest} proves the service takes the lock early enough, against a model.
 * This proves the part a model cannot: that {@code SELECT ... FOR NO KEY UPDATE} under
 * {@code EntityManager.refresh} really serialises two replicas' worth of transactions, that the row is
 * re-read afterwards so {@code @Version} does not fire on a shopper's double-click, and that a cart
 * saved earlier in the same transaction can be locked at all.
 *
 * <p>Transactions are real here: the class opts out of the test-managed one, because two threads
 * cannot race inside it.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
@Import({CartService.class, CartCheckoutCleanupService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CartConcurrentEditIT {

    private static final java.util.concurrent.atomic.AtomicInteger COUNTRIES =
            new java.util.concurrent.atomic.AtomicInteger();

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @MockitoBean AccountStatusValidator accountStatusValidator;
    @MockitoBean CurrencyExchangeService currencyExchangeService;
    @MockitoBean DeliveryFeePolicy deliveryFeePolicy;
    @MockitoBean VatPolicy vatPolicy;

    @Autowired CartService cartService;
    @Autowired CartCheckoutCleanupService cleanupService;
    @Autowired CartRepository cartRepository;
    @Autowired CartItemRepository cartItemRepository;
    @Autowired AuthCredentialRepository credentialRepository;
    @Autowired ProductRepository productRepository;
    @Autowired ProductCategoryRepository categoryRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired StoreProductRepository storeProductRepository;
    @Autowired CountryRepository countryRepository;
    @Autowired PlatformTransactionManager transactionManager;

    private UUID userId;
    private UUID credentialId;
    private UUID cartId;
    private Store store;
    private Product laptop;
    private Product cable;
    private UUID laptopLine;
    private UUID cableLine;

    @BeforeEach
    void basket() {
        Country country = new Country();
        // A unique column that outlives each test, so a random code here was a coin toss on every run.
        country.setCode("T%02d".formatted(COUNTRIES.incrementAndGet()));
        country.setName("Testland");
        country.setCurrency("AED");
        country = countryRepository.saveAndFlush(country);

        store = new Store();
        store.setCountry(country);
        store.setName("Store " + UUID.randomUUID());
        store.setSlug("store-" + UUID.randomUUID());
        store = storeRepository.saveAndFlush(store);

        ProductCategory category = new ProductCategory();
        category.setStatus("ACTIVE");
        category = categoryRepository.saveAndFlush(category);

        laptop = product(category);
        cable = product(category);
        storeProductRepository.saveAndFlush(new StoreProduct(store, laptop, new BigDecimal("20000.00")));
        storeProductRepository.saveAndFlush(new StoreProduct(store, cable, new BigDecimal("10.00")));

        userId = UUID.randomUUID();
        AuthCredentials credential = credentialRepository.saveAndFlush(new AuthCredentials(userId, "EMAIL"));
        credentialId = credential.getId();

        String countryCode = country.getCode();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Cart cart = new Cart(credentialRepository.findById(credentialId).orElseThrow());
            // The store's own market: addItem refuses a line from any other.
            cart.setCountryCode(countryCode);
            cart.setCurrency("AED");
            cart.setTotalPrice(new BigDecimal("10.00"));
            cart = cartRepository.saveAndFlush(cart);
            cartId = cart.getId();

            CartItem laptopItem = new CartItem(cart, laptop, null, 1, new BigDecimal("20000.00"), store.getId());
            laptopItem.setSelected(false);
            laptopLine = cartItemRepository.saveAndFlush(laptopItem).getId();
            cableLine = cartItemRepository.saveAndFlush(
                    new CartItem(cart, cable, null, 1, new BigDecimal("10.00"), store.getId())).getId();
        });
    }

    private Product product(ProductCategory category) {
        return productRepository.saveAndFlush(new Product(
                category, null, Product.ProductType.SIMPLE, false, null,
                "SKU-" + UUID.randomUUID(), "ACTIVE", Product.AvailabilityStatus.IN_STOCK, false, false));
    }

    private Callable<Void> asShopper(Runnable body) {
        return () -> {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(userId, null, List.of()));
            try {
                body.run();
            } finally {
                SecurityContextHolder.clearContext();
            }
            return null;
        };
    }

    private void together(Runnable first, Runnable second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (Future<Void> done : pool.invokeAll(List.of(asShopper(first), asShopper(second)))) {
                done.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private BigDecimal storedTotal() {
        return cartRepository.findById(cartId).orElseThrow().getTotalPrice();
    }

    private BigDecimal sumOfSelectedLines() {
        return CartLinePricing.subtotalOf(cartItemRepository.findByCartIdAndSelectedTrue(cartId));
    }

    private Runnable setSelected(boolean selected) {
        return () -> cartService.setItemSelection(credentialId, laptopLine, selected);
    }

    private Runnable setCableQuantity(int quantity) {
        UpdateCartItemRequest update = new UpdateCartItemRequest();
        update.setQuantity(quantity);
        return () -> cartService.updateItemQuantity(credentialId, cableLine, update);
    }

    @Test
    void parallelEditsNeverLeaveTheStoredTotalBelowTheLines() throws Exception {
        // Repeated because the bug is a race: one pass proves little. Before the fix a few rounds were
        // enough to land a total with the laptop line ticked and the laptop not in it.
        for (int round = 2; round < 60; round++) {
            boolean tick = round % 2 == 0;
            together(setSelected(tick), setCableQuantity(round));

            BigDecimal lines = sumOfSelectedLines();
            assertEquals(0, lines.compareTo(storedTotal()),
                    "round " + round + ": stored " + storedTotal() + " over lines adding up to " + lines);
        }
    }

    @Test
    void aDoubleClickOnAddMakesOneLineAndRaisesNoConflict() throws Exception {
        AddToCartRequest add = new AddToCartRequest();
        add.setProductId(cable.getId());
        add.setStoreId(store.getId());
        add.setQuantity(1);
        Runnable click = () -> cartService.addItem(credentialId, add);

        together(click, click);

        List<CartItem> cables = cartItemRepository.findByCartId(cartId).stream()
                .filter(line -> line.getId().equals(cableLine))
                .toList();
        assertEquals(1, cables.size());
        assertEquals(3, cables.get(0).getQuantity(), "one existing unit plus two clicks");
        assertEquals(0, sumOfSelectedLines().compareTo(storedTotal()));
    }

    @Test
    void aCartSavedInThisTransactionCanBeLocked() {
        // Buy Now: the cart is created and checked out in one transaction, then createOrder locks it.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Cart fresh = new Cart(credentialRepository.findById(credentialId).orElseThrow());
            fresh.setStatus(Cart.CartStatus.CHECKED_OUT);
            fresh = cartRepository.save(fresh);

            Cart saved = fresh;
            assertDoesNotThrow(() -> cartRepository.lockForEdit(saved));
            assertEquals(Cart.CartStatus.CHECKED_OUT, saved.getStatus());
        });
    }

    @Test
    void clearingACartAndClosingItThroughAFreshCopyRaisesNoConflict() {
        // What a cash Buy Now does: the clean-up detaches the session and saves through a merged copy,
        // and the caller closes the cart afterwards. Through the original instance that is a stale
        // version and fails an order that has already been placed; through a fresh read it does not.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Cart cart = cartRepository.findById(cartId).orElseThrow();
            cartRepository.lockForEdit(cart);

            cleanupService.clearOrderedItems(cartId);

            cartRepository.findById(cartId).ifPresent(spent -> {
                spent.setStatus(Cart.CartStatus.ABANDONED);
                cartRepository.saveAndFlush(spent);
            });
        });

        assertEquals(Cart.CartStatus.ABANDONED, cartRepository.findById(cartId).orElseThrow().getStatus());
    }

    @Test
    void aWriterHoldingAStaleCopyIsRefusedInsteadOfOverwritingTheTotal() {
        // The net under the lock: nothing in the codebase should do this any more.
        Cart stale = cartRepository.findById(cartId).orElseThrow();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Cart current = cartRepository.findById(cartId).orElseThrow();
            current.setTotalPrice(new BigDecimal("99.00"));
            cartRepository.saveAndFlush(current);
        });

        stale.setTotalPrice(BigDecimal.ONE);

        assertThrows(ObjectOptimisticLockingFailureException.class, () -> cartRepository.saveAndFlush(stale));
        assertEquals(0, new BigDecimal("99.00").compareTo(storedTotal()));
    }
}
