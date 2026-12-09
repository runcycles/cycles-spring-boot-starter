package io.runcycles.client.java.spring.model;

import java.util.Map;

/**
 * Uniform wrapper for all Cycles API responses, distinguishing between
 * successful results, HTTP-level errors, and transport-level failures.
 *
 * <p>Use the static factory methods ({@link #success}, {@link #httpError},
 * {@link #transportError}) to create instances. Query methods like
 * {@link #is2xx()}, {@link #is4xx()}, {@link #is5xx()}, and
 * {@link #isTransportError()} enable branching on response category
 * without inspecting raw status codes.
 *
 * @param <T> the response body type (typically {@code Map<String, Object>})
 */
public class CyclesResponse<T> {
    private final int status;
    private final T body;
    private final String errorMessage;
    private final boolean transportError;
    private final Throwable transportException;
    private final Integer retryAfterMs;
    private final Long dateMs;
    private final boolean bodyUnreadable;

    private CyclesResponse(int status,
                           T body,
                           String errorMessage,
                           boolean transportError,
                           Throwable transportException,
                           Integer retryAfterMs,
                           Long dateMs) {
        this(status, body, errorMessage, transportError, transportException, retryAfterMs, dateMs, false);
    }

    private CyclesResponse(int status,
                           T body,
                           String errorMessage,
                           boolean transportError,
                           Throwable transportException,
                           Integer retryAfterMs,
                           Long dateMs,
                           boolean bodyUnreadable) {
        this.bodyUnreadable = bodyUnreadable;
        this.status = status;
        this.body = body;
        this.errorMessage = errorMessage;
        this.transportError = transportError;
        this.transportException = transportException;
        this.retryAfterMs = retryAfterMs;
        this.dateMs = dateMs;
    }

    /**
     * Creates a successful response with the given HTTP status and body.
     *
     * @param status the HTTP status code
     * @param body   the response body
     * @param <T>    the body type
     * @return a new success response
     */
    public static <T> CyclesResponse<T> success(int status, T body) {
        return new CyclesResponse<>(status, body, null, false, null, null, null);
    }

    /**
     * Creates a successful response that also carries the server's {@code Date}
     * response header parsed to epoch milliseconds.
     *
     * @param status the HTTP status code
     * @param body   the response body
     * @param dateMs the {@code Date} header in epoch milliseconds, or {@code null}
     * @param <T>    the body type
     * @return a new success response
     */
    public static <T> CyclesResponse<T> success(int status, T body, Long dateMs) {
        return new CyclesResponse<>(status, body, null, false, null, null, dateMs);
    }

    /**
     * Creates an HTTP-error response (4xx/5xx) with the error message and body.
     *
     * @param status       the HTTP status code
     * @param errorMessage the error message
     * @param body         the response body
     * @param <T>          the body type
     * @return a new HTTP-error response
     */
    public static <T> CyclesResponse<T> httpError(int status, String errorMessage, T body) {
        return new CyclesResponse<>(status, body, errorMessage, false, null, null, null);
    }

    /**
     * Creates an HTTP-error response (4xx/5xx) that also carries the server's
     * {@code Retry-After} header converted to milliseconds.
     *
     * @param status       the HTTP status code
     * @param errorMessage the error message
     * @param body         the response body
     * @param retryAfterMs the {@code Retry-After} header in milliseconds, or {@code null}
     * @param <T>          the body type
     * @return a new HTTP-error response
     */
    public static <T> CyclesResponse<T> httpError(int status, String errorMessage, T body, Integer retryAfterMs) {
        return new CyclesResponse<>(status, body, errorMessage, false, null, retryAfterMs, null);
    }

    /**
     * Creates an HTTP error response whose body could not be read; see
     * {@link #isBodyUnreadable()}.
     *
     * @param status       the HTTP status code
     * @param errorMessage the error message
     * @param body         the stand-in error body
     * @param retryAfterMs the {@code Retry-After} delay in milliseconds, or {@code null}
     * @param <T>          the body type
     * @return a new HTTP error response marked as having an unreadable body
     */
    public static <T> CyclesResponse<T> httpErrorUnreadableBody(int status, String errorMessage, T body,
                                                                 Integer retryAfterMs) {
        return new CyclesResponse<>(status, body, errorMessage, false, null, retryAfterMs, null, true);
    }

    /**
     * Returns whether this is an HTTP error whose body could not be read (non-JSON,
     * invalid content type, malformed or oversized). The status is the server's; the
     * body is a client-built stand-in with error code {@code UNKNOWN}. Retry logic
     * treats such responses as transient: the outcome of the request is not known.
     *
     * @return {@code true} if the error body was unreadable
     */
    public boolean isBodyUnreadable() {
        return bodyUnreadable;
    }

    /**
     * Creates a transport-error response (e.g. connection timeout, DNS failure).
     *
     * @param ex  the transport exception
     * @param <T> the body type
     * @return a new transport-error response
     */
    public static <T> CyclesResponse<T> transportError(Throwable ex) {
        String message = ex != null ? ex.getMessage() : "Unknown transport error";
        return new CyclesResponse<>(-1, null, message, true, ex, null, null);
    }

    /**
     * Extracts a string attribute from the body map.
     *
     * @param key the attribute key
     * @return the string value, or {@code null}
     */
    public String getBodyAttributeAsString(String key) {
        if (key != null && body != null && body instanceof Map<?, ?> map) {
            Object value = map.get(key);
            return value != null ? String.valueOf(value) : null;
        }
        return null;
    }

    /**
     * Returns whether the response status is in the 2xx range.
     *
     * @return {@code true} if successful
     */
    public boolean is2xx() {
        return status >= 200 && status < 300;
    }

    /**
     * Returns whether the response status is in the 4xx range.
     *
     * @return {@code true} if a client error
     */
    public boolean is4xx() {
        return status >= 400 && status < 500;
    }

    /**
     * Returns whether the response status is in the 5xx range.
     *
     * @return {@code true} if a server error
     */
    public boolean is5xx() {
        return status >= 500 && status < 600;
    }

    /**
     * Returns whether this is a transport-level error.
     *
     * @return {@code true} if the request failed at the transport layer
     */
    public boolean isTransportError() {
        return transportError;
    }

    /**
     * Returns the HTTP status code.
     *
     * @return the status code, or {@code -1} for transport errors
     */
    public int getStatus() {
        return status;
    }

    /**
     * Returns the response body.
     *
     * @return the body, or {@code null} for transport errors
     */
    public T getBody() {
        return body;
    }

    /**
     * Returns the error message.
     *
     * @return the error message, or {@code null} for successful responses
     */
    public String getErrorMessage() {
        return errorMessage;
    }

    /**
     * Returns the transport exception.
     *
     * @return the exception, or {@code null} if not a transport error
     */
    public Throwable getTransportException() {
        return transportException;
    }

    /**
     * Returns the server's {@code Retry-After} header (seconds, per spec) converted
     * to milliseconds. Servers send this on 429 {@code LIMIT_EXCEEDED} rate-limit
     * responses (runtime spec v0.1.25.12).
     *
     * @return the retry-after delay in milliseconds, or {@code null} when absent
     */
    public Integer getRetryAfterMs() {
        return retryAfterMs;
    }

    /**
     * Returns the server's {@code Date} response header parsed to epoch milliseconds.
     * Captured on successful (2xx) responses only. Per RFC 9110 this is a
     * whole-second, best-effort origination timestamp that intermediaries may
     * replace, and it is not guaranteed to share a clock with body fields like
     * {@code expires_at_ms} — so it must never be used as a lease-scheduling
     * correctness input. Heartbeats use {@code remaining_ttl_ms} when present
     * and the documented monotonic fallback otherwise.
     *
     * @return the {@code Date} header in epoch milliseconds, or {@code null} when
     *         absent or unparseable
     */
    public Long getDateMs() {
        return dateMs;
    }

    /**
     * Parses the body as a typed {@link ErrorResponse} if this is an error response.
     *
     * @return the parsed error response, or {@code null} if the body does not
     *         contain a recognizable error envelope
     */
    @SuppressWarnings("unchecked")
    public ErrorResponse getErrorResponse() {
        if (body instanceof Map<?, ?> map) {
            return ErrorResponse.fromMap((Map<String, Object>) map);
        }
        return null;
    }

    @Override
    public String toString() {
        return "CyclesResponse{" +
                "status=" + status +
                ", body=" + body +
                ", errorMessage='" + errorMessage + '\'' +
                ", transportError=" + transportError +
                ", transportException=" + transportException +
                '}';
    }
}
