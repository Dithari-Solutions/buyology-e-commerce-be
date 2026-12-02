package com.buyology.ecommerce.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * A current authenticator code from a signed-in user, for the settings endpoints. Unlike
 * {@link MfaCodeRequest} there is no ticket: the session is the proof of the password. Regenerating
 * recovery codes took MfaCodeRequest, whose required {@code mfaToken} the dashboard never sends, so every
 * attempt was refused with 400.
 */
public class MfaCurrentCodeRequest {

    @NotBlank
    private String code;

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
}
