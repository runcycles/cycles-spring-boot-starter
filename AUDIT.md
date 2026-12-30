# Cycles Protocol v0.1.25 — Client (Spring Boot Starter) Audit

## 2026-12-30 — Correct the 0.3.6 release notes (no version bump)

The 0.3.6 notes said that `jackson-databind` 2.21.10 fixes all four issues. CVE-2026-142547 is in `jackson-core`, which moves to 2.21.10 together with it, so 0.3.6 brings all four fixes as stated. The notes also left out Jackson 3: Spring Boot 4.0.11, 4.1.4 and 4.2.1 manage 3.1.9, and 3.1.10 fixes the same four issues. The changelog now covers both points, the entry below names the right modules, and the GitHub release notes get the changelog text. Found by the review of cycles-spring-ai-starter #146.

## 2026-12-29 — Jackson 2.21.10 (0.3.6)

**Change.** `jackson-databind` moves from 2.21.9 to 2.21.10, released on 2026-12-12, and brings `jackson-core` 2.21.10. Together they fix CVE-2026-142546, CVE-2026-150521 and GHSA-268j-6pjg-73vh (`jackson-databind`) and CVE-2026-142547 (`jackson-core`). No production Java code or protocol change.

**Why not 2.23.1 (Dependabot #156).** 2.21 is Jackson's long-term support line and the one that Spring Boot 3.5.16, 4.0.11, 4.1.4 and 4.2.1 manage; 2.23 is not long-term, and 2.22 closed when 2.23.0 came out. 2.21.9 and 2.21.10 together carry every security fix listed for 2.23.1. Resolving sample applications showed the cost of 2.23.1: with Gradle's `platform(...)`, Jackson's BOM moved the application's other Jackson 2 modules to 2.23 as well, and an unmanaged Maven application got `jackson-databind` 2.23.1 next to 2.21.4 modules. With the Spring Boot parent or the `io.spring.dependency-management` plugin nothing changed. Dependabot now ignores minor and major Jackson 2 updates; patch updates still come through.

**Verification.** 584 tests pass with 2.21.10 on Spring Boot 3.3.13, 3.4.13, 3.5.16, 4.0.11, 4.1.4 and 4.2.1, with the 95% coverage gate met on 3.5.16. The CI job `Spring Boot compatibility` keeps using the Jackson version each release manages, so the 2.21.10 runs on the other five lines were made locally. The release also carries `aspectjweaver` 1.9.27 (#157).

## 2026-12-28 — Spring Boot 4 support (0.3.5)

**Problem.** 0.3.4 does not start in a plain Spring Boot 4 application. The commit journal uses Jackson 2 (`TypeReference`, `ObjectMapper`), which Spring Boot 4's web starters no longer bring in, so it worked only if another library supplied it. `spring-boot-starter-aop` has no Spring Boot 4 release either.

**Change.** The starter declares `jackson-databind` 2.21.9 and `aspectjweaver` 1.9.25.1 directly and drops `spring-boot-starter-aop`. Nothing else in that starter is lost: `spring-aop` still arrives with `spring-boot-starter-webflux`, and `AopAutoConfiguration` is in `spring-boot-autoconfigure` on both lines. Jackson is ahead of the 2.21.4 that Spring Boot 3.5.16 manages because that version has open advisories. No production Java code changes and no protocol change.

**One jar for every line.** The new CI job `Spring Boot compatibility` compiles once against 3.5.16 and runs those classes on 3.3.13, 3.4.13, 4.0.11, 4.1.4 and 4.2.1 with the AspectJ and Jackson 2 versions each release manages. The new `CyclesApplicationTest` starts a real application and checks that a denied reservation stops an `@Cycles` method, because the aspect works only if Spring Boot's own auto-configuration enables it.

**Why the build stays on Spring Boot 3.5.16.** Building on 4.0.11 was tried first, because GHSA-qrf8-rpgm-gx6r on `spring-boot-autoconfigure` has no open-source fix in the 3.5 line. It moved a Spring Boot 3.5.16 application to 4.0.11 with Gradle's `platform(...)` BOM or no version management, and gave an unmanaged Maven application a mix of both. Built on 3.5.16, the starter leaves such applications on 3.5.16. On other versions, a build that does not enforce its Spring Boot version can still end up with some modules on 3.5.16, as with earlier releases; the README says how to enforce it. The advisory concerns Spring Security request matchers, which the starter does not use; the application's own Spring Boot version decides whether it is affected. The Dependabot alert therefore stays open.

**Verification.** 584 tests pass on 3.3.13, 3.4.13, 3.5.16, 4.0.11, 4.1.4 and 4.2.1 from the same compiled classes, with the 95% coverage gate met on 3.5.16. Plain web applications on 3.5.16, 4.0.11 and 4.2.1 start with the packaged jar and guard an `@Cycles` method; the 4.0.11 one fails to start with 0.3.4. With Gradle `platform(...)`, a 3.5.16 application stays on 3.5.16 and a 4.2.1 application on 4.2.1.

## 2026-12-09 — Fallback overage policy and undecodable error bodies (0.3.4)

**Fallback events.** `CyclesLifecycleService.buildEventFallbackBody` omitted `overage_policy`, relying on the spec default `ALLOW_IF_AVAILABLE` ("never rejects"). cycles-protocol runtime 0.1.25.19 removed that schema default: an omitted policy now inherits the deepest budget's `commit_overage_policy`, then the tenant's `default_commit_overage_policy`. cycles-server 0.1.25.64 implements it, so against an inherited `REJECT` with insufficient funds the fallback event returned `409 BUDGET_EXCEEDED` and completed spend went unrecorded. New fallback bodies set `overage_policy: ALLOW_IF_AVAILABLE`, matching cycles-spring-ai-starter 0.4.1. Journaled bodies are replayed unchanged, because the event reuses the commit's idempotency key.

**Undecodable error bodies.** `DefaultCyclesClient.exchangeAndMap` decoded every body as a JSON map; a decode failure escaped to the outer catch and became `CyclesResponse.transportError`, dropping the status. A `409` from a proxy with an HTML body was therefore indistinguishable from an unreachable server, and the Spring AI starter's `fail-open=true` path ran the call unbudgeted. For non-2xx responses, any exception while reading the body (codec failure, unsupported or invalid content type, `DataBufferLimitException` past the 256 KiB codec limit, a read failure) now yields the real status, the stand-in body `{"error": "UNKNOWN", "message": "HTTP <status> response body could not be decoded"}`, and the new `CyclesResponse.isBodyUnreadable()` flag. For a `410` the stand-in code is `RESERVATION_EXPIRED`, because the protocol returns 410 only with that code (cycles-protocol-v0: "Expired reservations MUST return HTTP 410 with error=RESERVATION_EXPIRED"). Body extraction is deferred so a content-type parse error raised synchronously is handled the same way.

Each caller keeps the outcome it had when these responses were transport errors, except that the status is now available:
- `JournaledCommitRetryEngine` (and `InMemoryCommitRetryEngine`, which extends it) treats an unreadable error, including `401`/`403`, as transient for both commits and expired-commit events; an unreadable `410` on a commit still switches to event mode. Without this, the stand-in `UNKNOWN` would hit the "4xx without a recognized code" branch, and an HTML `403` the authentication branch, both of which end the run; with journaling disabled that would lose the spend.
- `CyclesLifecycleService` checks a raw `410` before the transient branch, so an expired commit schedules the event fallback immediately whatever its body says. `RESERVATION_EXPIRED` on any other status keeps its original place after the transient branch, so a `429` honors `Retry-After` and an ambiguous `5xx` is replayed with the same key before any separate event debit.
- Spring AI 0.4.1 sees `UNKNOWN` (retryable) on a commit and schedules a durable retry. For an unreadable `410` it sees `RESERVATION_EXPIRED` and schedules the event fallback. (Spring AI checks retryable codes before `410`, so `UNKNOWN` there would have retried the expired commit.) An empty body was rejected because Spring AI releases a reservation on a commit `4xx` with no error code; this starter's own `@Cycles` lifecycle schedules a same-key replay for that case. Spring AI's reserve classifier still treats any `409` other than `IDEMPOTENCY_MISMATCH` as a denial.
- 2xx decode failures remain transport errors; a fail-open caller such as Spring AI still proceeds without a reservation in that case, as before.

**Verification.** `CyclesLifecycleServiceTest` asserts the policy on the fallback body, that an unreadable `410` schedules the event fallback without a commit retry or release, and that a `503` carrying `RESERVATION_EXPIRED` schedules a commit retry, not an event. `DefaultCyclesClientTest` covers `409` responses with an HTML body, malformed JSON, a body over the codec limit and an invalid `Content-Type`; a commit `409` with an HTML body (retryable code); an HTML `410` (`RESERVATION_EXPIRED`); and a malformed `200` (still a transport error). `JournaledCommitRetryEngineTest` covers retrying an unreadable commit `409` and `403` to success, an unreadable `410` switching to event mode, and retrying an unreadable event `409` to success. `mvn verify`: 583 tests pass; JaCoCo instruction coverage from a freshly generated report 95.96% (12,281 of 12,798; gate 95%).

## 2026-12-06 — Dependabot dependency review

PRs #150 and #151 align the Java client and its demo on Maven Flatten Plugin 1.10.1 for POM generation.

## 2026-11-22 — Dependabot dependency review

PR #143 updated `actions/setup-java` in CI and publishing. The `d1374f8` pin matches upstream v6.3.0, and both workflows continue to select Temurin JDK 21.

## 2026-11-14 — Dependabot Java build tooling review

Consolidates PRs #139, #141, and #142: SHA-pinned `actions/setup-java`
6.2.0 and Flatten Maven Plugin 1.9.0 in the client and demo modules. The
action SHA `77dd5b2ce225ea11469928ac317850245a74ae78` matches the upstream
v6.2.0 tag. Flatten 1.9.0 requires Maven 3.9.0 or later; this source-build
requirement is now documented in the README. Existing
`resolveCiFriendliesOnly` settings and release publishing behavior are preserved.

References:

- https://github.com/actions/setup-java/releases/tag/v6.2.0
- https://github.com/mojohaus/flatten-maven-plugin/releases/tag/1.9.0

No runtime dependencies, public APIs, or YAML protocol contracts change.
The existing 95% instruction-coverage gate is retained. The combined update
must pass Java build/tests, coverage, demo compilation, and durable recovery
conformance before merge; no release publication is triggered by this review.

Local validation with Maven 3.9.4 and Java 21: all 570 client tests pass;
instruction coverage is 95.94% and line coverage is 95.99%. Client clean
install and demo clean verify both succeed. The generated flattened client
POM resolves the artifact version to `0.3.3`.

## 2026-10-30 — Dependabot CodeQL uploader review

PR #137 updates the SHA-pinned CodeQL SARIF uploader from 4.39.0 to 4.39.1.
The new SHA, 9b3254085494b55a0f7c4c2b3d2d52cc712ce370, was verified
against the upstream annotated v4.39.1 tag. Current main is incorporated
before rerunning CI. Runtime dependencies and YAML protocol contracts are
unchanged by this maintenance update. Java build/tests, coverage, and
durable recovery conformance must pass before merge; coverage gates remain
unchanged.

## 2026-10-23 — Publishing and workflow dependency maintenance

Consolidates Dependabot PRs #133, #132, and #134: Central publishing Maven plugin
0.12.0, setup-java 6.1.0, and CodeQL SARIF uploader 4.39.0. Action pins were
verified against upstream release tags. Plugin 0.12.0 fixes Maven 3.10
staging metadata and adds opt-in skipUpload; existing publishing settings
are preserved. Reference: https://central.sonatype.org/publish/publish-portal-maven/

No runtime dependencies, public APIs, or YAML protocol contracts change.
Existing Java 21 build, tests, coverage, and applicable recovery-conformance
gates must pass on the consolidated commit before merge. Coverage thresholds
remain unchanged. Publishing-profile validation does not upload artifacts.


## 2026-08-06 — Never release known spend (v0.3.3)

Recognized terminal commit rejection no longer releases a reservation after
the guarded method completed. Release is scoped to an exception from the
method itself; post-action settlement failures surface without returning
known-spend budget. Missing required `actual` configuration now fails before
reservation/action execution, while a failing explicit actual expression
falls back to the estimate with `metadata.actual_source=estimate` so completed
work is still settled. Regression tests cover all three boundaries. Final
verification: 570 tests pass; coverage is 95.89% instructions, 95.92% lines,
and 84.63% branches; the full Maven verify and artifact builds are clean.

## 2026-07-30 — machine-readable recovery evidence

No runtime change. Durable recovery conformance now emits and uploads the
profile 0.3 machine-readable evidence report from both CI and release
workflows, even when a scenario fails. The report binds all 12 scenarios and
their exact native tests to the SDK commit, protocol commit, catalog digest,
and Actions run. The README badge links the public SDK conformance matrix.

## 2026-07-27 — Heartbeat drift fix + estimate-as-actual marker

v0.3.1. Heartbeat redesigned around a conservative lead lower bound (v2.3): `extend_by_ms` is relative to the current `expires_at_ms` per spec, so the old extend-every-`ttl/2`-tick loop drifted expiry `+ttl/2` per beat (zombie budget lockup on process death) and burned the server's capped `extension_count` twice as fast. Each beat now computes `leadMinMs = grantsSum − elapsedMonotonicMs` (grants = differences of successive returned `expires_at_ms`, same server frame — no cross-clock math; starts at 0), skips only at `leadMin ≥ 1.5·lastGrant`, and otherwise extends by the *requested* ttl; beats are one-shot and self-rescheduling (next delay `clamp(grant/2, 500, requestedTtl/2)`), which removes the fixed-rate catch-up hazard by construction. The first beat is IMMEDIATE (~0ms): tenant policy `max_reservation_ttl_ms` caps the granted TTL silently and the create response has no effective-TTL field, so any bounded first-beat delay can outlive a small capped lease — the immediate extend primes the grant observation instead (v2.2's Date-derived first-beat hint is removed from the heartbeat path; `CyclesResponse.getDateMs()` stays as a general accessor), and a transiently failed primed beat retries at `min(requestedTtl/2, 30s)` with the same idempotency key — never at 0 (no hot-loop against a down server). Spec review round 4 also flagged the maximum-LEAD clamp regime: when a depleting budget holds expiry at ≈ now+L, successive `expires_at_ms` differences measure elapsed time, not lease, and grant-derived cadence would collapse to the floor and burn `max_extensions` in seconds — a success whose grant is ≤0, or both <0.9× the requested ttl and inside the elapsed band (0.75×–1.25× elapsed-since-last-success), now HOLDS the cadence at `min(requestedTtl/2, 30s)` (never tightens) and warns once per heartbeat (likely budget depletion); real per-extend grants still tighten normally. The band's lower bound fixes a sticky misclassification (caught by the Rust port, adopted fleet-wide): after a `leadMin` skip the next grant spans a doubled gap, so a genuine grant-clamped server shows grant ≈ elapsed exactly once — upper-bound-only would lock it in the hold, where a clamped lease banks less than elapsed per cycle and decays to a lapse; with the band the hold lasts at most one cycle (ratio falls to ~0.5, exits, re-tightens) while a true maximum-lead clamp tracks any gap (ratio ≈ 1) and stays held. Failed extends replay the same idempotency key next beat; 410/`RESERVATION_EXPIRED`/`RESERVATION_FINALIZED`/`MAX_EXTENSIONS_EXCEEDED`/`TENANT_CLOSED`/`NOT_FOUND` cancel the heartbeat permanently; the 1000ms interval floor is removed (spec ttl min 1000 → steady-state delay ≥500ms). Round-5 spec review (user-approved) established the (grant, elapsed) heuristic is formally undecidable (sticky counterexample: ttl 24s, +10s grants → held cadence 12s → post-skip ratio 0.833 stays in-band forever, lease erodes to lapse), so spec PR #148 adds `remaining_ttl_ms` (int64 ≥0, remaining lifetime at response evaluation, same snapshot as `expires_at_ms`, present on successful live-reservation responses, absent on dry-run/DENY) to both create and extend responses — parsed via `ReservationResult`/`ExtendResult.getRemainingTtlMs()` and NORMATIVE for scheduling when present, per the settled spec (PR #148 head dd60c27, HEARTBEAT GUIDANCE = authority): only a schema-valid HTTP 200 extend response (`status=ACTIVE` + `expires_at_ms`) or the initial create counts as success in field mode — any other/malformed 2xx is ambiguous → transient with same-key recovery; scheduling uses per-attempt monotonic rtt (rounded up, max tracked), `leadFloor = max(0, remaining − rtt)`, `attemptBudget = max(enforcedRequestTimeout, 1s, 2×maxRtt)` (autoconfiguration wires `cycles.http.connect-timeout + read-timeout`; unknown → +∞ → delay 0), `safetyMargin = max(1s, 2×maxRtt)`, `retryReserve = 2×attemptBudget + safetyMargin`, `nextDelay = max(0, leadFloor − retryReserve)` — recomputed from every schema-valid response, first beat from the create's field (no 0ms prime; create replays recompute the field server-side, rtt is per-attempt), `leadMin` skip bypassed, overflow-safe saturating ms arithmetic, budgets/margins rounded up and leads/delays down. Zero-delay guard: a schema-valid success with `nextDelay = 0` permits one immediate fresh attempt (new key); a second consecutive zero stops and surfaces (lease shorter than the retry-safety budget) — unknown timing/timeout never downgrades to the fieldless fallback. Recovery (timeout/conn/5xx/429/ambiguous-2xx): `currentLeadEstimate = max(0, lastLeadFloor − elapsedSinceThatResponse)`, `retryWindow = currentLeadEstimate − attemptBudget − safetyMargin` unclamped; window <0 → stop, no retry; non-429 retries the same key after `min(30s, lead/4, window)`; 429 retries at exactly `1000×Retry-After` only when ≤ window, else stops; recovery repeats with lead/window recomputed after every failure, window=0 → one immediate retry then stop, plus a no-progress guard; other 4xx → stop and surface without key rotation. Grants/`leadMin` bookkeeping keeps running so the band heuristic — now explicitly the best-effort fallback, valid only for per-extend-delta clamping servers (sticky window grant ∈ [0.75×min(ttl/2, 30s), 0.9×ttl)) — takes over the moment a schema-valid response lacks the field. Separately, when the estimate is committed as actual (`useEstimateIfActualNotProvided` fallback), the commit metadata now carries `actual_source=estimate` (also flows into the `/v1/events` recovery body). 556 tests pass; JaCoCo ≥95% INSTRUCTION gate met (98.35%).

Final self-review correction: the strict success predicate is uniform in both
server-authoritative and fieldless fallback scheduling. Only a complete,
schema-valid HTTP 200 create/extend response succeeds; malformed or non-200
2xx responses remain ambiguous and recover with the same key. The create
deadline covers the whole attempt, one same-key create recovery is allowed,
post-receipt setup time is deducted, and reliable pre-field RTT samples stay
in the safety budget. This supersedes the older any-2xx wording above.
The final Maven verification ran 562 tests with no failures; JaCoCo instruction
coverage remains 98.35%.

## 2026-07-27 — Durable commit retries (journal + /v1/events fallback)

v0.3.0. Ports cycles-client-python PR #89's full three-round design (shipped in Python v0.5.0 and TypeScript v0.4.0) with a byte-compatible journal format and pinned cross-SDK `authFingerprint` vectors. Failed commits are journaled to `~/.runcycles/commit-journal/<fingerprint>/` before background retries start and replayed once per identity on the next JVM start by the new autoconfigured `JournaledCommitRetryEngine`; `RESERVATION_EXPIRED` now recovers spend via `POST /v1/events` instead of dropping it, 429 honors/persists `Retry-After`, 401/403 retains the journal and never releases. New `cycles.journal.*` and `cycles.retry.flush-timeout` properties. 504 tests pass; JaCoCo ≥95% INSTRUCTION gate met.

Self-review hardening (same date): UNKNOWN-code/codeless 4xx now retains the journal entry instead of discarding it, bare 410s (even bodyless) trigger the expired `/v1/events` fallback in both engine and lifecycle, `Retry-After` parsing rejects negatives and clamps to 1h everywhere it is seeded/stashed/restored, the deprecated 2-arg `schedule` Jackson-converts POJO bodies instead of nulling them, the journal's non-atomic move fallback is limited to `AtomicMoveNotSupportedException`, `destroy()` releases the replay claim for same-JVM restarts, and memory-only flush timeouts log at ERROR.

**Date:** 2026-07-11 (Unreleased — adds two additive `ErrorCode` enum constants to `cycles-client-java-spring/.../model/ErrorCode.java`: `LIMIT_EXCEEDED` (HTTP 429 throttling with `Retry-After`, runtime spec `cycles-protocol-v0.yaml` revision v0.1.25.12) and `TENANT_CLOSED` (HTTP 409 permanent denial on a CLOSED owning tenant, also a `reason_code` on dry-run/decide DENYs, revision v0.1.25.13). Enum order matches the spec `ErrorCode` enum: `… MAX_EXTENSIONS_EXCEEDED, LIMIT_EXCEEDED, TENANT_CLOSED, INTERNAL_ERROR`. Enum-only, mirroring the sibling `BUDGET_CLOSED`/`BUDGET_EXCEEDED` codes — no new typed exception subclass. Retryability wired via `ErrorCode.isRetryable()`: `LIMIT_EXCEEDED`=true (transient), `TENANT_CLOSED`=false (permanent). Forward-compat note: unknown codes previously deserialized to `UNKNOWN`, which `isRetryable()` treats as retryable — so `TENANT_CLOSED` was silently retryable before this change; this is partly a retry-semantics correction, not just typing. 441 tests pass; JaCoCo ≥95% INSTRUCTION gate met.),
2026-06-18 (v0.2.5 — adds declarative commit metadata binding via `@Cycles(metadata = "...")`; metadata SpEL is evaluated at commit time against the method invocation, merged with `CyclesContextHolder` commit metadata, and skipped non-fatally on evaluation failure. Version bumped via the single `.mvn/maven.config` source of truth.),
2026-05-22 (v0.2.4 — `expires_from`/`expires_to` and `finalized_from`/`finalized_to` ISO-8601 window-filter passthrough on `listReservations` per `cycles-protocol-v0.yaml` revision 2026-05-22; closes the Spring Boot starter side of runcycles/cycles-server#162. No code change — `Map<String, String>` already forwards arbitrary keys; added a regression test on `DefaultCyclesClient` that pins all four new params on the wire. Spring's `WebClient` leaves colons unencoded (same as v0.2.3). 434 tests pass; JaCoCo gate met.),
2026-05-21 (v0.2.3 — `from` / `to` ISO-8601 window-filter passthrough on `listReservations` per `cycles-protocol-v0.yaml` revision 2026-05-21; closes the Spring Boot starter side of runcycles/cycles-server#159. No code change — `Map<String, String>` already forwards arbitrary keys; added a regression test on `DefaultCyclesClient` that pins the passthrough. Spring's `WebClient` leaves colons unencoded in the query component (RFC 3986 §3.4-valid), so the wire form is `from=2026-05-21T00:00:00Z`. 433 tests pass; JaCoCo coverage gate met. Version bumped via the single `.mvn/maven.config` source of truth.),
2026-03-08
**Spec:** `cycles-protocol-v0.yaml` (OpenAPI 3.1.0, v0.1.25)
**Client:** `cycles-client-java-spring` (Spring Boot 3.5.15 / Java 21 / WebClient)
**Server audit:** See `cycles-server/AUDIT.md` (all passing)

---

## Summary

| Category | Pass | Issues |
|----------|------|--------|
| Endpoints & HTTP Methods | 9/9 | 0 |
| Request Schemas (field names & JSON keys) | 6/6 | 0 |
| Response Schemas (field names & JSON keys) | 10/10 | 0 |
| Enum Values | 5/5 | 0 |
| Nested Object Serialization | 6/6 | 0 |
| Auth Header (X-Cycles-API-Key) | — | 0 |
| Idempotency (header ↔ body sync) | — | 0 |
| Subject Validation | — | 0 |
| Response Header Capture | — | 1 |
| Client-Side Spec Constraint Validation | — | 1 |
| Default Value Handling (typed DTOs) | — | 1 |

**Overall: Client is protocol-conformant.** All endpoints, schemas, field names, JSON keys, and enum values match the OpenAPI spec and server implementation exactly. Three non-critical gaps identified (response headers, client-side validation, default handling).

---

## Audit Scope

Compared the following across all three artifacts (spec YAML, server Java, client Java):
- All 9 endpoint paths, HTTP methods, and path/query parameters
- All 6 request DTO `toMap()` serializations vs spec schemas
- All 10 response DTO `fromMap()` deserializations vs spec schemas
- All 5 enum types and their values
- Nested object serialization (Subject, Action, Amount, SignedAmount, Caps, StandardMetrics)
- Auth and idempotency header handling
- Subject constraint validation (`anyOf` / at least one standard field)
- Annotation-based request building (`CyclesRequestBuilderService`)
- Lifecycle orchestration (`CyclesLifecycleService`)

---

## PASS — Correctly Implemented

### Endpoints (all 9 match spec and server)

| Spec Endpoint | Client Path | HTTP Method | Match |
|---|---|---|---|
| `/v1/decide` | `/v1/decide` | POST | PASS |
| `/v1/reservations` (create) | `/v1/reservations` | POST | PASS |
| `/v1/reservations` (list) | `/v1/reservations` | GET | PASS |
| `/v1/reservations/{reservation_id}` | `/v1/reservations/{reservation_id}` | GET | PASS |
| `/v1/reservations/{reservation_id}/commit` | `/v1/reservations/{reservation_id}/commit` | POST | PASS |
| `/v1/reservations/{reservation_id}/release` | `/v1/reservations/{reservation_id}/release` | POST | PASS |
| `/v1/reservations/{reservation_id}/extend` | `/v1/reservations/{reservation_id}/extend` | POST | PASS |
| `/v1/balances` | `/v1/balances` | GET | PASS |
| `/v1/events` | `/v1/events` | POST | PASS |

### Request Schemas (all match spec JSON keys)

**ReservationCreateRequest** — spec required: `[idempotency_key, subject, action, estimate]`
- `toMap()` keys: `idempotency_key`, `subject`, `action`, `estimate`, `ttl_ms`, `grace_period_ms`, `overage_policy`, `dry_run`, `metadata` — all snake_case, all match spec

**CommitRequest** — spec required: `[idempotency_key, actual]`
- `toMap()` keys: `idempotency_key`, `actual`, `metrics`, `metadata` — all match spec

**ReleaseRequest** — spec required: `[idempotency_key]`
- `toMap()` keys: `idempotency_key`, `reason` — all match spec

**DecisionRequest** — spec required: `[idempotency_key, subject, action, estimate]`
- `toMap()` keys: `idempotency_key`, `subject`, `action`, `estimate`, `metadata` — all match spec

**EventCreateRequest** — spec required: `[idempotency_key, subject, action, actual]`
- `toMap()` keys: `idempotency_key`, `subject`, `action`, `actual`, `overage_policy`, `metrics`, `client_time_ms`, `metadata` — all match spec

**ReservationExtendRequest** — spec required: `[idempotency_key, extend_by_ms]`
- `toMap()` keys: `idempotency_key`, `extend_by_ms`, `metadata` — all match spec

### Response Schemas (all match spec JSON keys)

| Spec Schema | Client Class | JSON Keys | Match |
|---|---|---|---|
| `ReservationCreateResponse` | `ReservationResult` | `decision`, `reservation_id`, `affected_scopes`, `expires_at_ms`, `scope_path`, `reserved`, `caps`, `reason_code`, `retry_after_ms`, `balances` | PASS |
| `CommitResponse` | `CommitResult` | `status`, `charged`, `released`, `balances` | PASS |
| `ReleaseResponse` | `ReleaseResult` | `status`, `released`, `balances` | PASS |
| `DecisionResponse` | `DecisionResult` | `decision`, `caps`, `reason_code`, `retry_after_ms`, `affected_scopes` | PASS |
| `EventCreateResponse` | `EventResult` | `status`, `event_id`, `balances` | PASS |
| `ReservationExtendResponse` | `ExtendResult` | `status`, `expires_at_ms`, `balances` | PASS |
| `BalanceResponse` | `BalanceQueryResult` | `balances`, `has_more`, `next_cursor` | PASS |
| `ReservationDetail` | `ReservationDetailResult` | `reservation_id`, `status`, `idempotency_key`, `subject`, `action`, `reserved`, `committed`, `created_at_ms`, `expires_at_ms`, `finalized_at_ms`, `scope_path`, `affected_scopes`, `metadata` | PASS |
| `ReservationSummary` | `ReservationSummaryResult` | `reservation_id`, `status`, `idempotency_key`, `subject`, `action`, `reserved`, `created_at_ms`, `expires_at_ms`, `scope_path`, `affected_scopes` | PASS |
| `ReservationListResponse` | `ReservationListResult` | `reservations`, `has_more`, `next_cursor` | PASS |

### Nested Object Schemas (all match)

| Spec Schema | Client Class | JSON Keys | Match |
|---|---|---|---|
| `Subject` | `Subject` | `tenant`, `workspace`, `app`, `workflow`, `agent`, `toolset`, `dimensions` | PASS |
| `Action` | `Action` | `kind`, `name`, `tags` | PASS |
| `Amount` | `Amount` | `unit`, `amount` | PASS |
| `SignedAmount` | `SignedAmount` | `unit`, `amount` | PASS |
| `Caps` | `Caps` | `max_tokens`, `max_steps_remaining`, `tool_allowlist`, `tool_denylist`, `cooldown_ms` | PASS |
| `StandardMetrics` | `CyclesMetrics` | `tokens_input`, `tokens_output`, `latency_ms`, `model_version`, `custom` | PASS |
| `Balance` | `Balance` | `scope`, `scope_path`, `remaining` (SignedAmount), `reserved`, `spent`, `allocated`, `debt`, `overdraft_limit`, `is_over_limit` | PASS |
| `ErrorResponse` | `ErrorResponse` | `error`, `message`, `request_id`, `details` | PASS |

### Enum Values (all match spec)

| Spec Enum | Client Enum | Values | Match |
|---|---|---|---|
| `DecisionEnum` | `Decision` | `ALLOW`, `ALLOW_WITH_CAPS`, `DENY` | PASS |
| `UnitEnum` | `Unit` | `USD_MICROCENTS`, `TOKENS`, `CREDITS`, `RISK_POINTS` | PASS |
| `CommitOveragePolicy` | `CommitOveragePolicy` | `REJECT`, `ALLOW_IF_AVAILABLE`, `ALLOW_WITH_OVERDRAFT` | PASS |
| `ReservationStatus` | `ReservationStatus` | `ACTIVE`, `COMMITTED`, `RELEASED`, `EXPIRED` | PASS |
| `ErrorCode` | `ErrorCode` | All 17 spec values + `UNKNOWN` (client fallback) | PASS |

Note: Client `ErrorCode` adds `UNKNOWN` as a fallback for unrecognized server error codes. This is a client-side convenience and does not violate the spec.

### Auth & Idempotency (correct)

- **X-Cycles-API-Key**: Set on all requests via `WebClient` base configuration in `CyclesAutoConfiguration`
- **X-Idempotency-Key**: Extracted from request body `idempotency_key` field and set as header via `DefaultCyclesClient.extractIdempotencyKey()`. Supports both `Map` bodies (direct key lookup) and POJO bodies (reflection-based `getIdempotencyKey()` getter). Header and body values always match (copied from body to header), satisfying the spec rule: "If X-Idempotency-Key header is present and body.idempotency_key is present, they MUST match."

### Subject Validation (correct)

- `CyclesRequestBuilderService.validateMandatory()` requires `Subject.tenant` to be non-blank (spec: tenant MUST be validated against effective tenant)
- `CyclesRequestBuilderService.validateMandatory()` requires at least one standard field (spec: `anyOf` constraint)
- `Subject.hasAtLeastOneStandardField()` checks all 6 standard fields
- Field length validation: enforces `maxLength: 128` for all Subject fields (spec constraint)

### Annotation-Based Request Building (correct)

- `CyclesRequestBuilderService` validates:
  - `ttl_ms` range: 1000–86400000 (matches spec `minimum: 1000, maximum: 86400000`)
  - `grace_period_ms` range: 0–60000 (matches spec `minimum: 0, maximum: 60000`)
  - `extend_by_ms` range: 1–86400000 (matches spec `minimum: 1, maximum: 86400000`)
  - `overage_policy` against spec enum values
  - `unit` against spec enum values
  - `Amount >= 0` (matches spec `minimum: 0`)
  - `Action.kind` maxLength: 64, `Action.name` maxLength: 256

### Lifecycle Orchestration (correct)

- Reserve → Execute → Commit flow with proper cleanup (release on failure)
- Heartbeat-based TTL extension using `extend` endpoint
- Commit retry engine for transient failures (transport errors, 5xx)
- Declarative `@Cycles(metadata = "...")` commit metadata binding evaluates at commit time, merges with `CyclesContextHolder` metadata, and skips evaluation failures without failing the guarded call
- Dry-run handling returns `DryRunResult` without requiring commit/release
- `DENY` decision correctly raises `CyclesProtocolException`
- `ALLOW_WITH_CAPS` correctly propagates `Caps` via `CyclesReservationContext`

### HTTP Status Code Handling (correct)

- `is2xx()` correctly handles both 200 (most endpoints) and 201 (events)
- Error responses parsed via `ErrorResponse.fromMap()` for structured error extraction
- `ErrorCode` mapped from response body `error` field

---

## Issues Found

### Issue 1 (LOW): Response headers not captured

**Spec:** All endpoints define response headers `X-Request-Id` and `X-Cycles-Tenant`. `/v1/decide` additionally returns `X-RateLimit-Remaining` and `X-RateLimit-Reset`.

**Client:** `DefaultCyclesClient.exchangeAndMap()` only extracts the response body and HTTP status code. Response headers are discarded:

```java
// DefaultCyclesClient.java:137-158
private CyclesResponse<Map<String, Object>> exchangeAndMap(WebClient.RequestHeadersSpec<?> request) {
    return request.exchangeToMono(response ->
            response.bodyToMono(MAP_TYPE)
                    .defaultIfEmpty(Map.of())
                    .map(responseBody -> {
                        int status = response.statusCode().value();
                        // ← response headers not captured
                        ...
                    })
    ).block();
}
```

**Impact:** Callers cannot access `X-Request-Id` for log correlation or `X-Cycles-Tenant` for tenant verification. Not a protocol violation (headers are informational), but reduces observability.

**Recommendation:** Add `Map<String, String> responseHeaders` to `CyclesResponse` and populate it from `response.headers()`.

---

### Issue 2 (LOW): Typed DTOs don't validate spec constraints

**Spec:** Defines constraints on request fields:
- `IdempotencyKey`: `minLength: 1, maxLength: 256`
- `Subject` fields: `maxLength: 128`
- `Action.kind`: `maxLength: 64`, `Action.name`: `maxLength: 256`
- `Amount.amount`: `minimum: 0`
- `ttl_ms`: `minimum: 1000, maximum: 86400000`
- `grace_period_ms`: `minimum: 0, maximum: 60000`
- `extend_by_ms`: `minimum: 1, maximum: 86400000`

**Client:** The annotation-based path (`CyclesRequestBuilderService`) validates most of these. However, the typed DTO builders (`ReservationCreateRequest.Builder`, `CommitRequest.Builder`, etc.) perform no validation. A caller using:

```java
ReservationCreateRequest.builder()
    .ttlMs(-1L)          // violates minimum: 1000
    .gracePeriodMs(999999L) // violates maximum: 60000
    .build();
```

...would produce a request that the server rejects with 400.

**Impact:** Late error detection (server-side 400 instead of client-side exception). Not a protocol violation since the server enforces constraints.

**Recommendation:** Add validation in `build()` methods or document that typed DTOs require caller validation.

---

### Issue 3 (LOW): Typed DTO builders always emit spec-default values

**Spec:** Defines defaults for several fields:
- `ttl_ms` default: `60000`
- `grace_period_ms` default: `5000`
- `overage_policy` default: `ALLOW_IF_AVAILABLE`
- `dry_run` default: `false`

**Client:** The `ReservationCreateRequest.Builder` initializes these to spec defaults:

```java
private Long ttlMs = 60000L;
private Long gracePeriodMs = 5000L;
private CommitOveragePolicy overagePolicy = CommitOveragePolicy.ALLOW_IF_AVAILABLE;
private Boolean dryRun = false;
```

Since `toMap()` includes all non-null fields, requests built via the typed DTO always include `ttl_ms`, `grace_period_ms`, `overage_policy`, and `dry_run` — even when they match the server's defaults. The annotation-based path (`CyclesRequestBuilderService.buildReservation()`) correctly omits `overage_policy` when `ALLOW_IF_AVAILABLE` and `dry_run` when `false`.

**Impact:** Slightly verbose request payloads. Not a protocol violation (server accepts explicit defaults).

**Recommendation:** In `toMap()`, skip fields that match spec defaults, or change builder defaults to `null` and let the server apply defaults.

---

## Verdict

The client is **fully protocol-conformant** with the Cycles Protocol v0.1.23 OpenAPI spec. All 9 endpoints, 6 request schemas, 10 response schemas, 5 enum types, and all nested object serializations match the spec exactly. JSON field names use correct snake_case mapping throughout. Auth headers, idempotency handling, and subject validation all follow spec normative rules.

Three low-severity gaps identified (response header capture, typed DTO validation, default value handling) — none are protocol violations; all are quality-of-life improvements for client consumers.

---

## Changelog

### 2026-04-27 — Issue #49: SpEL on `@Cycles` subject fields + BeanPostProcessor warning

- `CyclesExpressionEvaluator.evaluateString` resolves SpEL on `@Cycles` subject fields (`tenant`, `workspace`, `app`, `workflow`, `agent`, `toolset`) when the annotation value's first non-whitespace character is `#`. Literal values (e.g. `workspace = "production"`) bypass the parser and remain unchanged — fully backward-compatible. `#result` is intentionally not exposed because subject fields are resolved before the guarded method runs.
- `CyclesRequestBuilderService` gains a context-aware `buildReservation` overload `(Cycles, long, String, String, Map, Method, Object[], Object)` that the AOP path uses. The existing 5-arg overload delegates with `null` invocation context (literal-only), so programmatic callers (`buildDecision`, `buildEvent`) keep their previous semantics.
- `CyclesAutoConfiguration#cyclesSelfInvocationDetector` is now `static`, eliminating the Spring startup warning *"Bean ... is not eligible for getting processed by all BeanPostProcessors"* and ensuring the configuration class is properly post-processed.
- New tests: `CyclesExpressionEvaluatorTest.EvaluateString` (literal/null/blank/`#var`/nested/safe-nav/non-String/leading-whitespace) and `CyclesRequestBuilderServiceTest.BuildReservationSpel` (end-to-end resolution of `@Cycles(workspace = "#workspaceId")` with fallback to resolver on null).

---

## 0.2.2 — Maven Central Metadata Refresh (2026-05-07)

**Files:** `cycles-client-java-spring/pom.xml`. **No code changes.** Wire format, public API, Spring AOP integration, and protocol conformance are identical to 0.2.1.

- **`<description>` rewritten** to lead with the cost / action / audit pillars and explicit AI-agent / Spring AI positioning: *"Spring Boot starter for AI agent runtime control with Cycles. Enforce LLM cost limits, tool call caps, action permissions, and audit trails on Spring AI / Spring Boot agents before execution. Reactive WebFlux client with @Cycles annotation, SpEL-based subject routing, and per-tenant budget enforcement."*
- **`<name>` updated** to *"Cycles Client Java Spring — AI agent runtime control for Spring Boot"*.

Maven Central uses the pom `<description>` as the primary search/snippet field (no keyword field exists in Maven coordinates), so it's the only SEO lever available for the artifact. The previous one-liner *"Spring-based Java client for the Cycles protocol."* offered no category-search surface.

Driven by package-portfolio SEO diagnostic. Companion fixes for other client packages tracked in their respective repos.

---

## CI: SNAPSHOT-version guard on publish.yaml (2026-05-12)

**Files:** `.github/workflows/publish.yaml`. **No code changes.** Wire format, public API, and protocol conformance unchanged.

Closes `runcycles/.github#61` for this repo. Mirrors the same fix already present in `cycles-spring-ai-starter/.github/workflows/publish.yaml`.

Added two guard steps to both jobs (`test-release-build` and `publish`):

1. **Verify pom version is not SNAPSHOT.** Reads the resolved project version via `mvn help:evaluate -Dexpression=project.version` and fails the workflow if it ends in `-SNAPSHOT`. Sonatype Central rejects SNAPSHOT publishes server-side, but a runner-side fail surfaces the operator error before the deploy phase.
2. **Verify pom version matches release tag.** Catches the case where someone cuts a release tagged `v0.2.3` while the pom is still on `0.2.2`. Without this check, Maven would publish at the pom version, producing a Central artifact whose Maven coordinate doesn't match the git tag — recoverable but confusing.

The guards run before the build/deploy steps so they fail fast. Workflow shape is otherwise unchanged.

Protocol conformance: No protocol or wire-format changes. CI-only update.
