# PayLink UI-to-OpenAPI Mapping & Postman Reconciliation

**Authoritative OpenAPI Contract:** [`docs/openapi.yaml`](openapi.yaml) (`OpenAPI 3.1.0`, generated directly from Spring Boot 4.2 + `springdoc-openapi-starter-webmvc-ui:3.3.0`)  
**Live Endpoints:** `/v3/api-docs` (JSON), `/v3/api-docs.yaml` (YAML), `/swagger-ui.html` (Swagger UI)  
**Preserved UI:** Existing PayLink React + TypeScript + Vite UI under `frontend/` (color palette `#1D356D`, `#52366F`, `#86396E`, `#C23E73`, layout, typography, and components preserved intact).

---

## 1. Postman Reconciliation Summary

| Check | Pre-Migration Postman / OpenAPI Baseline | Authoritative Backend OpenAPI 3.1.0 (`docs/openapi.yaml`) | Resolution |
|---|---|---|---|
| Workspace collections | `Omar Wael's Workspace` had `0` collections prior to importing raw `/v3/api-docs` (`paylink-openapi.json`, 37 KB) | Single source of truth in Spring Boot controllers + `docs/openapi.yaml` | Replaced Postman workflow with live OpenAPI 3.1.0 + `docs/openapi.yaml` |
| YAML endpoint access | `GET /v3/api-docs.yaml` returned `401 Unauthorized` (`SecurityConfig` only permitted `/v3/api-docs/**`) | Publicly accessible (`200 OK`) after adding `/v3/api-docs.yaml` to `SecurityConfig` | Fixed without changing any API route or contract |
| `securitySchemes.bearerAuth` | Emitted invalid `name: bearerAuth` on `type: http` (failed Redocly OpenAPI 3.1 struct validation) | Valid OpenAPI 3.1 `http` / `bearer` / `JWT` scheme | Fixed in `OpenApiConfig` |
| Tags & Promotions module | Duplicate tags across `OpenApiConfig` + controllers; `AdminPromotionController` lacked `@Tag`, `@Operation`, `@ApiResponses`, `@SecurityRequirement` | 9 deduplicated canonical tags (`Authentication`, `Accounts`, `Wallets`, `Biller Catalog`, `Promotions`, `Payments`, `Notifications`, `Reconciliation`, `Biller Callbacks`) | Fixed in `OpenApiConfig` & `AdminPromotionController` |
| Error response schemas | Error status codes (`400`–`504`) defaulted to `*/*` with success DTO schemas | Typed `application/json` schemas: `ApiError`, `CatalogError`, `SettlementFileResponse` (`422` on `/reconciliation/run`), plus reusable `UnauthorizedError` and `ForbiddenError` responses | Fixed via `OpenApiCustomizer` |

---

## 2. Existing UI Screens Mapped to OpenAPI Endpoints

Every screen in the preserved `frontend/` UI maps directly to verified operations in `docs/openapi.yaml` (29 frontend-facing operations + 1 system-to-system webhook = **30 application operations total**):

| Screen / Component | Role | OpenAPI `operationId` & Endpoint | Request / Response Schemas | UI States Covered |
|---|---|---|---|---|
| **Auth — Login / Register** (`AuthView.tsx`) | Public | `login` (`POST /api/v1/auth/login`), `register` (`POST /api/v1/auth/register`) | `LoginRequest`, `RegisterRequest` → `AuthResponse`, `ApiError` | Loading (`Submitting...`), validation/auth error banner, session storage |
| **Global Topbar & Account Banner** (`App.tsx`) | All authenticated | `getMyProfile` (`GET /api/v1/accounts/me`), Actuator `GET /actuator/health` | `AccountProfileResponse`, `{ status }` | Live `API UP/DOWN` dot, auto-logout on expired JWT (`401`), Swagger link |
| **Customer — Wallet & Top-Up** (`CustomerView.tsx`) | `CUSTOMER` | `getMyWallet` (`GET /api/v1/wallets/me`), `topUpByCard` (`POST /api/v1/wallets/me/top-up/card`), `getMyTransactions` (`GET /api/v1/wallets/me/transactions`) | `CardTopUpRequest` → `WalletBalanceDto`, `TopUpResponse`, `PagedTransactionHistoryResponse`, `ApiError` | Loading, success notice, empty ledger row, card decline (`422`) error banner, `entryType` filter & pagination |
| **Customer — Pay a Bill** (`CustomerView.tsx`) | `CUSTOMER` | `listActiveBillers` (`GET /api/v1/billers`), `getActiveBiller` (`GET /api/v1/billers/{id}`), `createInquiry` (`POST /api/v1/inquiries`), `getInquiry` (`GET /api/v1/inquiries/{id}`), `createPayment` (`POST /api/v1/payments`) | `CreateInquiryRequest`, `CreatePaymentRequest` (+ `Idempotency-Key`) → `CategorizedBillersResponse`, `BillerDetailResponse`, `BillInquiryResponse`, `PaymentResponse`, `ApiError` / `CatalogError` | Loading, dynamic regex input rendering, 5-min quote card, editable `Idempotency-Key`, async TopUpNet refresh, error handling |
| **Customer — My Payments** (`CustomerView.tsx`) | `CUSTOMER` | `getMyPayments` (`GET /api/v1/payments/me`) | `PagedPaymentResponse`, `ApiError` | Empty state, paginated table, status badges (`COMPLETED`, `SENT_TO_BILLER`, `UNKNOWN`, `REFUNDED`, `FAILED`) |
| **Customer — Notifications** (`CustomerView.tsx`) | `CUSTOMER` | `getMyNotifications` (`GET /api/v1/notifications/me`) | `NotificationResponse[]`, `ApiError` | Empty state, channel/status badges, RTL rendering for `AR` |
| **Agent — Cash Deposit & Catalog** (`AgentView.tsx`) | `AGENT` | `topUpByAgentCash` (`POST /api/v1/agent/wallets/{customerId}/top-up/cash`), `listActiveBillers` (`GET /api/v1/billers`) | `AgentCashTopUpRequest` → `TopUpResponse`, `CategorizedBillersResponse`, `ApiError` | Loading, deposit receipt alert, empty biller state, error banner |
| **Support/Admin — Payment & Wallet Lookup** (`SupportAdminView.tsx`) | `SUPPORT`, `ADMIN` *(wallet lookup is `SUPPORT` only)* | `getSupportPaymentDetails` (`GET /api/v1/support/payments/{reference}`), `getCustomerWallet` (`GET /api/v1/wallets/{customerId}`) | `SupportPaymentDetailResponse`, `WalletBalanceDto`, `ApiError` | Busy lock, full state transition timeline + ledger table, explicit `ADMIN` 403 note on wallet lookup |
| **Support/Admin — Customer Account Block Controls (FR-21)** (`SupportAdminView.tsx`) | `SUPPORT`, `ADMIN` | `blockCustomerAccount` (`PATCH /api/v1/support/accounts/{customerId}/block`), `unblockCustomerAccount` (`PATCH /api/v1/support/accounts/{customerId}/unblock`) | `AccountBlockRequest` → `AccountBlockStatusResponse`, `ApiError` | Manual Block / Unblock toggle, mandatory audit reason, live audited response card, policy notes |
| **Support/Admin — Reconciliation** (`SupportAdminView.tsx`) | `SUPPORT`, `ADMIN` | `runReconciliation` (`POST /api/v1/reconciliation/run`), `listReports` (`GET /api/v1/reconciliation/reports`), `getReport` (`GET /api/v1/reconciliation/reports/{id}`), `reviewItem` (`PATCH /api/v1/reconciliation/items/{itemId}/review`) | `RunReconciliationRequest`, `ReviewReconciliationItemRequest` → `SettlementFileResponse` (`202` or `422`), `ReconciliationReportResponse`, `ReconciliationItemResponse`, `ApiError` | Busy lock, `202`/`422` status feedback, empty report/discrepancy states, inline review note action |
| **Admin — Biller & Service Catalog** (`SupportAdminView.tsx`) | `ADMIN` | `listActiveBillers` (`GET /api/v1/billers`), `getActiveBiller` (`GET /api/v1/billers/{id}`), `createBiller` (`POST /api/v1/admin/billers`), `updateBiller` (`PUT /api/v1/admin/billers/{id}`), `disableBiller` (`PATCH /api/v1/admin/billers/{id}/disable`), `addService` (`POST /api/v1/admin/billers/{billerId}/services`), `disableService` (`PATCH /api/v1/admin/services/{serviceId}/disable`) | `CreateBillerRequest`, `UpdateBillerRequest`, `CreateServiceRequest` → `BillerDetailResponse`, `ServiceResponse`, `CatalogError` | Success/error alerts, normalized `CatalogError` parsing |
| **Admin — Promotions** (`SupportAdminView.tsx`) | `ADMIN` | `getPromotions` (`GET /api/v1/admin/promotions`), `createPromotion` (`POST /api/v1/admin/promotions`) | `CreatePromotionRequest` → `PromotionResponse`, `ApiError` | Empty state, active/inactive badges, success/error alerts |
| **System Webhook (Non-UI)** | External Biller (`TopUpNet`) | `handleTopUpNetCallback` (`POST /api/v1/callbacks/topupnet`) | Raw JSON + `X-TopUpNet-Signature` → `CallbackAckResponse`, `ApiError` | System-to-system callback; no UI screen required |

---

## 3. Documented Inconsistencies & Backend Gaps (No Endpoints Invented)

1. **Dual Error Envelopes:** `CatalogExceptionHandler` (`/api/v1/billers/**`, `/api/v1/admin/billers/**`, `/api/v1/admin/services/**` on `400`/`404`/`409`) returns `CatalogError` (`error`, `fieldErrors`), whereas all other endpoints return `ApiError` (`errorCode`, `details`). Both schemas are explicitly documented in `docs/openapi.yaml` and normalized in `frontend/src/api.ts`.
2. **Role Asymmetry on Wallet Inspection:** `GET /api/v1/wallets/{customerId}` permits `CUSTOMER` (self) and `SUPPORT`, but returns `403 ACCESS_DENIED` for `ADMIN`. The UI explicitly surfaces this note for `ADMIN` users.
3. **CORS Not Configured in `SecurityConfig`:** Cross-origin browser deployment (outside Vite's `/api` proxy) will require configuring `CorsConfigurationSource` in `SecurityConfig` if hosted on a separate domain/port.
4. **No Separate Figma File Key Supplied:** Figma MCP (`figma_figma`) is connected as `Omar Wael`, but no external Figma design file URL was provided; the preserved UI is the implemented React + Vite frontend (`frontend/`).
5. **Database Entities Without REST Endpoints (Out of Scope / Not Invented):**
   - Token refresh / logout / password change / customer KYC tier upgrade (`BASIC` → `VERIFIED`).
   - Admin user listing, fee-rule CRUD, system configuration CRUD, audit-log viewer, and manual refund-request endpoints (`refund_request` table exists, while refusal refunds are executed automatically in backend flows).
   - Agent bill payment on behalf of a customer (current backend restricts `/api/v1/inquiries` and `/api/v1/payments` to `CUSTOMER`).
