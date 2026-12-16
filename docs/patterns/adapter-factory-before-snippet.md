# Pattern #3 (Adapter) & Pattern #4 (Factory) — Code Before (Protocol `if/else` Branching)

> **NON-PRODUCTION EXAMPLE ONLY.** This snippet illustrates the tightly coupled *before* design that the **Adapter** and **Factory** patterns replace. Do not place protocol-specific HTTP/XML/JSON branching inside any production payment or gateway service.

## Code Before (Monolithic `if/else` Protocol Branching)

```java
// BEFORE: Tightly coupled — one monolithic service branches on billerCode for every protocol.
@Service
@RequiredArgsConstructor
public class MonolithicBillerClientExample {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public BillerPaymentResponse submitPayment(BillerPaymentRequest request) {
        String code = request.billerCode();

        // PROBLEM 1 (OCP Violation): Adding a 4th/5th biller (e.g., NetCo or GasCo) forces edits
        // to this core class and re-testing every existing biller integration.
        if ("ELECTROCO".equalsIgnoreCase(code)) {
            // REST/JSON v1 mixed directly into payment orchestration
            Map<String, Object> body = Map.of(
                    "reference", request.paymentReference(),
                    "meterNumber", request.inputValues().get("meterNumber"),
                    "amount", request.amount().toPlainString()
            );
            // PROBLEM 2 (Modifiability / ElectroCo v2): When ElectroCo upgrades to API v2
            // (piasters, renamed fields, signed headers), payment-layer code must change!
            String rawJson = restClient.post()
                    .uri("http://mock-electroco:8081/api/v1/payments")
                    .body(body)
                    .retrieve()
                    .body(String.class);
            return parseElectroCoJson(rawJson);

        } else if ("AQUACO".equalsIgnoreCase(code)) {
            // PROBLEM 3 (SRP Violation): SOAP/XML envelope assembly, XML fault parsing,
            // and secret masking leak directly into the caller.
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
            // PROBLEM 4 (Async Semantics Leaking): Caller must remember that HTTP 202 means
            // ACCEPTED (not COMPLETED) and wait for an HMAC-signed async webhook callback.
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

        } else {
            throw new IllegalArgumentException("Unsupported biller: " + code);
        }
    }
}
```

## Why We Replaced It With Adapter (#3) + Factory (#4)
- **Adapter Pattern (`BillerAdapter`):** Each provider (`ElectroCoAdapter`, `AquaCoAdapter`, `TopUpNetAdapter`) encapsulates its own wire protocol (REST/JSON, SOAP/XML, Async REST/JSON), timeout handling (`BillerResult.TIMEOUT`), error normalization (OQ-35), credential masking (OQ-40), and settlement file parsing behind one uniform interface (`billerCode()`, `inquire(...)`, `pay(...)`, `queryStatus(...)`, `parseSettlementFile(...)`).
- **Factory Pattern (`BillerAdapterFactory`):** Spring automatically injects `List<BillerAdapter>` into `BillerAdapterFactory`, which registers them into an immutable map keyed by `billerCode()`. Adding a new biller or upgrading `ElectroCoAdapter` to API v2 requires **zero changes** to `BillerAdapterFactory`, `BillerGatewayService`, `payment/`, `wallet/`, `fee/`, or `notification/`.
