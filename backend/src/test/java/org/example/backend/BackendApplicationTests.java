package org.example.backend;

import io.swagger.v3.oas.models.OpenAPI;
import org.example.backend.config.CorsConfig;
import org.example.backend.config.CorsProperties;
import org.example.backend.config.DiffProperties;
import org.example.backend.config.GeminiProperties;
import org.example.backend.config.GitHubProperties;
import org.example.backend.config.HttpProperties;
import org.example.backend.config.RateLimitProperties;
import org.example.backend.config.ScanProperties;
import org.example.backend.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class BackendApplicationTests {

	@Autowired
	private ApplicationContext context;

	@Autowired
	private ConfigurableEnvironment environment;

	@Test
	void contextLoads() {
		assertThat(environment.getPropertySources())
				.extracting(PropertySource::getName)
				.noneMatch(name -> name.contains(".env"));

		assertThat(context.getBean(OpenAPI.class)).isNotNull();
		assertThat(context.getBean(CorsConfig.class)).isNotNull();
		assertThat(context.getBean(GlobalExceptionHandler.class)).isNotNull();
		assertThat(context.getBean(CorsProperties.class)).isNotNull();
		assertThat(context.getBean(GitHubProperties.class)).isNotNull();
		assertThat(context.getBean(GeminiProperties.class)).isNotNull();
		assertThat(context.getBean(HttpProperties.class)).isNotNull();
		assertThat(context.getBean(RateLimitProperties.class)).isNotNull();
		assertThat(context.getBean(ScanProperties.class)).isNotNull();
		assertThat(context.getBean(DiffProperties.class)).isNotNull();
	}
}
