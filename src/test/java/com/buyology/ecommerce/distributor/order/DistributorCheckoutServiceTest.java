package com.buyology.ecommerce.distributor.order;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver.CompanyContext;
import com.buyology.ecommerce.distributor.config.StripeProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutLineInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipToInput;
import com.buyology.ecommerce.distributor.order.domain.DeliveryOption;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderEventRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderUnitRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorCheckoutService;
import com.buyology.ecommerce.distributor.order.service.DistributorErpSyncService;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderViews;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.PricedCart;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.PricedLine;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.Totals;
import com.buyology.ecommerce.distributor.order.service.DistributorStockLock;
import com.buyology.ecommerce.distributor.warehouse.DistributorWarehouse;
import com.buyology.ecommerce.distributor.warehouse.DistributorWarehouseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Placing an order: approval threshold, payment method rules, the first problem refuses, status by method. */
class DistributorCheckoutServiceTest {

    private final CompanyContextResolver contexts = mock(CompanyContextResolver.class);
    private final DistributorWarehouseRepository warehouses = mock(DistributorWarehouseRepository.class);
    private final DistributorPricingService pricing = mock(DistributorPricingService.class);
    private final DistributorStockLock lock = mock(DistributorStockLock.class);
    private final DistributorInvoiceService invoiceService = mock(DistributorInvoiceService.class);
    private final DocumentNumbers numbers = mock(DocumentNumbers.class);
    private final DistributorOrderRepository orders = mock(DistributorOrderRepository.class);
    private final DistributorErpSyncService erpSync = mock(DistributorErpSyncService.class);
    private final StripeProperties stripe = new StripeProperties();
    private final DistributorCheckoutService service = new DistributorCheckoutService(contexts, warehouses, pricing, lock,
            invoiceService, numbers, orders, mock(DistributorOrderLineRepository.class), mock(DistributorOrderUnitRepository.class),
            mock(DistributorOrderEventRepository.class), mock(DistributorOrderViews.class), stripe, mock(DistributorMailer.class),
            mock(DistributorAudit.class), erpSync, new ObjectMapper(),
            mock(com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.class),
            mock(com.buyology.ecommerce.distributor.notification.DistributorNotifier.class));

    private final DistributorCompany company = new DistributorCompany();
    private final DistributorWarehouse warehouse = new DistributorWarehouse();

    @BeforeEach
    void setUp() {
        company.setId(UUID.randomUUID());
        company.setName("Acme Distribution");
        company.setPaymentTermDays(30);
        company.setCreditLimit(new BigDecimal("50000"));
        when(contexts.of(company.getId())).thenReturn(new CompanyContext(company, null, null));
        warehouse.setId(UUID.randomUUID());
        warehouse.setName("Main");
        warehouse.setCode("MAIN");
        when(warehouses.findByIdAndCompanyIdAndDeletedAtIsNull(warehouse.getId(), company.getId())).thenReturn(Optional.of(warehouse));
        when(numbers.next(DocumentNumbers.ORDER)).thenReturn("DO-261129-0001");
        when(orders.save(any())).thenAnswer(call -> {
            DistributorOrder order = call.getArgument(0);
            if (order.getId() == null) order.setId(UUID.randomUUID());
            return order;
        });
        priceAt("6000.00");
    }

    private void priceAt(String total) {
        BigDecimal amount = new BigDecimal(total);
        PricedLine line = new PricedLine(DistributorOrderLine.Kind.PRODUCT, UUID.randomUUID(), "LAPTOP-1", "Laptop", null, null,
                null, 1, 1, amount, amount, amount, null);
        when(pricing.price(any(), any(), any(), any())).thenReturn(new PricedCart(List.of(line),
                List.of(new DistributorPricingService.UnitLine("LAPTOP-1", "Laptop", 1, amount)),
                new Totals(amount, BigDecimal.ZERO, new BigDecimal("5"), BigDecimal.ZERO, amount), "USD", List.of()));
    }

    private CheckoutInput input(String method) {
        return new CheckoutInput(List.of(new CheckoutLineInput("product", UUID.randomUUID(), 1, null)), "standard", "PO-1", null,
                "DAP", new ShipToInput(warehouse.getId()), null, false, method);
    }

    private DistributorPrincipal member(Role role, String limit) {
        return new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), company.getId(), role, "Sara",
                limit == null ? null : new BigDecimal(limit));
    }

    @Test
    void aBuyerAboveTheirLimitMustAskForApproval() {
        assertThatThrownBy(() -> service.placeOrder(member(Role.BUYER, "5000"), input("bank_transfer")))
                .isInstanceOfSatisfying(DistributorException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("approval_required");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getDetails()).containsKeys("approvalLimit", "total");
                });
        verify(orders, never()).save(any());
    }

    @Test
    void theOwnerAndABuyerWithinTheLimitPlaceDirectly() {
        service.placeOrder(member(Role.OWNER, null), input("bank_transfer"));
        priceAt("4999.99");
        service.placeOrder(member(Role.BUYER, "5000"), input("bank_transfer"));
        verify(lock, org.mockito.Mockito.times(2)).acquire();
    }

    @Test
    void aBankTransferOrderWaitsForItsMoneyAndAnAccountOrderIsPlaced() {
        ArgumentCaptor<DistributorOrder> saved = ArgumentCaptor.forClass(DistributorOrder.class);
        service.placeOrder(member(Role.OWNER, null), input("bank_transfer"));
        verify(orders).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(DistributorOrderStatus.AWAITING_PAYMENT);
        assertThat(saved.getValue().getCustomerCompanyName()).as("from the company record").isEqualTo("Acme Distribution");
        assertThat(saved.getValue().getShipToCode()).isEqualTo("MAIN");
        verify(erpSync, never()).syncAfterCommit(any());

        when(invoiceService.accountBlock(any(), any(), any())).thenReturn(null);
        service.placeOrder(member(Role.OWNER, null), input("account"));
        verify(orders, org.mockito.Mockito.times(2)).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(DistributorOrderStatus.PLACED);
        verify(erpSync).syncAfterCommit(any());
    }

    @Test
    void cardNeedsStripeAndAccountNeedsCredit() {
        assertThatThrownBy(() -> service.placeOrder(member(Role.OWNER, null), input("card")))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("card_payments_disabled"));
        when(invoiceService.accountBlock(any(), any(), any())).thenReturn("account_limit");
        assertThatThrownBy(() -> service.placeOrder(member(Role.OWNER, null), input("account")))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("account_limit"));
    }

    @Test
    void theFirstPricingProblemRefusesTheOrder() {
        when(pricing.price(any(), any(), any(), any())).thenReturn(new PricedCart(List.of(), List.of(),
                new Totals(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO), "USD",
                List.of(new DistributorPricingService.Problem(HttpStatus.CONFLICT, "insufficient_stock", "Not enough",
                        Map.of("sku", "LAPTOP-1")))));
        assertThatThrownBy(() -> service.placeOrder(member(Role.OWNER, null), input("bank_transfer")))
                .isInstanceOfSatisfying(DistributorException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("insufficient_stock");
                    assertThat(e.getDetails()).containsEntry("sku", "LAPTOP-1");
                });
    }

    @Test
    void checkoutFieldsAreValidatedLikeTheDashboard() {
        UUID item = UUID.randomUUID();
        assertCode(new CheckoutInput(List.of(), "standard", "PO", null, "DAP", null, null, null, "card"), "no_items");
        assertCode(new CheckoutInput(List.of(new CheckoutLineInput("product", item, 1, null)), "standard", " ", null, "DAP",
                new ShipToInput(warehouse.getId()), null, null, "card"), "po_required");
        assertCode(new CheckoutInput(List.of(new CheckoutLineInput("product", item, 1, null)), "standard", "PO", null, "DAP",
                null, null, null, "card"), "ship_to_required");
        assertCode(new CheckoutInput(List.of(new CheckoutLineInput("product", item, 1, null)), "standard", "PO", null, "DAP",
                new ShipToInput(UUID.randomUUID()), null, null, "card"), "warehouse_invalid");
        assertCode(new CheckoutInput(List.of(new CheckoutLineInput("product", item, 1, null)), "standard", "PO", null, "CIF",
                new ShipToInput(warehouse.getId()), null, null, "card"), "order_invalid");
        assertCode(new CheckoutInput(List.of(new CheckoutLineInput("product", item, 1, null)), "pickup", "PO", null, "EXW",
                null, "2020-01-01", null, "card"), "requested_date_too_soon");
        // Collection needs no warehouse.
        DistributorCheckoutService.Validated pickup = service.validate(company.getId(), new CheckoutInput(
                List.of(new CheckoutLineInput("product", item, 1, null)), "pickup", "PO", null, "EXW", null, null, null,
                "bank_transfer"), false, true);
        assertThat(pickup.delivery()).isEqualTo(DeliveryOption.PICKUP);
        assertThat(pickup.warehouse()).isNull();
    }

    private void assertCode(CheckoutInput input, String code) {
        assertThatThrownBy(() -> service.validate(company.getId(), input, false, true))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }
}
