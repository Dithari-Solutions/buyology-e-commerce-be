package com.buyology.ecommerce.review.service;

import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.review.domain.ProductReview;
import com.buyology.ecommerce.review.domain.enums.ModerationStatus;
import com.buyology.ecommerce.review.dto.PostDeliveryRatingRequest;
import com.buyology.ecommerce.review.repository.CourierRatingRepository;
import com.buyology.ecommerce.review.repository.ProductReviewRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Pins the product reviews that ride along with a post-delivery courier rating.
 *
 * <p>These reviews are stamped "verified purchase", and nothing checked that the product was on the
 * order: one delivered courier order let a customer file a verified review for anything in the
 * catalogue, and the body reached the moderation queue with its markup. The content filter is the one
 * thing it does not share with other reviews: see {@link CourierRatingService}. Everything here waits
 * for a person anyway, and a refusal would take the courier's stars down with it.
 */
class CourierRatingProductReviewTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final UUID ordered = UUID.randomUUID();

    private final CourierRatingRepository ratings = mock(CourierRatingRepository.class);
    private final ProductReviewRepository reviews = mock(ProductReviewRepository.class);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final UserRepository users = mock(UserRepository.class);

    private final CourierRatingService service = new CourierRatingService(
            ratings, reviews, orders, products, users);

    @BeforeEach
    void setUp() {
        Order order = new Order();
        order.setStatus(OrderStatus.DELIVERED);
        order.setCourierUserId(UUID.randomUUID());
        OrderItem item = new OrderItem();
        item.setProductId(ordered);
        order.getItems().add(item);

        Users user = new Users();
        user.setId(userId);
        when(orders.findByIdAndUserId(orderId, userId)).thenReturn(Optional.of(order));
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(products.findById(any())).thenAnswer(call -> {
            Product product = new Product();
            product.setId(call.getArgument(0));
            return Optional.of(product);
        });
    }

    private PostDeliveryRatingRequest rating(UUID productId, String body) {
        PostDeliveryRatingRequest.ProductRatingEntry entry = new PostDeliveryRatingRequest.ProductRatingEntry();
        entry.setProductId(productId);
        entry.setStars((short) 5);
        entry.setBody(body);
        PostDeliveryRatingRequest request = new PostDeliveryRatingRequest();
        request.setCourierStars(5);
        request.setProductRatings(List.of(entry));
        return request;
    }

    private ProductReview savedReview() {
        ArgumentCaptor<ProductReview> saved = ArgumentCaptor.forClass(ProductReview.class);
        verify(reviews).save(saved.capture());
        return saved.getValue();
    }

    private void assertNothingSaved() {
        verify(reviews, never()).save(any());
        verify(ratings, never()).save(any());
    }

    @Test
    void aProductThatWasNotOnTheOrderCannotBeReviewed() {
        // The finding: a "verified purchase" review for something this customer never bought.
        UUID somethingElse = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class,
                () -> service.submitPostDeliveryRating(orderId, userId, rating(somethingElse, "Great")));

        assertNothingSaved();
    }

    @Test
    void oneForeignProductRefusesTheWholeRatingBeforeAnythingIsWritten() {
        PostDeliveryRatingRequest request = rating(ordered, "Good");
        PostDeliveryRatingRequest.ProductRatingEntry foreign = new PostDeliveryRatingRequest.ProductRatingEntry();
        foreign.setProductId(UUID.randomUUID());
        foreign.setStars((short) 1);
        request.setProductRatings(List.of(request.getProductRatings().get(0), foreign));

        assertThrows(IllegalArgumentException.class,
                () -> service.submitPostDeliveryRating(orderId, userId, request));

        assertNothingSaved();
    }

    @Test
    void aProductThatWasOnTheOrderIsReviewedAsAVerifiedPurchaseAwaitingModeration() {
        service.submitPostDeliveryRating(orderId, userId, rating(ordered, "Works well"));

        ProductReview review = savedReview();
        assertEquals("Works well", review.getBody());
        assertTrue(review.getIsVerifiedPurchase());
        assertEquals(ModerationStatus.PENDING, review.getStatus());
    }

    @Test
    void markupInTheBodyIsStripped() {
        service.submitPostDeliveryRating(orderId, userId, rating(ordered, "<b>Works</b> well"));

        assertEquals("Works well", savedReview().getBody());
    }

    @Test
    void textTheContentFilterWouldRefuseWaitsForAPersonAndKeepsTheStars() {
        service.submitPostDeliveryRating(orderId, userId, rating(ordered, "<script>alert(1)</script>"));

        verify(ratings).save(any());
        ProductReview review = savedReview();
        assertEquals(ModerationStatus.PENDING, review.getStatus());
        assertFalse(review.getBody().contains("<script"), review.getBody());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "I got it on time, thank you",   // the Azerbaijani list holds a bare "got" and "am"
            "I am very happy with this laptop",
            "Good phone -- fast delivery",   // a double hyphen reads as a SQL comment
            "\u062e\u062f\u0645\u0629 \u0627\u0644\u0632\u0628\u0627\u0626\u0646 \u0645\u0645\u062a\u0627\u0632\u0629" // "customer service is excellent": the Arabic list has no word boundaries
    })
    void everydayReviewTextCannotCostTheCourierItsStars(String body) {
        service.submitPostDeliveryRating(orderId, userId, rating(ordered, body));

        verify(ratings).save(any());
        assertEquals(body, savedReview().getBody());
    }

    @Test
    void aRatingWithStarsAndNoTextStillWorks() {
        service.submitPostDeliveryRating(orderId, userId, rating(ordered, null));

        assertNull(savedReview().getBody());
    }

    @Test
    void aCourierRatingWithNoProductsIsUntouched() {
        PostDeliveryRatingRequest request = new PostDeliveryRatingRequest();
        request.setCourierStars(4);

        service.submitPostDeliveryRating(orderId, userId, request);

        verify(ratings).save(any());
        verify(reviews, never()).save(any());
    }
}
