package com.buyology.ecommerce.infrastructure.config;

import com.buyology.ecommerce.common.utils.BoundedDecimals;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.InitBinder;

import java.math.BigDecimal;

/** Holds every BigDecimal bound from a query or form parameter to {@link BoundedDecimals}. */
@ControllerAdvice
public class BoundedDecimalBinding {

    @InitBinder
    public void boundDecimals(WebDataBinder binder) {
        binder.registerCustomEditor(BigDecimal.class, new BoundedDecimals.ParameterEditor());
    }
}
