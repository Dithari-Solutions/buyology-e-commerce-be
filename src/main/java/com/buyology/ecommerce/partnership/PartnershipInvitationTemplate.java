package com.buyology.ecommerce.partnership;

import com.buyology.ecommerce.common.service.LegalFooter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Component
public class PartnershipInvitationTemplate {
    public static final String VERSION = "2026-11-29";
    public static final String SUBJECT = "Your invitation to partner with Dithari";
    public static final int MAX_RECIPIENTS = 50;
    private final String html;

    public PartnershipInvitationTemplate() throws IOException {
        this(LegalFooter.DEFAULT_NAME, "");
    }

    /** The footer names the company from app.legal-name / app.legal-address, as every other email does. */
    @Autowired
    public PartnershipInvitationTemplate(@Value("${app.legal-name:" + LegalFooter.DEFAULT_NAME + "}") String legalName,
                                         @Value("${app.legal-address:}") String legalAddress) throws IOException {
        try (var in = new ClassPathResource("static/partnership-invitation.html").getInputStream()) {
            html = LegalFooter.fill(new String(in.readAllBytes(), StandardCharsets.UTF_8), legalName, legalAddress);
        }
    }
    public record Preview(String version, String subject, String html, int maxRecipients) {}
    public Preview preview() { return new Preview(VERSION, SUBJECT, html, MAX_RECIPIENTS); }
}
