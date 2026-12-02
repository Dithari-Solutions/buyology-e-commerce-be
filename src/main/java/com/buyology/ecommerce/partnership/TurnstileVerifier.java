package com.buyology.ecommerce.partnership;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * Checks a Cloudflare Turnstile token, the proof that a person filled in a public form.
 *
 * <p>Off until {@code app.turnstile.secret} (TURNSTILE_SECRET) is set, so the backend can ship before
 * the forms send a token. Once it is set, a submission without a valid token is refused with 400 and
 * nothing is saved. The token travels in the {@value #HEADER} header, not in the body, because the body
 * is stored and compared on a retry, and a token is single-use.
 */
@Component
public class TurnstileVerifier {

    private static final Logger log = LoggerFactory.getLogger(TurnstileVerifier.class);

    public static final String HEADER = "X-Turnstile-Token";

    private final RestTemplate restTemplate;
    private final String secret;
    private final String verifyUrl;

    public TurnstileVerifier(RestTemplate restTemplate,
                             @Value("${app.turnstile.secret:}") String secret,
                             @Value("${app.turnstile.verify-url:https://challenges.cloudflare.com/turnstile/v0/siteverify}")
                             String verifyUrl) {
        this.restTemplate = restTemplate;
        this.secret = secret == null ? "" : secret.trim();
        this.verifyUrl = verifyUrl;
    }

    public boolean isEnabled() {
        return !secret.isEmpty();
    }

    /** Returns when the token is good or the check is off; otherwise throws the answer to give. */
    public void verify(String token) {
        if (!isEnabled()) {
            return;
        }
        if (token == null || token.isBlank() || token.length() > 2048) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please complete the verification and try again.");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("secret", secret);
        form.add("response", token);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        Map<?, ?> answer;
        try {
            answer = restTemplate.postForObject(verifyUrl, new HttpEntity<>(form, headers), Map.class);
        } catch (RestClientException e) {
            log.warn("[Turnstile] Verification call failed: {}", e.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Verification is unavailable right now. Please try again in a minute.");
        }
        if (answer == null || !Boolean.TRUE.equals(answer.get("success"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please complete the verification and try again.");
        }
    }
}
