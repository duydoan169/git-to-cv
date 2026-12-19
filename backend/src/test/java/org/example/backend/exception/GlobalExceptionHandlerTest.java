package org.example.backend.exception;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import org.example.backend.model.dto.response.ErrorResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.method.MethodValidationResult;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

	private GlobalExceptionHandler handler;
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		handler = new GlobalExceptionHandler();
		mockMvc = MockMvcBuilders.standaloneSetup(new TestProbeController())
				.setControllerAdvice(handler)
				.build();
	}

	@Test
	void handlesApiException() throws Exception {
		mockMvc.perform(get("/api/test/api-exception"))
				.andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.status").value(429))
				.andExpect(jsonPath("$.error").value("Too Many Requests"))
				.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
				.andExpect(jsonPath("$.message").value("Daily limit exceeded"))
				.andExpect(jsonPath("$.path").value("/api/test/api-exception"))
				.andExpect(jsonPath("$.timestamp").exists())
				.andExpect(jsonPath("$.fieldErrors").doesNotExist());
	}

	@Test
	void handlesMethodArgumentNotValidException() throws Exception {
		mockMvc.perform(post("/api/test/body")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"\",\"count\":0}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.error").value("Bad Request"))
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
				.andExpect(jsonPath("$.message").value("Validation failed for 2 field(s)"))
				.andExpect(jsonPath("$.path").value("/api/test/body"))
				.andExpect(jsonPath("$.fieldErrors.name").exists())
				.andExpect(jsonPath("$.fieldErrors.count").exists());
	}

	@Test
	void handlesHandlerMethodValidationExceptionForInputParameter() throws Exception {
		mockMvc.perform(get("/api/test/validated-param").param("limit", "0"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.error").value("Bad Request"))
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
				.andExpect(jsonPath("$.message").value("Validation failed for 1 parameter(s)"))
				.andExpect(jsonPath("$.path").value("/api/test/validated-param"))
				.andExpect(jsonPath("$.fieldErrors").isMap())
				.andExpect(jsonPath("$.fieldErrors.limit").exists());
	}

	@Test
	void handlesHandlerMethodValidationExceptionForReturnValue() throws Exception {
		Method method = TestProbeController.class.getDeclaredMethod("validatedParam", int.class);
		MethodParameter returnParam = new MethodParameter(method, -1);
		ParameterValidationResult result = new ParameterValidationResult(
				returnParam,
				null,
				List.of(new DefaultMessageSourceResolvable(new String[] { "invalid" }, "internal return error")),
				null,
				null,
				null,
				(value, type) -> null
		);
		MethodValidationResult validationResult = MethodValidationResult.create(
				new TestProbeController(),
				method,
				List.of(result)
		);
		HandlerMethodValidationException ex = new HandlerMethodValidationException(validationResult);
		assertThat(ex.isForReturnValue()).isTrue();

		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/test/return-value");
		ResponseEntity<ErrorResponse> response = handler.handleHandlerMethodValidation(ex, request);

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
		ErrorResponse body = response.getBody();
		assertThat(body).isNotNull();
		assertThat(body.getStatus()).isEqualTo(500);
		assertThat(body.getError()).isEqualTo("Internal Server Error");
		assertThat(body.getCode()).isEqualTo("INTERNAL_ERROR");
		assertThat(body.getMessage()).isEqualTo("An unexpected error occurred");
		assertThat(body.getPath()).isEqualTo("/api/test/return-value");
		assertThat(body.getFieldErrors()).isNull();
	}

	@Test
	void handlesConstraintViolationExceptionAsInternalError() {
		ConstraintViolationException ex = new ConstraintViolationException(
				"JPA entity constraint failed: secret_column",
				Set.of()
		);
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/test/internal");

		ResponseEntity<ErrorResponse> response = handler.handleConstraintViolation(ex, request);

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
		ErrorResponse body = response.getBody();
		assertThat(body).isNotNull();
		assertThat(body.getStatus()).isEqualTo(500);
		assertThat(body.getCode()).isEqualTo("INTERNAL_ERROR");
		assertThat(body.getMessage()).isEqualTo("An unexpected error occurred");
		assertThat(body.getFieldErrors()).isNull();
		assertThat(body.getMessage()).doesNotContain("secret_column");
	}

	@Test
	void handlesHttpMessageNotReadableException() throws Exception {
		mockMvc.perform(post("/api/test/body")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{invalid"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
				.andExpect(jsonPath("$.message").value("Malformed or unreadable request body"))
				.andExpect(jsonPath("$.message").value(not(containsString("jackson"))))
				.andExpect(jsonPath("$.fieldErrors").doesNotExist());
	}

	@Test
	void handlesMethodArgumentTypeMismatchException() throws Exception {
		mockMvc.perform(get("/api/test/type-mismatch").param("id", "abc"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
				.andExpect(jsonPath("$.message").value("Invalid value for parameter 'id'"))
				.andExpect(jsonPath("$.fieldErrors").doesNotExist());
	}

	@Test
	void handlesMissingServletRequestParameterException() throws Exception {
		mockMvc.perform(get("/api/test/missing-param"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.code").value("MISSING_PARAMETER"))
				.andExpect(jsonPath("$.message").value("Required parameter 'name' is missing"))
				.andExpect(jsonPath("$.fieldErrors").doesNotExist());
	}

	@Test
	void handlesNoResourceFoundException() {
		NoResourceFoundException ex = new NoResourceFoundException(HttpMethod.GET, "/api/unknown", "Not found");
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/unknown");

		ResponseEntity<ErrorResponse> response = handler.handleNoResourceFound(ex, request);

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
		ErrorResponse body = response.getBody();
		assertThat(body).isNotNull();
		assertThat(body.getStatus()).isEqualTo(404);
		assertThat(body.getError()).isEqualTo("Not Found");
		assertThat(body.getCode()).isEqualTo("NOT_FOUND");
		assertThat(body.getMessage()).isEqualTo("Resource not found");
		assertThat(body.getPath()).isEqualTo("/api/unknown");
		assertThat(body.getFieldErrors()).isNull();
	}

	@Test
	void handlesUnexpectedExceptionWithoutLeakingInternals() throws Exception {
		String responseBody = mockMvc.perform(get("/api/test/unexpected"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.status").value(500))
				.andExpect(jsonPath("$.error").value("Internal Server Error"))
				.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
				.andExpect(jsonPath("$.message").value("An unexpected error occurred"))
				.andExpect(jsonPath("$.fieldErrors").doesNotExist())
				.andReturn()
				.getResponse()
				.getContentAsString();

		assertThat(responseBody)
				.doesNotContain("SELECT")
				.doesNotContain("sk-12345")
				.doesNotContain("RuntimeException")
				.doesNotContain("TestProbeController");
	}

	@RestController
	static class TestProbeController {

		@GetMapping("/api/test/api-exception")
		String apiException() {
			throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Daily limit exceeded");
		}

		@PostMapping("/api/test/body")
		String validBody(@Valid @RequestBody TestPayload payload) {
			return payload.name();
		}

		@GetMapping("/api/test/validated-param")
		String validatedParam(@RequestParam("limit") @Min(1) int limit) {
			return String.valueOf(limit);
		}

		@GetMapping("/api/test/type-mismatch")
		String typeMismatch(@RequestParam("id") Integer id) {
			return String.valueOf(id);
		}

		@GetMapping("/api/test/missing-param")
		String missingParam(@RequestParam("name") String name) {
			return name;
		}

		@GetMapping("/api/test/unexpected")
		String unexpected() {
			throw new RuntimeException("SELECT * FROM users; secret=sk-12345");
		}
	}

	record TestPayload(
			@NotBlank String name,
			@Min(1) int count
	) {
	}
}
