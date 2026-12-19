package org.example.backend.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.scan")
public record ScanProperties(
		@Min(1) int timelineCommitLimit,
		@Min(1) int authorDiscoveryCommitLimit
) {
}
