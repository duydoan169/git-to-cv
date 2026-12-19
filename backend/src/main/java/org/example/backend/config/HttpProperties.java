package org.example.backend.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.http")
public record HttpProperties(
		@Min(0) int maxRetries,
		@Min(1) int analyzeTimeBudgetMs
) {
}
