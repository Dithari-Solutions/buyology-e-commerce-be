package com.buyology.ecommerce.distributor.common;

import com.buyology.ecommerce.common.response.ApiResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Answers {@link DistributorException} in the backend's envelope, with the code in {@code data}.
 * Scoped to the distributor controllers; everything else still goes through GlobalExceptionHandler.
 */
@RestControllerAdvice(basePackages = "com.buyology.ecommerce.distributor")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DistributorExceptionHandler {

    @ExceptionHandler(DistributorException.class)
    public ResponseEntity<ApiResponse<Map<String, Object>>> handle(DistributorException ex) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", ex.getCode());
        data.putAll(ex.getDetails());
        return ResponseEntity.status(ex.getStatus())
                .body(new ApiResponse<>(ex.getStatus().value(), ex.getMessage(), data));
    }

    /** Two people (or a webhook and a person) changed the same order, invoice or transfer at once. */
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiResponse<Map<String, Object>>> concurrent(ObjectOptimisticLockingFailureException ex) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", "concurrent_update");
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiResponse<>(409,
                "Someone else changed this at the same moment. Reload and try again.", data));
    }
}
