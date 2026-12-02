package com.buyology.ecommerce.cart.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.cart.domain.Cart;
import com.buyology.ecommerce.cart.domain.CartItem;
import com.buyology.ecommerce.cart.dto.CartCountResponse;
import com.buyology.ecommerce.cart.repository.CartItemRepository;
import com.buyology.ecommerce.cart.repository.CartItemSpecSelectionRepository;
import com.buyology.ecommerce.cart.repository.CartRepository;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.order.service.DeliveryFeePolicy;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductSpecOptionRepository;
import com.buyology.ecommerce.product.repository.ProductVariantRepository;
import com.buyology.ecommerce.store.repository.StoreLocationRepository;
import com.buyology.ecommerce.store.repository.StoreOperatingHoursRepository;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.store.repository.StoreProductVariantRepository;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.buyology.ecommerce.user.service.AccountStatusValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Pins what "the shopper's cart" means once a checkout has been started and not paid for.
 *
 * <p>Checkout flips the cart to CHECKED_OUT and it stays there until a payment actually succeeds
 * (success marks it ABANDONED). Everyone who reached the checkout page and did not pay — abandoned
 * at the gateway, was signed out, closed the tab — is therefore holding one, and that state was
 * read three different ways by three parts of the same page: {@code getCart} resumed it and showed
 * every item, the badge counted only ACTIVE and said the cart was empty, and the buttons on the
 * cart page looked only for ACTIVE and answered 404. Nothing was ever deleted; the reports of carts
 * emptying themselves after a checkout were the header and the buttons disagreeing with the page.
 *
 * <p>Also covers the duplicate-cart race, which is the other half of the same story: find-or-create
 * is a read then an insert, a page load fires several cart calls at once, and every one of them
 * read "no cart" and inserted. Where V17's partial unique index exists the loser's insert fails and
 * the shopper is shown "A record with the same unique value already exists" — the checkout-page
 * error; where it does not, they quietly end up with two carts and their items split across them.
 */
class CartLifecycleTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID credentialId = UUID.randomUUID();

    private CartRepository cartRepository;
    private CartItemRepository cartItemRepository;
    private AuthCredentialRepository authCredentialRepository;
    private AuthCredentials credentials;
    private CartService service;

    @BeforeEach
    void setUp() {
        cartRepository = mock(CartRepository.class);
        cartItemRepository = mock(CartItemRepository.class);
        authCredentialRepository = mock(AuthCredentialRepository.class);

        credentials = new AuthCredentials();
        credentials.setId(credentialId);
        credentials.setUserId(userId);
        when(authCredentialRepository.findById(credentialId)).thenReturn(Optional.of(credentials));
        when(authCredentialRepository.findByIdForUpdate(credentialId)).thenReturn(Optional.of(credentials));
        when(cartRepository.save(any(Cart.class))).thenAnswer(i -> i.getArgument(0));
        when(cartItemRepository.findByCartId(any())).thenReturn(List.of());
        when(cartItemRepository.findByCartIdAndSelectedTrue(any())).thenReturn(List.of());

        service = new CartService(
                cartRepository,
                cartItemRepository,
                mock(CartItemSpecSelectionRepository.class),
                authCredentialRepository,
                mock(ProductRepository.class),
                mock(ProductVariantRepository.class),
                mock(ProductSpecOptionRepository.class),
                mock(StoreProductRepository.class),
                false,   // enforceProductStock — the legacy stock_quantity guard, off
                false,   // expressEnabled — 30-minute delivery, off
                mock(StoreProductVariantRepository.class),
                mock(StoreLocationRepository.class),
                mock(StoreOperatingHoursRepository.class),
                mock(UserProfilesRepository.class),
                mock(AccountStatusValidator.class),
                mock(CurrencyExchangeService.class),
                mock(DeliveryFeePolicy.class),
                new com.buyology.ecommerce.order.service.VatPolicy(new java.math.BigDecimal("5"), ""));

        // requireOwnedCredential asserts the principal owns the credential.
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userId, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // ── The badge must agree with the page ───────────────────────────────────

    @Test
    void theBadgeCountsACartLeftBehindByAnUnpaidCheckout() {
        // The reported "my cart is empty after logging back in". getCart resumes this exact cart
        // and renders both lines; the badge read zero over the top of it.
        Cart checkedOut = cart(Cart.CartStatus.CHECKED_OUT);
        noActiveCart();
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.of(checkedOut));
        when(cartItemRepository.findByCartId(checkedOut.getId()))
                .thenReturn(List.of(line(2), line(3)));

        CartCountResponse count = body(service.getCartCount(credentialId));

        assertEquals(2, count.getItemCount(), "both lines are still in the cart");
        assertEquals(5, count.getTotalQuantity());
    }

    @Test
    void countingTheBadgeDoesNotResumeTheCart() {
        // A badge poll is a read. Resuming here would flip the cart out of CHECKED_OUT behind the
        // back of a checkout that may still be completing at the gateway.
        Cart checkedOut = cart(Cart.CartStatus.CHECKED_OUT);
        noActiveCart();
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.of(checkedOut));

        service.getCartCount(credentialId);

        assertEquals(Cart.CartStatus.CHECKED_OUT, checkedOut.getStatus());
        verify(cartRepository, never()).save(any(Cart.class));
    }

    @Test
    void anEmptyBadgeIsStillEmpty() {
        noActiveCart();
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.empty());

        CartCountResponse count = body(service.getCartCount(credentialId));

        assertEquals(0, count.getItemCount());
        assertEquals(0, count.getTotalQuantity());
    }

    // ── The buttons must work on the cart the page is showing ────────────────

    @Test
    void removingALineWorksOnACartLeftBehindByAnUnpaidCheckout() {
        // Before: 404 "No active cart found" on a cart the page had just rendered in full.
        Cart checkedOut = cart(Cart.CartStatus.CHECKED_OUT);
        noActiveCart();
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.of(checkedOut));
        CartItem item = line(1);
        item.setCart(checkedOut);
        when(cartItemRepository.findById(item.getId())).thenReturn(Optional.of(item));

        ResponseEntity<ApiResponse<com.buyology.ecommerce.cart.dto.CartResponse>> response =
                service.removeItem(credentialId, item.getId());

        assertEquals(200, response.getStatusCode().value(), "the line must actually be removable");
        verify(cartItemRepository).delete(item);
        assertEquals(Cart.CartStatus.ACTIVE, checkedOut.getStatus(),
                "editing the basket means the shopper is no longer mid-checkout");
    }

    // ── One cart per shopper, however many requests arrive at once ───────────

    @Test
    void aCartLoadThatLosesTheRaceReturnsTheWinnersCartInsteadOfCreatingASecond() {
        // Two cart calls from one page load. Both read "no ACTIVE cart" before either inserts. The
        // loser then blocks on the credential lock, and the re-read behind it is the whole fix: it
        // must find the winner's cart. Creating another here is what produced either the 409 or a
        // silently split cart.
        Cart winners = cart(Cart.CartStatus.ACTIVE);
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.ACTIVE))
                .thenReturn(Optional.empty())          // the read that raced
                .thenReturn(Optional.of(winners));     // the re-read, behind the lock

        var response = service.getCart(credentialId, null, null);

        assertEquals(winners.getId(), body(response).getId(), "the loser adopts the winner's cart");
        verify(authCredentialRepository).findByIdForUpdate(credentialId);
        verify(cartRepository, never()).save(any(Cart.class));
    }

    @Test
    void theCredentialIsLockedBeforeTheCartIsCreated() {
        // Without the lock the re-read above proves nothing: both callers would read "no cart" and
        // both would insert. Creating without taking it first is the bug.
        noActiveCart();
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.empty());

        service.getCart(credentialId, null, null);

        var order = inOrder(authCredentialRepository, cartRepository);
        order.verify(authCredentialRepository).findByIdForUpdate(credentialId);
        order.verify(cartRepository).save(any(Cart.class));
    }

    @Test
    void aCartLoadStillResumesTheCartLeftBehindByAnUnpaidCheckout() {
        // The pre-existing behaviour this must not regress: no new cart, and the items stay.
        Cart checkedOut = cart(Cart.CartStatus.CHECKED_OUT);
        noActiveCart();
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.of(checkedOut));

        var response = service.getCart(credentialId, null, null);

        assertEquals(checkedOut.getId(), body(response).getId());
        assertEquals(Cart.CartStatus.ACTIVE, checkedOut.getStatus());
    }

    // ── Ticking a line is an edit like any other ─────────────────────────────

    @Test
    void tickingALineOnACheckedOutCartResumesItLikeEveryOtherEdit() {
        // This used to change the line in place, which is how a basket could be changed underneath a
        // checkout already under way: the cart stayed CHECKED_OUT, so createOrder had no way to know.
        Cart checkedOut = cart(Cart.CartStatus.CHECKED_OUT);
        CartItem line = line(1);
        line.setCart(checkedOut);
        line.setSelected(false);
        line.setTotalPrice(new java.math.BigDecimal("20000.00"));
        noActiveCart();
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.of(checkedOut));
        when(cartItemRepository.findById(line.getId())).thenReturn(Optional.of(line));

        ResponseEntity<?> response = service.setItemSelection(credentialId, line.getId(), true);

        assertEquals(200, response.getStatusCode().value());
        assertTrue(line.isSelected());
        assertEquals(Cart.CartStatus.ACTIVE, checkedOut.getStatus());
        verify(cartRepository).lockForEdit(checkedOut);
    }

    @Test
    void aLineFromAnotherCartIsNotFoundAndIsNotTouched() {
        Cart mine = cart(Cart.CartStatus.ACTIVE);
        CartItem foreign = line(1);
        foreign.setCart(cart(Cart.CartStatus.ACTIVE));
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.ACTIVE)).thenReturn(Optional.of(mine));
        when(cartItemRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));

        ResponseEntity<?> response = service.setItemSelection(credentialId, foreign.getId(), false);

        assertEquals(404, response.getStatusCode().value());
        assertTrue(foreign.isSelected(), "the line keeps its state");
    }

    @Test
    void withNoCartAtAllTheAnswerIsStillNotFound() {
        noActiveCart();
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.empty());

        assertEquals(404, service.setItemSelection(credentialId, UUID.randomUUID(), true)
                .getStatusCode().value());
    }

    // ── Every write holds the lock, and judges the cart by what the lock returned ──

    @Test
    void readingTheCartHoldsItsLockBecauseReadingCanWrite() {
        // Rendering re-prices the lines and corrects the total, so a read is a writer.
        Cart active = cart(Cart.CartStatus.ACTIVE);
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.ACTIVE)).thenReturn(Optional.of(active));

        service.getCart(credentialId, null, null);

        verify(cartRepository).lockForEdit(active);
    }

    @Test
    void anEditQueuedBehindAPaymentDoesNotReviveTheCartItClosed() {
        // The lookup found it ACTIVE. While this request waited for the lock the payment settled and
        // closed it. Editing it now would lose the shopper's change in a cart nothing will read.
        Cart closing = cart(Cart.CartStatus.ACTIVE);
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.ACTIVE)).thenReturn(Optional.of(closing));
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.empty());
        doAnswer(call -> {
            closing.setStatus(Cart.CartStatus.ABANDONED);
            return null;
        }).when(cartRepository).lockForEdit(closing);

        assertEquals(404, service.removeItem(credentialId, UUID.randomUUID()).getStatusCode().value());
        assertEquals(Cart.CartStatus.ABANDONED, closing.getStatus());
    }

    @Test
    void aReadThatQueuedBehindACheckoutDoesNotUndoIt() {
        // The cart was ACTIVE when this read looked and CHECKED_OUT once it held the lock. Resuming it
        // here would flip it back between POST /checkout and the POST /orders right behind it, and the
        // order would be refused because a page happened to load.
        Cart raced = cart(Cart.CartStatus.ACTIVE);
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.ACTIVE)).thenReturn(Optional.of(raced));
        doAnswer(call -> {
            raced.setStatus(Cart.CartStatus.CHECKED_OUT);
            return null;
        }).when(cartRepository).lockForEdit(raced);

        var shown = body(service.getCart(credentialId, null, null));

        assertEquals(raced.getId(), shown.getId());
        assertEquals(Cart.CartStatus.CHECKED_OUT, raced.getStatus());
    }

    @Test
    void aCheckoutThatWonTheRaceIsEditedAsTheCheckedOutCartItNowIs() {
        // The lookup found it ACTIVE; under the lock it is CHECKED_OUT. Same cart, and the edit means
        // the shopper is no longer checking out, so it is resumed rather than refused.
        Cart raced = cart(Cart.CartStatus.ACTIVE);
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.ACTIVE)).thenReturn(Optional.of(raced));
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.CHECKED_OUT)).thenReturn(Optional.of(raced));
        doAnswer(call -> {
            if (raced.getStatus() == Cart.CartStatus.ACTIVE) raced.setStatus(Cart.CartStatus.CHECKED_OUT);
            return null;
        }).when(cartRepository).lockForEdit(raced);
        CartItem line = line(1);
        line.setCart(raced);
        line.setTotalPrice(new java.math.BigDecimal("10.00"));
        when(cartItemRepository.findById(line.getId())).thenReturn(Optional.of(line));

        ResponseEntity<?> response = service.setAllSelection(credentialId, true);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(Cart.CartStatus.ACTIVE, raced.getStatus());
    }

    // ── A total that drifted corrects itself on the next read ─────────────────

    @Test
    void aReadCorrectsAStoredTotalThatDriftedFromItsLines() {
        // Without this a checkout refused over a drifted total could never succeed: the shopper
        // reloads the basket, sees the same wrong figure, and is refused again.
        Cart drifted = cart(Cart.CartStatus.ACTIVE);
        drifted.setTotalPrice(new java.math.BigDecimal("10.00"));
        CartItem laptop = line(1);
        laptop.setCart(drifted);
        laptop.setTotalPrice(new java.math.BigDecimal("20000.00"));
        laptop.setUnitPrice(new java.math.BigDecimal("20000.00"));
        laptop.setProduct(new com.buyology.ecommerce.product.domain.Product());
        CartItem unticked = line(1);
        unticked.setCart(drifted);
        unticked.setSelected(false);
        unticked.setTotalPrice(new java.math.BigDecimal("500.00"));
        unticked.setUnitPrice(new java.math.BigDecimal("500.00"));
        unticked.setProduct(new com.buyology.ecommerce.product.domain.Product());
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.ACTIVE)).thenReturn(Optional.of(drifted));
        when(cartItemRepository.findByCartId(drifted.getId())).thenReturn(List.of(laptop, unticked));

        var cart = body(service.getCart(credentialId, null, null));

        assertEquals(0, new java.math.BigDecimal("20000.00").compareTo(cart.getTotalPrice()),
                "the true total of the SELECTED lines");
        assertEquals(0, new java.math.BigDecimal("20000.00").compareTo(drifted.getTotalPrice()));
        verify(cartRepository).save(drifted);
    }

    @Test
    void aReadOfAnHonestCartWritesNothing() {
        Cart honest = cart(Cart.CartStatus.ACTIVE);
        honest.setTotalPrice(new java.math.BigDecimal("500.00"));
        CartItem line = line(1);
        line.setCart(honest);
        line.setTotalPrice(new java.math.BigDecimal("500.00"));
        line.setUnitPrice(new java.math.BigDecimal("500.00"));
        line.setProduct(new com.buyology.ecommerce.product.domain.Product());
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.ACTIVE)).thenReturn(Optional.of(honest));
        when(cartItemRepository.findByCartId(honest.getId())).thenReturn(List.of(line));

        service.getCart(credentialId, null, null);

        verify(cartRepository, never()).save(any(Cart.class));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void noActiveCart() {
        when(cartRepository.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(
                credentialId, Cart.CartStatus.ACTIVE)).thenReturn(Optional.empty());
    }

    private Cart cart(Cart.CartStatus status) {
        Cart cart = new Cart(credentials);
        cart.setId(UUID.randomUUID());
        cart.setStatus(status);
        return cart;
    }

    private CartItem line(int quantity) {
        CartItem item = new CartItem();
        item.setId(UUID.randomUUID());
        item.setQuantity(quantity);
        return item;
    }

    private static <T> T body(ResponseEntity<ApiResponse<T>> response) {
        return java.util.Objects.requireNonNull(response.getBody()).getData();
    }
}
