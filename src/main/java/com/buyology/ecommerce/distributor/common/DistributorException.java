package com.buyology.ecommerce.distributor.common;

import org.springframework.http.HttpStatus;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A refusal with a machine-readable code, answered as
 * {@code {statusCode, message, data: {code, ...details}}} by {@link DistributorExceptionHandler}.
 *
 * <p>The codes are the distributor dashboard's {@code errors.*} keys where one exists, so its api mode can
 * show the same translated message its mock mode does.
 */
public class DistributorException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> details = new LinkedHashMap<>();

    public DistributorException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    /** Adds a detail to the response's {@code data}. A null value is left out. */
    public DistributorException with(String key, Object value) {
        if (value != null) details.put(key, value);
        return this;
    }

    public HttpStatus getStatus() { return status; }
    public String getCode() { return code; }
    public Map<String, Object> getDetails() { return Collections.unmodifiableMap(details); }

    public static DistributorException notFound() {
        return new DistributorException(HttpStatus.NOT_FOUND, "not_found", "Not found");
    }

    public static DistributorException notFound(String code, String message) {
        return new DistributorException(HttpStatus.NOT_FOUND, code, message);
    }

    public static DistributorException forbidden() {
        return new DistributorException(HttpStatus.FORBIDDEN, "forbidden",
                "You do not have permission to perform this action");
    }

    public static DistributorException badRequest(String code, String message) {
        return new DistributorException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static DistributorException conflict(String code, String message) {
        return new DistributorException(HttpStatus.CONFLICT, code, message);
    }

    /** A field that failed validation, as {@code invalid_input} with the field named. */
    public static DistributorException invalid(String field, String message) {
        return badRequest("invalid_input", message).with("field", field);
    }
}
