package com.buyology.ecommerce.common.exception;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.exception.FileValidationException;
import com.buyology.ecommerce.order.exception.OrderNotFoundException;
import com.buyology.ecommerce.product.domain.ProductNotFoundException;
import com.buyology.ecommerce.story.domain.StoryNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.stream.Collectors;
import java.util.Objects;

@RestControllerAdvice(basePackages = "com.buyology.ecommerce")
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // ── Domain-specific not-found exceptions ─────────────────────────────────

    @ExceptionHandler(StoryNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleStoryNotFound(StoryNotFoundException ex) {
        return ApiResponse.failure(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(ProductNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleProductNotFound(ProductNotFoundException ex) {
        return ApiResponse.failure(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(OrderNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleOrderNotFound(OrderNotFoundException ex) {
        return ApiResponse.failure(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    // ── Validation & bad-input ────────────────────────────────────────────────

    @ExceptionHandler(FileValidationException.class)
    public ResponseEntity<ApiResponse<Void>> handleFileValidation(FileValidationException ex) {
        return ApiResponse.failure(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        return ApiResponse.failure(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return ApiResponse.failure(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody(HttpMessageNotReadableException ex) {
        return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Malformed or unreadable request body");
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParam(MissingServletRequestParameterException ex) {
        return ApiResponse.failure(HttpStatus.BAD_REQUEST,
                "Required parameter '" + ex.getParameterName() + "' is missing");
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingHeader(MissingRequestHeaderException ex) {
        return ApiResponse.failure(HttpStatus.BAD_REQUEST,
                "Required header '" + ex.getHeaderName() + "' is missing");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String message = "Invalid value '" + ex.getValue() + "' for parameter '" + ex.getName() + "'";
        return ApiResponse.failure(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        return ApiResponse.failure(HttpStatusCode.valueOf(413), "Upload size exceeds the maximum allowed limit");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrity(DataIntegrityViolationException ex) {
        // Log the most-specific cause — it carries the actual constraint name (e.g.
        // "...violates unique constraint \"payment_transactions_intention_id_key\""),
        // which the generic top-level message hides. Don't leak it to the client.
        Throwable root = ex.getMostSpecificCause();
        log.warn("Data integrity violation: {}", root != null ? root.getMessage() : ex.getMessage());
        return ApiResponse.failure(HttpStatus.CONFLICT, "A record with the same unique value already exists");
    }

    // ── Server-side errors ────────────────────────────────────────────────────

    /**
     * A refused sale, because the units are not there.
     *
     * <p>409 like any other conflict, but with wording written for a shopper — see
     * {@link com.buyology.ecommerce.product.domain.InsufficientStockException}. The identifiers go to
     * the log rather than into the response, which is the opposite of what the older stock refusals
     * did. Logged at INFO, not ERROR: two people wanting the last unit is the system working.
     */
    @ExceptionHandler(com.buyology.ecommerce.product.domain.InsufficientStockException.class)
    public ResponseEntity<ApiResponse<Void>> handleInsufficientStock(
            com.buyology.ecommerce.product.domain.InsufficientStockException ex) {
        log.info("[STOCK] Refused a sale for units that are not there: {}", ex.describeForLog());
        return ApiResponse.failure(HttpStatus.CONFLICT, ex.getMessage());
    }

    /**
     * A basket that got dearer while the customer was looking at it.
     *
     * <p>409 with wording written for a shopper, and INFO not ERROR: a sale ending between the cart
     * being rendered and Pay being pressed is the feature working, not a fault. The amounts go to the
     * log; the customer is sent back to a basket that re-prices itself on read and will show them the
     * new figures. A basket that got CHEAPER never arrives here — it is charged at the lower price.
     */
    @ExceptionHandler(com.buyology.ecommerce.cart.domain.CartPriceChangedException.class)
    public ResponseEntity<ApiResponse<Void>> handleCartPriceChanged(
            com.buyology.ecommerce.cart.domain.CartPriceChangedException ex) {
        log.info("[PRICE] Refused a checkout that would have charged more than the basket showed: {}",
                ex.describeForLog());
        return ApiResponse.failure(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalState(IllegalStateException ex) {
        log.error("Illegal state: {}", ex.getMessage(), ex);
        return ApiResponse.failure(HttpStatus.CONFLICT, ex.getMessage());
    }

    // ── Authentication / authorization ────────────────────────────────────────

    @ExceptionHandler(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnauthenticated(
            org.springframework.security.authentication.AuthenticationCredentialsNotFoundException ex) {
        return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Authentication required");
    }

    @ExceptionHandler({
            org.springframework.security.access.AccessDeniedException.class,
            org.springframework.security.authorization.AuthorizationDeniedException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(RuntimeException ex) {
        return ApiResponse.failure(HttpStatus.FORBIDDEN, "You do not have permission to perform this action");
    }

    // ── External payment gateway ──────────────────────────────────────────────

    @ExceptionHandler(com.buyology.ecommerce.payment.exception.PaymentGatewayException.class)
    public ResponseEntity<ApiResponse<Void>> handlePaymentGateway(
            com.buyology.ecommerce.payment.exception.PaymentGatewayException ex) {
        // A payment-specific message instead of the opaque 500, but not the gateway's own text: that
        // is for the log, under a reference the shopper can quote. Staff keep it, because the
        // dashboard is where a wrong id gets told apart from a credentials problem.
        String reference = ErrorReference.next();
        log.error("Payment gateway error [ref {}]: {}", reference, ex.getMessage());
        String message = com.buyology.ecommerce.common.utils.SecurityUtils.isAdmin()
                ? ex.getMessage() + " (reference " + reference + ")"
                : "The payment could not be completed. Please try again, and quote reference "
                        + reference + " if it keeps happening.";
        return ApiResponse.failure(HttpStatus.BAD_GATEWAY, message);
    }

    // ── Missing resource (404) ────────────────────────────────────────────────
    // e.g. "Wallet not found" for a non-B2B user, or a missing record — return a clear
    // 404 with the message instead of an opaque 500. (Clients already treat 404 as "none".)
    @ExceptionHandler(java.util.NoSuchElementException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoSuchElement(java.util.NoSuchElementException ex) {
        log.warn("Resource not found: {}", ex.getMessage());
        return ApiResponse.failure(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    // Preserve intentional HTTP errors (including public product-slug 404s) instead
    // of routing them through the generic 500 handler and confusing crawlers.
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> handleResponseStatus(
            org.springframework.web.server.ResponseStatusException ex) {
        String message = ex.getStatusCode().is5xxServerError()
                ? "An unexpected error occurred"
                : Objects.toString(ex.getReason(), "The request could not be completed");
        return ResponseEntity.status(ex.getStatusCode()).headers(ex.getHeaders())
                .body(new ApiResponse<>(ex.getStatusCode().value(), message, null));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGeneral(Exception ex) {
        log.error("Unexpected error: {}", ex.getMessage(), ex);
        return ApiResponse.failure(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred");
    }
}
