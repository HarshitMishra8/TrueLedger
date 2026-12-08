package com.trueledger.common.error;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.MismatchedInputException;

/**
 * Turns every exception into an RFC 9457 {@link ProblemDetail} response with a stable
 * {@code code} property (see {@link ErrorCode}).
 *
 * <p>Example body:
 * <pre>
 * { "type": "about:blank", "title": "Account not found", "status": 404,
 *   "detail": "Account 0193... was not found", "instance": "/api/v1/accounts/0193...",
 *   "code": "ACCOUNT_NOT_FOUND" }
 * </pre>
 *
 * <p>Rule: never leak internals. Expected failures ({@link ApiException}) carry a
 * client-safe message. Anything else is logged in full on the server and returned to the
 * client as a generic {@code INTERNAL_ERROR}, with no SQL, class names or stack traces.
 *
 * <p>Extends {@link ResponseEntityExceptionHandler}, which already maps Spring MVC's own
 * exceptions (bad JSON, unknown URL, wrong method, ...) to ProblemDetail; we only add the
 * {@code code} and replace messages that could echo internals.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    static final String CODE = "code";
    static final String ERRORS = "errors";

    /** One invalid field in a request body, e.g. {@code {"field":"currency","message":"..."}}. */
    public record FieldViolation(String field, String message) {
    }

    // ---------------------------------------------------------------- our own exceptions

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> handleApiException(ApiException ex) {
        return problem(ex.errorCode(), ex.getMessage());
    }

    /**
     * Could not get a row lock in time (lock_timeout, SQLSTATE 55P03) or was chosen as a
     * deadlock victim (40P01). The transaction rolled back, so nothing changed: 409, retry.
     * With ordered locking deadlocks should not happen; if this is logged often, investigate.
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    ResponseEntity<ProblemDetail> handleLockFailure(PessimisticLockingFailureException ex) {
        log.warn("Lock conflict, request rejected for retry: {}", ex.getMostSpecificCause().getMessage());
        return problem(ErrorCode.CONCURRENCY_CONFLICT,
                "The request conflicted with a concurrent operation and was not applied; please retry");
    }

    /** Last resort: a bug or infrastructure failure. Log everything, reveal nothing. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        log.error("Unhandled exception", ex);
        return problem(ErrorCode.INTERNAL_ERROR, "An unexpected error occurred");
    }

    // ---------------------------------------------------------------- Spring MVC exceptions

    /** {@code @Valid} request body failed Bean Validation: list every bad field. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<FieldViolation> violations = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> new FieldViolation(fe.getField(), Objects.requireNonNullElse(fe.getDefaultMessage(), "is invalid")))
                .sorted(Comparator.comparing(FieldViolation::field).thenComparing(FieldViolation::message))
                .toList();
        ProblemDetail body = problemDetail(ErrorCode.VALIDATION_FAILED, "Request has invalid fields");
        body.setProperty(ERRORS, violations);
        return ResponseEntity.status(body.getStatus()).headers(headers).body(body);
    }

    /** Constraint annotations on {@code @RequestParam}/{@code @PathVariable}, e.g. {@code @Max(100) int limit}. */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<FieldViolation> violations = ex.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream().map(error -> new FieldViolation(
                        Objects.requireNonNullElse(result.getMethodParameter().getParameterName(), "parameter"),
                        Objects.requireNonNullElse(error.getDefaultMessage(), "is invalid"))))
                .sorted(Comparator.comparing(FieldViolation::field).thenComparing(FieldViolation::message))
                .toList();
        ProblemDetail body = problemDetail(ErrorCode.VALIDATION_FAILED, "Request has invalid parameters");
        body.setProperty(ERRORS, violations);
        return ResponseEntity.status(body.getStatus()).headers(headers).body(body);
    }

    /** Missing body, invalid JSON, or a value of the wrong JSON type (e.g. a number for "amount"). */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        // ex.getMessage() can contain parser internals and the raw input; never send it.
        // We only name the field, taken from Jackson's structured path (not from a message).
        String detail = jsonFieldPath(ex)
                .map(path -> "Field '" + path + "' is missing a valid value or has the wrong JSON type")
                .orElse("Request body is missing or is not valid JSON");
        ProblemDetail body = problemDetail(ErrorCode.MALFORMED_REQUEST, detail);
        return ResponseEntity.status(body.getStatus()).headers(headers).body(body);
    }

    /** "amount" or "items[2].amount", if the failure is a type mismatch on a known field. */
    private static Optional<String> jsonFieldPath(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof MismatchedInputException mie && !mie.getPath().isEmpty()) {
                StringBuilder path = new StringBuilder();
                for (JacksonException.Reference ref : mie.getPath()) {
                    if (ref.getPropertyName() != null) {
                        path.append(path.isEmpty() ? "" : ".").append(ref.getPropertyName());
                    } else if (ref.getIndex() >= 0) {
                        path.append('[').append(ref.getIndex()).append(']');
                    }
                }
                return path.isEmpty() ? Optional.empty() : Optional.of(path.toString());
            }
        }
        return Optional.empty();
    }

    /** A path/query parameter could not be converted, e.g. {@code /accounts/not-a-uuid}. */
    @Override
    protected ResponseEntity<Object> handleTypeMismatch(
            TypeMismatchException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String name = ex instanceof MethodArgumentTypeMismatchException m ? m.getName() : ex.getPropertyName();
        // The default detail echoes the raw input value; we name the parameter only.
        ProblemDetail body = problemDetail(ErrorCode.VALIDATION_FAILED, "Parameter '" + name + "' has an invalid format");
        return ResponseEntity.status(body.getStatus()).headers(headers).body(body);
    }

    /**
     * Every other Spring MVC exception (404 unknown URL, 405, 415, ...) ends up here.
     * For those, {@code body} is still null: the framework builds the ProblemDetail inside
     * {@code super.handleExceptionInternal}. So we let it do that first, then attach our code.
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
        if (response != null && response.getBody() instanceof ProblemDetail pd
                && (pd.getProperties() == null || !pd.getProperties().containsKey(CODE))) {
            pd.setProperty(CODE, codeForStatus(response.getStatusCode().value()).name());
        }
        return response;
    }

    // ---------------------------------------------------------------- helpers

    private static ResponseEntity<ProblemDetail> problem(ErrorCode code, String detail) {
        ProblemDetail body = problemDetail(code, detail);
        return ResponseEntity.status(body.getStatus()).body(body);
    }

    private static ProblemDetail problemDetail(ErrorCode code, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(code.httpStatus()), detail);
        body.setTitle(code.title());
        body.setProperty(CODE, code.name());
        return body;
    }

    private static ErrorCode codeForStatus(int status) {
        return switch (status) {
            case 400 -> ErrorCode.MALFORMED_REQUEST;
            case 404 -> ErrorCode.RESOURCE_NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
            default -> status >= 500 ? ErrorCode.INTERNAL_ERROR : ErrorCode.MALFORMED_REQUEST;
        };
    }
}
