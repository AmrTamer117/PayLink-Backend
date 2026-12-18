/**
 * Typed PayLink REST API client aligned with the authoritative OpenAPI 3.1 contract
 * in docs/openapi.yaml (live JSON: /v3/api-docs, live YAML: /v3/api-docs.yaml).
 */
import type {
  AccountBlockStatusResponse,
  AccountProfileResponse,
  AuthResponse,
  BillInquiryResponse,
  BillerDetailResponse,
  CategorizedBillersResponse,
  NormalizedApiError,
  NotificationResponse,
  PagedPaymentResponse,
  PagedTransactionHistoryResponse,
  PaymentResponse,
  PreferredLanguage,
  PromotionResponse,
  ReconciliationItemResponse,
  ReconciliationReportResponse,
  ServiceResponse,
  SettlementFileResponse,
  SupportPaymentDetailResponse,
  TopUpResponse,
  TransactionType,
  WalletBalanceDto,
} from './types';

export class ApiClientError extends Error {
  readonly info: NormalizedApiError;

  constructor(info: NormalizedApiError) {
    super(info.message);
    this.info = info;
  }
}

async function request<T>(
  path: string,
  options: {
    method?: string;
    token?: string | null;
    body?: unknown;
    headers?: Record<string, string>;
    allowStatus?: number[];
  } = {},
): Promise<{ status: number; data: T }> {
  const headers: Record<string, string> = { ...(options.headers ?? {}) };
  if (options.token) {
    headers.Authorization = `Bearer ${options.token}`;
  }
  if (options.body !== undefined && !headers['Content-Type']) {
    headers['Content-Type'] = 'application/json';
  }

  const response = await fetch(path, {
    method: options.method ?? 'GET',
    headers,
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
  });

  const text = await response.text();
  let parsed: unknown = null;
  if (text) {
    try {
      parsed = JSON.parse(text);
    } catch {
      parsed = text;
    }
  }

  const allowed = options.allowStatus ?? [];
  if (!response.ok && !allowed.includes(response.status)) {
    const obj = (parsed && typeof parsed === 'object' ? parsed : {}) as Record<string, unknown>;
    const code = String(obj.errorCode ?? obj.error ?? `HTTP_${response.status}`);
    const message = String(obj.message ?? response.statusText ?? 'Request failed');
    const details = (obj.details ?? obj.fieldErrors ?? {}) as Record<string, unknown>;
    throw new ApiClientError({
      status: response.status,
      code,
      message,
      details,
      raw: parsed,
    });
  }

  return { status: response.status, data: parsed as T };
}

export const api = {
  health: async () => (await request<{ status: string }>('/actuator/health')).data,

  // Auth
  login: async (phoneNumber: string, password: string) =>
    (await request<AuthResponse>('/api/v1/auth/login', {
      method: 'POST',
      body: { phoneNumber, password },
    })).data,

  register: async (payload: {
    fullName: string;
    phoneNumber: string;
    email: string;
    password: string;
    preferredLanguage?: PreferredLanguage;
  }) =>
    (await request<AuthResponse>('/api/v1/auth/register', {
      method: 'POST',
      body: payload,
    })).data,

  // Account
  getMe: async (token: string) =>
    (await request<AccountProfileResponse>('/api/v1/accounts/me', { token })).data,

  blockCustomerAccount: async (token: string, customerId: number, reason: string) =>
    (await request<AccountBlockStatusResponse>(`/api/v1/support/accounts/${customerId}/block`, {
      method: 'PATCH',
      token,
      body: { reason },
    })).data,

  unblockCustomerAccount: async (token: string, customerId: number, reason: string) =>
    (await request<AccountBlockStatusResponse>(`/api/v1/support/accounts/${customerId}/unblock`, {
      method: 'PATCH',
      token,
      body: { reason },
    })).data,

  // Wallets
  getMyWallet: async (token: string) =>
    (await request<WalletBalanceDto>('/api/v1/wallets/me', { token })).data,

  getCustomerWallet: async (token: string, customerId: number) =>
    (await request<WalletBalanceDto>(`/api/v1/wallets/${customerId}`, { token })).data,

  getMyTransactions: async (
    token: string,
    params: { page?: number; size?: number; entryType?: TransactionType | ''; from?: string; to?: string },
  ) => {
    const qs = new URLSearchParams();
    if (params.page !== undefined) qs.set('page', String(params.page));
    if (params.size !== undefined) qs.set('size', String(params.size));
    if (params.entryType) qs.set('entryType', params.entryType);
    if (params.from) qs.set('from', params.from);
    if (params.to) qs.set('to', params.to);
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return (await request<PagedTransactionHistoryResponse>(`/api/v1/wallets/me/transactions${suffix}`, { token })).data;
  },

  topUpByCard: async (
    token: string,
    payload: { amount: number; cardNumber: string; simulateFailure: boolean },
  ) =>
    (await request<TopUpResponse>('/api/v1/wallets/me/top-up/card', {
      method: 'POST',
      token,
      body: payload,
    })).data,

  topUpByAgentCash: async (
    token: string,
    customerId: number,
    payload: { amount: number; reason?: string },
  ) =>
    (await request<TopUpResponse>(`/api/v1/agent/wallets/${customerId}/top-up/cash`, {
      method: 'POST',
      token,
      body: payload,
    })).data,

  // Catalog
  listBillers: async (token: string, category?: string) => {
    const qs = category ? `?category=${encodeURIComponent(category)}` : '';
    return (await request<CategorizedBillersResponse>(`/api/v1/billers${qs}`, { token })).data;
  },

  getBiller: async (token: string, id: number) =>
    (await request<BillerDetailResponse>(`/api/v1/billers/${id}`, { token })).data,

  createBiller: async (
    token: string,
    payload: {
      code: string;
      name: string;
      category: string;
      integrationType: string;
      timeoutSeconds: number;
      reason?: string;
    },
  ) =>
    (await request<BillerDetailResponse>('/api/v1/admin/billers', {
      method: 'POST',
      token,
      body: payload,
    })).data,

  updateBiller: async (
    token: string,
    id: number,
    payload: {
      code: string;
      name: string;
      category: string;
      integrationType: string;
      timeoutSeconds: number;
      reason?: string;
    },
  ) =>
    (await request<BillerDetailResponse>(`/api/v1/admin/billers/${id}`, {
      method: 'PUT',
      token,
      body: payload,
    })).data,

  disableBiller: async (token: string, id: number, reason?: string) => {
    const qs = reason ? `?reason=${encodeURIComponent(reason)}` : '';
    return (await request<BillerDetailResponse>(`/api/v1/admin/billers/${id}/disable${qs}`, {
      method: 'PATCH',
      token,
    })).data;
  },

  addService: async (
    token: string,
    billerId: number,
    payload: {
      name: string;
      minAmount: number;
      maxAmount: number;
      inputFields: Array<{
        fieldName: string;
        displayName: string;
        dataType: string;
        required: boolean;
        validationRule?: string;
        displayOrder: number;
      }>;
      reason?: string;
    },
  ) =>
    (await request<ServiceResponse>(`/api/v1/admin/billers/${billerId}/services`, {
      method: 'POST',
      token,
      body: payload,
    })).data,

  disableService: async (token: string, serviceId: number, reason?: string) => {
    const qs = reason ? `?reason=${encodeURIComponent(reason)}` : '';
    return (await request<ServiceResponse>(`/api/v1/admin/services/${serviceId}/disable${qs}`, {
      method: 'PATCH',
      token,
    })).data;
  },

  // Promotions
  listPromotions: async (token: string) =>
    (await request<PromotionResponse[]>('/api/v1/admin/promotions', { token })).data,

  createPromotion: async (
    token: string,
    payload: {
      billerId: number;
      description?: string;
      startDate: string;
      endDate: string;
      active: boolean;
      reason?: string;
    },
  ) =>
    (await request<PromotionResponse>('/api/v1/admin/promotions', {
      method: 'POST',
      token,
      body: payload,
    })).data,

  // Payments & Inquiries
  createInquiry: async (
    token: string,
    payload: {
      billerId: number;
      serviceId: number;
      inputValues: Record<string, unknown>;
      amount?: number;
    },
  ) =>
    (await request<BillInquiryResponse>('/api/v1/inquiries', {
      method: 'POST',
      token,
      body: payload,
    })).data,

  getInquiry: async (token: string, id: number) =>
    (await request<BillInquiryResponse>(`/api/v1/inquiries/${id}`, { token })).data,

  createPayment: async (
    token: string,
    idempotencyKey: string,
    payload: { inquiryId: number; amount?: number },
  ) =>
    (await request<PaymentResponse>('/api/v1/payments', {
      method: 'POST',
      token,
      headers: { 'Idempotency-Key': idempotencyKey },
      body: payload,
    })).data,

  getMyPayments: async (token: string, page = 0, size = 20) =>
    (await request<PagedPaymentResponse>(`/api/v1/payments/me?page=${page}&size=${size}`, { token })).data,

  getSupportPayment: async (token: string, reference: string) =>
    (await request<SupportPaymentDetailResponse>(
      `/api/v1/support/payments/${encodeURIComponent(reference)}`,
      { token },
    )).data,

  // Notifications
  getMyNotifications: async (token: string) =>
    (await request<NotificationResponse[]>('/api/v1/notifications/me', { token })).data,

  // Reconciliation
  runReconciliation: async (
    token: string,
    payload: {
      billerId: number;
      businessDate: string;
      content: string;
      fileName?: string;
      fileType?: string;
    },
  ) =>
    request<SettlementFileResponse>('/api/v1/reconciliation/run', {
      method: 'POST',
      token,
      body: payload,
      allowStatus: [422],
    }),

  listReconciliationReports: async (token: string) =>
    (await request<ReconciliationReportResponse[]>('/api/v1/reconciliation/reports', { token })).data,

  getReconciliationReport: async (token: string, id: number) =>
    (await request<ReconciliationReportResponse>(`/api/v1/reconciliation/reports/${id}`, { token })).data,

  reviewReconciliationItem: async (token: string, itemId: number, reviewNote: string) =>
    (await request<ReconciliationItemResponse>(`/api/v1/reconciliation/items/${itemId}/review`, {
      method: 'PATCH',
      token,
      body: { reviewNote },
    })).data,
};

export function formatEgp(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—';
  return `${Number(value).toLocaleString('en-EG', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })} EGP`;
}

export function formatError(err: unknown): string {
  if (err instanceof ApiClientError) {
    const detailsEntries = Object.entries(err.info.details ?? {});
    const detailText = detailsEntries.length
      ? ` — ${detailsEntries.map(([k, v]) => `${k}: ${String(v)}`).join('; ')}`
      : '';
    return `[${err.info.status} ${err.info.code}] ${err.info.message}${detailText}`;
  }
  if (err instanceof Error) return err.message;
  return String(err);
}
