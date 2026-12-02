package com.buyology.ecommerce.customeremail.controller;

import com.buyology.ecommerce.customeremail.service.CustomerEmailService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The unsubscribe link carried by every customer email.
 *
 * <p>Unauthenticated by necessity — it is clicked from an inbox, where nobody is signed in — and it
 * returns a page rather than JSON for the same reason. It mirrors the newsletter's unsubscribe
 * endpoint, including its known weakness: a link in an email can be prefetched by a scanner, which
 * would opt someone out without them clicking. That is a real flaw and it is inherited knowingly;
 * fixing it properly means a confirmation step on the page, which is worth doing but is not this
 * change.
 */
@RestController
@Tag(name = "Email opt-out")
public class EmailOptOutController {

    private final CustomerEmailService service;

    /** The storefront "Back to Dithari" links to (app.web-base-url). */
    @Value("${app.web-base-url:https://buyology.online}")
    private String webBaseUrl = "https://buyology.online";

    public EmailOptOutController(CustomerEmailService service) {
        this.service = service;
    }

    @GetMapping(value = "/api/email/opt-out", produces = MediaType.TEXT_HTML_VALUE)
    @Operation(summary = "Stop sending marketing email to this customer")
    public ResponseEntity<String> optOut(@RequestParam("token") String token) {
        boolean ok;
        try {
            ok = service.optOut(UUID.fromString(token));
        } catch (IllegalArgumentException badUuid) {
            ok = false;
        }
        String message = ok
                ? "You have been unsubscribed. You will not receive marketing email from Dithari again."
                : "That unsubscribe link is not valid. Please contact support if you keep receiving email.";
        return ResponseEntity.ok("""
                <!doctype html><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Dithari</title>
                <body style="margin:0;background:#fbf1dd">
                <div style="font-family:system-ui,sans-serif;max-width:34rem;margin:4rem auto;padding:0 1.5rem;
                            line-height:1.6;color:#052e22">
                  <h1 style="font-size:1.35rem;margin:0 0 .75rem;color:#084734">Dithari</h1>
                  <p>""" + message + """
                  </p>
                  <p style="margin-top:1.5rem">
                    <a href="{{STORE_URL}}" style="color:#084734">Back to Dithari</a>
                  </p>
                </div>
                </body>
                """.replace("{{STORE_URL}}", storeLink()));
    }

    /** The configured store address; anything but an http(s) URL falls back to the default. */
    private String storeLink() {
        String base = webBaseUrl == null ? "" : webBaseUrl.trim();
        return base.matches("https?://[A-Za-z0-9.-]+(:\\d+)?/?") ? base : "https://buyology.online";
    }
}
