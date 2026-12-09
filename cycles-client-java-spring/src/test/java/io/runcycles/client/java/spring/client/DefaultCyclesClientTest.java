package io.runcycles.client.java.spring.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.runcycles.client.java.spring.model.CyclesResponse;
import io.runcycles.client.java.spring.model.ErrorCode;
import io.runcycles.client.java.spring.model.ErrorResponse;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("DefaultCyclesClient")
class DefaultCyclesClientTest {

    private MockWebServer server;
    private DefaultCyclesClient client;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();

        WebClient webClient = WebClient.builder()
                .baseUrl(server.url("/").toString())
                .defaultHeader("X-Cycles-API-Key", "test-key")
                .build();
        client = new DefaultCyclesClient(webClient);
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    private void enqueueJson(int status, Map<String, Object> body) throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(status)
                .setHeader("Content-Type", "application/json")
                .setBody(mapper.writeValueAsString(body)));
    }

    // ========================================================================
    // POST endpoints
    // ========================================================================

    @Nested
    @DisplayName("createReservation")
    class CreateReservation {

        @Test
        void shouldPostToCorrectPath() throws Exception {
            enqueueJson(200, Map.of("decision", "ALLOW", "reservation_id", "res-1"));

            Map<String, Object> body = new HashMap<>();
            body.put("idempotency_key", "idem-1");
            body.put("subject", Map.of("tenant", "t1"));
            body.put("action", Map.of("kind", "test", "name", "test"));
            body.put("estimate", Map.of("unit", "TOKENS", "amount", 100));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(body);

            assertThat(resp.is2xx()).isTrue();
            assertThat(resp.getBody().get("reservation_id")).isEqualTo("res-1");

            RecordedRequest req = server.takeRequest();
            assertThat(req.getMethod()).isEqualTo("POST");
            assertThat(req.getPath()).isEqualTo("/v1/reservations");
        }

        @Test
        void shouldSetIdempotencyHeader() throws Exception {
            enqueueJson(200, Map.of("decision", "ALLOW", "reservation_id", "res-1"));

            Map<String, Object> body = new HashMap<>();
            body.put("idempotency_key", "my-idem-key");

            client.createReservation(body);

            RecordedRequest req = server.takeRequest();
            assertThat(req.getHeader("X-Idempotency-Key")).isEqualTo("my-idem-key");
        }

        @Test
        void shouldHandleHttpError() throws Exception {
            enqueueJson(409, Map.of("error", "BUDGET_EXCEEDED",
                    "message", "Insufficient budget", "request_id", "req-1"));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.is2xx()).isFalse();
            assertThat(resp.getStatus()).isEqualTo(409);
            assertThat(resp.getErrorMessage()).isEqualTo("Insufficient budget");
            assertThat(resp.getRetryAfterMs()).isNull();
        }

        @Test
        void shouldKeepStatusWhenErrorBodyIsNotJson() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(409)
                    .setHeader("Content-Type", "text/html")
                    .setBody("<html><body>Conflict</body></html>"));

            assertUndecodable(client.createReservation(Map.of("idempotency_key", "idem-1")), 409);
        }

        @Test
        void shouldKeepStatusWhenErrorBodyIsMalformedJson() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(409)
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"error\": \"BUDGET_EXC"));

            assertUndecodable(client.createReservation(Map.of("idempotency_key", "idem-1")), 409);
        }

        @Test
        void shouldKeepStatusWhenErrorBodyExceedsCodecLimit() throws Exception {
            // WebFlux's default in-memory limit is 256 KiB.
            String big = "x".repeat(300 * 1024);
            server.enqueue(new MockResponse()
                    .setResponseCode(409)
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"error\": \"BUDGET_EXCEEDED\", \"message\": \"" + big + "\"}"));

            assertUndecodable(client.createReservation(Map.of("idempotency_key", "idem-1")), 409);
        }

        @Test
        void shouldKeepStatusWhenErrorContentTypeIsInvalid() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(409)
                    .setHeader("Content-Type", "not-a-media-type")
                    .setBody("{\"error\": \"BUDGET_EXCEEDED\"}"));

            assertUndecodable(client.createReservation(Map.of("idempotency_key", "idem-1")), 409);
        }

        @Test
        void undecodableCommitErrorIsRetryable() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(409)
                    .setHeader("Content-Type", "text/html")
                    .setBody("<html>proxy</html>"));

            CyclesResponse<Map<String, Object>> resp = client.commitReservation("res-1",
                    Map.of("idempotency_key", "idem-1"));

            assertUndecodable(resp, 409);
            assertThat(ErrorResponse.fromMap(resp.getBody()).getErrorCode().isRetryable()).isTrue();
        }

        @Test
        void unreadable410ReportsReservationExpired() throws Exception {
            // The protocol returns 410 only with RESERVATION_EXPIRED.
            server.enqueue(new MockResponse()
                    .setResponseCode(410)
                    .setHeader("Content-Type", "text/html")
                    .setBody("<html>gone</html>"));

            CyclesResponse<Map<String, Object>> resp = client.commitReservation("res-1",
                    Map.of("idempotency_key", "idem-1"));

            assertThat(resp.isTransportError()).isFalse();
            assertThat(resp.isBodyUnreadable()).isTrue();
            assertThat(resp.getStatus()).isEqualTo(410);
            assertThat(ErrorResponse.fromMap(resp.getBody()).getErrorCode())
                    .isEqualTo(ErrorCode.RESERVATION_EXPIRED);
        }

        private void assertUndecodable(CyclesResponse<Map<String, Object>> resp, int status) {
            assertThat(resp.isTransportError()).isFalse();
            assertThat(resp.isBodyUnreadable()).isTrue();
            assertThat(resp.getStatus()).isEqualTo(status);
            assertThat(resp.getBody()).containsEntry("error", "UNKNOWN");
            assertThat(ErrorResponse.fromMap(resp.getBody()).getErrorCode()).isEqualTo(ErrorCode.UNKNOWN);
            assertThat(resp.getErrorMessage())
                    .isEqualTo("HTTP " + status + " response body could not be decoded");
        }

        @Test
        void shouldStillFailWhenSuccessBodyIsMalformedJson() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"decision\": \"ALL"));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.isTransportError()).isTrue();
        }

        @Test
        void shouldCaptureRetryAfterHeaderInMillisOn429() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Retry-After", "7")
                    .setBody(mapper.writeValueAsString(Map.of(
                            "error", "LIMIT_EXCEEDED", "message", "Rate limited", "request_id", "req-1"))));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.getStatus()).isEqualTo(429);
            // Retry-After is integer seconds per spec, converted to milliseconds
            assertThat(resp.getRetryAfterMs()).isEqualTo(7000);
        }

        @Test
        void shouldIgnoreNonIntegerRetryAfterHeader() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Retry-After", "Wed, 21 Oct 2026 07:28:00 GMT")
                    .setBody(mapper.writeValueAsString(Map.of(
                            "error", "LIMIT_EXCEEDED", "message", "Rate limited", "request_id", "req-1"))));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.getStatus()).isEqualTo(429);
            assertThat(resp.getRetryAfterMs()).isNull();
        }

        @Test
        void shouldRejectNegativeRetryAfterHeader() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Retry-After", "-5")
                    .setBody(mapper.writeValueAsString(Map.of(
                            "error", "LIMIT_EXCEEDED", "message", "Rate limited", "request_id", "req-1"))));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.getStatus()).isEqualTo(429);
            assertThat(resp.getRetryAfterMs()).isNull();
        }

        @Test
        void shouldRejectSignedRetryAfterHeader() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Retry-After", "+5")
                    .setBody(mapper.writeValueAsString(Map.of(
                            "error", "LIMIT_EXCEEDED", "message", "Rate limited",
                            "request_id", "req-1"))));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.getRetryAfterMs()).isNull();
        }

        @Test
        void shouldRejectUnrepresentableRetryAfterHeader() throws Exception {
            // Shortening this value would retry before the server permitted it.
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Retry-After", "999999999999")
                    .setBody(mapper.writeValueAsString(Map.of(
                            "error", "LIMIT_EXCEEDED", "message", "Rate limited", "request_id", "req-1"))));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.getStatus()).isEqualTo(429);
            assertThat(resp.getRetryAfterMs()).isNull();
        }

        @Test
        void shouldCaptureDateHeaderAsEpochMillisOnSuccess() throws Exception {
            String httpDate = "Wed, 21 Oct 2026 07:28:00 GMT";
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Date", httpDate)
                    .setBody(mapper.writeValueAsString(Map.of(
                            "decision", "ALLOW", "reservation_id", "res-1"))));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            long expected = java.time.ZonedDateTime
                    .parse(httpDate, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli();
            assertThat(resp.is2xx()).isTrue();
            assertThat(resp.getDateMs()).isEqualTo(expected);
        }

        @Test
        void shouldReturnNullDateMsWhenDateHeaderAbsent() throws Exception {
            enqueueJson(200, Map.of("decision", "ALLOW", "reservation_id", "res-1"));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.is2xx()).isTrue();
            assertThat(resp.getDateMs()).isNull();
        }

        @Test
        void shouldReturnNullDateMsWhenDateHeaderGarbage() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Date", "not-a-date")
                    .setBody(mapper.writeValueAsString(Map.of(
                            "decision", "ALLOW", "reservation_id", "res-1"))));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.is2xx()).isTrue();
            assertThat(resp.getDateMs()).isNull();
        }

        @Test
        void shouldPreserveRepresentableRetryAfterHeader() throws Exception {
            // A long but representable server delay must not be shortened.
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Retry-After", "7200")
                    .setBody(mapper.writeValueAsString(Map.of(
                            "error", "LIMIT_EXCEEDED", "message", "Rate limited", "request_id", "req-1"))));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(Map.of(
                    "idempotency_key", "idem-1"));

            assertThat(resp.getRetryAfterMs()).isEqualTo(7_200_000);
        }
    }

    @Nested
    @DisplayName("commitReservation")
    class CommitReservation {

        @Test
        void shouldPostToCorrectPath() throws Exception {
            enqueueJson(200, Map.of("status", "COMMITTED",
                    "charged", Map.of("unit", "TOKENS", "amount", 800)));

            CyclesResponse<Map<String, Object>> resp = client.commitReservation("res-123",
                    Map.of("idempotency_key", "com-1",
                            "actual", Map.of("unit", "TOKENS", "amount", 800)));

            assertThat(resp.is2xx()).isTrue();

            RecordedRequest req = server.takeRequest();
            assertThat(req.getPath()).isEqualTo("/v1/reservations/res-123/commit");
        }
    }

    @Nested
    @DisplayName("releaseReservation")
    class ReleaseReservation {

        @Test
        void shouldPostToCorrectPath() throws Exception {
            enqueueJson(200, Map.of("status", "RELEASED",
                    "released", Map.of("unit", "TOKENS", "amount", 1000)));

            CyclesResponse<Map<String, Object>> resp = client.releaseReservation("res-123",
                    Map.of("idempotency_key", "rel-1"));

            assertThat(resp.is2xx()).isTrue();

            RecordedRequest req = server.takeRequest();
            assertThat(req.getPath()).isEqualTo("/v1/reservations/res-123/release");
        }
    }

    @Nested
    @DisplayName("extendReservation")
    class ExtendReservation {

        @Test
        void shouldPostToCorrectPath() throws Exception {
            enqueueJson(200, Map.of("status", "ACTIVE", "expires_at_ms", 1700000090000L));

            CyclesResponse<Map<String, Object>> resp = client.extendReservation("res-123",
                    Map.of("idempotency_key", "ext-1", "extend_by_ms", 30000));

            assertThat(resp.is2xx()).isTrue();

            RecordedRequest req = server.takeRequest();
            assertThat(req.getPath()).isEqualTo("/v1/reservations/res-123/extend");
        }
    }

    @Nested
    @DisplayName("decide")
    class Decide {

        @Test
        void shouldPostToCorrectPath() throws Exception {
            enqueueJson(200, Map.of("decision", "ALLOW"));

            CyclesResponse<Map<String, Object>> resp = client.decide(
                    Map.of("idempotency_key", "dec-1",
                            "subject", Map.of("tenant", "t1"),
                            "action", Map.of("kind", "test", "name", "test"),
                            "estimate", Map.of("unit", "TOKENS", "amount", 100)));

            assertThat(resp.is2xx()).isTrue();
            assertThat(resp.getBody().get("decision")).isEqualTo("ALLOW");

            RecordedRequest req = server.takeRequest();
            assertThat(req.getPath()).isEqualTo("/v1/decide");
        }
    }

    @Nested
    @DisplayName("createEvent")
    class CreateEvent {

        @Test
        void shouldPostToCorrectPath() throws Exception {
            enqueueJson(201, Map.of("status", "APPLIED", "event_id", "evt-1"));

            CyclesResponse<Map<String, Object>> resp = client.createEvent(
                    Map.of("idempotency_key", "evt-1",
                            "subject", Map.of("tenant", "t1"),
                            "action", Map.of("kind", "test", "name", "test"),
                            "actual", Map.of("unit", "TOKENS", "amount", 500)));

            assertThat(resp.is2xx()).isTrue();
            assertThat(resp.getBody().get("event_id")).isEqualTo("evt-1");

            RecordedRequest req = server.takeRequest();
            assertThat(req.getPath()).isEqualTo("/v1/events");
        }
    }

    // ========================================================================
    // GET endpoints
    // ========================================================================

    @Nested
    @DisplayName("getReservation")
    class GetReservation {

        @Test
        void shouldGetToCorrectPath() throws Exception {
            enqueueJson(200, Map.of("reservation_id", "res-123", "status", "ACTIVE"));

            CyclesResponse<Map<String, Object>> resp = client.getReservation("res-123");

            assertThat(resp.is2xx()).isTrue();
            assertThat(resp.getBody().get("reservation_id")).isEqualTo("res-123");

            RecordedRequest req = server.takeRequest();
            assertThat(req.getMethod()).isEqualTo("GET");
            assertThat(req.getPath()).isEqualTo("/v1/reservations/res-123");
        }
    }

    @Nested
    @DisplayName("listReservations")
    class ListReservations {

        @Test
        void shouldIncludeQueryParams() throws Exception {
            enqueueJson(200, Map.of("reservations", java.util.List.of()));

            client.listReservations(Map.of("status", "ACTIVE", "tenant", "t1"));

            RecordedRequest req = server.takeRequest();
            assertThat(req.getMethod()).isEqualTo("GET");
            String path = req.getPath();
            assertThat(path).contains("status=ACTIVE");
            assertThat(path).contains("tenant=t1");
        }

        // cycles-protocol-v0.yaml revision 2026-05-21 — from/to ISO-8601
        // window-filter passthrough. The existing Map<String,String> signature
        // already accepts the new params; this test pins the contract so future
        // tightening cannot drop them silently. Spring's WebClient leaves
        // colons unencoded in the query string (RFC 3986 §3.4 permits `:` in
        // the query component), so we assert the raw ISO-8601 form.
        @Test
        void shouldForwardFromToWindowFilter() throws Exception {
            enqueueJson(200, Map.of("reservations", java.util.List.of()));

            client.listReservations(Map.of(
                "tenant", "acme",
                "from", "2026-05-21T00:00:00Z",
                "to", "2026-05-22T00:00:00Z"
            ));

            RecordedRequest req = server.takeRequest();
            assertThat(req.getMethod()).isEqualTo("GET");
            String path = req.getPath();
            assertThat(path).contains("tenant=acme");
            assertThat(path).contains("from=2026-05-21T00:00:00Z");
            assertThat(path).contains("to=2026-05-22T00:00:00Z");
        }

        // cycles-protocol-v0.yaml revision 2026-05-22 — expires_*/finalized_*
        // ISO-8601 window-filter passthrough. Same shape as from/to; Spring's
        // WebClient leaves colons unencoded (RFC 3986 §3.4 permits `:` in the
        // query component).
        @Test
        void shouldForwardExpiresAndFinalizedWindows() throws Exception {
            enqueueJson(200, Map.of("reservations", java.util.List.of()));

            client.listReservations(Map.of(
                "tenant", "acme",
                "expires_from", "2026-05-22T00:00:00Z",
                "expires_to", "2026-05-23T00:00:00Z",
                "finalized_from", "2026-05-15T00:00:00Z",
                "finalized_to", "2026-05-22T00:00:00Z"
            ));

            RecordedRequest req = server.takeRequest();
            assertThat(req.getMethod()).isEqualTo("GET");
            String path = req.getPath();
            assertThat(path).contains("tenant=acme");
            assertThat(path).contains("expires_from=2026-05-22T00:00:00Z");
            assertThat(path).contains("expires_to=2026-05-23T00:00:00Z");
            assertThat(path).contains("finalized_from=2026-05-15T00:00:00Z");
            assertThat(path).contains("finalized_to=2026-05-22T00:00:00Z");
        }
    }

    @Nested
    @DisplayName("getBalances")
    class GetBalances {

        @Test
        void shouldIncludeQueryParams() throws Exception {
            enqueueJson(200, Map.of("balances", java.util.List.of()));

            client.getBalances(Map.of("tenant", "t1", "include_children", "true"));

            RecordedRequest req = server.takeRequest();
            assertThat(req.getMethod()).isEqualTo("GET");
            String path = req.getPath();
            assertThat(path).contains("tenant=t1");
            assertThat(path).contains("include_children=true");
        }
    }

    // ========================================================================
    // Error handling
    // ========================================================================

    @Nested
    @DisplayName("Error Handling")
    class ErrorHandling {

        @Test
        void shouldParseStructuredError() throws Exception {
            enqueueJson(409, Map.of(
                    "error", "BUDGET_EXCEEDED",
                    "message", "Insufficient budget for scope tenant:t1",
                    "request_id", "req-abc"
            ));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(
                    Map.of("idempotency_key", "x"));

            assertThat(resp.is2xx()).isFalse();
            assertThat(resp.getStatus()).isEqualTo(409);
            assertThat(resp.getErrorMessage()).isEqualTo("Insufficient budget for scope tenant:t1");
        }

        @Test
        void shouldHandleEmptyBody() throws Exception {
            server.enqueue(new MockResponse()
                    .setResponseCode(204)
                    .setHeader("Content-Type", "application/json"));

            CyclesResponse<Map<String, Object>> resp = client.getReservation("res-1");

            // 204 is 2xx, body should be empty map
            assertThat(resp.is2xx()).isTrue();
            assertThat(resp.getBody()).isEmpty();
        }

        @Test
        void shouldHandleTransportError() {
            // Shut down server to simulate transport error
            try { server.shutdown(); } catch (Exception e) { /* ignore */ }

            CyclesResponse<Map<String, Object>> resp = client.createReservation(
                    Map.of("idempotency_key", "x"));

            assertThat(resp.isTransportError()).isTrue();
        }
    }

    // ========================================================================
    // Idempotency key extraction
    // ========================================================================

    @Nested
    @DisplayName("Idempotency Key Extraction")
    class IdempotencyKeyExtraction {

        @Test
        void shouldExtractFromMap() throws Exception {
            enqueueJson(200, Map.of("decision", "ALLOW"));

            client.createReservation(Map.of("idempotency_key", "my-key-123"));

            RecordedRequest req = server.takeRequest();
            assertThat(req.getHeader("X-Idempotency-Key")).isEqualTo("my-key-123");
        }

        @Test
        void shouldNotSetHeaderWhenKeyAbsent() throws Exception {
            enqueueJson(200, Map.of("decision", "ALLOW"));

            client.createReservation(Map.of("other_field", "value"));

            RecordedRequest req = server.takeRequest();
            assertThat(req.getHeader("X-Idempotency-Key")).isNull();
        }

        @Test
        void shouldExtractFromPojoViaReflection() throws Exception {
            enqueueJson(200, Map.of("decision", "ALLOW"));

            // POJO with getIdempotencyKey() method
            var pojo = new Object() {
                @SuppressWarnings("unused")
                public String getIdempotencyKey() { return "pojo-key-456"; }
            };
            client.createReservation(pojo);

            RecordedRequest req = server.takeRequest();
            assertThat(req.getHeader("X-Idempotency-Key")).isEqualTo("pojo-key-456");
        }

        @Test
        void shouldReturnNullWhenPojoHasNoIdempotencyKeyGetter() throws Exception {
            enqueueJson(200, Map.of("decision", "ALLOW"));

            var pojo = new Object() {
                @SuppressWarnings("unused")
                public String getName() { return "test"; }
            };
            client.createReservation(pojo);

            RecordedRequest req = server.takeRequest();
            assertThat(req.getHeader("X-Idempotency-Key")).isNull();
        }
    }

    // ========================================================================
    // Error message fallback paths
    // ========================================================================

    @Nested
    @DisplayName("Error message fallback paths")
    class ErrorMessageFallback {

        @Test
        void shouldFallbackToErrorFieldWhenNoStructuredMessage() throws Exception {
            // Response with "error" key but no structured ErrorResponse message
            enqueueJson(400, Map.of("error", "INVALID_REQUEST"));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(
                    Map.of("idempotency_key", "x"));

            assertThat(resp.is2xx()).isFalse();
            assertThat(resp.getErrorMessage()).isEqualTo("INVALID_REQUEST");
        }

        @Test
        void shouldFallbackToHttpStatusWhenNoErrorInfo() throws Exception {
            // Response with no error or message fields
            enqueueJson(418, Map.of("something", "unrelated"));

            CyclesResponse<Map<String, Object>> resp = client.createReservation(
                    Map.of("idempotency_key", "x"));

            assertThat(resp.is2xx()).isFalse();
            assertThat(resp.getErrorMessage()).isEqualTo("HTTP 418");
        }
    }

    // ========================================================================
    // GET transport error
    // ========================================================================

    @Nested
    @DisplayName("GET transport error")
    class GetTransportError {

        @Test
        void shouldHandleGetTransportError() {
            try { server.shutdown(); } catch (Exception e) { /* ignore */ }

            CyclesResponse<Map<String, Object>> resp = client.getReservation("res-1");

            assertThat(resp.isTransportError()).isTrue();
        }
    }
}
