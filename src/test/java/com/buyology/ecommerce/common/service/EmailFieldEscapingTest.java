package com.buyology.ecommerce.common.service;

import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import com.buyology.ecommerce.common.utils.HtmlSanitizer;
import com.buyology.ecommerce.infrastructure.config.OtpProperties;
import com.buyology.ecommerce.infrastructure.config.TwilioSendGridProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sendgrid.Request;
import com.sendgrid.Response;
import com.sendgrid.SendGrid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Nothing a person typed may reach an email as markup.
 *
 * <p>POST /api/b2b/inquiries needs no login and its fields went into the template untouched, so
 * anyone could send a convincing "session expired" email from the platform's own sender to the admin
 * mailbox. Rather than list the fields, the first test here calls every send method with a payload in
 * every string, so a sender added next year is covered the day it appears.
 */
class EmailFieldEscapingTest {

    /** Breaks out of an attribute and opens a link: the two things an email field must not do. */
    private static final String PAYLOAD =
            "\"><a href=\"https://evil.example/\" onmouseover=\"x\">Your session expired</a>";

    /**
     * Staff's own HTML: campaign and newsletter bodies and the reviewed partnership invitation are
     * HTML on purpose, and only an admin can write them.
     */
    private static final Set<String> CARRY_STAFF_HTML =
            Set.of("sendCustomerCampaignEmail", "sendNewsletterEmail", "sendPartnershipInvitationEmail");

    private final SendGrid sendGrid = mock(SendGrid.class);
    private EmailService service;

    @BeforeEach
    void stubSendGrid() throws Exception {
        TwilioSendGridProperties props = new TwilioSendGridProperties();
        props.setApiKey("SG.test");
        props.setFromEmail("noreply@example.test");
        props.setFromName("Test");
        service = new EmailService(mock(EmailOtpRepository.class), props, new OtpProperties());
        Response accepted = new Response();
        accepted.setStatusCode(202);
        accepted.setBody("");
        when(sendGrid.api(any(Request.class))).thenReturn(accepted);
        ReflectionTestUtils.setField(service, "sendGrid", sendGrid);
    }

    private String sentHtml() throws Exception {
        ArgumentCaptor<Request> request = ArgumentCaptor.forClass(Request.class);
        verify(sendGrid).api(request.capture());
        clearInvocations(sendGrid);
        return new ObjectMapper().readTree(request.getValue().getBody()).at("/content/0/value").asText();
    }

    // ── Every sender ─────────────────────────────────────────────────────────

    static Stream<Method> senders() {
        return Arrays.stream(EmailService.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()))
                .filter(method -> method.getName().startsWith("send"))
                .filter(method -> !CARRY_STAFF_HTML.contains(method.getName()));
    }

    @ParameterizedTest
    @MethodSource("senders")
    void noFieldReachesTheEmailAsMarkup(Method sender) throws Exception {
        sender.invoke(service, argumentsFor(sender));

        String html = sentHtml();
        assertThat(html).as(sender.toString())
                .doesNotContain("href=\"https://evil.example/\"")
                .doesNotContain("onmouseover=\"");
    }

    private static Object[] argumentsFor(Method sender) {
        Parameter[] parameters = sender.getParameters();
        assertThat(parameters[0].isNamePresent()).as("needs -parameters, like the application").isTrue();
        Object[] arguments = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            arguments[i] = i == 0 ? "recipient@example.test" : argumentFor(parameters[i]);
        }
        return arguments;
    }

    private static Object argumentFor(Parameter parameter) {
        Class<?> type = parameter.getType();
        if (type == int.class) return 2;
        if (type == boolean.class) return true;
        if (type == BigDecimal.class) return BigDecimal.ONE;
        if (type == List.class) return lineFor(parameter);
        if (parameter.getName().equals("statusName")) return "READY_FOR_PICKUP";
        // The one value that arrives as HTML: see aDeliveryAddressIsNotEscapedTwice.
        if (parameter.getName().equals("deliveryAddress")) return "Line 1<br/>";
        return PAYLOAD;
    }

    private static List<?> lineFor(Parameter parameter) {
        Class<?> line = (Class<?>) ((ParameterizedType) parameter.getParameterizedType()).getActualTypeArguments()[0];
        if (line == EmailService.CartLine.class) {
            return List.of(new EmailService.CartLine(PAYLOAD, 1, PAYLOAD));
        }
        if (line == EmailService.OrderEmailItem.class) {
            return List.of(new EmailService.OrderEmailItem(PAYLOAD, 1, BigDecimal.ONE, BigDecimal.ONE));
        }
        return List.of(new EmailService.B2bOrderLine(PAYLOAD, PAYLOAD, 1, PAYLOAD, PAYLOAD, PAYLOAD, PAYLOAD, PAYLOAD));
    }

    // ── The public inquiry form ──────────────────────────────────────────────

    @Test
    void anInquiryShowsWhatWasTypedAsText() throws Exception {
        service.sendB2bInquiryNotification("admin@example.test", "<b>Acme</b>", "<i>Sam</i>",
                "a@example.test", "<u>+971</u>", 5, "<a href=\"https://evil.example\">Log in again</a>");

        assertThat(sentHtml())
                .contains("&lt;b&gt;Acme&lt;/b&gt;", "&lt;i&gt;Sam&lt;/i&gt;", "&lt;u&gt;+971&lt;/u&gt;")
                .contains("&lt;a href=&quot;https://evil.example&quot;&gt;Log in again&lt;/a&gt;")
                .doesNotContain("<a href=\"https://evil.example");
    }

    @Test
    void anInquiryWithNoPhoneOrMessageStillReads() throws Exception {
        service.sendB2bInquiryNotification("admin@example.test", "Acme", "Sam", "a@example.test", null, 5, null);

        assertThat(sentHtml()).contains("Acme", "Sam", "—").doesNotContain("{{");
    }

    @Test
    void aQuoteNotificationEscapesTheCompany() throws Exception {
        service.sendB2bQuoteSubmittedNotification("procurement@example.test", "<b>Acme</b>", "Q-1", 3,
                "https://dashboard.example.test/quotes/1?a=1&b=2");

        assertThat(sentHtml())
                .contains("&lt;b&gt;Acme&lt;/b&gt;")
                .contains("href=\"https://dashboard.example.test/quotes/1?a=1&amp;b=2\"");
    }

    // ── Escaped exactly once ─────────────────────────────────────────────────

    @Test
    void anOrdinaryNameIsEscapedOnceNotTwice() throws Exception {
        service.sendB2bInquiryNotification("admin@example.test", "Tom & Jerry's", "Sam", "a@example.test", null, 5, null);

        assertThat(sentHtml()).contains("Tom &amp; Jerry&#39;s").doesNotContain("&amp;amp;").doesNotContain("&amp;#39;");

        service.sendSupportReceivedEmail("customer@example.test", "O'Brien", "T-1", "Can't sign in");
        assertThat(sentHtml()).contains("O&#39;Brien", "Can&#39;t sign in").doesNotContain("&amp;#39;");
    }

    @Test
    void aDeliveryAddressIsNotEscapedTwice() throws Exception {
        // Built as HTML by OrderService, which escapes each line and joins them with <br/>.
        service.sendOrderConfirmationEmail("customer@example.test", "Sam", "BUY-1", "2026-11-06",
                List.of(new EmailService.OrderEmailItem("Laptop", 1, BigDecimal.TEN, BigDecimal.TEN)), "AED",
                BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.TEN,
                "Villa &lt;3<br/>Dubai<br/>", "Tomorrow", 1, "https://example.test/o/1", false);

        assertThat(sentHtml()).contains("Villa &lt;3<br/>Dubai<br/>").doesNotContain("&lt;br").doesNotContain("&amp;lt;");
    }

    @Test
    void anAmountStillReadsAsAnAmount() throws Exception {
        service.sendRepairPriceEmail("customer@example.test", "Sam", "R-1", "Phone", "AED",
                new BigDecimal("150.5"), "2 days", null);

        assertThat(sentHtml()).contains("AED 150.50");
    }

    // ── Staff HTML stays HTML ────────────────────────────────────────────────

    @Test
    void aCampaignBodyStaysTheAdminsHtml() throws Exception {
        service.sendCustomerCampaignEmail("customer@example.test", "Sale", "<p><b>Sale</b> starts now</p>",
                "https://example.test/u");

        assertThat(sentHtml()).contains("<p><b>Sale</b> starts now</p>");
    }

    // ── Decoded text from the sanitizer ──────────────────────────────────────

    /**
     * stripHtml decodes, so a product name submitted as &amp;lt;img...&amp;gt; is stored as a live
     * tag. It stays plain text in the database, and the email is where it has to be made safe.
     */
    @Test
    void textTheSanitizerDecodedIsEscapedWhereItIsRendered() throws Exception {
        String stored = HtmlSanitizer.stripHtml("&lt;img src=x onerror=alert(1)&gt;");
        assertThat(stored).isEqualTo("<img src=x onerror=alert(1)>");

        service.sendSupplierProductUnderReviewEmail("supplier@example.test", "Sam", stored, "SKU-1");

        assertThat(sentHtml()).contains("&lt;img src=x onerror=alert(1)&gt;").doesNotContain("<img src=x");
    }
}
