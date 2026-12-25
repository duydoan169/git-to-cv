package org.example.backend.config;

import org.example.backend.service.CommitTimelineService;
import org.example.backend.service.GitHubDiscoveryService;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.core.properties.SwaggerUiConfigProperties;
import org.springdoc.core.properties.SwaggerUiOAuthProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springdoc.webmvc.ui.SwaggerConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest
@ActiveProfiles("test")
@EnableConfigurationProperties(CorsProperties.class)
@Import(OpenApiConfig.class)
@ImportAutoConfiguration({
		SpringDocConfiguration.class,
		SpringDocConfigProperties.class,
		SpringDocWebMvcConfiguration.class,
		SwaggerConfig.class,
		SwaggerUiConfigProperties.class,
		SwaggerUiOAuthProperties.class
})
class OpenApiEndpointsTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private GitHubDiscoveryService gitHubDiscoveryService;

	@MockitoBean
	private CommitTimelineService commitTimelineService;

	@Test
	void apiDocsEndpointReturnsConfiguredMetadata() throws Exception {
		mockMvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.info.title").value("Git-to-CV API"))
				.andExpect(jsonPath("$.info.version").value("1.0.0"))
				.andExpect(jsonPath("$.info.description").isNotEmpty());
	}

	@Test
	void swaggerUiHtmlIsAccessibleOrRedirects() throws Exception {
		MvcResult result = mockMvc.perform(get("/swagger-ui.html")).andReturn();
		int status = result.getResponse().getStatus();

		if (status >= 300 && status < 400) {
			assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
					.contains("swagger-ui");
		} else {
			assertThat(status).isEqualTo(200);
		}
	}
}
