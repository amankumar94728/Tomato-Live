package com.tomato.live.auth;

import com.tomato.live.common.ApiException;
import com.tomato.live.common.RateLimit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Auth")
@SecurityRequirements
public class AuthController {
    public record RegisterRequest(
            @NotNull Role role,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Email @Size(max = 200) String email,
            @NotBlank @Size(min = 8, max = 72) String password,
            @DecimalMin("-90") @DecimalMax("90") Double lat,
            @DecimalMin("-180") @DecimalMax("180") Double lng,
            @Min(1) @Max(10) Integer capacity,
            @Min(1) @Max(180) Integer prepMinutes) {}

    public record LoginRequest(@NotBlank String email, @NotBlank String password) {}

    public record Session(UUID id, Role role, String token) {}

    private final AccountService accounts;
    private final TokenService tokens;

    public AuthController(AccountService accounts, TokenService tokens) {
        this.accounts = accounts;
        this.tokens = tokens;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @RateLimit(name = "register", perMinute = 60)
    @Operation(summary = "Create a customer, restaurant or rider account",
            description = "Restaurants must send lat and lng. Riders may send capacity (default 2). Admins cannot self-register.")
    public Session register(@Valid @RequestBody RegisterRequest r) {
        if (r.role() == Role.ADMIN || r.role() == Role.SYSTEM) throw ApiException.forbidden("This role cannot self-register");
        if (r.role() == Role.RESTAURANT && (r.lat() == null || r.lng() == null)) {
            throw ApiException.badRequest("VALIDATION_FAILED", "A restaurant needs lat and lng");
        }
        UUID id = accounts.register(r);
        return new Session(id, r.role(), tokens.issue(id, r.role()));
    }

    @PostMapping("/login")
    @RateLimit(name = "login", perMinute = 30)
    @Operation(summary = "Exchange email and password for a JWT")
    public Session login(@Valid @RequestBody LoginRequest r) {
        Actor actor = accounts.authenticate(r.email(), r.password());
        return new Session(actor.id(), actor.role(), tokens.issue(actor.id(), actor.role()));
    }
}
