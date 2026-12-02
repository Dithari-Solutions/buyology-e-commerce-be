package com.buyology.ecommerce.distributor.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Stripe card payments for distributors ({@code stripe.*}). Server-side PaymentIntents over Stripe's REST
 * API with the secret key; no SDK, because the Maven build runs offline.
 *
 * <p>Off unless {@code STRIPE_ENABLED=true}, and even then only usable with both the secret key and the
 * webhook signing secret: a payment the webhook cannot verify would never be recorded, so the pair is
 * all or nothing.
 */
@Component
@ConfigurationProperties(prefix = "stripe")
public class StripeProperties {

    private static final Logger log = LoggerFactory.getLogger(StripeProperties.class);

    private boolean enabled = false;
    /** sk_live_… / sk_test_… (or a restricted rk_ key). Secret. */
    private String secretKey = "";
    /** pk_live_… / pk_test_…, handed to the dashboard for Stripe.js. Not secret. */
    private String publishableKey = "";
    /** whsec_… of the webhook endpoint. Secret. */
    private String webhookSecret = "";
    /** How old a signed delivery may be, in seconds (Stripe's own default is 300). */
    private long webhookToleranceSeconds = 300;
    private String apiBase = "https://api.stripe.com";
    private long timeoutMs = 15000;

    @PostConstruct
    void reportMisconfiguration() {
        if (enabled && !isUsable()) {
            log.error("[STRIPE] STRIPE_ENABLED=true but STRIPE_SECRET_KEY and/or STRIPE_WEBHOOK_SECRET are "
                    + "missing or malformed: card payments stay OFF until both are set.");
        } else if (isUsable()) {
            log.info("[STRIPE] Card payments for distributors are on ({} mode).",
                    secretKey.startsWith("sk_live_") || secretKey.startsWith("rk_live_") ? "live" : "test");
        }
    }

    /** On, with a secret key and a webhook secret that at least look right. */
    public boolean isUsable() {
        return enabled
                && secretKey != null && (secretKey.startsWith("sk_") || secretKey.startsWith("rk_"))
                && webhookSecret != null && webhookSecret.startsWith("whsec_");
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getSecretKey() { return secretKey == null ? "" : secretKey.trim(); }
    public void setSecretKey(String secretKey) { this.secretKey = secretKey == null ? "" : secretKey.trim(); }
    public String getPublishableKey() { return publishableKey == null ? "" : publishableKey.trim(); }
    public void setPublishableKey(String publishableKey) { this.publishableKey = publishableKey; }
    public String getWebhookSecret() { return webhookSecret == null ? "" : webhookSecret.trim(); }
    public void setWebhookSecret(String webhookSecret) { this.webhookSecret = webhookSecret == null ? "" : webhookSecret.trim(); }
    public long getWebhookToleranceSeconds() { return webhookToleranceSeconds <= 0 ? 300 : webhookToleranceSeconds; }
    public void setWebhookToleranceSeconds(long webhookToleranceSeconds) { this.webhookToleranceSeconds = webhookToleranceSeconds; }
    public String getApiBase() { return apiBase == null || apiBase.isBlank() ? "https://api.stripe.com" : apiBase.trim(); }
    public void setApiBase(String apiBase) { this.apiBase = apiBase; }
    public long getTimeoutMs() { return timeoutMs <= 0 ? 15000 : timeoutMs; }
    public void setTimeoutMs(long timeoutMs) { this.timeoutMs = timeoutMs; }
}
