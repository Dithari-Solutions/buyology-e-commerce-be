package com.buyology.ecommerce.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The service accounts that may sign in without the authenticator code while two-factor sign-in is on,
 * such as the n8n product workflow, which has nobody to type a code.
 *
 * <p>An exemption needs every one of these, so a password on its own is never enough:
 * <ul>
 *   <li>the email is in {@code mfa.exempt-emails} (MFA_EXEMPT_EMAILS), which is empty by default;</li>
 *   <li>the sign-in request carries {@code mfa.exempt-key} (MFA_EXEMPT_KEY) in the {@value #HEADER}
 *       header. That second secret lives only in the service's own settings, so a phished, guessed or
 *       reused password still meets the authenticator step. With no key configured nobody is exempt;</li>
 *   <li>it is a password sign-in (provider LOCAL), not Google, Apple or a setup link;</li>
 *   <li>the account holds no SUPERADMIN role. Read on every sign-in, so granting the role later ends
 *       the exemption without a config change.</li>
 * </ul>
 *
 * <p>Each exempt sign-in is audited (MFA_EXEMPT_SIGNIN). At start-up the list is logged with what each
 * entry resolves to; the key never is, nor anything worked out from it.
 */
@Component
public class MfaExemptions {

    private static final Logger log = LoggerFactory.getLogger(MfaExemptions.class);

    /** The request header that carries {@code mfa.exempt-key}. */
    public static final String HEADER = "X-MFA-Exempt-Key";

    static final int MIN_KEY_LENGTH = 32;

    private static final String SUPERADMIN = "SUPERADMIN";
    private static final String LOCAL = "LOCAL";

    private final boolean mfaEnabled;
    private final Set<String> emails;
    // Compared as digests, so the comparison takes the same time whatever is presented.
    private final byte[] keyDigest;
    private final AuthCredentialRepository credentials;
    private final UserRoleRepository userRoles;

    public MfaExemptions(@Value("${mfa.enabled:true}") boolean mfaEnabled,
                         @Value("${mfa.exempt-emails:}") String exemptEmails,
                         @Value("${mfa.exempt-key:}") String exemptKey,
                         AuthCredentialRepository credentials,
                         UserRoleRepository userRoles) {
        this.mfaEnabled = mfaEnabled;
        this.emails = parseEmails(exemptEmails);
        this.keyDigest = parseKey(exemptKey);
        this.credentials = credentials;
        this.userRoles = userRoles;
    }

    /**
     * Whether this sign-in may skip the second factor. {@code roleNames} are the account's current roles,
     * as the caller already read them for the privileged check.
     */
    public boolean isExempt(AuthCredentials login, Collection<String> roleNames, HttpServletRequest request) {
        if (!active() || login == null || login.getEmail() == null) {
            return false;
        }
        if (!LOCAL.equalsIgnoreCase(login.getProvider())) {
            return false;
        }
        if (!emails.contains(normalize(login.getEmail()))) {
            return false;
        }
        if (roleNames != null && roleNames.stream().anyMatch(SUPERADMIN::equalsIgnoreCase)) {
            return false;
        }
        return request != null && keyMatches(request.getHeader(HEADER));
    }

    /** Whether any exemption can apply at all: a list and a key are both configured. */
    boolean active() {
        return !emails.isEmpty() && keyDigest != null;
    }

    /** The configured addresses, lowercased. For the start-up log and tests. */
    Set<String> emails() {
        return emails;
    }

    /** Says at start-up who is exempt and why any listed address is not. Never logs the key. */
    @EventListener(ApplicationReadyEvent.class)
    public void logConfiguration() {
        if (emails.isEmpty()) {
            if (mfaEnabled) {
                log.info("[MFA] Two-factor sign-in is on for every privileged account. No exemptions "
                        + "(MFA_EXEMPT_EMAILS is empty).");
            }
            return;
        }
        if (keyDigest == null) {
            log.warn("[MFA] MFA_EXEMPT_EMAILS lists {} account(s) but MFA_EXEMPT_KEY is not set, so none of them "
                    + "is exempt: every privileged sign-in needs the authenticator code.", emails.size());
            return;
        }
        if (!mfaEnabled) {
            log.info("[MFA] Two-factor sign-in is off (MFA_ENABLED=false). The {} exemption(s) below apply "
                    + "once it is switched on.", emails.size());
        }
        for (String email : emails) {
            try {
                log.info("[MFA] {}", describe(email));
            } catch (RuntimeException e) {
                log.warn("[MFA] Could not check the exemption for {}: {}", email, e.getClass().getSimpleName());
            }
        }
    }

    /** One start-up line for one listed address. */
    String describe(String email) {
        // Stored addresses are not always lowercase; the sign-in check compares them lowercased too.
        Optional<AuthCredentials> login = credentials.findAllByEmailIgnoreCase(email).stream()
                .filter(c -> LOCAL.equalsIgnoreCase(c.getProvider()))
                .findFirst();
        if (login.isEmpty()) {
            return "Not exempt: " + email + " has no password sign-in on this platform.";
        }
        List<String> roles = userRoles.findRoleNamesByUserId(login.get().getUserId());
        if (roles.stream().anyMatch(SUPERADMIN::equalsIgnoreCase)) {
            return "Not exempt: " + email + " is a SUPERADMIN, and a SUPERADMIN is never exempt.";
        }
        return "Exempt from the authenticator code when the sign-in carries " + HEADER + ": " + email
                + " (roles: " + (roles.isEmpty() ? "none" : String.join(", ", roles)) + ").";
    }

    private boolean keyMatches(String presented) {
        if (keyDigest == null || presented == null || presented.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(keyDigest, sha256(presented));
    }

    private static Set<String> parseEmails(String configured) {
        Set<String> parsed = new LinkedHashSet<>();
        if (configured == null) {
            return parsed;
        }
        for (String part : configured.split(",")) {
            String email = normalize(part);
            if (!email.isEmpty()) {
                parsed.add(email);
            }
        }
        return Set.copyOf(parsed);
    }

    /**
     * Empty means no key, so nobody is exempt. Set, it is a bearer secret with no user and no expiry, so a
     * short one stops the start-up instead of quietly running with a weak lock. Whitespace is refused
     * because servers trim header values, so a key pasted with a newline would never match.
     */
    private static byte[] parseKey(String configured) {
        if (configured == null || configured.isEmpty()) {
            return null;
        }
        if (configured.length() < MIN_KEY_LENGTH || configured.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalStateException("MFA_EXEMPT_KEY (mfa.exempt-key) must be at least " + MIN_KEY_LENGTH
                    + " characters with no spaces or line breaks. Leave it empty to exempt nobody.");
        }
        return sha256(configured);
    }

    private static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
