package com.paylink.common.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MapSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH = "bearerAuth";
    private static final String JSON_MEDIA_TYPE = "application/json";
    private static final String WILDCARD_MEDIA_TYPE = "*/*";
    private static final String API_ERROR_REF = "#/components/schemas/ApiError";
    private static final String CATALOG_ERROR_REF = "#/components/schemas/CatalogError";
    private static final Set<String> CATALOG_ERROR_STATUSES = Set.of("400", "404", "409");

    @Bean
    public OpenAPI payLinkOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("PayLink Digital Bill Payment & Wallet API")
                        .version("1.0.0")
                        .description(
                                "Authoritative OpenAPI 3.1 specification for the PayLink modular monolith backend "
                                        + "(Java 21 / Spring Boot 4.2 / PostgreSQL 16 / Apache Kafka 3.9).\n\n"
                                        + "**Conventions & Guarantees:**\n"
                                        + "- **Authentication:** Stateless JWT Bearer tokens (`Authorization: Bearer <token>`, "
                                        + "15-minute TTL) for roles `CUSTOMER`, `AGENT`, `SUPPORT`, and `ADMIN`.\n"
                                        + "- **Money Precision (NFR-02):** All monetary amounts are exact 2-decimal `EGP` values "
                                        + "backed by PostgreSQL `NUMERIC(19,2)` and an append-only immutable `ledger_entry` table.\n"
                                        + "- **Idempotency (FR-10):** `POST /api/v1/payments` requires an `Idempotency-Key` header.\n"
                                        + "- **Error Envelopes:** Most endpoints return `ApiError` (`errorCode`, `details`); "
                                        + "Biller Catalog validation/not-found/conflict responses return `CatalogError` "
                                        + "(`error`, `fieldErrors`)."
                        )
                        .contact(new Contact().name("PayLink Engineering Team"))
                        .license(new License().name("MIT").url("https://opensource.org/licenses/MIT")))
                .servers(List.of(
                        new Server()
                                .url("http://localhost:8080")
                                .description("Local Docker Compose / Spring Boot development server")
                ))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH))
                .components(new Components()
                        .addSecuritySchemes(
                                BEARER_AUTH,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")
                                        .description("JWT access token obtained from POST /api/v1/auth/login or /register")
                        )
                        .addResponses("UnauthorizedError", buildErrorResponse(
                                "Missing, expired, or invalid JWT Bearer token", API_ERROR_REF))
                        .addResponses("ForbiddenError", buildErrorResponse(
                                "Authenticated caller lacks required role or resource ownership", API_ERROR_REF))
                );
    }

    @Bean
    public OpenApiCustomizer openApiSchemaAndErrorCustomizer() {
        return openApi -> {
            if (openApi.getComponents() == null) {
                openApi.setComponents(new Components());
            }
            openApi.getComponents().addSchemas("ApiError", buildApiErrorSchema());
            openApi.getComponents().addSchemas("CatalogError", buildCatalogErrorSchema());

            deduplicateAndOrderTags(openApi);

            if (openApi.getPaths() == null) {
                return;
            }
            openApi.getPaths().forEach((path, pathItem) -> {
                if (pathItem == null) {
                    return;
                }
                boolean isCatalogPath = path.startsWith("/api/v1/billers")
                        || path.startsWith("/api/v1/admin/billers")
                        || path.startsWith("/api/v1/admin/services");
                for (PathItem.HttpMethod method : PathItem.HttpMethod.values()) {
                    var operation = pathItem.readOperationsMap().get(method);
                    if (operation == null || operation.getResponses() == null) {
                        continue;
                    }
                    for (String statusCode : List.copyOf(operation.getResponses().keySet())) {
                        ApiResponse response = operation.getResponses().get(statusCode);
                        if (response == null) {
                            continue;
                        }
                        if (isErrorStatus(statusCode)) {
                            if ("401".equals(statusCode)
                                    && !"/api/v1/auth/login".equals(path)
                                    && !"/api/v1/callbacks/topupnet".equals(path)) {
                                operation.getResponses().addApiResponse(
                                        statusCode,
                                        new ApiResponse().$ref("#/components/responses/UnauthorizedError")
                                );
                                continue;
                            }
                            if ("403".equals(statusCode)) {
                                operation.getResponses().addApiResponse(
                                        statusCode,
                                        new ApiResponse().$ref("#/components/responses/ForbiddenError")
                                );
                                continue;
                            }
                            String schemaRef = resolveErrorSchemaRef(path, statusCode, isCatalogPath);
                            response.setContent(new Content().addMediaType(
                                    JSON_MEDIA_TYPE,
                                    new MediaType().schema(new Schema<>().$ref(schemaRef))
                            ));
                        } else if (response.getContent() != null
                                && response.getContent().containsKey(WILDCARD_MEDIA_TYPE)
                                && !response.getContent().containsKey(JSON_MEDIA_TYPE)) {
                            MediaType wildcardMedia = response.getContent().remove(WILDCARD_MEDIA_TYPE);
                            response.getContent().addMediaType(JSON_MEDIA_TYPE, wildcardMedia);
                        }
                    }
                }
            });
        };
    }

    private void deduplicateAndOrderTags(OpenAPI openApi) {
        Map<String, Tag> canonicalTags = new LinkedHashMap<>();
        canonicalTags.put("Authentication", new Tag().name("Authentication")
                .description("Customer registration and JWT authentication endpoints"));
        canonicalTags.put("Accounts", new Tag().name("Accounts")
                .description("Authenticated user account profile, tier limits, and Support block/unblock controls"));
        canonicalTags.put("Wallets", new Tag().name("Wallets")
                .description("Wallet balances, immutable ledger history, card top-up, and agent cash deposits"));
        canonicalTags.put("Biller Catalog", new Tag().name("Biller Catalog")
                .description("Customer biller browsing and Admin biller/service management"));
        canonicalTags.put("Promotions", new Tag().name("Promotions")
                .description("Admin promotional zero-fee campaign windows"));
        canonicalTags.put("Payments", new Tag().name("Payments")
                .description("Bill inquiry quotes, idempotent payments, customer history, and Support lookup"));
        canonicalTags.put("Notifications", new Tag().name("Notifications")
                .description("Customer notification receipts and delivery statuses (EN/AR)"));
        canonicalTags.put("Reconciliation", new Tag().name("Reconciliation")
                .description("Daily biller settlement ingestion (Kafka), reports, and Support discrepancy review"));
        canonicalTags.put("Biller Callbacks", new Tag().name("Biller Callbacks")
                .description("HMAC-SHA256 authenticated asynchronous biller webhook callbacks"));

        if (openApi.getTags() != null) {
            for (Tag existing : openApi.getTags()) {
                if (existing != null && existing.getName() != null) {
                    canonicalTags.putIfAbsent(existing.getName(), existing);
                }
            }
        }
        openApi.setTags(new ArrayList<>(canonicalTags.values()));
    }

    private String resolveErrorSchemaRef(String path, String statusCode, boolean isCatalogPath) {
        if ("/api/v1/reconciliation/run".equals(path) && "422".equals(statusCode)) {
            return "#/components/schemas/SettlementFileResponse";
        }
        if (isCatalogPath && CATALOG_ERROR_STATUSES.contains(statusCode)) {
            return CATALOG_ERROR_REF;
        }
        return API_ERROR_REF;
    }

    private boolean isErrorStatus(String statusCode) {
        return statusCode != null && (statusCode.startsWith("4") || statusCode.startsWith("5"));
    }

    private Schema<?> buildApiErrorSchema() {
        return new ObjectSchema()
                .description("Standard PayLink error response returned by GlobalExceptionHandler and SecurityConfig")
                .addProperty("timestamp", new StringSchema().format("date-time")
                        .description("UTC timestamp when the error occurred"))
                .addProperty("status", new IntegerSchema().format("int32")
                        .description("HTTP status code"))
                .addProperty("errorCode", new StringSchema()
                        .description("Machine-readable PayLink error code (e.g., VALIDATION_ERROR, INSUFFICIENT_FUNDS)"))
                .addProperty("message", new StringSchema()
                        .description("Human-readable error description"))
                .addProperty("details", new MapSchema()
                        .description("Optional key-value validation or contextual error details"))
                .required(List.of("timestamp", "status", "errorCode", "message", "details"));
    }

    private Schema<?> buildCatalogErrorSchema() {
        return new ObjectSchema()
                .description("Biller catalog error response returned by CatalogExceptionHandler for 400/404/409 errors")
                .addProperty("timestamp", new StringSchema().format("date-time")
                        .description("UTC timestamp when the error occurred"))
                .addProperty("status", new IntegerSchema().format("int32")
                        .description("HTTP status code"))
                .addProperty("error", new StringSchema()
                        .description("Catalog error code (CATALOG_NOT_FOUND, CATALOG_CONFLICT, CATALOG_VALIDATION_ERROR, INVALID_REQUEST)"))
                .addProperty("message", new StringSchema()
                        .description("Human-readable error description"))
                .addProperty("fieldErrors", new MapSchema()
                        .additionalProperties(new StringSchema())
                        .description("Optional field-level validation messages (omitted when empty)"))
                .required(List.of("timestamp", "status", "error", "message"));
    }

    private ApiResponse buildErrorResponse(String description, String schemaRef) {
        return new ApiResponse()
                .description(description)
                .content(new Content().addMediaType(
                        JSON_MEDIA_TYPE,
                        new MediaType().schema(new Schema<>().$ref(schemaRef))
                ));
    }
}
