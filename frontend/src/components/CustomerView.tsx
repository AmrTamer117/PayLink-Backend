import { useEffect, useState, type FormEvent } from 'react';
import {
  Bell,
  CreditCard,
  History,
  Receipt,
  RefreshCw,
  Send,
  Wallet,
} from 'lucide-react';
import { api, formatEgp, formatError } from '../api';
import type {
  BillInquiryResponse,
  BillerDetailResponse,
  BillerSummaryResponse,
  NotificationResponse,
  PagedPaymentResponse,
  PagedTransactionHistoryResponse,
  PaymentResponse,
  TransactionType,
  WalletBalanceDto,
} from '../types';

interface Props {
  token: string;
}

type SubTab = 'wallet' | 'pay' | 'payments' | 'notifications';

const MOCK_HINTS: Record<string, Array<{ label: string; values: Record<string, string>; amount?: string }>> = {
  ELECTROCO: [
    { label: 'Meter 10000001 (350.00)', values: { meterNumber: '10000001' } },
    { label: 'Meter 10000004 (42.25)', values: { meterNumber: '10000004' } },
  ],
  AQUACO: [
    { label: 'WTR-100001 (200.00)', values: { subscriberNumber: 'WTR-100001' } },
    { label: 'WTR-100004 (85.00)', values: { subscriberNumber: 'WTR-100004' } },
  ],
  TOPUPNET: [
    { label: '01012345678 (50.00)', values: { mobileNumber: '01012345678' }, amount: '50.00' },
    { label: '01122334455 (10.00)', values: { mobileNumber: '01122334455' }, amount: '10.00' },
  ],
};

function statusBadgeClass(state: string): string {
  if (state === 'COMPLETED' || state === 'DELIVERED') return 'badge ok';
  if (state === 'SENT_TO_BILLER' || state === 'UNKNOWN' || state === 'PENDING' || state === 'FUNDS_HELD') {
    return 'badge warn';
  }
  return 'badge err';
}

export function CustomerView({ token }: Props) {
  const [subTab, setSubTab] = useState<SubTab>('wallet');
  const [wallet, setWallet] = useState<WalletBalanceDto | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  // Card Top-Up state
  const [topUpAmount, setTopUpAmount] = useState('500.00');
  const [cardNumber, setCardNumber] = useState('4111111111111111');
  const [simulateFailure, setSimulateFailure] = useState(false);
  const [topUpLoading, setTopUpLoading] = useState(false);

  // Ledger history state
  const [txPage, setTxPage] = useState(0);
  const [txFilterType, setTxFilterType] = useState<TransactionType | ''>('');
  const [txHistory, setTxHistory] = useState<PagedTransactionHistoryResponse | null>(null);

  // Pay Bill state
  const [categoryFilter, setCategoryFilter] = useState('');
  const [billers, setBillers] = useState<BillerSummaryResponse[]>([]);
  const [categories, setCategories] = useState<string[]>([]);
  const [selectedBiller, setSelectedBiller] = useState<BillerDetailResponse | null>(null);
  const [selectedServiceId, setSelectedServiceId] = useState<number | null>(null);
  const [inputValues, setInputValues] = useState<Record<string, string>>({});
  const [inquiryAmount, setInquiryAmount] = useState('');
  const [inquiry, setInquiry] = useState<BillInquiryResponse | null>(null);
  const [idempotencyKey, setIdempotencyKey] = useState<string>(() => crypto.randomUUID());
  const [paymentAmountOverride, setPaymentAmountOverride] = useState('');
  const [paymentResult, setPaymentResult] = useState<PaymentResponse | null>(null);
  const [payLoading, setPayLoading] = useState(false);

  // Payments & Notifications state
  const [payPage, setPayPage] = useState(0);
  const [payments, setPayments] = useState<PagedPaymentResponse | null>(null);
  const [notifications, setNotifications] = useState<NotificationResponse[]>([]);

  async function refreshWallet() {
    try {
      setWallet(await api.getMyWallet(token));
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function refreshTransactions(page = txPage, entryType = txFilterType) {
    try {
      setTxHistory(await api.getMyTransactions(token, { page, size: 15, entryType }));
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function refreshBillers(cat = categoryFilter) {
    try {
      const res = await api.listBillers(token, cat || undefined);
      setBillers(res.billers);
      if (!cat) {
        setCategories(Object.keys(res.billersByCategory));
      }
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function refreshPayments(page = payPage) {
    try {
      setPayments(await api.getMyPayments(token, page, 15));
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function refreshNotifications() {
    try {
      setNotifications(await api.getMyNotifications(token));
    } catch (err) {
      setError(formatError(err));
    }
  }

  useEffect(() => {
    void refreshWallet();
    void refreshTransactions(0, '');
    void refreshBillers('');
    void refreshPayments(0);
    void refreshNotifications();
  }, [token]);

  async function handleCardTopUp(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setNotice(null);
    setTopUpLoading(true);
    try {
      const res = await api.topUpByCard(token, {
        amount: Number(topUpAmount),
        cardNumber: cardNumber.trim(),
        simulateFailure,
      });
      setNotice(`Card top-up succeeded (+${formatEgp(res.amount)}). Entry #${res.entryId}.`);
      await Promise.all([refreshWallet(), refreshTransactions(0, txFilterType)]);
      setTxPage(0);
    } catch (err) {
      setError(formatError(err));
    } finally {
      setTopUpLoading(false);
    }
  }

  async function selectBiller(id: number) {
    setError(null);
    setNotice(null);
    setInquiry(null);
    setPaymentResult(null);
    try {
      const detail = await api.getBiller(token, id);
      setSelectedBiller(detail);
      const firstSvc = detail.services[0] ?? null;
      setSelectedServiceId(firstSvc ? firstSvc.id : null);
      const blankInputs: Record<string, string> = {};
      firstSvc?.inputFields.forEach((f) => { blankInputs[f.fieldName] = ''; });
      setInputValues(blankInputs);
      setInquiryAmount('');
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function handleCreateInquiry(e: FormEvent) {
    e.preventDefault();
    if (!selectedBiller || !selectedServiceId) return;
    setError(null);
    setNotice(null);
    setPaymentResult(null);
    setPayLoading(true);
    try {
      const res = await api.createInquiry(token, {
        billerId: selectedBiller.id,
        serviceId: selectedServiceId,
        inputValues,
        amount: inquiryAmount.trim() ? Number(inquiryAmount) : undefined,
      });
      setInquiry(res);
      setIdempotencyKey(crypto.randomUUID());
      setPaymentAmountOverride('');
    } catch (err) {
      setError(formatError(err));
    } finally {
      setPayLoading(false);
    }
  }

  async function handleRefetchInquiry() {
    if (!inquiry) return;
    setError(null);
    try {
      const fresh = await api.getInquiry(token, inquiry.inquiryId);
      setInquiry(fresh);
      setNotice(`Refetched inquiry #${fresh.inquiryId} via GET /api/v1/inquiries/${fresh.inquiryId}.`);
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function handleExecutePayment(e: FormEvent) {
    e.preventDefault();
    if (!inquiry) return;
    setError(null);
    setNotice(null);
    setPayLoading(true);
    try {
      const res = await api.createPayment(token, idempotencyKey.trim(), {
        inquiryId: inquiry.inquiryId,
        amount: paymentAmountOverride.trim() ? Number(paymentAmountOverride) : undefined,
      });
      setPaymentResult(res);
      setNotice(`Payment ${res.reference} returned state: ${res.state}`);
      await Promise.all([refreshWallet(), refreshPayments(0), refreshTransactions(0, txFilterType)]);
      if (res.state === 'SENT_TO_BILLER') {
        setTimeout(() => {
          void refreshWallet();
          void refreshPayments(0);
          void refreshNotifications();
        }, 1200);
      } else {
        void refreshNotifications();
      }
    } catch (err) {
      setError(formatError(err));
    } finally {
      setPayLoading(false);
    }
  }

  const activeService = selectedBiller?.services.find((s) => s.id === selectedServiceId) ?? null;

  return (
    <>
      <div className="tabs">
        <button className={`tab ${subTab === 'wallet' ? 'active' : ''}`} onClick={() => setSubTab('wallet')}>
          <Wallet size={15} /> Wallet &amp; Top-Up
        </button>
        <button className={`tab ${subTab === 'pay' ? 'active' : ''}`} onClick={() => setSubTab('pay')}>
          <Send size={15} /> Pay a Bill
        </button>
        <button
          className={`tab ${subTab === 'payments' ? 'active' : ''}`}
          onClick={() => { setSubTab('payments'); void refreshPayments(payPage); }}
        >
          <Receipt size={15} /> My Payments
        </button>
        <button
          className={`tab ${subTab === 'notifications' ? 'active' : ''}`}
          onClick={() => { setSubTab('notifications'); void refreshNotifications(); }}
        >
          <Bell size={15} /> Notifications ({notifications.length})
        </button>
      </div>

      {error && <div className="alert error">{error}</div>}
      {notice && <div className="alert success">{notice}</div>}

      {subTab === 'wallet' && (
        <>
          <div className="grid-2" style={{ marginBottom: 18 }}>
            <div className="card card-hero">
              <div className="card-title">
                <span>My PayLink Wallet</span>
                <button className="btn btn-ghost-light btn-sm" onClick={() => void refreshWallet()}>
                  <RefreshCw size={13} /> Refresh
                </button>
              </div>
              <div className="grid-2" style={{ gap: 12 }}>
                <div>
                  <div className="muted">Available Balance</div>
                  <div className="stat-value">{formatEgp(wallet?.availableBalance)}</div>
                </div>
                <div>
                  <div className="muted">Held Balance</div>
                  <div className="stat-value">{formatEgp(wallet?.heldBalance)}</div>
                </div>
              </div>
              <div className="muted" style={{ marginTop: 8 }}>
                Wallet #{wallet?.walletId ?? '—'} · Type: {wallet?.walletType ?? 'CUSTOMER'} · Computed live from immutable ledger
              </div>
            </div>

            <div className="card">
              <div className="card-title">
                <span className="row"><CreditCard size={17} /> Top Up by Card</span>
                <span className="badge rose">10 – 10,000 EGP</span>
              </div>
              <form onSubmit={handleCardTopUp}>
                <div className="row" style={{ marginBottom: 10 }}>
                  {['100.00', '500.00', '1000.00', '2500.00'].map((amt) => (
                    <button key={amt} type="button" className="chip" onClick={() => setTopUpAmount(amt)}>
                      +{amt} EGP
                    </button>
                  ))}
                </div>
                <div className="form-grid">
                  <div className="field">
                    <label>Amount (EGP)</label>
                    <input
                      type="number"
                      step="0.01"
                      value={topUpAmount}
                      onChange={(e) => setTopUpAmount(e.target.value)}
                      required
                    />
                  </div>
                  <div className="field">
                    <label>Card Number (ending 0000 declines)</label>
                    <input
                      value={cardNumber}
                      onChange={(e) => setCardNumber(e.target.value)}
                      required
                    />
                  </div>
                </div>
                <div className="row" style={{ justifyContent: 'space-between', marginTop: 4 }}>
                  <label className="row muted" style={{ cursor: 'pointer' }}>
                    <input
                      type="checkbox"
                      checked={simulateFailure}
                      onChange={(e) => setSimulateFailure(e.target.checked)}
                    />
                    Simulate card decline (422)
                  </label>
                  <button className="btn btn-accent" disabled={topUpLoading}>
                    {topUpLoading ? 'Authorizing...' : 'Top Up Wallet'}
                  </button>
                </div>
              </form>
            </div>
          </div>

          <div className="card">
            <div className="card-title">
              <span className="row"><History size={17} /> Ledger Transaction History</span>
              <div className="row">
                <select
                  value={txFilterType}
                  onChange={(e) => {
                    const val = e.target.value as TransactionType | '';
                    setTxFilterType(val);
                    setTxPage(0);
                    void refreshTransactions(0, val);
                  }}
                  style={{ padding: '5px 9px', borderRadius: 7, border: '1px solid var(--border)' }}
                >
                  <option value="">All entry types</option>
                  {['TOP_UP', 'HOLD', 'RELEASE', 'CHARGE', 'REFUND', 'FEE_INCOME', 'COMMISSION'].map((t) => (
                    <option key={t} value={t}>{t}</option>
                  ))}
                </select>
                <button className="btn btn-outline btn-sm" onClick={() => void refreshTransactions(txPage, txFilterType)}>
                  <RefreshCw size={13} /> Refresh
                </button>
              </div>
            </div>
            <div className="table-wrap">
              <table>
                <thead>
                  <tr>
                    <th>ID</th>
                    <th>Type</th>
                    <th>Bucket</th>
                    <th>Amount</th>
                    <th>Payment</th>
                    <th>Reason</th>
                    <th>Time</th>
                  </tr>
                </thead>
                <tbody>
                  {txHistory?.content.map((row) => (
                    <tr key={row.entryId}>
                      <td className="mono">{row.entryId}</td>
                      <td><span className="badge navy">{row.entryType}</span></td>
                      <td><span className="badge plum">{row.balanceType}</span></td>
                      <td className="mono" style={{ fontWeight: 700, color: row.amount >= 0 ? 'var(--ok-text)' : 'var(--rose)' }}>
                        {row.amount >= 0 ? '+' : ''}{formatEgp(row.amount)}
                      </td>
                      <td className="mono">{row.paymentId ?? '—'}</td>
                      <td>{row.reason}</td>
                      <td className="muted">{new Date(row.createdAt).toLocaleString()}</td>
                    </tr>
                  ))}
                  {(!txHistory || txHistory.content.length === 0) && (
                    <tr><td colSpan={7} className="muted">No ledger entries yet. Top up your wallet to begin.</td></tr>
                  )}
                </tbody>
              </table>
            </div>
            {txHistory && txHistory.totalPages > 1 && (
              <div className="row" style={{ marginTop: 12, justifyContent: 'space-between' }}>
                <span className="muted">Page {txHistory.page + 1} of {txHistory.totalPages} ({txHistory.totalElements} entries)</span>
                <div className="row">
                  <button
                    className="btn btn-outline btn-sm"
                    disabled={!txHistory.hasPrevious}
                    onClick={() => { setTxPage(txPage - 1); void refreshTransactions(txPage - 1, txFilterType); }}
                  >Prev</button>
                  <button
                    className="btn btn-outline btn-sm"
                    disabled={!txHistory.hasNext}
                    onClick={() => { setTxPage(txPage + 1); void refreshTransactions(txPage + 1, txFilterType); }}
                  >Next</button>
                </div>
              </div>
            )}
          </div>
        </>
      )}

      {subTab === 'pay' && (
        <>
          <div className="card">
            <div className="card-title">
              <span>1. Choose a Biller</span>
              <div className="row">
                <button
                  type="button"
                  className={`chip`}
                  onClick={() => { setCategoryFilter(''); void refreshBillers(''); }}
                >All</button>
                {categories.map((cat) => (
                  <button
                    key={cat}
                    type="button"
                    className="chip"
                    onClick={() => { setCategoryFilter(cat); void refreshBillers(cat); }}
                  >{cat}</button>
                ))}
              </div>
            </div>
            <div className="grid-3">
              {billers.map((b) => (
                <div
                  key={b.id}
                  className={`biller-card ${selectedBiller?.id === b.id ? 'selected' : ''}`}
                  onClick={() => void selectBiller(b.id)}
                >
                  <div className="row" style={{ justifyContent: 'space-between', marginBottom: 6 }}>
                    <strong>{b.name}</strong>
                    <span className="badge plum">{b.integrationType}</span>
                  </div>
                  <div className="muted mono">{b.code} · {b.category}</div>
                </div>
              ))}
            </div>
          </div>

          {selectedBiller && (
            <div className="grid-2" style={{ marginTop: 16 }}>
              <div className="card">
                <div className="card-title">
                  <span>2. Bill Inquiry — {selectedBiller.name}</span>
                  <span className="badge navy">{selectedBiller.code}</span>
                </div>

                {MOCK_HINTS[selectedBiller.code] && (
                  <div style={{ marginBottom: 12 }}>
                    <div className="muted" style={{ marginBottom: 5 }}>Quick mock biller fixtures:</div>
                    <div className="row">
                      {MOCK_HINTS[selectedBiller.code].map((h) => (
                        <button
                          key={h.label}
                          type="button"
                          className="chip"
                          onClick={() => {
                            setInputValues({ ...h.values });
                            setInquiryAmount(h.amount ?? '');
                          }}
                        >{h.label}</button>
                      ))}
                    </div>
                  </div>
                )}

                <form onSubmit={handleCreateInquiry}>
                  <div className="field">
                    <label>Service</label>
                    <select
                      value={selectedServiceId ?? ''}
                      onChange={(e) => setSelectedServiceId(Number(e.target.value))}
                    >
                      {selectedBiller.services.map((s) => (
                        <option key={s.id} value={s.id}>
                          {s.name} ({s.minAmount}–{s.maxAmount} EGP)
                        </option>
                      ))}
                    </select>
                  </div>

                  {activeService?.inputFields
                    .slice()
                    .sort((a, b) => a.displayOrder - b.displayOrder)
                    .map((f) => (
                      <div key={f.id} className="field">
                        <label>
                          {f.displayName} {f.required ? '*' : ''}{' '}
                          {f.validationRule && <span className="muted mono">({f.validationRule})</span>}
                        </label>
                        <input
                          value={inputValues[f.fieldName] ?? ''}
                          onChange={(e) => setInputValues({ ...inputValues, [f.fieldName]: e.target.value })}
                          required={f.required}
                        />
                      </div>
                    ))}

                  {selectedBiller.integrationType === 'ASYNC_CALLBACK' && (
                    <div className="field">
                      <label>Top-Up Amount (EGP) *</label>
                      <input
                        type="number"
                        step="0.01"
                        value={inquiryAmount}
                        onChange={(e) => setInquiryAmount(e.target.value)}
                        placeholder="50.00"
                        required
                      />
                    </div>
                  )}

                  <button className="btn btn-primary" disabled={payLoading}>
                    {payLoading ? 'Querying Biller...' : 'Get Bill Quote'}
                  </button>
                </form>
              </div>

              <div className="card">
                <div className="card-title">
                  <span>3. Confirm &amp; Pay</span>
                  {inquiry && (
                    <button type="button" className="btn btn-outline btn-sm" onClick={() => void handleRefetchInquiry()}>
                      GET /inquiries/{inquiry.inquiryId}
                    </button>
                  )}
                </div>

                {!inquiry ? (
                  <p className="muted">Submit a bill inquiry on the left to lock a 5-minute quote.</p>
                ) : (
                  <form onSubmit={handleExecutePayment}>
                    <div className="alert info">
                      <div><strong>Inquiry #{inquiry.inquiryId}</strong> · {inquiry.billerName} ({inquiry.serviceName})</div>
                      {inquiry.customerName && <div>Account Holder: {inquiry.customerName}</div>}
                      <div>Bill Amount: <strong>{formatEgp(inquiry.billAmount)}</strong> · Service Fee: <strong>{formatEgp(inquiry.serviceFee)}</strong></div>
                      <div style={{ fontSize: '1.05rem', marginTop: 4 }}>
                        Total Due: <strong>{formatEgp(inquiry.totalAmount)}</strong>
                      </div>
                      <div className="muted">Expires: {new Date(inquiry.expiresAt).toLocaleTimeString()}</div>
                    </div>

                    <div className="field">
                      <label>Idempotency-Key Header (reuse same key to test replay/409)</label>
                      <div className="row">
                        <input
                          style={{ flex: 1 }}
                          className="mono"
                          value={idempotencyKey}
                          onChange={(e) => setIdempotencyKey(e.target.value)}
                          required
                        />
                        <button
                          type="button"
                          className="btn btn-outline btn-sm"
                          onClick={() => setIdempotencyKey(crypto.randomUUID())}
                        >New UUID</button>
                      </div>
                    </div>

                    <div className="field">
                      <label>Amount Override (optional — leave blank for full bill; change to test 400 partial rejection)</label>
                      <input
                        type="number"
                        step="0.01"
                        value={paymentAmountOverride}
                        onChange={(e) => setPaymentAmountOverride(e.target.value)}
                        placeholder={String(inquiry.billAmount)}
                      />
                    </div>

                    <button className="btn btn-accent" disabled={payLoading} style={{ width: '100%' }}>
                      {payLoading ? 'Processing Payment...' : `Pay ${formatEgp(inquiry.totalAmount)}`}
                    </button>
                  </form>
                )}

                {paymentResult && (
                  <div className="alert success" style={{ marginTop: 14 }}>
                    <div className="row" style={{ justifyContent: 'space-between' }}>
                      <strong className="mono">{paymentResult.reference}</strong>
                      <span className={statusBadgeClass(paymentResult.state)}>{paymentResult.state}</span>
                    </div>
                    <div>Total: {formatEgp(paymentResult.totalAmount)} · Biller Ref: <span className="mono">{paymentResult.billerReference ?? 'Pending callback'}</span></div>
                    {paymentResult.failureReason && <div>Reason: {paymentResult.failureReason}</div>}
                  </div>
                )}
              </div>
            </div>
          )}
        </>
      )}

      {subTab === 'payments' && (
        <div className="card">
          <div className="card-title">
            <span>My Payment History</span>
            <button className="btn btn-outline btn-sm" onClick={() => void refreshPayments(payPage)}>
              <RefreshCw size={13} /> Refresh
            </button>
          </div>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Reference</th>
                  <th>State</th>
                  <th>Biller ID</th>
                  <th>Bill</th>
                  <th>Fee</th>
                  <th>Total</th>
                  <th>Biller Ref</th>
                  <th>Created</th>
                </tr>
              </thead>
              <tbody>
                {payments?.content.map((p) => (
                  <tr key={p.paymentId}>
                    <td className="mono"><strong>{p.reference}</strong></td>
                    <td><span className={statusBadgeClass(p.state)}>{p.state}</span></td>
                    <td className="mono">{p.billerId}</td>
                    <td className="mono">{formatEgp(p.billAmount)}</td>
                    <td className="mono">{formatEgp(p.serviceFee)}</td>
                    <td className="mono"><strong>{formatEgp(p.totalAmount)}</strong></td>
                    <td className="mono">{p.billerReference ?? '—'}</td>
                    <td className="muted">{new Date(p.createdAt).toLocaleString()}</td>
                  </tr>
                ))}
                {(!payments || payments.content.length === 0) && (
                  <tr><td colSpan={8} className="muted">No payments yet.</td></tr>
                )}
              </tbody>
            </table>
          </div>
          {payments && payments.totalPages > 1 && (
            <div className="row" style={{ marginTop: 12, justifyContent: 'space-between' }}>
              <span className="muted">Page {payments.page + 1} of {payments.totalPages} ({payments.totalElements} payments)</span>
              <div className="row">
                <button
                  className="btn btn-outline btn-sm"
                  disabled={!payments.hasPrevious}
                  onClick={() => { setPayPage(payPage - 1); void refreshPayments(payPage - 1); }}
                >Prev</button>
                <button
                  className="btn btn-outline btn-sm"
                  disabled={!payments.hasNext}
                  onClick={() => { setPayPage(payPage + 1); void refreshPayments(payPage + 1); }}
                >Next</button>
              </div>
            </div>
          )}
        </div>
      )}

      {subTab === 'notifications' && (
        <div className="card">
          <div className="card-title">
            <span>My Notification Receipts</span>
            <button className="btn btn-outline btn-sm" onClick={() => void refreshNotifications()}>
              <RefreshCw size={13} /> Refresh
            </button>
          </div>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>ID</th>
                  <th>Channel</th>
                  <th>Lang</th>
                  <th>Status</th>
                  <th>Type</th>
                  <th>Message</th>
                  <th>Retries</th>
                </tr>
              </thead>
              <tbody>
                {notifications.map((n) => (
                  <tr key={n.id}>
                    <td className="mono">{n.id}</td>
                    <td><span className="badge navy">{n.channel}</span></td>
                    <td><span className="badge plum">{n.language}</span></td>
                    <td><span className={statusBadgeClass(n.status)}>{n.status}</span></td>
                    <td className="mono">{n.messageType}</td>
                    <td dir={n.language === 'AR' ? 'rtl' : 'ltr'}>{n.message}</td>
                    <td className="mono">{n.retryCount}</td>
                  </tr>
                ))}
                {notifications.length === 0 && (
                  <tr><td colSpan={7} className="muted">No notifications delivered yet.</td></tr>
                )}
              </tbody>
            </table>
          </div>
        </div>
      )}
    </>
  );
}
