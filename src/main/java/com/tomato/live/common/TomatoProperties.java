package com.tomato.live.common;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("tomato")
public record TomatoProperties(
        @NotBlank(message = "JWT_SECRET must be set") @Size(min = 32, message = "JWT_SECRET must be at least 32 characters") String jwtSecret,
        @NotBlank(message = "WEBHOOK_SECRET must be set") String webhookSecret,
        @NotNull Duration webhookTolerance,
        @NotNull Duration tokenTtl,
        String adminEmail,
        String adminPassword,
        boolean evalEnabled,
        boolean mockPaymentsEnabled,
        boolean rateLimitEnabled,
        boolean demoDataEnabled,
        @Valid @NotNull Dispatch dispatch,
        @Valid @NotNull Ai ai) {

    public record Dispatch(int workers, Duration offerTtl, Duration pollInterval, double baseRadiusMeters,
                           double maxRadiusMeters, Duration retryCooldown, Duration riderOfflineAfter) {}

    public record Ai(String apiKey, String model, Duration timeout, String baseUrl) {}
}
