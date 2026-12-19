package org.example.backend.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimitProperties(
		@Min(1) int dailyLimitPerIp,
		@NotBlank String timezone,
		boolean trustForwardedHeaders
) {
}
