package com.buyology.ecommerce.distributor.common;

import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.infrastructure.config.OtpProperties;
import com.buyology.ecommerce.infrastructure.config.TwilioSendGridProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sendgrid.Request;
import com.sendgrid.Response;
import com.sendgrid.SendGrid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Distributor emails are plain text made into Dithari-branded HTML, with every value escaped. */
class DistributorEmailTest {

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
        return new ObjectMapper().readTree(request.getValue().getBody()).at("/content/0/value").asText();
    }

    @Test
    void paragraphsLinesAndTheButtonAreRenderedAndValuesEscaped() throws Exception {
        service.sendDistributorEmail("owner@example.test", "Action needed", "Transfer not confirmed",
                "We could not confirm BT-1: <b>wrong</b> amount\n\nLine one\nLine two", "Open payments",
                "https://distributor.dithari.com/payments?a=1&b=2");

        assertThat(sentHtml())
                .contains("<p>We could not confirm BT-1: &lt;b&gt;wrong&lt;/b&gt; amount</p>")
                .contains("<p>Line one<br/>Line two</p>")
                .contains("href=\"https://distributor.dithari.com/payments?a=1&amp;b=2\"")
                .contains(">Open payments</a>")
                .contains("Transfer not confirmed")
                .doesNotContain("<b>wrong</b>");
    }

    @Test
    void onlyAnHttpAddressBecomesAButton() throws Exception {
        service.sendDistributorEmail("owner@example.test", "S", "H", "Text", "Open", "javascript:alert(1)");

        assertThat(sentHtml()).doesNotContain("javascript:").doesNotContain(">Open</a>");
    }
}
