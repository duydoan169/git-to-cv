package org.example.backend.config;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfigurationPropertiesValidationTest {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
			.withUserConfiguration(TestPropertiesConfig.class);

	private static String[] validProperties() {
		return new String[] {
				"app.cors.frontend-origin=http://localhost:5173",
				"app.github.base-url=https://api.github.com",
				"app.github.token=dummy-github-token",
				"app.github.connect-timeout-ms=5000",
				"app.github.read-timeout-ms=10000",
				"app.gemini.base-url=https://generativelanguage.googleapis.com",
				"app.gemini.api-key=dummy-gemini-key",
				"app.gemini.model=gemini-flash-lite-latest",
				"app.gemini.connect-timeout-ms=5000",
				"app.gemini.read-timeout-ms=20000",
				"app.http.max-retries=0",
				"app.http.analyze-time-budget-ms=30000",
				"app.rate-limit.daily-limit-per-ip=15",
				"app.rate-limit.timezone=Asia/Ho_Chi_Minh",
				"app.rate-limit.trust-forwarded-headers=false",
				"app.scan.timeline-commit-limit=100",
				"app.scan.author-discovery-commit-limit=300",
				"app.diff.max-chars-per-file=4000",
				"app.diff.max-input-tokens=12000"
		};
	}

	@Test
	void allPropertiesBindValidValues() {
		contextRunner.withPropertyValues(validProperties()).run(context -> {
			assertThat(context).hasNotFailed();

			assertThat(context.getBean(CorsProperties.class).frontendOrigin())
					.isEqualTo("http://localhost:5173");

			GitHubProperties github = context.getBean(GitHubProperties.class);
			assertThat(github.baseUrl()).isEqualTo("https://api.github.com");
			assertThat(github.token()).isEqualTo("dummy-github-token");
			assertThat(github.connectTimeoutMs()).isEqualTo(5000);
			assertThat(github.readTimeoutMs()).isEqualTo(10000);

			GeminiProperties gemini = context.getBean(GeminiProperties.class);
			assertThat(gemini.baseUrl()).isEqualTo("https://generativelanguage.googleapis.com");
			assertThat(gemini.apiKey()).isEqualTo("dummy-gemini-key");
			assertThat(gemini.model()).isEqualTo("gemini-flash-lite-latest");
			assertThat(gemini.thinkingLevel()).isNull();
			assertThat(gemini.connectTimeoutMs()).isEqualTo(5000);
			assertThat(gemini.readTimeoutMs()).isEqualTo(20000);

			HttpProperties http = context.getBean(HttpProperties.class);
			assertThat(http.maxRetries()).isZero();
			assertThat(http.analyzeTimeBudgetMs()).isEqualTo(30000);

			RateLimitProperties rateLimit = context.getBean(RateLimitProperties.class);
			assertThat(rateLimit.dailyLimitPerIp()).isEqualTo(15);
			assertThat(rateLimit.timezone()).isEqualTo("Asia/Ho_Chi_Minh");
			assertThat(rateLimit.trustForwardedHeaders()).isFalse();

			ScanProperties scan = context.getBean(ScanProperties.class);
			assertThat(scan.timelineCommitLimit()).isEqualTo(100);
			assertThat(scan.authorDiscoveryCommitLimit()).isEqualTo(300);

			DiffProperties diff = context.getBean(DiffProperties.class);
			assertThat(diff.maxCharsPerFile()).isEqualTo(4000);
			assertThat(diff.maxInputTokens()).isEqualTo(12000);
		});
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   " })
	void corsPropertiesRejectBlankFrontendOrigin(String value) {
		contextRunner.withPropertyValues(validProperties())
				.withPropertyValues("app.cors.frontend-origin=" + value)
				.run(context -> assertThat(context).hasFailed());
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"app.github.base-url=",
			"app.github.base-url=   ",
			"app.github.token=",
			"app.github.token=   ",
			"app.github.connect-timeout-ms=0",
			"app.github.read-timeout-ms=0"
	})
	void gitHubPropertiesRejectInvalidValues(String override) {
		contextRunner.withPropertyValues(validProperties())
				.withPropertyValues(override)
				.run(context -> assertThat(context).hasFailed());
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"app.gemini.base-url=",
			"app.gemini.base-url=   ",
			"app.gemini.api-key=",
			"app.gemini.api-key=   ",
			"app.gemini.model=",
			"app.gemini.model=   ",
			"app.gemini.connect-timeout-ms=0",
			"app.gemini.read-timeout-ms=0"
	})
	void geminiPropertiesRejectInvalidValues(String override) {
		contextRunner.withPropertyValues(validProperties())
				.withPropertyValues(override)
				.run(context -> assertThat(context).hasFailed());
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"app.http.max-retries=-1",
			"app.http.analyze-time-budget-ms=0"
	})
	void httpPropertiesRejectInvalidValues(String override) {
		contextRunner.withPropertyValues(validProperties())
				.withPropertyValues(override)
				.run(context -> assertThat(context).hasFailed());
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"app.rate-limit.daily-limit-per-ip=0",
			"app.rate-limit.timezone=",
			"app.rate-limit.timezone=   "
	})
	void rateLimitPropertiesRejectInvalidValues(String override) {
		contextRunner.withPropertyValues(validProperties())
				.withPropertyValues(override)
				.run(context -> assertThat(context).hasFailed());
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"app.scan.timeline-commit-limit=0",
			"app.scan.timeline-commit-limit=101",
			"app.scan.author-discovery-commit-limit=0",
			"app.scan.author-discovery-commit-limit=301"
	})
	void scanPropertiesRejectInvalidValues(String override) {
		contextRunner.withPropertyValues(validProperties())
				.withPropertyValues(override)
				.run(context -> assertThat(context).hasFailed());
	}

	@ParameterizedTest
	@ValueSource(ints = { 1, 100 })
	void scanPropertiesAcceptValidTimelineCommitLimitBoundaries(int limit) {
		contextRunner.withPropertyValues(validProperties())
				.withPropertyValues("app.scan.timeline-commit-limit=" + limit)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBean(ScanProperties.class).timelineCommitLimit())
							.isEqualTo(limit);
				});
	}

	@ParameterizedTest
	@ValueSource(ints = { 1, 300 })
	void scanPropertiesAcceptValidAuthorDiscoveryCommitLimitBoundaries(int limit) {
		contextRunner.withPropertyValues(validProperties())
				.withPropertyValues("app.scan.author-discovery-commit-limit=" + limit)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBean(ScanProperties.class).authorDiscoveryCommitLimit())
							.isEqualTo(limit);
				});
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"app.diff.max-chars-per-file=0",
			"app.diff.max-input-tokens=0"
	})
	void diffPropertiesRejectInvalidValues(String override) {
		contextRunner.withPropertyValues(validProperties())
				.withPropertyValues(override)
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void datasourceCredentialCheckRejectsBlankOrWhitespaceCredentials() {
		DataSourceCredentialsValidator validator = new DataSourceCredentialsValidator(null);

		for (String badValue : new String[] { null, "", "   " }) {
			JdbcConnectionDetails badUser = connectionDetails(badValue, "secret");
			assertThatThrownBy(() -> validator.validate(badUser))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("MYSQL_USER");

			JdbcConnectionDetails badPassword = connectionDetails("gittocv", badValue);
			assertThatThrownBy(() -> validator.validate(badPassword))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("MYSQL_PASSWORD");
		}

		assertThatCode(() -> validator.validate(connectionDetails("gittocv", "secret")))
				.doesNotThrowAnyException();
	}

	private static JdbcConnectionDetails connectionDetails(String username, String password) {
		return new JdbcConnectionDetails() {
			@Override
			public String getUsername() {
				return username;
			}

			@Override
			public String getPassword() {
				return password;
			}

			@Override
			public String getJdbcUrl() {
				return "jdbc:mysql://localhost:3306/git_to_cv_db";
			}
		};
	}

	@ParameterizedTest
	@ValueSource(strings = { "MYSQL_USER", "MYSQL_PASSWORD", "GITHUB_TOKEN", "GEMINI_API_KEY" })
	void missingRequiredEnvPlaceholdersFailResolution(String missingKey) {
		Map<String, Object> envValues = new HashMap<>(Map.of(
				"MYSQL_USER", "test-user",
				"MYSQL_PASSWORD", "test-password",
				"GITHUB_TOKEN", "test-github-token",
				"GEMINI_API_KEY", "test-gemini-key"
		));
		envValues.remove(missingKey);

		ConfigurableEnvironment env = loadApplicationYamlForTestProfile(envValues);
		// Remove application-test.yaml dummy overrides so missing placeholders in application.yaml are actually tested
		env.getPropertySources().stream()
				.map(PropertySource::getName)
				.filter(name -> name.contains("application-test.yaml"))
				.toList()
				.forEach(env.getPropertySources()::remove);
		String targetProperty = switch (missingKey) {
			case "MYSQL_USER" -> "spring.datasource.username";
			case "MYSQL_PASSWORD" -> "spring.datasource.password";
			case "GITHUB_TOKEN" -> "app.github.token";
			case "GEMINI_API_KEY" -> "app.gemini.api-key";
			default -> throw new IllegalArgumentException("Unexpected key: " + missingKey);
		};

		assertThatThrownBy(() -> env.getProperty(targetProperty))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining(missingKey);
	}

	@Test
	void testProfileDoesNotImportDotEnv() {
		ConfigurableEnvironment env = loadApplicationYamlForTestProfile(Map.of(
				"MYSQL_USER", "test-user",
				"MYSQL_PASSWORD", "test-password",
				"GITHUB_TOKEN", "test-github-token",
				"GEMINI_API_KEY", "test-gemini-key"
		));

		assertThat(env.getPropertySources())
				.extracting(PropertySource::getName)
				.noneMatch(name -> name.contains(".env"));
	}

	private static ConfigurableEnvironment loadApplicationYamlForTestProfile(Map<String, Object> overrides) {
		StandardEnvironment env = new StandardEnvironment();
		env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
		env.getPropertySources().addFirst(new MapPropertySource("test-overrides", overrides));
		env.setActiveProfiles("test");
		ConfigDataEnvironmentPostProcessor.applyTo(env);
		return env;
	}

	@Configuration(proxyBeanMethods = false)
	@EnableConfigurationProperties({
			CorsProperties.class,
			GitHubProperties.class,
			GeminiProperties.class,
			HttpProperties.class,
			RateLimitProperties.class,
			ScanProperties.class,
			DiffProperties.class
	})
	static class TestPropertiesConfig {
	}
}
