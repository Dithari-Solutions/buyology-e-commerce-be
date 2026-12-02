package com.buyology.ecommerce.role;

import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Ownership checks that {@code @PreAuthorize} expressions can call. */
@Component("accountAccess")
public class AccountAccess {

    private final AuthCredentialRepository authCredentialRepository;

    public AccountAccess(AuthCredentialRepository authCredentialRepository) {
        this.authCredentialRepository = authCredentialRepository;
    }

    /** Whether this login belongs to the signed-in account. */
    public boolean ownsCredential(UUID authCredentialId) {
        UUID currentUserId = SecurityUtils.currentUserIdOrNull();
        return currentUserId != null && authCredentialRepository.findById(authCredentialId)
                .map(credential -> currentUserId.equals(credential.getUserId()))
                .orElse(false);
    }
}
