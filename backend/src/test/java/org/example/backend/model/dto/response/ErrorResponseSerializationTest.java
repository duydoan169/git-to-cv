package org.example.backend.model.dto.response;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorResponseSerializationTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

	@Test
	void omitsNullOptionalFields() {
		ErrorResponse response = ErrorResponse.builder()
				.timestamp(LocalDateTime.of(2026, 12, 19, 6, 0, 0))
				.status(404)
				.error("Not Found")
				.message("Resource not found")
				.path("/api/missing")
				.build();

		JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(response));

		assertThat(json.has("timestamp")).isTrue();
		assertThat(json.get("status").asInt()).isEqualTo(404);
		assertThat(json.get("error").asString()).isEqualTo("Not Found");
		assertThat(json.get("message").asString()).isEqualTo("Resource not found");
		assertThat(json.get("path").asString()).isEqualTo("/api/missing");
		assertThat(json.has("fieldErrors")).isFalse();
		assertThat(json.has("code")).isFalse();
	}

	@Test
	void includesOptionalFieldsWhenPresent() {
		ErrorResponse response = ErrorResponse.builder()
				.timestamp(LocalDateTime.of(2026, 12, 19, 6, 0, 0))
				.status(400)
				.error("Bad Request")
				.message("Validation failed for 1 field(s)")
				.path("/api/items")
				.code("VALIDATION_ERROR")
				.fieldErrors(Map.of("name", "must not be blank"))
				.build();

		JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(response));

		assertThat(json.get("code").asString()).isEqualTo("VALIDATION_ERROR");
		assertThat(json.get("fieldErrors").get("name").asString()).isEqualTo("must not be blank");
	}

	@Test
	void serializesUtcTimestampAccurately() {
		LocalDateTime before = LocalDateTime.now(ZoneOffset.UTC);
		ErrorResponse response = ErrorResponse.builder()
				.timestamp(LocalDateTime.now(ZoneOffset.UTC))
				.status(500)
				.error("Internal Server Error")
				.message("An unexpected error occurred")
				.path("/api/error")
				.code("INTERNAL_ERROR")
				.build();
		LocalDateTime after = LocalDateTime.now(ZoneOffset.UTC);

		assertThat(response.getTimestamp()).isBetween(before, after);

		JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(response));
		LocalDateTime parsed = LocalDateTime.parse(json.get("timestamp").asString());
		assertThat(parsed).isBetween(before, after);
	}
}
