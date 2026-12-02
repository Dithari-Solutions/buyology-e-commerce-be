package com.buyology.ecommerce.common.utils;

import com.buyology.ecommerce.common.exception.GlobalExceptionHandler;
import com.buyology.ecommerce.infrastructure.config.BoundedDecimalBinding;
import com.buyology.ecommerce.infrastructure.config.ObjectMapperConfig;
import com.buyology.ecommerce.membership.controller.CreditPaybackController;
import com.buyology.ecommerce.order.controller.OrderController;
import com.buyology.ecommerce.payment.dto.InitiatePaymentRequest;
import com.buyology.ecommerce.promo.dto.ValidatePromoCodeRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A number that is cheap to send and ruinous to expand must stop where it enters.
 *
 * <p>The currency service guarded its own arithmetic, and that was taken to cover every caller. It did
 * not: {@code POST /api/promo/validate} never reaches it, and a 10% code on 1e20000000 held a thread for
 * nineteen minutes. These run the real ObjectMapper and the real MVC conversion service, with the bodies
 * of the routes that reached arithmetic first, because a guard nothing is wired to proves nothing.
 */
@SpringBootTest(classes = BoundedDecimalsTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc(addFilters = false)
class BoundedDecimalsTest {

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({PropertyPlaceholderAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class})
    @Import({ObjectMapperConfig.class, BoundedDecimalBinding.class, GlobalExceptionHandler.class, Routes.class})
    static class App {
    }

    /** Binds as the real controllers do. toString is scientific here, so it costs nothing to reach it. */
    @RestController
    static class Routes {
        @PostMapping("/promo")
        String promo(@RequestBody ValidatePromoCodeRequest body) {
            return body.getOrderAmount().toString();
        }

        @PostMapping("/payback")
        String payback(@RequestBody CreditPaybackController.InitiatePaybackRequest body) {
            return body.amount().toString();
        }

        @PostMapping("/pay-with-credit")
        String payWithCredit(@RequestBody OrderController.PayWithCreditRequest body) {
            return body.amount().toString();
        }

        @PostMapping("/payment")
        String payment(@RequestBody InitiatePaymentRequest body) {
            return body.getAmount().toString();
        }

        @GetMapping("/quote")
        String quote(@RequestParam BigDecimal subtotal) {
            return subtotal.toString();
        }

        @GetMapping("/optional")
        String optional(@RequestParam(required = false) BigDecimal total) {
            return String.valueOf(total);
        }

        static class Filter {
            private BigDecimal minPrice;
            public BigDecimal getMinPrice() { return minPrice; }
            public void setMinPrice(BigDecimal minPrice) { this.minPrice = minPrice; }
        }

        @GetMapping("/filter")
        String filter(@ModelAttribute Filter filter) {
            return filter.getMinPrice().toString();
        }
    }

    private static final String[] EXPENSIVE = {"1e500000000", "1E500000000", "1e-500000000", "1e1001", "1e-1001"};

    @Autowired MockMvc mvc;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;

    private void assertRefused(String path, String body) throws Exception {
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void everyBodyThatReachedArithmeticFirstIsRefusedBeforeItCan() throws Exception {
        for (String number : EXPENSIVE) {
            assertRefused("/promo", "{\"code\":\"SAVE\",\"orderAmount\":" + number + "}");
            assertRefused("/payback", "{\"amount\":" + number + "}");
            assertRefused("/pay-with-credit", "{\"amount\":" + number + "}");
            assertRefused("/payment", "{\"amount\":" + number + "}");
        }
    }

    @Test
    void writingTheNumberAsAStringChangesNothing() throws Exception {
        assertRefused("/promo", "{\"code\":\"SAVE\",\"orderAmount\":\"1e500000000\"}");
    }

    @Test
    void everyRequestParameterIsRefusedToo() throws Exception {
        for (String number : EXPENSIVE) {
            mvc.perform(get("/quote").param("subtotal", number)).andExpect(status().isBadRequest());
            mvc.perform(get("/filter").param("minPrice", number)).andExpect(status().isBadRequest());
        }
    }

    /** Web and mobile send String(number), so a summed basket arrives as all of these. */
    @ParameterizedTest
    @ValueSource(strings = {"59.97000000000001", "1.1102230246251565e-16", "2000.00", "0.1", "20000", "1e3",
            "1.7976931348623157e308", "5e-324"})
    void whatARealClientSendsPassesUntouched(String number) throws Exception {
        String expected = new BigDecimal(number).toString();

        mvc.perform(post("/payback").contentType(MediaType.APPLICATION_JSON).content("{\"amount\":" + number + "}"))
                .andExpect(status().isOk())
                .andExpect(content().string(expected));
        mvc.perform(get("/quote").param("subtotal", number))
                .andExpect(status().isOk())
                .andExpect(content().string(expected));
    }

    @Test
    void theValueIsNotRoundedOnTheWayIn() throws Exception {
        assertEquals(new BigDecimal("59.97000000000001"),
                json.readValue("{\"code\":\"X\",\"orderAmount\":59.97000000000001}", ValidatePromoCodeRequest.class)
                        .getOrderAmount());
    }

    @Test
    void aMissingOrEmptyParameterStaysNull() throws Exception {
        mvc.perform(get("/optional")).andExpect(content().string("null"));
        mvc.perform(get("/optional").param("total", "")).andExpect(content().string("null"));
    }

    @Test
    void nullInABodyStaysNull() throws Exception {
        assertNull(json.readValue("{\"amount\":null}", CreditPaybackController.InitiatePaybackRequest.class).amount());
    }

    @Test
    void aNumberParsedByHandMeetsTheSameLimit() {
        assertEquals(new BigDecimal("199.50"), BoundedDecimals.parse("199.50"));
        assertThrows(IllegalArgumentException.class, () -> BoundedDecimals.parse("1e500000000"));
        assertThrows(IllegalArgumentException.class, () -> BoundedDecimals.parse("not a number"));
    }
}
