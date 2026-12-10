package com.emi.research_agent.api;

import com.emi.research_agent.orchestrator.RunNotFoundException;
import com.emi.research_agent.orchestrator.RunStateConflictException;
import com.emi.research_agent.orchestrator.InvalidRunInputException;
import com.emi.research_agent.trace.SecretRedactor;
import jakarta.validation.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.net.URI;

/** Converts API failures to stable Problem Details responses. */
@RestControllerAdvice
@RequiredArgsConstructor
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private final SecretRedactor secretRedactor;

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            ConstraintViolationException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class, HandlerMethodValidationException.class,
            InvalidRunInputException.class})
    ResponseEntity<ProblemDetail> badRequest(Exception exception) {
        return problem(HttpStatus.BAD_REQUEST, "validation-error", "Invalid request",
                "The request is invalid or contains values outside the allowed range.");
    }

    @ExceptionHandler(RunNotFoundException.class)
    ResponseEntity<ProblemDetail> notFound(RunNotFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, "run-not-found", "Run not found", exception.getMessage());
    }

    @ExceptionHandler(RunStateConflictException.class)
    ResponseEntity<ProblemDetail> conflict(RunStateConflictException exception) {
        return problem(HttpStatus.CONFLICT, "invalid-run-state", "Run state conflict", exception.getMessage());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception exception) {
        if (exception instanceof ErrorResponse errorResponse) {
            HttpStatus status = HttpStatus.resolve(errorResponse.getStatusCode().value());
            HttpStatus resolved = status == null ? HttpStatus.BAD_REQUEST : status;
            String title = errorResponse.getBody().getTitle() != null
                    ? errorResponse.getBody().getTitle()
                    : resolved.getReasonPhrase();
            String detail = errorResponse.getBody().getDetail() != null
                    ? errorResponse.getBody().getDetail()
                    : resolved.getReasonPhrase();
            return problem(resolved, "http-" + resolved.value(), title, detail);
        }
        log.error("Unexpected API error: {}", secretRedactor.redact(exception.getMessage()));
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal-error", "Internal server error",
                "The request could not be completed.");
    }

    private ResponseEntity<ProblemDetail> problem(
            HttpStatus status,
            String type,
            String title,
            String detail
    ) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setType(URI.create("urn:company-research-agent:problem:" + type));
        body.setTitle(title);
        return ResponseEntity.status(status)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                .body(body);
    }
}
