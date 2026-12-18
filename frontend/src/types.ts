export type Role = 'CUSTOMER' | 'AGENT' | 'SUPPORT' | 'ADMIN';
export type PreferredLanguage = 'EN' | 'AR';
export type AccountStatus = 'ACTIVE' | 'BLOCKED';
export type VerificationLevel = 'BASIC' | 'VERIFIED';
export type WalletType = 'CUSTOMER' | 'AGENT' | 'PLATFORM';
export type TransactionType =
  | 'TOP_UP'
  | 'HOLD'
  | 'RELEASE'
  | 'CHARGE'
  | 'REFUND'
  | 'FEE_INCOME'
  | 'COMMISSION';
export type BalanceBucket = 'AVAILABLE' | 'HELD';
export type TopUpMethod = 'CARD' | 'AGENT_CASH';
export type PaymentStatus =
  | 'INITIATED'
  | 'FUNDS_HELD'
  | 'SENT_TO_BILLER'
  | 'UNKNOWN'
  | 'COMPLETED'
  | 'FAILED'
  | 'REFUNDED'
  | 'REJECTED';
export type Channel = 'SMS' | 'EMAIL' | 'PUSH';
export type DeliveryStatus = 'PENDING' | 'DELIVERED' | 'UNDELIVERED';
export type SettlementFileStatus = 'PROCESSED' | 'FAILED' | 'MISSING';
export type ReviewStatus = 'OPEN' | 'REVIEWED';

export interface AuthResponse {
  accessToken: string;
  tokenType: string;
  expiresInSeconds: number;
  userId: number;
  fullName: string;
  phoneNumber: string;
  role: Role;
}

export interface AccountProfileResponse {
  userId: number;
  fullName: string;
  phoneNumber: string;
  email: string;
  role: Role;
  preferredLanguage: PreferredLanguage;
  status: AccountStatus;
  verificationLevel: VerificationLevel | null;
  dailyLimit: number | null;
  walletId: number | null;
  createdAt: string;
}

export interface AccountBlockStatusResponse {
  customerId: number;
  fullName: string;
  phoneNumber: string;
  status: AccountStatus;
  manuallyBlocked: boolean;
  blockedUntil: string | null;
  action: 'BLOCKED' | 'UNBLOCKED' | string;
  reason: string;
  performedByUserId: number;
  updatedAt: string;
}

export interface WalletBalanceDto {
  walletId: number;
  userId: number | null;
  walletType: WalletType;
  currency: string;
  availableBalance: number;
  heldBalance: number;
}

export interface TopUpResponse {
  entryId: number;
  walletId: number;
  amount: number;
  topupMethod: TopUpMethod;
  availableBalance: number;
  heldBalance: number;
  currency: string;
  createdAt: string;
}

export interface LedgerEntryResponse {
  entryId: number;
  walletId: number;
  paymentId: number | null;
  entryType: TransactionType;
  balanceType: BalanceBucket;
  topupMethod: TopUpMethod | null;
  amount: number;
  reason: string;
  createdAt: string;
}

export interface PagedTransactionHistoryResponse {
  content: LedgerEntryResponse[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  hasPrevious: boolean;
}

export interface BillerSummaryResponse {
  id: number;
  code: string;
  name: string;
  category: string;
  integrationType: string;
  timeoutSeconds: number;
  status: string;
}

export interface CategorizedBillersResponse {
  totalCount: number;
  billersByCategory: Record<string, BillerSummaryResponse[]>;
  billers: BillerSummaryResponse[];
}

export interface InputFieldResponse {
  id: number;
  fieldName: string;
  displayName: string;
  dataType: string;
  required: boolean;
  validationRule: string | null;
  displayOrder: number;
}

export interface ServiceResponse {
  id: number;
  name: string;
  minAmount: number;
  maxAmount: number;
  status: string;
  inputFields: InputFieldResponse[];
}

export interface BillerDetailResponse {
  id: number;
  code: string;
  name: string;
  category: string;
  integrationType: string;
  timeoutSeconds: number;
  status: string;
  services: ServiceResponse[];
}

export interface PromotionResponse {
  id: number;
  billerId: number;
  description: string | null;
  startDate: string;
  endDate: string;
  active: boolean;
  createdAt: string;
}

export interface BillInquiryResponse {
  inquiryId: number;
  billerId: number;
  billerCode: string | null;
  billerName: string | null;
  serviceId: number;
  serviceName: string | null;
  inputValues: Record<string, unknown>;
  customerName: string | null;
  billAmount: number;
  serviceFee: number;
  totalAmount: number;
  currency: string;
  createdAt: string;
  expiresAt: string;
}

export interface PaymentResponse {
  paymentId: number;
  reference: string;
  inquiryId: number | null;
  customerId: number;
  billerId: number;
  serviceId: number;
  inputValues: Record<string, unknown>;
  billAmount: number;
  serviceFee: number;
  totalAmount: number;
  currency: string;
  state: PaymentStatus;
  failureReason: string | null;
  billerReference: string | null;
  nextRetryAt: string | null;
  createdAt: string;
  completedAt: string | null;
}

export interface PagedPaymentResponse {
  content: PaymentResponse[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  hasPrevious: boolean;
}

export interface PaymentTransitionResponse {
  transitionId: number;
  fromState: PaymentStatus | null;
  toState: PaymentStatus;
  event: string;
  reason: string | null;
  billerResponse: string | null;
  transitionedAt: string;
}

export interface SupportPaymentDetailResponse {
  payment: PaymentResponse;
  transitions: PaymentTransitionResponse[];
  ledgerEntries: LedgerEntryResponse[];
}

export interface NotificationResponse {
  id: number;
  channel: Channel;
  messageType: string;
  message: string;
  language: PreferredLanguage;
  status: DeliveryStatus;
  retryCount: number;
  nextRetryAt: string | null;
  lastError: string | null;
  deliveredAt: string | null;
  createdAt: string;
}

export interface SettlementFileResponse {
  settlementFileId: number;
  billerId: number;
  fileType: string | null;
  businessDate: string;
  fileName: string | null;
  checksum: string | null;
  status: SettlementFileStatus;
  recordCount: number | null;
  errorMessage: string | null;
  createdAt: string;
  processedAt: string | null;
}

export interface ReconciliationItemResponse {
  id: number;
  reportId: number | null;
  paymentId: number | null;
  paymentReference: string | null;
  billerReference: string | null;
  internalStatus: string | null;
  billerStatus: string | null;
  internalAmount: number | null;
  billerAmount: number | null;
  discrepancyType: string;
  billerRecord: Record<string, unknown> | null;
  reviewStatus: ReviewStatus;
  reviewedBy: number | null;
  reviewNote: string | null;
  reviewedAt: string | null;
}

export interface ReconciliationReportResponse {
  id: number;
  settlementFileId: number;
  businessDate: string;
  matchedCount: number;
  mismatchCount: number;
  missingCount: number;
  createdAt: string;
  items: ReconciliationItemResponse[];
}

export interface NormalizedApiError {
  status: number;
  code: string;
  message: string;
  details: Record<string, unknown>;
  raw?: unknown;
}
