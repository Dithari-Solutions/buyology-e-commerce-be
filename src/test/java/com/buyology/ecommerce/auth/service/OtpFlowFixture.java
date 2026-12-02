package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.EmailOtp;
import com.buyology.ecommerce.auth.domain.EmailOtp.OtpType;
import com.buyology.ecommerce.auth.dto.ForgotPasswordRequest;
import com.buyology.ecommerce.auth.dto.OtpVerifyRequest;
import com.buyology.ecommerce.auth.dto.ResetPasswordRequest;
import com.buyology.ecommerce.auth.dto.SignUpRequest;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.infrastructure.config.OtpProperties;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * AuthService over an in-memory {@code email_otp} table that follows the repository's rules, so the
 * signup and reset flows can be driven end to end: what was issued, which row a request lands on, what
 * was emailed and which accounts came out of it.
 */
final class OtpFlowFixture {

    static final String EMAIL = "someone@example.com";
    static final String PASSWORD = "Buyology2026!";
    static final String ATTACKER_PASSWORD = "Attacker2026!";

    final AuthService service;
    final List<EmailOtp> rows = new ArrayList<>();
    final List<AuthCredentials> accounts = new ArrayList<>();
    final List<String> emailedCodes = new ArrayList<>();
    final Object[] dependencies;

    /**
     * The attempts column. Kept apart from the entities because the claim is a bulk update, which does
     * not change an entity the request already loaded. It is seen on the next read, as in JPA.
     */
    private final Map<UUID, Integer> guessesSpent = new HashMap<>();

    /** How old a row looks once saved. Past the 60-second cooldown unless a test says otherwise. */
    long newRowAgeSeconds = 120;

    OtpFlowFixture(boolean requireSignupNonce) throws Exception {
        Constructor<?> ctor = AuthService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        dependencies = new Object[types.length];
        int booleans = 0;
        for (int i = 0; i < types.length; i++) {
            // mfaEnabled comes first, then the require-nonce switch.
            dependencies[i] = types[i] == boolean.class
                    ? (Object) (booleans++ == 1 && requireSignupNonce)
                    : mock(types[i]);
        }
        service = spy((AuthService) ctor.newInstance(dependencies));
        doReturn(ApiResponse.success("signed in", "Account created")).when(service).buildSigninResponse(any(), any());

        when(dependency(OtpProperties.class).getExpiryMinutes()).thenReturn(10);
        when(dependency(OtpProperties.class).getResendCooldownSeconds()).thenReturn(60);
        when(dependency(TokenService.class).buildSignupNonceCookieString(anyString(), any()))
                .thenAnswer(call -> TokenService.SIGNUP_NONCE_COOKIE + "=" + call.getArgument(0) + "; Path=/auth/verify-otp");
        when(dependency(UserRepository.class).save(any())).thenAnswer(call -> {
            Users user = call.getArgument(0);
            user.setId(UUID.randomUUID());
            return user;
        });
        AuthCredentialRepository credentials = dependency(AuthCredentialRepository.class);
        when(credentials.save(any())).thenAnswer(call -> {
            accounts.add(call.getArgument(0));
            return call.getArgument(0);
        });
        when(credentials.findAllByEmailAndProvider(anyString(), anyString())).thenAnswer(call ->
                accounts.stream().filter(a -> call.getArgument(0).equals(a.getEmail())).toList());
        doAnswer(call -> emailedCodes.add(call.getArgument(1)))
                .when(dependency(EmailService.class)).sendOtpEmail(anyString(), anyString());
        doAnswer(call -> emailedCodes.add(call.getArgument(1)))
                .when(dependency(EmailService.class)).sendPasswordResetOtpEmail(anyString(), anyString());
        stubTable(dependency(EmailOtpRepository.class));
    }

    private void stubTable(EmailOtpRepository otps) {
        when(otps.save(any())).thenAnswer(call -> {
            EmailOtp row = call.getArgument(0);
            if (!rows.contains(row)) {
                ReflectionTestUtils.setField(row, "id", UUID.randomUUID());
                ReflectionTestUtils.setField(row, "createdAt", Instant.now().minusSeconds(newRowAgeSeconds));
                rows.add(row);
            }
            return row;
        });
        when(otps.findTopByEmailAndTypeOrderByCreatedAtDesc(anyString(), any())).thenAnswer(call ->
                newest(row -> matches(row, call.getArgument(0), call.getArgument(1))));
        when(otps.findTopByEmailAndUsedFalseAndTypeOrderByCreatedAtDesc(anyString(), any())).thenAnswer(call ->
                newest(row -> !row.getUsed() && matches(row, call.getArgument(0), call.getArgument(1))));
        when(otps.findTopByEmailAndUsedFalseAndTypeAndClientNonceHashOrderByCreatedAtDesc(anyString(), any(), anyString()))
                .thenAnswer(call -> newest(row -> !row.getUsed() && matches(row, call.getArgument(0), call.getArgument(1))
                        && call.getArgument(2).equals(row.getClientNonceHash())));
        when(otps.claimAttempt(any(), anyInt())).thenAnswer(call -> {
            for (EmailOtp row : rows) {
                int spent = guessesSpent.getOrDefault(row.getId(), 0);
                if (row.getId().equals(call.getArgument(0)) && !row.getUsed() && spent < call.<Integer>getArgument(1)) {
                    guessesSpent.put(row.getId(), spent + 1);
                    return 1;
                }
            }
            return 0;
        });
        doAnswer(call -> {
            rows.stream().filter(row -> matches(row, call.getArgument(0), call.getArgument(1)))
                    .forEach(row -> row.setUsed(true));
            return null;
        }).when(otps).invalidateAllForEmailAndType(anyString(), any());
    }

    private static boolean matches(EmailOtp row, String email, OtpType type) {
        return row.getEmail().equals(email) && row.getType() == type;
    }

    /** Rows land in order, so among equal timestamps the last one written is the newest. */
    private Optional<EmailOtp> newest(Predicate<EmailOtp> filter) {
        List<EmailOtp> matching = rows.stream().filter(filter).toList();
        Optional<EmailOtp> newest = matching.stream().sorted(Comparator.comparing(rows::indexOf).reversed()).findFirst();
        newest.ifPresent(row -> row.setAttempts(guessesSpent.getOrDefault(row.getId(), 0)));
        return newest;
    }

    <T> T dependency(Class<T> type) {
        for (Object value : dependencies) {
            if (type.isInstance(value)) return type.cast(value);
        }
        throw new IllegalArgumentException(type.getName());
    }

    /** One browser or phone: what it holds in its cookie jar, as far as verify-otp can see. */
    final class Client {
        String nonce;

        ResponseEntity<ApiResponse<String>> signup(String password) {
            SignUpRequest request = new SignUpRequest();
            request.setEmail(EMAIL);
            request.setPassword(password);
            request.setRepeatedPassword(password);
            ResponseEntity<ApiResponse<String>> response = service.signup(request);
            String cookie = response.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
            if (cookie != null) {
                nonce = cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';'));
            }
            return response;
        }

        int verify(String code) {
            MockHttpServletRequest http = new MockHttpServletRequest();
            if (nonce != null) {
                http.setCookies(new Cookie(TokenService.SIGNUP_NONCE_COOKIE, nonce));
            }
            OtpVerifyRequest request = new OtpVerifyRequest();
            request.setEmail(EMAIL);
            request.setOtpCode(code);
            return service.verifyOtp(request, http).getStatusCode().value();
        }
    }

    Client client() {
        return new Client();
    }

    int forgotPassword() {
        ForgotPasswordRequest request = new ForgotPasswordRequest();
        request.setEmail(EMAIL);
        return service.forgotPassword(request).getStatusCode().value();
    }

    int resetPassword(String code) {
        ResetPasswordRequest request = new ResetPasswordRequest();
        request.setEmail(EMAIL);
        request.setOtpCode(code);
        request.setNewPassword(PASSWORD);
        request.setRepeatPassword(PASSWORD);
        return service.resetPassword(request).getStatusCode().value();
    }

    void anExistingAccount() {
        AuthCredentials account = new AuthCredentials();
        account.setId(UUID.randomUUID());
        account.setUserId(UUID.randomUUID());
        account.setEmail(EMAIL);
        when(dependency(AuthCredentialRepository.class).findByEmailAndProvider(EMAIL, "LOCAL"))
                .thenReturn(Optional.of(account));
    }

    static String wrongCode(String code) {
        return code.equals("000000") ? "000001" : "000000";
    }
}
