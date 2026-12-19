package org.example.backend.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

@WebMvcTest(controllers = CorsConfigTest.TestProbeController.class)
@ActiveProfiles("test")
@Import({ CorsConfig.class, CorsConfigTest.TestCorsPropertiesConfig.class })
class CorsConfigTest {

	private static final String CONFIGURED_ORIGIN = "https://app.example.com";
	private static final String UNCONFIGURED_ORIGIN = "https://other.example.com";

	@Autowired
	private MockMvc mockMvc;

	@Test
	void preflightAllowsConfiguredOriginOnApiPath() throws Exception {
		mockMvc.perform(options("/api/ping")
						.header(HttpHeaders.ORIGIN, CONFIGURED_ORIGIN)
						.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "DELETE")
						.header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Content-Type, X-Custom"))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, CONFIGURED_ORIGIN))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("GET")))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("POST")))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("PUT")))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("PATCH")))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("DELETE")))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("OPTIONS")))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString("Content-Type")))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString("X-Custom")))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, not("true")));
	}

	@Test
	void preflightOmitsAllowOriginForUnconfiguredOrigin() throws Exception {
		mockMvc.perform(options("/api/ping")
						.header(HttpHeaders.ORIGIN, UNCONFIGURED_ORIGIN)
						.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
				.andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
	}

	@Test
	void corsDoesNotApplyOutsideApiPrefix() throws Exception {
		mockMvc.perform(options("/other/ping")
						.header(HttpHeaders.ORIGIN, CONFIGURED_ORIGIN)
						.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
				.andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
	}

	@TestConfiguration
	static class TestCorsPropertiesConfig {
		@Bean
		CorsProperties corsProperties() {
			return new CorsProperties(CONFIGURED_ORIGIN);
		}
	}

	@RestController
	static class TestProbeController {
		@GetMapping("/api/ping")
		String apiPing() {
			return "ok";
		}

		@GetMapping("/other/ping")
		String otherPing() {
			return "ok";
		}
	}
}
