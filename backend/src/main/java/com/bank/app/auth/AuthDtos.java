package com.bank.app.auth;

import com.bank.app.account.AccountDto;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public final class AuthDtos {
    private AuthDtos() {}

    public record SignupRequest(
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(min = 8, max = 72, message = "must be 8-72 characters") String password,
            @NotBlank @Size(max = 100) String fullName) {}

    public record LoginRequest(@NotBlank String email, @NotBlank String password) {}

    public record UserDto(UUID id, String email, String fullName, String role) {}

    public record AuthResponse(String accessToken, UserDto user, AccountDto account) {}

    /** Body for the client + refresh token that the controller turns into an httpOnly cookie. */
    public record AuthResult(AuthResponse body, String refreshToken) {}
}
