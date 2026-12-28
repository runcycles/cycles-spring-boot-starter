package io.runcycles.client.java.spring;

import io.runcycles.client.java.spring.annotation.Cycles;
import io.runcycles.client.java.spring.model.CyclesProtocolException;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Starts a real application. {@code @Cycles} only guards a method if Spring Boot's own
 * auto-configuration turns on AspectJ proxies, which depends on the Boot version and on the
 * libraries this starter brings in.
 */
@DisplayName("Starter in a Spring Boot application")
class CyclesApplicationTest {

    @TempDir
    Path journalDir;

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class App {
        @Bean
        GuardedService guardedService() {
            return new GuardedService();
        }
    }

    static class GuardedService {
        final AtomicInteger calls = new AtomicInteger();

        @Cycles("100")
        public String call() {
            calls.incrementAndGet();
            return "done";
        }

        /** Reads through the proxy, whose own field is not the target's. */
        public int callCount() {
            return calls.get();
        }
    }

    @Test
    void shouldBlockAGuardedMethodWhenTheServerDeniesTheReservation() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(409)
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"error\":\"BUDGET_EXCEEDED\",\"message\":\"no budget\",\"request_id\":\"r1\"}"));
            server.start();

            // Command-line arguments, so that no outside configuration can redirect the test.
            try (var context = new SpringApplicationBuilder(App.class).web(WebApplicationType.NONE)
                    .run("--cycles.base-url=" + server.url("/"), "--cycles.api-key=test-key",
                            "--cycles.tenant=acme", "--cycles.journal.dir=" + journalDir)) {
                GuardedService service = context.getBean(GuardedService.class);

                CyclesProtocolException denied = assertThrows(CyclesProtocolException.class, service::call);

                assertThat(denied.isBudgetExceeded()).isTrue();
                assertThat(service.callCount()).isZero();
                assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull()
                        .extracting(RecordedRequest::getPath).isEqualTo("/v1/reservations");
            }
        }
    }
}
