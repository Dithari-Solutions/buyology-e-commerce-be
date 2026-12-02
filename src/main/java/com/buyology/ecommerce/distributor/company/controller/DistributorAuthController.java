package com.buyology.ecommerce.distributor.company.controller;

import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.company.CompanyDtos.InviteDetails;
import com.buyology.ecommerce.distributor.company.CompanyDtos.SetPasswordInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.SignInInput;
import com.buyology.ecommerce.distributor.company.service.DistributorAuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public sign-in steps of the distributor dashboard (permitted in SecurityConfig, throttled in the
 * credential tier of RateLimitingFilter). The 2FA steps, refresh and sign-out are the shared /auth/**
 * endpoints, called with {@code X-Client-Type: distributor}.
 */
@RestController
@RequestMapping("/api/distributor/auth")
public class DistributorAuthController {

    private final DistributorAuthService authService;

    public DistributorAuthController(DistributorAuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/signin")
    public ResponseEntity<ApiResponse<SignInResponse>> signin(@RequestBody SignInInput request, HttpServletRequest httpRequest) {
        return authService.signin(request, httpRequest);
    }

    @GetMapping("/validate-token")
    public ResponseEntity<ApiResponse<InviteDetails>> validateToken(@RequestParam("token") String token) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "Invite valid", authService.validate(token)));
    }

    @PostMapping("/set-password")
    public ResponseEntity<ApiResponse<SignInResponse>> setPassword(@RequestBody SetPasswordInput request,
                                                                   HttpServletRequest httpRequest) {
        return authService.setPassword(request, httpRequest);
    }
}
