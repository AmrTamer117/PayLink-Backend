# Design Patterns Catalogue — Pattern #3 (Adapter) & Pattern #4 (Factory)

This document records the PayLink problem statement, pre-refactoring code, real AI prompts and answers from our engineering conversation, critical engineering critiques, final production code excerpts, and repository folder mapping for **Pattern #3 (Adapter — Biller Protocol Integration)** and **Pattern #4 (Factory — Auto-Registering Biller Adapter Registry)**.

*(Note: Pattern #3 and Pattern #4 refer to the third and fourth design patterns in PayLink's Phase 2 pattern catalogue, implemented in `com.paylink.integration`, not GitHub pull requests #3 and #4.)*

---

## Pattern #3: Adapter Pattern — Heterogeneous Biller Integrations (`com.paylink.integration.adapter`)

### 1. Problem Solved in PayLink
PayLink integrates with three external billers that speak incompatible protocols, payload schemas, monetary formats, error structures, and settlement flows (FR-14, FR-15, NFR-04, NFR-05, NFR-06):

- **ElectroCo (Synchronous REST/JSON, later migrated to API v2):** Requires HMAC-SHA256 request signing (`X-ElectroCo-Timestamp`, `X-ElectroCo-Signature`), integer piaster amounts (`amount_piasters`), snake_case JSON fields, a strict configurable HTTP timeout (`BILLER_TIMEOUT_SECONDS = 10`), and CSV settlement file parsing.
- **AquaCo (Synchronous SOAP/XML):** Uses XML envelopes posted to `/aquaco/ws`, returns XML `<soap:Fault>` / `<ErrorCode>` nodes (e.g., `AQ_ERR_OVERPAYMENT_REJECTED`) that must be normalized into customer-safe failure messages without leaking raw XML or credentials (OQ-35, OQ-40), and exports XML settlement reports.
- **TopUpNet (Asynchronous REST/JSON + Webhooks):** Returns `HTTP 202` (`status: "accepted"`) on initial submission — which must map to `BillerResult.ACCEPTED` and **never** `SUCCESS`/`COMPLETED` — confirms outcomes asynchronously via HMAC-SHA256 webhooks, and exports JSON settlement files.

Without the Adapter pattern, protocol serialization, XML fault parsing, timeout mapping, secret masking, and settlement parsing leak directly into `PaymentService` and `ReconciliationService`, breaking the Single Responsibility Principle (SRP) and turning any provider API upgrade (such as ElectroCo API v2) into a cross-cutting rewrite.

### 2. Code Before
Excerpt from `docs/patterns/adapter-factory-before-snippet.md` (lines 16–68, committed as part of TDD Red commit `6a08638` on `2026-12-16` before implementing the adapters):

```java
// Source: docs/patterns/adapter-factory-before-snippet.md (MonolithicBillerClientExample)
public BillerPaymentResponse submitPayment(BillerPaymentRequest request) {
    String code = request.billerCode();

    if ("ELECTROCO".equalsIgnoreCase(code)) {
        Map<String, Object> body = Map.of(
                "reference", request.paymentReference(),
                "meterNumber", request.inputValues().get("meterNumber"),
                "amount", request.amount().toPlainString()
        );
        String rawJson = restClient.post()
                .uri("http://mock-electroco:8081/api/v1/payments")
                .body(body)
                .retrieve()
                .body(String.class);
        return parseElectroCoJson(rawJson);

    } else if ("AQUACO".equalsIgnoreCase(code)) {
        String soapXml = "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                + "<soap:Body><WaterBillPaymentRequest>"
                + "<ExternalTxnId>" + request.paymentReference() + "</ExternalTxnId>"
                + "<SubscriberRef>" + request.inputValues().get("subscriberNumber") + "</SubscriberRef>"
                + "<PaidAmount>" + request.amount().toPlainString() + "</PaidAmount>"
                + "</WaterBillPaymentRequest></soap:Body></soap:Envelope>";
        String rawXml = restClient.post()
                .uri("http://mock-aquaco:8082/aquaco/ws")
                .header("Content-Type", "text/xml")
                .body(soapXml)
                .retrieve()
                .body(String.class);
        return parseAquaCoSoapFaultOrSuccess(rawXml);

    } else if ("TOPUPNET".equalsIgnoreCase(code)) {
        Map<String, Object> body = Map.of(
                "reference", request.paymentReference(),
                "mobileNumber", request.inputValues().get("mobileNumber"),
                "amount", request.amount().toPlainString()
        );
        restClient.post()
                .uri("http://mock-topupnet:8083/api/v1/topups")
                .body(body)
                .retrieve()
                .toBodilessEntity();
        return acceptedResponse(request.paymentReference());
    } [...]
}
```

### 3. Real AI Prompt and Real AI Answer
*Source: This Antigravity project conversation on `2026-12-16` — initial Issue #15 (GitHub #23) implementation turn (user request with Issue #23 checklist + AI reply) followed by the same-day Issue #15 audit turn (user audit prompt + AI audit report).*

- **Real User Prompt (Initial Implementation — `2026-12-16 20:36:47+02:00`, with attached GitHub Issue #23 checklist):**
  > `[Integration] Adapter + Factory Pattern Biller Gateway & TopUpNet Callbacks (FR-14, FR-15)`
  > *(Egyptian Arabic request summarized faithfully alongside verbatim checklist requirements)* Asked the AI to implement everything in the Issue #23 checklist using TDD (without pushing to GitHub):
  > - Save a short "before" code snippet showing protocol `if/else` branching for Pattern #3 (Adapter) & Pattern #4 (Factory).
  > - Define clean `BillerAdapter` interface (`billerCode()`, `inquire(...)`, `pay(...)`, `queryStatus(...)`, `parseSettlementFile(...)`) and implement:
  >   - `ElectroCoAdapter` (REST/JSON v1, strict 10s HTTP client timeout from `ConfigurationService`).
  >   - `AquaCoAdapter` (SOAP-style XML serialization/parsing, normalizes XML error codes to clear customer failure reasons per OQ-35, masks any tokens/secrets per OQ-40).
  >   - `TopUpNetAdapter` (Async REST/JSON returning `BillerResult.ACCEPTED`; never marks Completed on initial response).
  > [...]

- **Real AI Answer (Initial Implementation — `2026-12-16`, summarized verbatim from reply covering commits `6a08638`, `91ae059`, `db3e441`):**
  > Implemented Order #15 (GitHub Issue #23) on branch `feat/p3-biller-adapters` via TDD (Red `6a08638` → Green `91ae059` → Refactor `db3e441`):
  > - Saved the `if/else` protocol branching snippet in `docs/patterns/adapter-factory-before-snippet.md`.
  > - Defined `BillerAdapter` with the 5 methods (`billerCode()`, `inquire(...)`, `pay(...)`, `queryStatus(...)`, `parseSettlementFile(...)`) and extracted a shared `AbstractHttpBillerAdapter` base class.
  > - Implemented `ElectroCoAdapter` (REST/JSON v1 + CSV settlement parser reading `BILLER_TIMEOUT_SECONDS`), `AquaCoAdapter` (SOAP XML with XXE hardening, fault code normalization per OQ-35, and `SensitiveDataMasker` per OQ-40), and `TopUpNetAdapter` (Async REST/JSON strictly returning `BillerResult.ACCEPTED` on `HTTP 202` + JSON settlement parser). [...]

- **Real Follow-Up Audit Prompt (`2026-12-16 20:59:10+02:00`, excerpts on Adapter items 1, 3, 4, 5):**
  > Audit and thoroughly test everything implemented for Issue #15 ([Integration] Adapter + Factory Biller Gateway & TopUpNet Callbacks) on branch `feat/p3-biller-adapters`. [...]
  > 1. `BillerAdapter` interface cleanly exposes `billerCode()`, `inquire(...)`, `pay(...)`, `queryStatus(...)`, and `parseSettlementFile(...)`. [...]
  > 3. `ElectroCoAdapter` (REST/JSON v1) reads its 10s HTTP client timeout from `ConfigurationService` (`BILLER_TIMEOUT_SECONDS`) — NO hardcoded timeout magic numbers — and uses exact `BigDecimal` (zero float/double).
  > 4. `AquaCoAdapter` (SOAP XML) serializes/parses XML cleanly, normalizes XML fault/error codes into clear customer-facing failure messages (no raw XML leaked), and masks any tokens/secrets in logs and sanitized responses.
  > 5. `TopUpNetAdapter` (Async REST/JSON) returns `BillerResult.ACCEPTED` on initial pay response and NEVER marks a payment `COMPLETED` synchronously. [...]

- **Real AI Audit Answer (`2026-12-16`, verbatim defect excerpts on Adapter items 3, 4, 5):**
  > - **Item 3 (`ElectroCoAdapter`) — PARTIAL FAIL:** Per-request timeout reads `BILLER_TIMEOUT_SECONDS` dynamically and all money uses scale-2 `BigDecimal` (0 floats/doubles), **but** `AbstractHttpBillerAdapter.java` hardcodes `DEFAULT_CONNECT_TIMEOUT_SECONDS = 5` (Bug #4).
  > - **Item 4 (`AquaCoAdapter`) — FAIL:** Valid SOAP XML, overpayment fault normalization (`AQ_ERR_OVERPAYMENT_REJECTED`), and XML response masking pass, **but**: (a) malformed XML during `pay()`/`queryStatus()` throws unhandled `BillerIntegrationException` at `AquaCoAdapter.java` instead of returning a normalized `BillerPaymentResponse` (Bug #3); (b) network `IOException` messages in `AquaCoAdapter.java`, `ElectroCoAdapter.java`, and `TopUpNetAdapter.java` are logged/rethrown without `SensitiveDataMasker.mask(...)` (Bug #5).
  > - **Item 5 (`TopUpNetAdapter`) — PASS (with minor defect):** Strictly returns `BillerResult.ACCEPTED` (never `SUCCESS`). Minor note: `TopUpNetAdapter.java` lets raw Jackson exception escape on malformed settlement JSON (Bug #6). [...]

### 4. Engineering Critique (What Was Wrong, Unnecessary, or Risky)
The first AI-generated Adapter implementation (`6a08638`–`db3e441`) had real defects that only surfaced under negative and security testing, plus remaining trade-offs in the current code:

1. **Hardcoded connect timeout violating configuration discipline (Bug #4, fixed in `284feda`):** `AbstractHttpBillerAdapter` initially hardcoded `DEFAULT_CONNECT_TIMEOUT_SECONDS = 5` in `HttpClient.newBuilder().connectTimeout(...)` instead of relying on `ConfigurationService` (`BILLER_TIMEOUT_SECONDS`). We removed the hardcoded constant so HTTP timeouts come exclusively from `resolveTimeout()`.
2. **Unhandled malformed XML crash in `AquaCoAdapter` (Bug #3, fixed in `284feda`):** On truncated XML or an upstream HTML proxy error page during `pay()` or `queryStatus()`, `AquaCoAdapter.parseXmlDocument(...)` threw an unhandled `BillerIntegrationException` instead of returning a normalized `BillerPaymentResponse(BillerResult.FAILED, ..., "AQ_ERR_MALFORMED_RESPONSE")`. That risked bubbling a raw 502/500 exception into payment orchestration instead of cleanly triggering `Failed -> Refunded`.
3. **Unmasked network `IOException` messages (Bug #5, fixed in `284feda`):** All three adapters initially logged or rethrew `ex.getMessage()` directly on `IOException`. If a URL query parameter or transport error contains a secret or token, raw exception logging violates OQ-40. Every catch path was hardened to pass `ex.getMessage()` through `SensitiveDataMasker.mask(...)`.
4. **Under-validated settlement parsers (Bug #6 in `284feda`, further hardened in `1342edb`):** `TopUpNetAdapter.parseSettlementFile(...)` originally allowed raw Jackson runtime exceptions to escape instead of throwing `InvalidRequestException`, and all three settlement parsers initially lacked strict validation for missing payment references, non-positive amounts, and invalid AquaCo XML root structures (needed so `ReconciliationService` marks malformed files `FAILED` with zero mutations).
5. **Remaining production risk in `ElectroCoAdapter` (API v2):** After PR #61 migrated `ElectroCoAdapter` to API v2, it retained a local fallback constant (`DEFAULT_SHARED_SECRET`) and a 3-arg constructor (`f9a9299`) for test compatibility. In production, startup configuration must enforce a non-default `ELECTROCO_SHARED_SECRET` rather than silently falling back to a dev secret.

### 5. Final Code (Current Production Excerpts)
**Adapter Interface — `src/main/java/com/paylink/integration/adapter/BillerAdapter.java` (lines 11–22):**

```java
public interface BillerAdapter {

    String billerCode();

    BillerInquiryResponse inquire(BillerInquiryRequest request);

    BillerPaymentResponse pay(BillerPaymentRequest request);

    BillerPaymentResponse queryStatus(String paymentReference);

    List<SettlementRecord> parseSettlementFile(String rawContent);
}
```

**ElectroCo API v2 Adapter (integer piasters + HMAC signing) — `src/main/java/com/paylink/integration/adapter/ElectroCoAdapter.java` (lines 143–158, 246–273):**

```java
Map<String, Object> payload = new LinkedHashMap<>();
payload.put("tx_ref", request.paymentReference());
payload.put("meter_ref", meterNumber);
payload.put("amount_piasters", moneyToPiasters(request.amount()));

String path = "/api/v2/payments";
String jsonBody = objectMapper.writeValueAsString(payload);
HttpRequest.Builder builder = HttpRequest.newBuilder()
        .uri(URI.create(baseUrl + path))
        .timeout(resolveTimeout())
        .header("Content-Type", "application/json")
        .header("Accept", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
applySignatureHeaders(builder, "POST", path, jsonBody);

return executePaymentHttpCall(request.paymentReference(), builder.build(), "payment");
```

```java
private void applySignatureHeaders(HttpRequest.Builder builder, String method, String path, String rawBody) {
    String timestamp = String.valueOf(Instant.now().getEpochSecond());
    String canonical = timestamp + "." + method.toUpperCase() + "." + path + "." + (rawBody != null ? rawBody : "");
    String signature = computeHmacSha256Hex(canonical);
    builder.header(TIMESTAMP_HEADER, timestamp);
    builder.header(SIGNATURE_HEADER, signature);
}

private long moneyToPiasters(BigDecimal amount) {
    return amount.multiply(PIASTERS_PER_EGP)
            .setScale(0, RoundingMode.UNNECESSARY)
            .longValueExact();
}

private BigDecimal piastersToMoney(long piasters) {
    return BigDecimal.valueOf(piasters, 2);
}
```

**AquaCo SOAP Adapter (malformed XML guard + fault normalization) — `src/main/java/com/paylink/integration/adapter/AquaCoAdapter.java` (lines 191–221):**

```java
Document doc;
try {
    doc = parseXmlDocument(rawXml);
} catch (BillerIntegrationException ex) {
    log.warn("AquaCo returned malformed XML for ref={} (HTTP {})",
            paymentReference, response.statusCode());
    return new BillerPaymentResponse(
            BILLER_CODE, paymentReference, null, BillerResult.FAILED,
            "Water biller returned an unreadable response; please try again later",
            "AQ_ERR_MALFORMED_RESPONSE", sanitized, Instant.now()
    );
}

if (hasElement(doc, "Fault") || response.statusCode() < 200 || response.statusCode() >= 300) {
    String errorCode = extractText(doc, "ErrorCode", "HTTP_" + response.statusCode());
    return new BillerPaymentResponse(
            BILLER_CODE, paymentReference, null, BillerResult.FAILED,
            normalizeErrorReason(errorCode), errorCode, sanitized, Instant.now()
    );
}
```

**TopUpNet Async Adapter (strict `ACCEPTED` mapping) — `src/main/java/com/paylink/integration/adapter/TopUpNetAdapter.java` (lines 107–115):**

```java
// FR-14 / FR-15: TopUpNet is strictly async — initial acceptance NEVER marks Completed (SUCCESS).
if (response.statusCode() == 202
        || (response.statusCode() == 200 && root != null
        && "accepted".equalsIgnoreCase(root.path("status").asString("")))) {
    return new BillerPaymentResponse(
            BILLER_CODE, request.paymentReference(), null, BillerResult.ACCEPTED,
            null, null, sanitized, Instant.now()
    );
}
```

### 6. Repository Folder & Class Mapping — Adapter Pattern

| Pattern | Repository Folder | Main Classes |
| :--- | :--- | :--- |
| Adapter (Contract & Shared Base) | `src/main/java/com/paylink/integration/adapter/` | `BillerAdapter`, `AbstractHttpBillerAdapter` |
| Adapter (Concrete Providers) | `src/main/java/com/paylink/integration/adapter/` | `ElectroCoAdapter` (REST/JSON v2 + HMAC + piasters), `AquaCoAdapter` (SOAP/XML), `TopUpNetAdapter` (Async REST/JSON) |
| Adapter (Normalized DTOs & Masking) | `src/main/java/com/paylink/integration/dto/`, `src/main/java/com/paylink/integration/util/` | `BillerInquiryRequest`, `BillerInquiryResponse`, `BillerPaymentRequest`, `BillerPaymentResponse`, `SettlementRecord`, `SensitiveDataMasker` |
| Adapter (Unit & End-to-End Tests) | `src/test/java/com/paylink/integration/adapter/`, `src/test/java/com/paylink/integration/` | `ElectroCoAdapterTest`, `AquaCoAdapterTest`, `TopUpNetAdapterTest`, `GasCoAdapter` (test-only 4th biller), `HardCase8PlugAndPlayBillerTest`, `HardCases2_3_6_Nfr05IntegrationTest` |

---

## Pattern #4: Factory Pattern — Auto-Registering Biller Adapter Registry (`com.paylink.integration.factory`)

### 1. Problem Solved in PayLink
Even with concrete adapters extracted, callers (`BillerGatewayService`, `PaymentService`, `ReconciliationService`) still need a way to select the right `BillerAdapter` dynamically at runtime from a biller code (`"ELECTROCO"`, `"AQUACO"`, `"TOPUPNET"`, or a future `"GASCO"`).

If selection uses a hardcoded `if/else` or `switch` inside `BillerGatewayService` (or inside a traditional switch-based Factory), onboarding a new biller still forces modifying existing production code and re-testing unrelated billers — violating the Open/Closed Principle (OCP) and failing Hard Case #8 (NFR-06: adding a 4th biller must require zero edits to `wallet`, `payment`, `fee`, `notification`, or the factory itself).

### 2. Code Before
Excerpt from `docs/patterns/adapter-factory-before-snippet.md` (lines 16–22, 37, 54, 69–72, committed in `6a08638` on `2026-12-16`):

```java
// Source: docs/patterns/adapter-factory-before-snippet.md (MonolithicBillerClientExample)
public BillerPaymentResponse submitPayment(BillerPaymentRequest request) {
    String code = request.billerCode();

    // PROBLEM 1 (OCP Violation): Adding a 4th/5th biller (e.g., NetCo or GasCo) forces edits
    // to this core class and re-testing every existing biller integration.
    if ("ELECTROCO".equalsIgnoreCase(code)) {
        [...]
    } else if ("AQUACO".equalsIgnoreCase(code)) {
        [...]
    } else if ("TOPUPNET".equalsIgnoreCase(code)) {
        [...]
    } else {
        throw new IllegalArgumentException("Unsupported biller: " + code);
    }
}
```

### 3. Real AI Prompt and Real AI Answer
*Source: This Antigravity project conversation on `2026-12-16` — the same Issue #15 (GitHub #23) implementation turn and follow-up audit turn that covered both Adapter (#3) and Factory (#4), plus the `2026-12-17` Hard Case #6 / #8 turn.*

- **Real User Prompt (Initial Implementation — `2026-12-16 20:36:47+02:00`, Issue #23 checklist excerpt for Factory & Gateway):**
  > - Implement `BillerAdapterFactory` auto-registering all `List<BillerAdapter>` Spring beans into a map keyed by `billerCode()` — so adding a new biller requires **zero changes** to the factory or existing modules!
  > - Implement `BillerGatewayService` + `CallbackController` (`POST /api/v1/callbacks/topupnet`): verify HMAC/shared-secret signature (`INVALID_SIGNATURE -> 401`), persist `BillerCallback`, detect & log duplicates (`DUPLICATE_IGNORED`, HTTP 200 idempotent ack), and emit normalized `BillerResultReceived` to Payment Processing.

- **Real AI Answer (Initial Implementation — `2026-12-16`, verbatim excerpt covering commits `6a08638`, `91ae059`, `db3e441`):**
  > - `BillerAdapterFactory` *(Pattern #4)* in `src/main/java/com/paylink/integration/factory/BillerAdapterFactory.java` — injects `List<BillerAdapter>` automatically from Spring and registers them in an immutable map keyed by `billerCode()` (case-insensitive); adding any new biller requires changing zero lines in the factory or other modules.
  > - `BillerGatewayService` + `CallbackController` — verifies `X-TopUpNet-Signature` (constant-time HMAC-SHA256 on raw body), persists `INVALID_SIGNATURE` (`401`), detects duplicates as `DUPLICATE_IGNORED` (`200 OK`), and on the first valid callback persists `PROCESSED` and emits `BillerResultReceived` via `DomainEventPublisher`. [...]

- **Real Follow-Up Audit Prompt (`2026-12-16 20:59:10+02:00`, excerpts on Factory & Gateway items 2, 6, 7):**
  > 2. `BillerAdapterFactory` auto-registers `List<BillerAdapter>` Spring beans into a map keyed by `billerCode()` with ZERO hardcoded `if/else` or `switch` statements (so a new biller bean works plug-and-play). [...]
  > 6. `BillerGatewayService` routes via `BillerAdapterFactory`, normalizes timeouts cleanly to `BillerResult.TIMEOUT` (not unhandled exceptions), and masks credentials/secrets.
  > 7. `CallbackController` (`POST /api/v1/callbacks/topupnet`) is permitted without JWT in `SecurityConfig`, verifies `X-TopUpNet-Signature` (HMAC-SHA256), rejects invalid/missing signatures with HTTP 401 + `INVALID_SIGNATURE`, persists `BillerCallback`, detects duplicates (`DUPLICATE_IGNORED` + idempotent HTTP 200), and emits normalized `BillerResultReceived` only once. [...]

- **Real AI Audit Answer (`2026-12-16`, verbatim defect excerpts on Factory & Gateway items 2, 6, 7):**
  > - **Item 2 (`BillerAdapterFactory`) — PASS:** `BillerAdapterFactory.java` uses an immutable map keyed by normalized `billerCode()`; plug-and-play verified in a real Spring context.
  > - **Item 6 (`BillerGatewayService`) — FAIL:** Routes cleanly via `BillerAdapterFactory`, **but** `BillerGatewayService.java` has no try/catch around `adapter.pay(...)` / `adapter.queryStatus(...)` — if an adapter throws a timeout or failure exception (potentially containing a secret), it bubbles out unhandled instead of normalizing to `BillerResult.TIMEOUT` / masked `BillerResult.FAILED` (Bug #2).
  > - **Item 7 (`CallbackController` / `BillerGatewayService`) — PARTIAL FAIL:** (a) **concurrent duplicate callbacks race** at `BillerGatewayService.java` — both threads pass `isDuplicateCallback(...)`, both save `PROCESSED`, and `BillerResultReceived` is emitted **twice** (Bug #1); (b) `@RequestBody byte[] rawBody` at `CallbackController.java` defaults `required = true`, returning `400` instead of `401 INVALID_SIGNATURE` on an unsigned empty body (Bug #7).

### 4. Engineering Critique (What Was Wrong, Unnecessary, or Risky)
While `BillerAdapterFactory` itself was clean and plug-and-play from the start, inspecting the surrounding factory-backed dispatch layer (`BillerGatewayService`) exposed four genuine engineering issues and architectural trade-offs:

1. **Unprotected gateway dispatch boundary (Bug #2, fixed in `284feda`):** The initial AI-generated `BillerGatewayService` simply returned `adapterFactory.getAdapter(code).pay(request)` with no normalization wrapper. Any new third-party `BillerAdapter` bean plugged into `BillerAdapterFactory` that threw `HttpTimeoutException` or a runtime exception containing a secret would crash `PaymentService` instead of yielding a uniform `BillerResult.TIMEOUT` or masked `BillerResult.FAILED`. We added `executeNormalizedPaymentCall(...)` and `sanitizeResponse(...)` at the gateway boundary so **every** factory-resolved adapter inherits timeout normalization and secret masking automatically.
2. **Concurrent callback race and lock-key defect (Bug #1 in `284feda`, second bug fixed in `c55d249`):** In the initial implementation, concurrent identical callbacks raced past `isDuplicateCallback(...)` and emitted `BillerResultReceived` twice. The first fix (`284feda`) added a 64-stripe lock keyed on `eventId` first, which our Hard Case #6 end-to-end test (`2026-12-17`) later proved was still insufficient: a late conflicting `failed` callback arriving with a **new `eventId`** for an already-`PROCESSED` payment landed on a different stripe and was saved as `PROCESSED` instead of `STATE_MISMATCH`. Commit `c55d249` fixed this by keying the lock on `(billerId, callbackReference)` and persisting post-final conflicting callbacks as `CallbackProcessingStatus.STATE_MISMATCH`.
3. **Single-JVM concurrency boundary (remaining scalability risk):** `BillerGatewayService`'s 64-stripe `synchronized` lock guarantees serialized callback deduplication within one Spring Boot JVM, but if PayLink scales horizontally across multiple replicas, concurrent callbacks hitting different instances will need a PostgreSQL partial unique index (e.g., on `(biller_id, callback_reference) WHERE processing_status = 'PROCESSED'`) or distributed lock.
4. **Static startup registration & asymmetric webhook dispatch (remaining trade-offs):** `BillerAdapterFactory` builds an immutable `Map.copyOf(registry)` once at application startup — giving zero lock contention and fail-fast duplicate-code detection, at the cost of requiring a restart to load new adapters. Moreover, outbound operations route cleanly through `BillerAdapterFactory`, whereas inbound webhook handling in `BillerGatewayService.processTopUpNetCallback(...)` still hardcodes `TopUpNetAdapter.BILLER_CODE` and directly injects `BillerRepository`; adding a second webhook-based biller would warrant extracting a `CallbackHandlerFactory` and replacing `BillerRepository` with `CatalogService`.

### 5. Final Code (Current Production Excerpts)
**Auto-Registering Factory — `src/main/java/com/paylink/integration/factory/BillerAdapterFactory.java` (lines 14–53):**

```java
@Component
public class BillerAdapterFactory {

    private final Map<String, BillerAdapter> adaptersByCode;

    public BillerAdapterFactory(List<BillerAdapter> adapters) {
        Map<String, BillerAdapter> registry = new LinkedHashMap<>();
        if (adapters != null) {
            for (BillerAdapter adapter : adapters) {
                String normalizedCode = normalizeCode(adapter.billerCode());
                if (registry.containsKey(normalizedCode)) {
                    throw new IllegalStateException(
                            "Duplicate BillerAdapter registered for billerCode: " + normalizedCode
                    );
                }
                registry.put(normalizedCode, adapter);
            }
        }
        this.adaptersByCode = Map.copyOf(registry);
    }

    public BillerAdapter getAdapter(String billerCode) {
        if (billerCode == null || billerCode.isBlank()) {
            throw new BillerIntegrationException(
                    HttpStatus.BAD_REQUEST, "INVALID_BILLER_CODE", "Biller code must not be blank"
            );
        }
        String normalized = normalizeCode(billerCode);
        BillerAdapter adapter = adaptersByCode.get(normalized);
        if (adapter == null) {
            throw new BillerIntegrationException(
                    HttpStatus.NOT_FOUND, "UNSUPPORTED_BILLER",
                    "No biller adapter registered for biller code: " + billerCode
            );
        }
        return adapter;
    }
}
```

**Factory-Routed Normalized Gateway — `src/main/java/com/paylink/integration/service/BillerGatewayService.java` (lines 139–162):**

```java
public BillerPaymentResponse pay(BillerPaymentRequest request) {
    if (request == null) {
        throw new InvalidRequestException("Biller payment request is required");
    }
    BillerAdapter adapter = adapterFactory.getAdapter(request.billerCode());
    return executeNormalizedPaymentCall(
            request.billerCode(),
            request.paymentReference(),
            () -> adapter.pay(request)
    );
}

public BillerPaymentResponse queryStatus(String billerCode, String paymentReference) {
    BillerAdapter adapter = adapterFactory.getAdapter(billerCode);
    return executeNormalizedPaymentCall(
            billerCode,
            paymentReference,
            () -> adapter.queryStatus(paymentReference)
    );
}

public List<SettlementRecord> parseSettlementFile(String billerCode, String rawContent) {
    return adapterFactory.getAdapter(billerCode).parseSettlementFile(rawContent);
}
```

### 6. Repository Folder & Class Mapping — Factory Pattern

| Pattern | Repository Folder | Main Classes |
| :--- | :--- | :--- |
| Factory (Auto-Registering Registry) | `src/main/java/com/paylink/integration/factory/` | `BillerAdapterFactory` |
| Factory Client / Gateway Facade | `src/main/java/com/paylink/integration/service/`, `src/main/java/com/paylink/integration/controller/` | `BillerGatewayService`, `CallbackController` |
| Callback Persistence & Security | `src/main/java/com/paylink/integration/model/`, `repository/`, `util/`, `exception/` | `BillerCallback`, `CallbackProcessingStatus`, `BillerCallbackRepository`, `HmacSignatureVerifier`, `InvalidCallbackSignatureException` |
| Code-Before Archive | `docs/patterns/` | `adapter-factory-before-snippet.md` |
| Factory, Gateway & Plug-and-Play Tests | `src/test/java/com/paylink/integration/factory/`, `service/`, `controller/`, `src/test/java/com/paylink/integration/` | `BillerAdapterFactoryTest`, `BillerGatewayServiceTest`, `CallbackControllerTest`, `GasCoAdapter`, `HardCase8PlugAndPlayBillerTest` |
