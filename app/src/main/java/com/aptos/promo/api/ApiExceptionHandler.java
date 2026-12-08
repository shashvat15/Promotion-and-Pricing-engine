package com.aptos.promo.api;

import com.aptos.promo.application.ConflictException;
import com.aptos.promo.application.InvalidSimulationException;
import com.aptos.promo.application.NotFoundException;
import com.aptos.promo.pricing.compile.InvalidRuleSetException;
import com.aptos.promo.pricing.core.InvariantViolationException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;

/** Maps failures to the documented status codes. Never leaks a stack trace or a half-computed price. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final Counter invariantViolations;

    public ApiExceptionHandler(MeterRegistry meters) {
        this.invariantViolations = Counter.builder("pricing.invariant.violations")
                .description("Prices refused by the invariant guard; any non-zero value is a bug")
                .register(meters);
    }

    @ExceptionHandler(InvalidRuleSetException.class)
    ResponseEntity<ApiError> invalidRuleSet(InvalidRuleSetException e) {
        return status(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_RULE_SET", "rule set is invalid", e.errors());
    }

    @ExceptionHandler(InvalidRequestException.class)
    ResponseEntity<ApiError> invalidRequest(InvalidRequestException e) {
        return status(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_REQUEST", "request is invalid", e.errors());
    }

    @ExceptionHandler(InvalidSimulationException.class)
    ResponseEntity<ApiError> invalidSimulation(InvalidSimulationException e) {
        return status(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_REQUEST", e.getMessage(), List.of(e.getMessage()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingRequestHeaderException.class})
    ResponseEntity<ApiError> malformed(Exception e) {
        return status(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "request body or path is not valid JSON of the expected shape", List.of());
    }

    @ExceptionHandler(NotFoundException.class)
    ResponseEntity<ApiError> notFound(NotFoundException e) {
        return status(HttpStatus.NOT_FOUND, "NOT_FOUND", e.getMessage(), List.of());
    }

    @ExceptionHandler(ConflictException.class)
    ResponseEntity<ApiError> conflict(ConflictException e) {
        return status(HttpStatus.CONFLICT, e.code(), e.getMessage(), List.of());
    }

    /** No in-memory fallback: without the database we cannot store quotes or protect limits. */
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiError> databaseDown(DataAccessException e) {
        log.warn("database unavailable: {}", e.getMessage());
        return status(HttpStatus.SERVICE_UNAVAILABLE, "DATABASE_UNAVAILABLE", "try again shortly", List.of());
    }

    @ExceptionHandler(InvariantViolationException.class)
    ResponseEntity<ApiError> invariantViolation(InvariantViolationException e) {
        invariantViolations.increment();
        log.error("invariant violation, price refused: {}", e.getMessage());
        return status(HttpStatus.INTERNAL_SERVER_ERROR, "INVARIANT_VIOLATION", "price could not be verified", List.of());
    }

    private static ResponseEntity<ApiError> status(HttpStatus status, String code, String message, List<String> errors) {
        return ResponseEntity.status(status).body(new ApiError(code, message, errors));
    }
}
