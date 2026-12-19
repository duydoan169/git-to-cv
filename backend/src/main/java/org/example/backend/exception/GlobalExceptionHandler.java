package org.example.backend.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.example.backend.model.dto.response.ErrorResponse;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final String INTERNAL_ERROR_MESSAGE = "An unexpected error occurred";
	private static final String VALIDATION_ERROR_CODE = "VALIDATION_ERROR";
	private static final String INTERNAL_ERROR_CODE = "INTERNAL_ERROR";

	@ExceptionHandler(ApiException.class)
	public ResponseEntity<ErrorResponse> handleApiException(ApiException ex, HttpServletRequest request) {
		return buildResponse(ex.getStatus(), ex.getCode(), ex.getMessage(), request, null);
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ErrorResponse> handleMethodArgumentNotValid(
			MethodArgumentNotValidException ex,
			HttpServletRequest request
	) {
		Map<String, String> fieldErrors = new LinkedHashMap<>();
		for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
			String message = fieldError.getDefaultMessage() != null
					? fieldError.getDefaultMessage()
					: "Invalid value";
			fieldErrors.putIfAbsent(fieldError.getField(), message);
		}
		String summary = "Validation failed for " + fieldErrors.size() + " field(s)";
		return buildResponse(HttpStatus.BAD_REQUEST, VALIDATION_ERROR_CODE, summary, request, fieldErrors);
	}

	@ExceptionHandler(HandlerMethodValidationException.class)
	public ResponseEntity<ErrorResponse> handleHandlerMethodValidation(
			HandlerMethodValidationException ex,
			HttpServletRequest request
	) {
		if (ex.isForReturnValue()) {
			log.error("Return value validation failed for {}: {}", request.getRequestURI(), ex.getMessage(), ex);
			return buildResponse(
					HttpStatus.INTERNAL_SERVER_ERROR,
					INTERNAL_ERROR_CODE,
					INTERNAL_ERROR_MESSAGE,
					request,
					null
			);
		}

		Map<String, String> fieldErrors = new LinkedHashMap<>();
		for (ParameterValidationResult result : ex.getParameterValidationResults()) {
			String paramName = result.getMethodParameter().getParameterName();
			if (paramName == null || paramName.isBlank()) {
				paramName = "arg" + result.getMethodParameter().getParameterIndex();
			}
			for (MessageSourceResolvable error : result.getResolvableErrors()) {
				String message = error.getDefaultMessage() != null
						? error.getDefaultMessage()
						: "Invalid value";
				fieldErrors.putIfAbsent(paramName, message);
			}
		}

		String summary = fieldErrors.isEmpty()
				? "Validation failed"
				: "Validation failed for " + fieldErrors.size() + " parameter(s)";
		return buildResponse(HttpStatus.BAD_REQUEST, VALIDATION_ERROR_CODE, summary, request, fieldErrors);
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<ErrorResponse> handleConstraintViolation(
			ConstraintViolationException ex,
			HttpServletRequest request
	) {
		log.error("Internal constraint violation for {}", request.getRequestURI(), ex);
		return buildResponse(
				HttpStatus.INTERNAL_SERVER_ERROR,
				INTERNAL_ERROR_CODE,
				INTERNAL_ERROR_MESSAGE,
				request,
				null
		);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ErrorResponse> handleHttpMessageNotReadable(
			HttpMessageNotReadableException ex,
			HttpServletRequest request
	) {
		return buildResponse(
				HttpStatus.BAD_REQUEST,
				"MALFORMED_REQUEST",
				"Malformed or unreadable request body",
				request,
				null
		);
	}

	@ExceptionHandler(MethodArgumentTypeMismatchException.class)
	public ResponseEntity<ErrorResponse> handleMethodArgumentTypeMismatch(
			MethodArgumentTypeMismatchException ex,
			HttpServletRequest request
	) {
		String message = "Invalid value for parameter '" + ex.getName() + "'";
		return buildResponse(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", message, request, null);
	}

	@ExceptionHandler(MissingServletRequestParameterException.class)
	public ResponseEntity<ErrorResponse> handleMissingServletRequestParameter(
			MissingServletRequestParameterException ex,
			HttpServletRequest request
	) {
		String message = "Required parameter '" + ex.getParameterName() + "' is missing";
		return buildResponse(HttpStatus.BAD_REQUEST, "MISSING_PARAMETER", message, request, null);
	}

	@ExceptionHandler(NoResourceFoundException.class)
	public ResponseEntity<ErrorResponse> handleNoResourceFound(
			NoResourceFoundException ex,
			HttpServletRequest request
	) {
		return buildResponse(HttpStatus.NOT_FOUND, "NOT_FOUND", "Resource not found", request, null);
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ErrorResponse> handleUnexpectedException(
			Exception ex,
			HttpServletRequest request
	) {
		log.error("Unhandled exception for {}", request.getRequestURI(), ex);
		return buildResponse(
				HttpStatus.INTERNAL_SERVER_ERROR,
				INTERNAL_ERROR_CODE,
				INTERNAL_ERROR_MESSAGE,
				request,
				null
		);
	}

	private ResponseEntity<ErrorResponse> buildResponse(
			HttpStatus status,
			String code,
			String message,
			HttpServletRequest request,
			Map<String, String> fieldErrors
	) {
		ErrorResponse body = ErrorResponse.builder()
				.timestamp(LocalDateTime.now(ZoneOffset.UTC))
				.status(status.value())
				.error(status.getReasonPhrase())
				.message(message)
				.path(request.getRequestURI())
				.fieldErrors(fieldErrors != null && !fieldErrors.isEmpty() ? fieldErrors : null)
				.code(code)
				.build();
		return ResponseEntity.status(status).body(body);
	}
}
