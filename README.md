[![CI](https://github.com/runcycles/cycles-spring-boot-starter/actions/workflows/ci.yml/badge.svg)](https://github.com/runcycles/cycles-spring-boot-starter/actions)
[![Recovery conformance](https://img.shields.io/github/actions/workflow/status/runcycles/cycles-spring-boot-starter/ci.yml?branch=main&label=recovery%20conformance)](https://runcycles.io/protocol/sdk-recovery-conformance)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)
[![Coverage](https://img.shields.io/badge/coverage-85%25-brightgreen)](https://github.com/runcycles/cycles-spring-boot-starter/actions)

# Cycles Spring Boot Starter — AI agent budget governance for Java/Spring

**Drop-in `@Cycles` annotation that enforces budget and action limits on Spring Boot AI agents and LLM-calling services.** Integrates with the [Cycles Protocol](https://github.com/runcycles/cycles-protocol) for runtime authority over agent spend, risk, and tool actions — multi-tenant, concurrency-safe, and Spring-native.

Reserve budget around guarded method executions using a **reserve / execute / commit** lifecycle. If the budget is exceeded, execution is denied before the guarded code runs. Compatible with Java 21+ and Spring Boot 3.3 through 4.x.

Building this repository from source requires Maven 3.9.0+ and Java 21+.

## Quick Start

### 1. Add the dependency

```xml
<dependency>
    <groupId>io.runcycles</groupId>
    <artifactId>cycles-client-java-spring</artifactId>
    <version>0.3.5</version>
</dependency>
```

Requires Java 21+ and Spring Boot 3.3+, including Spring Boot 4. Designed for blocking Spring MVC workloads — not compatible with reactive WebFlux pipelines (see [Threading Model](#threading-model)).

> **On Spring Boot 3?** The starter is built on Spring Boot 4.0 and uses your application's Spring Boot version when your build manages it. That is the case with `spring-boot-starter-parent` or an imported `spring-boot-dependencies` BOM in Maven, and with the `io.spring.dependency-management` plugin in Gradle. With Gradle's own `platform(...)` the higher version wins and moves your application to Spring Boot 4, so use `enforcedPlatform(...)` for the Spring Boot BOM instead. If your build does not manage the version at all, set up one of these first; otherwise you get Spring Boot 4 libraries, in Maven mixed with your Spring Boot 3 ones.

### 2. Configure the connection

Add the following to your project's `application.yml`:

```yaml
cycles:
  api-key: your-api-key
  base-url: http://localhost:7878
  tenant: my-tenant
  workspace: development
  app: my-app
```

> **Need an API key?** API keys are created via the Cycles Admin Server (port 7979). See the [deployment guide](https://runcycles.io/quickstart/deploying-the-full-cycles-stack#step-3-create-an-api-key) to create one, or run:
> ```bash
> curl -s -X POST http://localhost:7979/v1/admin/api-keys \
>   -H "Content-Type: application/json" \
>   -H "X-Admin-API-Key: admin-bootstrap-key" \
>   -d '{"tenant_id":"acme-corp","name":"dev-key","permissions":["reservations:create","reservations:commit","reservations:release","reservations:extend","reservations:list","balances:read","decide","events:create"]}' | jq -r '.key_secret'
> ```
> The key (e.g. `cyc_live_abc123...`) is shown only once — save it immediately. For key rotation and lifecycle details, see [API Key Management](https://runcycles.io/how-to/api-key-management-in-cycles).

### 3. Annotate your method

```java
@Service
public class LlmService {

    // Minimal — just the estimate expression
    @Cycles("#tokens * 10")
    public String generateText(String prompt, int tokens) {
        return callProvider(prompt, tokens);
    }
}
```

That's it. The aspect will automatically:
1. **Reserve** budget before the method runs (using the estimated amount)
2. **Execute** your method if the reservation is allowed
3. **Commit** the actual usage after the method completes (defaults to estimated amount)
4. **Release** the reservation if the method throws an exception

Action is auto-derived: `actionKind` = class name (`LlmService`), `actionName` = method name (`generateText`). Override when you need explicit control:

```java
@Cycles(value = "#tokens * 10",
        actionKind = "llm.completion",
        actionName = "gpt-4",
        actual = "#result.length() * 5")
public String generateText(String prompt, int tokens) { ... }
```

## How It Works

### The Reserve / Commit / Release Lifecycle

```
┌─────────────────────────────────────────────────────────────────┐
│  @Cycles method invocation                                      │
│                                                                 │
│  1. Evaluate estimate expression → Amount(unit, amount)         │
│  2. POST /v1/reservations                                       │
│     ├─ 409 (BUDGET_EXCEEDED / OVERDRAFT / DEBT)                 │
│     │   → throw CyclesProtocolException (method never runs)     │
│     ├─ 200 ALLOW → reservation created, continue                │
│     └─ 200 ALLOW_WITH_CAPS → Caps available via context         │
│  3. Start heartbeat (POST .../extend, grant-adaptive cadence)   │
│  4. Execute the guarded method                                  │
│     ├─ Success → evaluate actual expression                     │
│     │    POST /v1/reservations/{reservation_id}/commit          │
│     │            (retries on transient failure)                 │
│     └─ Failure → POST /v1/reservations/{reservation_id}/release │
│  5. Cancel heartbeat, clear CyclesContextHolder                 │
│                                                                 │
└─────────────────────────────────────────────────────────────────┘
```

### Budget outcome by scenario

| Scenario | Outcome | Detail |
|---|---|---|
| Reservation denied | **Neither** | `CyclesProtocolException` thrown; method never executes. Error may be `BUDGET_EXCEEDED`, `OVERDRAFT_LIMIT_EXCEEDED`, or `DEBT_OUTSTANDING` |
| `dryRun = true`, any decision | **Neither** | Returns `DryRunResult` or throws; no real reservation created |
| Method returns successfully | **Commit** | Actual amount charged; unused remainder auto-released |
| Method throws any exception | **Release** | Full reserved amount returned to budget; exception re-thrown |
| Commit fails (5xx / network) | **Retry** | Journaled to disk, then exponential backoff; see `cycles.retry.*` / `cycles.journal.*` config |
| Commit gets 429 / LIMIT_EXCEEDED | **Retry** | Rate-limited, not rejected; the server's `Retry-After` floors the next delay |
| Commit gets 401 / 403 | **Neither** | Journaled for replay after credentials are fixed; never released (the spend already happened) |
| Commit fails (recognized non-retryable 4xx) | **Neither** | Retry stops and the journal entry is discarded, but known spend is never released |
| Commit gets RESERVATION_EXPIRED | **Recover** | Server already reclaimed budget on TTL expiry; spend is recorded via `POST /v1/events` instead |
| Commit gets RESERVATION_FINALIZED | **Neither** | Already committed or released (idempotent replay) |
| Commit gets IDEMPOTENCY_MISMATCH | **Neither** | Previous commit already processed; no release attempted |

All exceptions thrown by the guarded method trigger release — no distinction between checked and unchecked exceptions. Post-action costing or settlement failures never release known spend; an actual-expression evaluation error commits the estimate with `metadata.actual_source=estimate`.

See [How Reserve-Commit Works](https://runcycles.io/protocol/how-reserve-commit-works-in-cycles) for the full protocol-level explanation.

### Decisions

The Cycles server returns one of three decisions on reservation:

| Decision | HTTP | Meaning |
|---|---|---|
| `ALLOW` | 200 | Budget available, reservation created |
| `ALLOW_WITH_CAPS` | 200 | Budget available with soft constraints (e.g., reduced token limits) |
| `DENY` | 409 | Insufficient budget — expressed as an HTTP 409 error with an `ErrorCode` |

Per the spec, budget denials for non-dry-run reservations are expressed as HTTP 409 responses (not a 200 with `decision=DENY`). The starter throws a `CyclesProtocolException` for all non-2xx responses.

When `ALLOW_WITH_CAPS` is returned, the `Caps` object is available via `CyclesContextHolder` inside your method (see [Accessing Caps](#accessing-caps-in-your-method)).

## Configuration Reference

All properties are configured in your project's `application.yml` (or `application.properties`).

### Connection Properties

```yaml
cycles:
  api-key: ${CYCLES_API_KEY}          # X-Cycles-API-Key header (required)
  base-url: http://localhost:7878     # Cycles server URL (required)

  # Default subject fields (applied to all @Cycles methods unless overridden per-annotation)
  tenant: acme-corp
  workspace: development
  app: my-app
  # workflow, agent, toolset — omit if not needed globally

  # HTTP client settings
  http:
    connect-timeout: 2s
    read-timeout: 5s

  # Commit retry settings (exponential backoff)
  retry:
    enabled: true
    max-attempts: 5
    initial-delay: 500ms
    multiplier: 2.0
    max-delay: 30s
    flush-timeout: 10s        # bounded shutdown wait for in-flight retries

  # Durable pending-commit journal (survives JVM restarts)
  journal:
    enabled: true
    # dir: /var/lib/cycles/commit-journal   # default: ~/.runcycles/commit-journal
```

### `@Cycles` Annotation

| Parameter | Required | Default | Description |
|---|---|---|---|
| `value` / `estimate` | Yes (one) | — | SpEL expression for estimated cost. Synonyms — use either one. `value` enables `@Cycles("1000")` shorthand; `estimate` reads naturally with `actual`. |
| `actionKind` | No | class name | Action category (e.g., `llm.completion`, `tool.search`) |
| `actionName` | No | method name | Action identifier (e.g., `gpt-4`, `web.search`) |
| `actual` | No | `""` | SpEL expression for actual cost (evaluated after method returns) |
| `metadata` | No | `""` | SpEL expression for commit metadata, evaluated after method returns. Must produce a `Map<String,Object>` |
| `actionTags` | No | `{}` | Policy tags (e.g., `{"prod", "customer-facing"}`) |
| `useEstimateIfActualNotProvided` | No | `true` | Use estimate as actual when `actual` is blank |
| `unit` | No | `USD_MICROCENTS` | Cost unit: `USD_MICROCENTS`, `TOKENS`, `CREDITS`, `RISK_POINTS` |
| `ttlMs` | No | `60000` | Reservation TTL in milliseconds (1,000–86,400,000) |
| `gracePeriodMs` | No | `-1` (server default) | Grace period for late commits (0–60,000 ms, server default: 5,000) |
| `overagePolicy` | No | `ALLOW_IF_AVAILABLE` | `REJECT`, `ALLOW_IF_AVAILABLE`, or `ALLOW_WITH_OVERDRAFT` |
| `dryRun` | No | `false` | Shadow-mode: server evaluates without persisting; method does NOT execute |
| `dimensions` | No | `{}` | Custom Subject dimensions as `"key=value"` pairs |
| `tenant` | No | `""` | Override tenant (falls back to config, then resolver) |
| `workspace` | No | `""` | Override workspace |
| `app` | No | `""` | Override app |
| `workflow` | No | `""` | Override workflow |
| `agent` | No | `""` | Override agent |
| `toolset` | No | `""` | Override toolset |

### Per-Annotation Subject Overrides

Any subject field set on `@Cycles` overrides the config default for that method call. This changes which budget scope the reservation targets.

```java
// Given config: tenant=acme-corp, workspace=development, app=my-app

// Uses ALL config defaults.
// Budget scope: tenant:acme-corp/workspace:development/app:my-app
@Cycles("1000")
public String defaultScope(String input) { ... }

// Overrides workspace → targets the STAGING budget, not development.
// Budget scope: tenant:acme-corp/workspace:staging/app:my-app
@Cycles(value = "1000", workspace = "staging")
public String stagingScope(String input) { ... }

// Overrides workspace AND app → targets production billing budget.
// Budget scope: tenant:acme-corp/workspace:production/app:billing-service
@Cycles(value = "#amount", workspace = "production", app = "billing-service")
public String productionBilling(int amount) { ... }
```

> **Budget scopes are independent.** `tenant:acme-corp/workspace:development` and `tenant:acme-corp/workspace:staging` have separate budgets. A reservation must pass budget checks at **all** affected scope levels in the hierarchy (e.g., both `tenant:acme-corp` and `tenant:acme-corp/workspace:staging`).

### SpEL Expressions

Estimate, actual, and metadata expressions are evaluated as SpEL with these variables available:

| Variable | Description |
|---|---|
| `#p0`, `#p1`, ... | Method parameters by index |
| `#paramName` | Method parameters by name (requires `-parameters` compiler flag) |
| `#result` | Method return value (available in `actual` and `metadata`) |
| `#args` | All method arguments as an array |
| `#target` | The target object (the bean instance) |
| `#root.target`, `#root.args`, `#root.result` | Root invocation object available to metadata expressions |

Examples:
```java
// Minimal — fixed estimate, estimate used as actual
@Cycles("1000")

// Estimate from parameter
@Cycles("#tokens * 10")

// With explicit actual
@Cycles(value = "#p1 * 10", actual = "#result.length() * 5")
```

#### SpEL on subject fields

The subject fields `tenant`, `workspace`, `app`, `workflow`, `agent`, and `toolset`
also support SpEL. A value whose first non-whitespace character is `#` is evaluated
against the method invocation; any other value is treated as a literal — so existing
literal configurations (e.g. `workspace = "production"`) keep working unchanged.

`#result` is **not** available on subject fields because they are resolved before
the guarded method runs (they go into the reservation request).

```java
@Cycles(value = "#tokens * 10", workspace = "#workspaceId")
public Response runRequest(int tokens, String workspaceId) { ... }

// Nested property
@Cycles(value = "#req.tokens", workspace = "#req.workspaceId")
public Response runRequest(Request req) { ... }
```

If a SpEL expression evaluates to `null` (e.g. `workspace = "#req?.workspaceId"`
with a null property), the resolver falls through to the configured default and
finally to a `CyclesFieldResolver` bean, just as if the annotation value were blank.

## Accessing Caps in Your Method

When the server returns `ALLOW_WITH_CAPS`, you can read the constraints inside your guarded method:

```java
@Cycles(value = "#tokens * 10",
        actual = "#result.length() * 5",
        actionKind = "llm.completion",
        actionName = "gpt-4")
public String generate(String prompt, int tokens) {
    CyclesReservationContext ctx = CyclesContextHolder.get();

    if (ctx.hasCaps()) {
        Caps caps = ctx.getCaps();

        // Reduce tokens if capped
        if (caps.getMaxTokens() != null) {
            tokens = Math.min(tokens, caps.getMaxTokens());
        }

        // Check if a tool is allowed
        if (!caps.isToolAllowed("web_search")) {
            // skip web search
        }
    }

    return callLlm(prompt, tokens);
}
```

Available `Caps` fields: `maxTokens`, `maxStepsRemaining`, `toolAllowlist`, `toolDenylist`, `cooldownMs`.

## Error Handling

When a reservation is denied or a protocol error occurs, a `CyclesProtocolException` is thrown:

```java
try {
    llmService.generateText(prompt, tokens);
} catch (CyclesProtocolException e) {
    ErrorCode code = e.getErrorCode();

    if (e.isBudgetExceeded()) {
        // Budget exhausted — show user a friendly message
    } else if (e.isOverdraftLimitExceeded()) {
        // Debt limit reached
    }

    // Also available:
    // e.getHttpStatus()
    // e.getReasonCode()
    // e.getMessage()
}
```

Error codes from the protocol:

| ErrorCode | HTTP | Meaning |
|---|---|---|
| `INVALID_REQUEST` | 400 | Malformed request (missing required fields, invalid values) |
| `UNAUTHORIZED` | 401 | Invalid or missing API key |
| `FORBIDDEN` | 403 | Tenant mismatch (subject.tenant vs effective tenant) |
| `NOT_FOUND` | 404 | Reservation does not exist |
| `BUDGET_EXCEEDED` | 409 | Insufficient budget for reservation or commit |
| `OVERDRAFT_LIMIT_EXCEEDED` | 409 | Debt exceeds overdraft limit, or scope is over-limit |
| `DEBT_OUTSTANDING` | 409 | Outstanding debt blocks new reservations |
| `RESERVATION_FINALIZED` | 409 | Reservation already committed or released |
| `IDEMPOTENCY_MISMATCH` | 409 | Same idempotency key with different payload |
| `UNIT_MISMATCH` | 400 | Commit unit differs from reservation unit |
| `RESERVATION_EXPIRED` | 410 | Reservation TTL + grace period elapsed |
| `INTERNAL_ERROR` | 500 | Server error |

## Subject Field Resolution

Subject fields (`tenant`, `workspace`, `app`, `workflow`, `agent`, `toolset`) are resolved in order:

1. **Annotation value** — `@Cycles(value = "1000", tenant = "my-tenant")`
2. **Configuration** — `cycles.tenant=my-tenant` in `application.yml`
3. **Dynamic resolver** — a Spring bean implementing `CyclesFieldResolver`

### Custom Resolver Example

Register a bean named after the field to resolve it dynamically at runtime:

```java
@Component("tenant")
public class TenantResolver implements CyclesFieldResolver {

    @Autowired
    private TenantService tenantService;

    @Override
    public String resolve() {
        return tenantService.getCurrentTenant();
    }
}
```

## Heartbeat (Automatic TTL Extension)

For long-running methods, the starter automatically extends the reservation TTL via the `/v1/reservations/{reservation_id}/extend` endpoint. When the server reports `remaining_ttl_ms` on create/extend responses (spec PR #148), the starter implements the spec's normative primary algorithm: each beat fires `remaining_ttl_ms` minus a retry reserve of two attempt budgets plus a safety margin — the attempt budget is the enforced per-attempt HTTP timeout (`cycles.http.connect-timeout` + `cycles.http.read-timeout`) widened by observed round-trip times — recomputed from every schema-valid 200 response; ambiguous responses and transient failures recover with the same idempotency key strictly inside the provably safe retry window (429 `Retry-After` is honored only when it fits), and the heartbeat stops and surfaces the condition when the lease is shorter than the retry-safety budget or no safe retry exists. Keep the HTTP timeouts small relative to your reservation TTLs (two attempt budgets plus one second must fit inside the granted lease), or field-mode beats degrade to a single immediate extension followed by a surfaced stop. Against older servers that omit the field, the starter falls back to a best-effort heuristic: the first beat fires immediately (a tenant policy may have silently capped the granted TTL far below the requested one, so no bounded first delay is safe); after that, beats self-reschedule at half the *observed* grant — the difference between successive `expires_at_ms` values returned by the server — and a beat is skipped while the accumulated grants prove the reservation still leads the clock by at least 1.5× the last grant. When extends stop gaining lease (expiry held in place by a depleting budget), the fallback cadence holds at `min(ttlMs/2, 30s)` instead of tightening and a single warning flags the likely budget depletion. This keeps the reservation alive without drifting its expiry ahead of the client or burning the server's capped extension count.

No configuration needed — it activates automatically when the server returns an `expires_at_ms` in the reservation response.

## Commit Retry (Durable)

A commit records spend that **already happened**, so it must never be lost. If a commit fails due to a transient error (network failure, 5xx, or 429 rate limiting), the starter journals the pending commit to disk and retries with exponential backoff on a background thread. Configure via:

```yaml
cycles:
  retry:
    enabled: true            # default: true
    max-attempts: 5          # default: 5
    initial-delay: 500ms     # default: 500ms
    multiplier: 2.0          # default: 2.0
    max-delay: 30s           # default: 30s
    flush-timeout: 10s       # default: 10s — bounded shutdown wait for in-flight retries
  journal:
    enabled: true            # default: true
    # dir: ...               # default: ~/.runcycles/commit-journal
```

Durability behavior (same design as the Python and TypeScript SDKs, journal format is cross-SDK compatible):

- Every pending commit is written to the journal **before** the first background retry — even when `cycles.retry.enabled=false` — and removed only on a terminal outcome (success, or a genuine 4xx rejection). If the JVM exits mid-retry, the entry survives and is replayed on the next run (commit and event requests carry idempotency keys, so replay is exactly-once).
- If the reservation expires before the commit lands (`RESERVATION_EXPIRED`), the spend is recovered via `POST /v1/events` with `recovered_reservation_id` and `recovery_reason` metadata.
- 429 responses honor the server's `Retry-After` as the floor for the next delay; the floor is persisted so a restart mid-wait does not replay into the throttle window.
- 401/403 stop retrying for the run but keep the journal entry — fix credentials and restart to replay. The reservation is never released in these paths, since releasing would return budget for real spend.
- Journal records are scoped per (server, credential) identity via a non-reversible PBKDF2 fingerprint directory, so processes sharing a journal directory but using different servers or API keys never replay each other's records. With `cycles.tenant` configured, the tenant is the identity — pending records survive API-key rotation.
- On Spring context shutdown the engine waits up to `cycles.retry.flush-timeout` for in-flight retries; unfinished work stays journaled.

## Dry Run (Shadow Mode)

Use `dryRun = true` to evaluate a reservation without persisting it or locking budget. The guarded method will **not** execute — the aspect returns a `DryRunResult` immediately after the server responds.

```java
@Cycles(value = "#tokens * 10", dryRun = true)
public String checkBudget(String prompt, int tokens) {
    // This method body never executes in dry_run mode.
    // The aspect returns a DryRunResult after the server evaluates.
    return callLlm(prompt, tokens);
}
```

If the server returns `decision=DENY`, a `CyclesProtocolException` is thrown (consistent with non-dry-run behavior), allowing callers to use dry-run as a programmatic budget availability check. If the decision is `ALLOW` or `ALLOW_WITH_CAPS`, the aspect returns a `DryRunResult` and the method does not execute.

The `DryRunResult` contains the full server evaluation:

```java
Object result = myService.checkBudget(prompt, tokens);
if (result instanceof DryRunResult dryRun) {
    Decision decision = dryRun.getDecision();       // ALLOW or ALLOW_WITH_CAPS
    Caps caps = dryRun.getCaps();                    // soft constraints (if any)
    List<String> scopes = dryRun.getAffectedScopes();
    String scopePath = dryRun.getScopePath();
    Amount reserved = dryRun.getReserved();
    List<Balance> balances = dryRun.getBalances();   // current balances (if returned)
}
```

## Metrics on Commit

The starter automatically includes `latency_ms` (method execution time) in every commit. You can also set additional metrics inside your guarded method:

```java
@Cycles(value = "#tokens * 10",
        actual = "#result.length() * 5",
        actionKind = "llm.completion",
        actionName = "gpt-4")
public String generate(String prompt, int tokens) {
    CyclesReservationContext ctx = CyclesContextHolder.get();

    LlmResponse response = callLlm(prompt, tokens);

    // Report token counts and model version
    CyclesMetrics metrics = new CyclesMetrics();
    metrics.setTokensInput(response.getInputTokens());
    metrics.setTokensOutput(response.getOutputTokens());
    metrics.setModelVersion(response.getModelVersion());
    metrics.putCustom("cache_hit", response.isCacheHit());
    ctx.setMetrics(metrics);

    return response.getText();
}
```

## Metadata on Commit

Attach arbitrary key-value metadata to the commit request for audit/debugging:

```java
@Cycles(value = "#audio.seconds",
        actionKind = "voice.transcribe",
        actionName = "audioToText",
        metadata = "{ 'request_id': #requestId, 'tenant_type': #root.target.tenantType }")
public Transcript processAudio(Audio audio, String requestId) {
    return transcribe(audio);
}
```

The `metadata` expression is evaluated after the guarded method returns, so it can
use method arguments, `#target`, `#root.target`, `#root.args`, and `#result`.
Evaluation failures are logged and skipped so metadata binding never breaks the
guarded call. The expression must evaluate to a `Map<String,Object>`.

You can still add or override metadata imperatively. If both annotation metadata
and `CyclesContextHolder` metadata contain the same key, the programmatic value
wins:

```java
@Cycles(...)
public String process(String input) {
    CyclesReservationContext ctx = CyclesContextHolder.get();
    ctx.setCommitMetadata(Map.of("source", "batch-job", "batch_id", batchId));
    return doWork(input);
}
```

## Custom Dimensions

Attach custom dimensions to the Subject for enterprise taxonomies:

```java
@Cycles(value = "1000",
        dimensions = {"cost_center=engineering", "project=alpha"})
public String generate(String prompt) { ... }
```

## Optional Endpoints (Programmatic Use)

The `CyclesClient` interface exposes all optional protocol endpoints for programmatic use:

```java
@Autowired
private CyclesClient cyclesClient;

// Preflight decision check (no reservation created)
CyclesResponse<Map<String,Object>> decision = cyclesClient.decide(decideBody);

// List reservations with filters
CyclesResponse<Map<String,Object>> list = cyclesClient.listReservations(
        Map.of("status", "ACTIVE", "app", "my-app"));

// Get reservation detail
CyclesResponse<Map<String,Object>> detail = cyclesClient.getReservation(reservationId);

// Query balances
CyclesResponse<Map<String,Object>> balances = cyclesClient.getBalances(
        Map.of("tenant", "my-tenant", "workspace", "production"));

// Post-only accounting event (no reservation)
CyclesResponse<Map<String,Object>> event = cyclesClient.createEvent(eventBody);
```

Use `CyclesRequestBuilderService` to build request bodies for `decide` and `event` endpoints.

## Customization

All beans are created with `@ConditionalOnMissingBean`, so you can override any component:

```java
@Bean
public CyclesClient cyclesClient() {
    // Custom HTTP client implementation
    return new MyCyclesClient();
}

@Bean(name = "cyclesWebClient")
public WebClient cyclesWebClient() {
    // Custom WebClient with additional headers, interceptors, etc.
    return WebClient.builder()
            .baseUrl("https://cycles.example.com")
            .defaultHeader("X-Cycles-API-Key", "my-key")
            .build();
}

@Bean
public CommitRetryEngine retryEngine() {
    // Custom retry strategy (e.g., persistent queue)
    return new MyPersistentRetryEngine();
}
```

## Project Structure

```
cycles-spring-boot-starter/
├── cycles-client-java-spring/         # The starter library
│   └── src/main/java/io/runcycles/client/java/spring/
│       ├── annotation/                # @Cycles annotation
│       ├── aspect/                    # CyclesAspect (AOP interceptor)
│       ├── autoconfigure/             # Spring Boot auto-configuration
│       ├── client/                    # CyclesClient interface & HTTP impl
│       ├── config/                    # CyclesProperties
│       ├── context/                   # CyclesContextHolder, request builders
│       ├── evaluation/                # SpEL evaluator, field resolvers
│       ├── journal/                   # Durable pending-commit journal
│       ├── model/                     # Decision, Caps, ErrorCode, exceptions
│       ├── retry/                     # CommitRetryEngine, JournaledCommitRetryEngine
│       └── util/                      # Constants, validation
└── cycles-demo-client-java-spring/    # Demo application
    └── src/main/java/io/runcycles/demo/client/spring/
        ├── controller/
        │   ├── LlmController.java           # LLM endpoints with error handling
        │   └── DemoController.java          # Central demo REST API (/api/demo/*)
        ├── service/
        │   ├── LlmService.java              # @Cycles with context, metrics, metadata
        │   ├── AnnotationShowcaseService.java # Annotation variations (units, TTL, etc.)
        │   ├── ProgrammaticClientService.java # Direct CyclesClient usage
        │   └── EventService.java            # Standalone events (direct debit)
        ├── resolvers/
        │   └── CyclesTenantResolver.java    # Dynamic tenant via CyclesFieldResolver
        ├── error/
        │   └── CyclesExceptionHandler.java  # Global error handler
        └── resources/
            └── application.yml              # Demo configuration
```

## Demo Application

The demo app at `cycles-demo-client-java-spring/` showcases every major feature of the starter.

**Prerequisites:** You need a running Cycles stack with a tenant, API key, and budget. Follow the [deployment guide](https://runcycles.io/quickstart/deploying-the-full-cycles-stack) to set up the `acme-corp` tenant used by the demo. Then:

```bash
cd cycles-demo-client-java-spring
export CYCLES_API_KEY=cyc_live_...   # paste the key from the deployment guide
mvn spring-boot:run
```

Start with the simplest endpoint:
```bash
curl -X POST http://localhost:7955/api/demo/annotation/minimal?input=hello
```

Hit `GET http://localhost:7955/api/demo/index` for a full listing of all endpoints with copy-paste curl commands.

Key demo scenarios:
- **`/api/llm/*`** — `@Cycles` annotation with `CyclesContextHolder`, `CyclesMetrics`, and `commitMetadata`
- **`/api/demo/annotation/*`** — Annotation variations: per-annotation budget targeting (`workspace`/`app` override), `unit=TOKENS`, `unit=CREDITS`, `overagePolicy`, `ttlMs`/`gracePeriodMs`, `dryRun`, `dimensions`, `workflow`/`agent`
- **`/api/demo/client/*`** — Programmatic `CyclesClient` usage: reserve/commit, reserve/release, preflight `decide()`, `getBalances()`, `listReservations()`
- **`/api/demo/events/*`** — Standalone events via `createEvent()` (direct debit without reservation)

## Protocol Spec Coverage

This starter implements the [Cycles Protocol v0](https://github.com/runcycles/cycles-protocol/blob/main/cycles-protocol-v0.yaml) (v0.1.23).

| Feature | Status | Notes |
|---|---|---|
| `POST /v1/reservations` (create) | Implemented | Core — via `@Cycles` annotation and `CyclesClient` |
| `POST /v1/reservations/{reservation_id}/commit` | Implemented | Core — automatic after guarded method returns |
| `POST /v1/reservations/{reservation_id}/release` | Implemented | Core — automatic on method failure |
| `POST /v1/reservations/{reservation_id}/extend` | Implemented | Core — automatic heartbeat |
| `POST /v1/decide` | Implemented | Programmatic via `CyclesClient.decide()` |
| `GET /v1/reservations` | Implemented | Programmatic via `CyclesClient.listReservations()` |
| `GET /v1/reservations/{reservation_id}` | Implemented | Programmatic via `CyclesClient.getReservation()` |
| `GET /v1/balances` | Implemented | Programmatic via `CyclesClient.getBalances()` |
| `POST /v1/events` | Implemented | Programmatic via `CyclesClient.createEvent()` |
| `dry_run` on reservation | Implemented | Via `@Cycles(dryRun = true)` — method does not execute |
| `metrics` on commit | Implemented | Auto `latency_ms`; user sets via `CyclesContextHolder` |
| `metadata` on requests | Implemented | User sets commit metadata via `CyclesContextHolder` |
| `X-Idempotency-Key` header | Implemented | Sent automatically on all POST requests |
| `Subject.dimensions` | Implemented | Via `@Cycles(dimensions = {"key=value"})` |

## Self-Invocation (Internal Method Calls)

Spring's proxy-based AOP **does not intercept internal method calls** within the same class. If a method calls another method in the same bean using `this.method()`, the call bypasses the proxy and the `@Cycles` aspect never fires.

```java
// BROKEN — @Cycles is silently ignored on internal calls
@Service
public class MyService {

    public String handleRequest(String input) {
        return guardedCall(input);  // calls this.guardedCall() — bypasses proxy
    }

    @Cycles("#input.length() * 10")
    public String guardedCall(String input) {
        return "Processed: " + input;  // @Cycles never activates
    }
}
```

### Workaround 1: Extract to a Separate Bean (Recommended)

Move the `@Cycles`-annotated method into its own `@Service` and inject it:

```java
@Service
public class GuardedService {

    @Cycles("#input.length() * 10")
    public String guardedCall(String input) {
        return "Processed: " + input;  // @Cycles works — called through proxy
    }
}

@Service
public class MyService {

    @Autowired
    private GuardedService guardedService;

    public String handleRequest(String input) {
        return guardedService.guardedCall(input);
    }
}
```

### Workaround 2: Self-Inject the Proxy

If extracting a bean is impractical, inject the proxy of your own class using `@Lazy`:

```java
@Service
public class MyService {

    @Lazy
    @Autowired
    private MyService self;

    public String handleRequest(String input) {
        return self.guardedCall(input);  // calls through proxy — @Cycles works
    }

    @Cycles("#input.length() * 10")
    public String guardedCall(String input) {
        return "Processed: " + input;
    }
}
```

> **Startup warning:** The starter logs a `WARN` at startup when it detects a bean where some methods have `@Cycles` and others do not, since this pattern is susceptible to self-invocation issues. The warning is informational — it does not block startup.

## Nested @Cycles (Cross-Service Calls)

Calling a `@Cycles`-annotated method from inside another `@Cycles`-annotated method — even across different beans — throws an `IllegalStateException`. This is intentional:

- **Double-counting:** The outer reservation already reserves budget for the full operation. An inner reservation would deduct *additional* budget from the same pool, over-reserving.
- **Protocol design:** The Cycles Protocol v0 has no concept of parent/child reservations. Each reservation is independent and atomic.

```java
// BROKEN — throws IllegalStateException("Nested @Cycles not supported")
@Service
public class Orchestrator {

    @Autowired private LlmService llmService;

    @Cycles("#tokens * 10")
    public String orchestrate(int tokens) {
        return llmService.generate("hello", tokens);  // throws!
    }
}

@Service
public class LlmService {

    @Cycles("#tokens * 5")  // ← second @Cycles while outer is active
    public String generate(String prompt, int tokens) { ... }
}
```

**Correct pattern:** Place `@Cycles` at the outermost entry point only. Inner services should be plain methods:

```java
@Service
public class Orchestrator {

    @Autowired private LlmService llmService;

    @Cycles("#tokens * 10")
    public String orchestrate(int tokens) {
        return llmService.generate("hello", tokens);  // works — no @Cycles on inner method
    }
}

@Service
public class LlmService {

    // No @Cycles here — called from within an already-guarded operation
    public String generate(String prompt, int tokens) { ... }
}
```

## Threading Model

`CyclesContextHolder` uses `ThreadLocal` to propagate reservation context to the guarded method. This works correctly with blocking Spring MVC but **does not work with reactive WebFlux pipelines**. Context will not propagate across reactive operator boundaries (e.g. `Mono.flatMap`, `Flux.map`), and calling `CyclesContextHolder.get()` from a scheduler thread will return `null`.

If you are using WebFlux, do not rely on `CyclesContextHolder` inside reactive chains. This is a known design constraint for v0 — the library targets Spring MVC and blocking Spring AI workloads.

## Documentation

- [Cycles Documentation](https://runcycles.io) — full docs site
- [Spring Boot Quickstart](https://runcycles.io/quickstart/getting-started-with-the-cycles-spring-boot-starter) — getting started guide
- [Spring Client Configuration Reference](https://runcycles.io/configuration/client-configuration-reference-for-cycles-spring-boot-starter) — all configuration options

## License

Apache 2.0
