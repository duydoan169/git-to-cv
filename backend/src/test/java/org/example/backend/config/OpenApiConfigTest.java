package org.example.backend.config;

import io.swagger.v3.oas.models.OpenAPI;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OpenApiConfigTest {

	@Test
	void openApiMetadataMatchesSpec() {
		OpenAPI openApi = new OpenApiConfig().openApi();

		assertThat(openApi.getInfo()).isNotNull();
		assertThat(openApi.getInfo().getTitle()).isEqualTo("Git-to-CV API");
		assertThat(openApi.getInfo().getVersion()).isEqualTo("1.0.0");
		assertThat(openApi.getInfo().getDescription()).isNotBlank();
	}
}
