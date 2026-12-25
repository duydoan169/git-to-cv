package org.example.backend.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.scan")
public record ScanProperties(
		@Min(1) @Max(100) int timelineCommitLimit,
		@Min(1) @Max(300) int authorDiscoveryCommitLimit
) {
}
