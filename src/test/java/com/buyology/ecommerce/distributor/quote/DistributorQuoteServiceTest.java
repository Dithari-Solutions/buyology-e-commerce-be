package com.buyology.ecommerce.distributor.quote;

import com.buyology.ecommerce.common.utils.BusinessZone;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutInput;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorCheckoutService;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderViews;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.AcceptInput;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.CounterInput;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.OfferInput;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Quotes: what expires, what Dithari may answer, and accepting placing the order at the offered prices. */
class DistributorQuoteServiceTest {

    private final DistributorQuoteRepository quotes = mock(DistributorQuoteRepository.class);
    private final DistributorQuoteItemRepository items = mock(DistributorQuoteItemRepository.class);
    private final DistributorQuoteMessageRepository messages = mock(DistributorQuoteMessageRepository.class);
    private final DistributorCheckoutService checkout = mock(DistributorCheckoutService.class);
    private final DistributorOrderRepository orders = mock(DistributorOrderRepository.class);
    private final DistributorQuoteService service = new DistributorQuoteService(quotes, items, messages,
            mock(DistributorPricingService.class), checkout, mock(DistributorOrderViews.class), orders,
            mock(CompanyContextResolver.class), mock(DistributorCompanyRepository.class), mock(CountryRepository.class),
            mock(DocumentNumbers.class), mock(DistributorNotifier.class), mock(DistributorCommerceMailer.class),
            mock(DistributorAudit.class));

    private final UUID companyId = UUID.randomUUID();
    private final LocalDate today = LocalDate.now(BusinessZone.ID);
    private final DistributorQuote quote = new DistributorQuote();
    private final DistributorQuoteItem item = new DistributorQuoteItem();
    private final DistributorPrincipal owner = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), companyId,
            DistributorMember.Role.OWNER, "Aisha", null);

    @BeforeEach
    void setUp() {
        quote.setId(UUID.randomUUID());
        quote.setNumber("Q-261129-0003");
        quote.setCompanyId(companyId);
        quote.setRequestedByMemberId(owner.memberId());
        quote.setRequestedByName("Aisha");
        quote.setStatus(DistributorQuote.Status.REQUESTED);
        quote.setCurrency("USD");
        item.setQuoteId(quote.getId());
        item.setKind(DistributorOrderLine.Kind.PRODUCT);
        item.setItemId(UUID.randomUUID());
        item.setSku("LAPTOP-1");
        item.setName("Laptop");
        item.setQuantity(25);
        item.setYourUnitPrice(new BigDecimal("1000.00"));
        when(quotes.findById(quote.getId())).thenReturn(Optional.of(quote));
        when(quotes.findByNumberAndCompanyId("Q-261129-0003", companyId)).thenReturn(Optional.of(quote));
        when(quotes.findByNumber("Q-261129-0003")).thenReturn(Optional.of(quote));
        when(items.findByQuoteIdInOrderByPositionAsc(anyCollection())).thenReturn(List.of(item));
        when(messages.findByQuoteIdInOrderByCreatedAtAsc(anyCollection())).thenReturn(List.of());
        when(orders.findByIdIn(anyCollection())).thenReturn(List.of());
    }

    @Test
    void anOfferPastItsDayReadsAsExpired() {
        quote.setStatus(DistributorQuote.Status.OFFERED);
        quote.setValidUntil(today);
        assertThat(DistributorQuoteService.status(quote, today)).isEqualTo("offered");
        assertThat(DistributorQuoteService.status(quote, today.plusDays(1))).isEqualTo("expired");
    }

    @Test
    void dithariPricesEveryItemWithAValidDay() {
        assertThatThrownBy(() -> service.offer("Q-261129-0003", new OfferInput(Map.of(), today.plusDays(5).toString(), null, null), null))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getDetails()).containsEntry("field", "prices"));
        assertThatThrownBy(() -> service.offer("Q-261129-0003", new OfferInput(Map.of(item.getItemId().toString(),
                new BigDecimal("950")), today.plusDays(91).toString(), null, null), null))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getDetails()).containsEntry("field", "validUntil"));

        service.offer("Q-261129-0003", new OfferInput(Map.of(item.getItemId().toString(), new BigDecimal("950")),
                today.plusDays(14).toString(), "Net 30", "Best we can do"), UUID.randomUUID());
        assertThat(quote.getStatus()).isEqualTo(DistributorQuote.Status.OFFERED);
        assertThat(item.getOfferedUnitPrice()).isEqualByComparingTo("950.00");
        assertThat(quote.getTerms()).isEqualTo("Net 30");

        assertThatThrownBy(() -> service.offer("Q-261129-0003", new OfferInput(Map.of(item.getItemId().toString(),
                new BigDecimal("940")), today.plusDays(14).toString(), null, null), null))
                .as("an offer waits for the distributor").isInstanceOfSatisfying(DistributorException.class,
                        e -> assertThat(e.getCode()).isEqualTo("nothing_to_answer"));
    }

    @Test
    void anExpiredOfferCanBeRenewed() {
        quote.setStatus(DistributorQuote.Status.OFFERED);
        quote.setValidUntil(today.minusDays(1));
        item.setOfferedUnitPrice(new BigDecimal("950.00"));

        service.offer("Q-261129-0003", new OfferInput(Map.of(item.getItemId().toString(), new BigDecimal("960")),
                today.plusDays(7).toString(), null, "Renewed"), UUID.randomUUID());

        assertThat(quote.getStatus()).isEqualTo(DistributorQuote.Status.OFFERED);
        assertThat(quote.getValidUntil()).isEqualTo(today.plusDays(7));
        assertThat(item.getOfferedUnitPrice()).isEqualByComparingTo("960.00");
        assertThat(DistributorQuoteService.status(quote, today)).isEqualTo("offered");
    }

    @Test
    void aCounterNeedsALiveOffer() {
        assertThatThrownBy(() -> service.counter(owner, "Q-261129-0003", new CounterInput(Map.of(item.getItemId().toString(),
                new BigDecimal("900")), null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("not_offered"));
        quote.setStatus(DistributorQuote.Status.OFFERED);
        quote.setValidUntil(today.minusDays(1));
        assertThatThrownBy(() -> service.counter(owner, "Q-261129-0003", new CounterInput(Map.of(item.getItemId().toString(),
                new BigDecimal("900")), null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("quote_expired"));
        quote.setValidUntil(today.plusDays(3));
        item.setOfferedUnitPrice(new BigDecimal("950.00"));
        service.counter(owner, "Q-261129-0003", new CounterInput(Map.of(item.getItemId().toString(), new BigDecimal("900")), "Meet us"));
        assertThat(quote.getStatus()).isEqualTo(DistributorQuote.Status.COUNTERED);
        assertThat(item.getCounterUnitPrice()).isEqualByComparingTo("900.00");
    }

    @Test
    void acceptingPlacesTheOrderAtTheOfferedPrices() {
        quote.setStatus(DistributorQuote.Status.OFFERED);
        quote.setValidUntil(today.plusDays(3));
        item.setOfferedUnitPrice(new BigDecimal("950.00"));
        DistributorOrder placed = new DistributorOrder();
        placed.setId(UUID.randomUUID());
        placed.setNumber("DO-261129-0200");
        when(checkout.placeQuoted(eq(owner), any(CheckoutInput.class), any())).thenReturn(placed);

        service.accept(owner, "Q-261129-0003", new AcceptInput("pickup", "PO-77", null, "EXW", null, null, false, "account"));

        ArgumentCaptor<CheckoutInput> order = ArgumentCaptor.forClass(CheckoutInput.class);
        ArgumentCaptor<DistributorPricingService.QuoteTerms> terms = ArgumentCaptor.forClass(DistributorPricingService.QuoteTerms.class);
        verify(checkout).placeQuoted(eq(owner), order.capture(), terms.capture());
        assertThat(order.getValue().lines()).hasSize(1);
        assertThat(order.getValue().lines().get(0).quantity()).isEqualTo(25);
        assertThat(order.getValue().purchaseOrder()).isEqualTo("PO-77");
        assertThat(terms.getValue().unitPrices()).containsEntry("product:" + item.getItemId(), new BigDecimal("950.00"));
        assertThat(quote.getStatus()).isEqualTo(DistributorQuote.Status.CONVERTED);
        assertThat(quote.getOrderId()).isEqualTo(placed.getId());
    }

    @Test
    void aDeclinedQuoteIsClosed() {
        service.decline(owner, "Q-261129-0003", new DistributorQuoteService.DeclineInput("Found it cheaper"));
        assertThat(quote.getStatus()).isEqualTo(DistributorQuote.Status.DECLINED);
        assertThatThrownBy(() -> service.message(owner, "Q-261129-0003", new DistributorQuoteService.MessageInput("Hello?")))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("quote_closed"));
        verify(checkout, never()).placeQuoted(any(), any(), any());
    }
}
