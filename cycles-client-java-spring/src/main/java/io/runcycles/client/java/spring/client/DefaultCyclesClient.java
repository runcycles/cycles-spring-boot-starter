package io.runcycles.client.java.spring.client;

import io.runcycles.client.java.spring.model.CyclesResponse;
import io.runcycles.client.java.spring.model.ErrorResponse;
import io.runcycles.client.java.spring.util.Constants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.lang.reflect.Method;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * Default {@link CyclesClient} implementation backed by Spring {@link WebClient}.
 *
 * <p>Communicates with the Cycles API over HTTP, automatically extracting idempotency
 * keys from request bodies and mapping responses into {@link CyclesResponse} instances.
 * Transport errors are captured rather than thrown, allowing callers to handle them
 * uniformly via {@link CyclesResponse#isTransportError()}.
 */
public class DefaultCyclesClient implements CyclesClient {
    private static final Logger LOG = LoggerFactory.getLogger(DefaultCyclesClient.class);
    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {};

    private final WebClient webClient;

    /**
     * Creates a new client backed by the given WebClient.
     *
     * @param webClient the pre-configured WebClient for Cycles API calls
     */
    public DefaultCyclesClient(WebClient webClient) {
        this.webClient = webClient;
    }

    // ---- Core reservation lifecycle ----

    @Override
    public CyclesResponse<Map<String, Object>> createReservation(Object body) {
        LOG.debug("Executing reservation create via cycles remote service");
        return executePost("/v1/reservations", null, body);
    }

    @Override
    public CyclesResponse<Map<String, Object>> commitReservation(String reservationId, Object body) {
        return executePost("/v1/reservations/{reservation_id}/commit", reservationId, body);
    }

    @Override
    public CyclesResponse<Map<String, Object>> releaseReservation(String reservationId, Object body) {
        return executePost("/v1/reservations/{reservation_id}/release", reservationId, body);
    }

    @Override
    public CyclesResponse<Map<String, Object>> extendReservation(String reservationId, Object body) {
        return executePost("/v1/reservations/{reservation_id}/extend", reservationId, body);
    }

    // ---- Optional endpoints ----

    @Override
    public CyclesResponse<Map<String, Object>> decide(Object body) {
        LOG.debug("Executing decide via cycles remote service");
        return executePost("/v1/decide", null, body);
    }

    @Override
    public CyclesResponse<Map<String, Object>> listReservations(Map<String, String> queryParams) {
        LOG.debug("Listing reservations: queryParams={}", queryParams);
        return executeGet("/v1/reservations", null, queryParams);
    }

    @Override
    public CyclesResponse<Map<String, Object>> getReservation(String reservationId) {
        LOG.debug("Getting reservation: reservationId={}", reservationId);
        return executeGet("/v1/reservations/{reservation_id}", reservationId, null);
    }

    @Override
    public CyclesResponse<Map<String, Object>> getBalances(Map<String, String> queryParams) {
        LOG.debug("Querying balances: queryParams={}", queryParams);
        return executeGet("/v1/balances", null, queryParams);
    }

    @Override
    public CyclesResponse<Map<String, Object>> createEvent(Object body) {
        LOG.debug("Creating event via cycles remote service");
        return executePost("/v1/events", null, body);
    }

    // ---- HTTP helpers ----

    private CyclesResponse<Map<String, Object>> executePost(String uri, String pathParam, Object body) {
        LOG.debug("Started executing POST: uri={}, pathParam={}", uri, pathParam);
        try {
            String idempotencyKey = extractIdempotencyKey(body);

            WebClient.RequestHeadersSpec<?> request = webClient.post()
                    .uri(uriBuilder -> {
                        if (pathParam != null) {
                            return uriBuilder.path(uri).build(pathParam);
                        }
                        return uriBuilder.path(uri).build();
                    })
                    .headers(headers -> {
                        if (idempotencyKey != null) {
                            headers.set(Constants.X_IDEMPOTENCY_KEY_HEADER, idempotencyKey);
                        }
                    })
                    .bodyValue(body);

            return exchangeAndMap(request);

        } catch (Exception ex) {
            LOG.error("Failed to execute POST: uri={}, pathParam={}", uri, pathParam, ex);
            return CyclesResponse.transportError(ex);
        } finally {
            LOG.debug("Finished POST: uri={}, pathParam={}", uri, pathParam);
        }
    }

    private CyclesResponse<Map<String, Object>> executeGet(String uri, String pathParam,
                                                           Map<String, String> queryParams) {
        LOG.debug("Started executing GET: uri={}, pathParam={}, queryParams={}", uri, pathParam, queryParams);
        try {
            WebClient.RequestHeadersSpec<?> request = webClient.get()
                    .uri(uriBuilder -> {
                        uriBuilder.path(uri);
                        if (queryParams != null) {
                            queryParams.forEach(uriBuilder::queryParam);
                        }
                        if (pathParam != null) {
                            return uriBuilder.build(pathParam);
                        }
                        return uriBuilder.build();
                    });

            return exchangeAndMap(request);

        } catch (Exception ex) {
            LOG.error("Failed to execute GET: uri={}, pathParam={}", uri, pathParam, ex);
            return CyclesResponse.transportError(ex);
        } finally {
            LOG.debug("Finished GET: uri={}, pathParam={}", uri, pathParam);
        }
    }

    private CyclesResponse<Map<String, Object>> exchangeAndMap(WebClient.RequestHeadersSpec<?> request) {
        return request.exchangeToMono(response ->
                decodeBody(response)
                        .map(decoded -> {
                            Map<String, Object> responseBody = decoded.body();
                            int status = response.statusCode().value();
                            if (response.statusCode().is2xxSuccessful()) {
                                Long dateMs = parseDateMs(
                                        response.headers().asHttpHeaders().getFirst("Date"));
                                return CyclesResponse.success(status, responseBody, dateMs);
                            }
                            // Use structured ErrorResponse parsing for consistent error extraction
                            ErrorResponse errorResponse = ErrorResponse.fromMap(responseBody);
                            String errorMessage;
                            if (errorResponse != null && errorResponse.getMessage() != null) {
                                errorMessage = errorResponse.getMessage();
                            } else if (responseBody.get("error") != null) {
                                errorMessage = String.valueOf(responseBody.get("error"));
                            } else {
                                errorMessage = "HTTP " + status;
                            }
                            Integer retryAfterMs = parseRetryAfterMs(
                                    response.headers().asHttpHeaders().getFirst("Retry-After"));
                            if (decoded.unreadable()) {
                                return CyclesResponse.httpErrorUnreadableBody(
                                        status, errorMessage, responseBody, retryAfterMs);
                            }
                            return CyclesResponse.httpError(status, errorMessage, responseBody, retryAfterMs);
                        })
        ).block();
    }

    /**
     * Error code reported for a non-2xx response whose body could not be read. It is
     * the same code {@link io.runcycles.client.java.spring.model.ErrorCode#fromString}
     * yields for a code this client does not recognize, so callers keep their
     * unknown-code handling: a commit is retried rather than released, and a
     * reservation {@code 409} is still a denial.
     */
    static final String UNDECODABLE_ERROR_CODE = "UNKNOWN";

    /**
     * Error code reported for an unreadable {@code 410}. The protocol returns 410
     * only with {@code RESERVATION_EXPIRED}, so the status alone establishes expiry
     * and callers take their expired-commit path (the {@code POST /v1/events}
     * fallback) instead of retrying the commit.
     */
    static final String UNDECODABLE_410_ERROR_CODE = "RESERVATION_EXPIRED";

    /**
     * Decodes the response body as a JSON object. For a non-2xx response whose body
     * cannot be read (non-JSON proxy page, wrong or invalid content type, malformed
     * JSON, a body over the codec size limit, or a failure while reading it) the
     * response keeps its HTTP status, with error code {@value #UNDECODABLE_ERROR_CODE}
     * ({@value #UNDECODABLE_410_ERROR_CODE} for a {@code 410}),
     * instead of becoming a transport error: a {@code 409} stays a {@code 409} and is
     * not mistaken for an unreachable server. A 2xx body that cannot be decoded is
     * still reported as a transport error.
     */
    private static Mono<DecodedBody> decodeBody(
            org.springframework.web.reactive.function.client.ClientResponse response) {
        // Deferred so that exceptions raised while resolving the content type are
        // delivered as error signals rather than thrown from this method.
        Mono<DecodedBody> body = Mono.defer(() -> response.bodyToMono(MAP_TYPE))
                .map(map -> new DecodedBody(map, false))
                .defaultIfEmpty(new DecodedBody(Map.of(), false));
        if (response.statusCode().is2xxSuccessful()) {
            return body;
        }
        int status = response.statusCode().value();
        String code = status == 410 ? UNDECODABLE_410_ERROR_CODE : UNDECODABLE_ERROR_CODE;
        return body.onErrorResume(Exception.class, ex -> {
            LOG.warn("Could not read HTTP {} error body; reporting error code {}: {}",
                    status, code, ex.toString());
            return Mono.just(new DecodedBody(Map.of(
                    "error", code,
                    "message", "HTTP " + status + " response body could not be decoded"), true));
        });
    }

    /** A decoded response body, and whether it stands in for a body that could not be read. */
    private record DecodedBody(Map<String, Object> body, boolean unreadable) {}

    /**
     * Parses a {@code Retry-After} header value (integer seconds, per spec) into
     * milliseconds. The HTTP-date form is not used by the spec and is ignored, as
     * are negative values. Values that cannot be represented exactly by the
     * response model are rejected rather than shortened: retrying earlier than
     * the server requested would violate the throttle.
     */
    private static Integer parseRetryAfterMs(String headerValue) {
        if (headerValue == null) {
            return null;
        }
        String value = headerValue.trim();
        if (!value.matches("^[0-9]+$")) {
            return null;
        }
        try {
            long seconds = Long.parseLong(value);
            long ms = Math.multiplyExact(seconds, 1000L);
            if (ms > Integer.MAX_VALUE) {
                return null;
            }
            return (int) ms;
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    /**
     * Parses an RFC 1123 {@code Date} response header into epoch milliseconds.
     * Absent or malformed values return {@code null} — callers fall back to
     * behavior that does not depend on the server timestamp.
     */
    private static Long parseDateMs(String headerValue) {
        if (headerValue == null) {
            return null;
        }
        try {
            return ZonedDateTime.parse(headerValue.trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli();
        } catch (DateTimeParseException e) {
            LOG.debug("Ignoring unparseable Date response header: {}", headerValue);
            return null;
        }
    }

    private String extractIdempotencyKey(Object body) {
        // Fast path: Map bodies (used by CyclesRequestBuilderService)
        if (body instanceof Map<?, ?> map) {
            Object key = map.get(Constants.IDEMPOTENCY_KEY);
            return key != null ? String.valueOf(key) : null;
        }
        // POJO bodies: try reflection for getIdempotencyKey() getter
        try {
            Method getter = body.getClass().getMethod("getIdempotencyKey");
            Object key = getter.invoke(body);
            return key != null ? String.valueOf(key) : null;
        } catch (Exception e) {
            LOG.debug("Could not extract idempotency_key from body type {}: {}",
                    body.getClass().getSimpleName(), e.getMessage());
            return null;
        }
    }
}
