package com.buyology.ecommerce.common.service;

import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import com.buyology.ecommerce.infrastructure.config.OtpProperties;
import com.buyology.ecommerce.infrastructure.config.TwilioSendGridProperties;
import com.buyology.ecommerce.partnership.PartnershipInvitationTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sendgrid.Request;
import com.sendgrid.Response;
import com.sendgrid.SendGrid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Email footers name the company from app.legal-name / app.legal-address. Unset, they read exactly as
 * before ("Dithari · United Arab Emirates"); set, every footer carries the legal name and address.
 */
class EmailFooterLegalNameTest {

    private static final String NAME = "Dithari Trading FZ-LLC";
    private static final String ADDRESS = "Office 1203, Example Tower, Dubai, United Arab Emirates";

    private final SendGrid sendGrid = mock(SendGrid.class);
    private EmailService service;

    @BeforeEach
    void setUp() throws Exception {
        TwilioSendGridProperties props = new TwilioSendGridProperties();
        props.setApiKey("SG.test");
        props.setFromEmail("noreply@example.test");
        props.setFromName("Dithari");
        service = new EmailService(mock(EmailOtpRepository.class), props, new OtpProperties());
        Response accepted = new Response();
        accepted.setStatusCode(202);
        accepted.setBody("");
        when(sendGrid.api(any(Request.class))).thenReturn(accepted);
        ReflectionTestUtils.setField(service, "sendGrid", sendGrid);
    }

    private void configure(String name, String address) {
        ReflectionTestUtils.setField(service, "legalName", name);
        ReflectionTestUtils.setField(service, "legalAddress", address);
    }

    private String sentHtml() throws Exception {
        ArgumentCaptor<Request> request = ArgumentCaptor.forClass(Request.class);
        verify(sendGrid).api(request.capture());
        clearInvocations(sendGrid);
        return new ObjectMapper().readTree(request.getValue().getBody()).at("/content/0/value").asText();
    }

    private String template(String file) throws Exception {
        Method load = EmailService.class.getDeclaredMethod("loadTemplate", String.class);
        load.setAccessible(true);
        return (String) load.invoke(service, "static/" + file);
    }

    @Test
    void unsetTheFootersReadAsBefore() throws Exception {
        service.sendAccountDeletionRequestedEmail("a@example.test", "Sam");
        assertThat(sentHtml()).contains("Dithari · United Arab Emirates · ");

        assertThat(template("repair-request-received.html")).contains("Dithari · United Arab Emirates");
        assertThat(template("order-confirmation.html")).contains("Dithari &middot; United Arab Emirates");
        assertThat(template("refund-approved.html")).contains("© Dithari. All rights reserved.<br />United Arab Emirates");
    }

    @Test
    void blankSettingsAreTheDefaultsBecauseComposePassesUnsetVariablesAsEmpty() throws Exception {
        configure("  ", "");

        service.sendAccountDeletionRequestedEmail("a@example.test", "Sam");

        assertThat(sentHtml()).contains("Dithari · United Arab Emirates · ");
    }

    @Test
    void theConfiguredNameAndAddressReachEveryKindOfFooter() throws Exception {
        configure(NAME, ADDRESS);

        service.sendAccountDeletionRequestedEmail("a@example.test", "Sam");
        assertThat(sentHtml()).contains(NAME + " · " + ADDRESS);

        assertThat(template("sell-offer.html")).contains(NAME + " · " + ADDRESS);
        assertThat(template("order-status-update.html")).contains(NAME + " &middot; " + ADDRESS);
        assertThat(template("promo-code.html")).contains("© " + NAME + ". All rights reserved.<br />" + ADDRESS);
        assertThat(template("newsletter-email.html")).contains(NAME + " &middot; " + ADDRESS);
        assertThat(template("abandoned-cart.html")).contains(NAME + " &middot; " + ADDRESS);
    }

    @Test
    void theSettingsAreTextNotMarkup() throws Exception {
        configure("A & B <Trading>", "Line one\n  line \"two\"");

        service.sendAccountDeletionRequestedEmail("a@example.test", "Sam");

        assertThat(sentHtml())
                .contains("A &amp; B &lt;Trading&gt; · Line one line &quot;two&quot;")
                .doesNotContain("<Trading>");
    }

    @Test
    void noTemplateIsSentWithAnUnfilledCompanyLine() throws Exception {
        configure(NAME, ADDRESS);
        var templates = new PathMatchingResourcePatternResolver().getResources("classpath:static/*.html");
        assertThat(templates).isNotEmpty();
        for (var resource : templates) {
            String html = template(resource.getFilename());
            assertThat(html).as(resource.getFilename()).doesNotContain("{{LEGAL_NAME}}").doesNotContain("{{LEGAL_ADDRESS}}");
        }
    }

    @Test
    void theB2bSellerIsTheLegalCompany() throws Exception {
        service.sendB2bQuoteReadyEmail("buyer@example.test", "Sam", "Q-1001", "AED", "1,000.00", List.of(),
                null, null, "Buyer LLC", null, "buyer@example.test", null, null);
        assertThat(sentHtml()).contains("Seller</p>").contains("Dithari<br/>United Arab Emirates<br/>");

        configure("A & B Trading", ADDRESS);
        service.sendB2bQuoteReadyEmail("buyer@example.test", "Sam", "Q-1001", "AED", "1,000.00", List.of(),
                null, null, "Buyer LLC", null, "buyer@example.test", null, null);
        assertThat(sentHtml()).contains("A &amp; B Trading<br/>" + ADDRESS + "<br/>");
    }

    @Test
    void thePartnershipInvitationPreviewIsFilledTheSameWay() throws Exception {
        String unset = new PartnershipInvitationTemplate().preview().html();
        assertThat(unset).contains("Dithari · United Arab Emirates").doesNotContain("{{LEGAL_");

        String set = new PartnershipInvitationTemplate(NAME, ADDRESS).preview().html();
        assertThat(set).contains(NAME + " · " + ADDRESS);
    }
}
