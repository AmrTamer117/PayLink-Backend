import { useEffect, useState, type FormEvent } from 'react';
import {
  Building2,
  CheckCircle2,
  FileSpreadsheet,
  Lock,
  Percent,
  RefreshCw,
  Search,
  ShieldAlert,
  Unlock,
  Wallet,
} from 'lucide-react';
import { api, formatEgp, formatError } from '../api';
import type {
  AccountBlockStatusResponse,
  BillerDetailResponse,
  BillerSummaryResponse,
  PromotionResponse,
  ReconciliationReportResponse,
  Role,
  SettlementFileResponse,
  SupportPaymentDetailResponse,
  WalletBalanceDto,
} from '../types';

interface Props {
  token: string;
  role: Role;
}

type SubTab = 'support' | 'accounts' | 'reconciliation' | 'catalog' | 'promotions';

export function SupportAdminView({ token, role }: Props) {
  const isAdmin = role === 'ADMIN';
  const [subTab, setSubTab] = useState<SubTab>(isAdmin ? 'catalog' : 'support');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  // Support: Payment Audit + Wallet Lookup
  const [payRef, setPayRef] = useState('');
  const [payDetail, setPayDetail] = useState<SupportPaymentDetailResponse | null>(null);
  const [lookupCustomerId, setLookupCustomerId] = useState('');
  const [walletLookup, setWalletLookup] = useState<WalletBalanceDto | null>(null);

  // Support: Customer Account Block Controls (FR-21)
  const [blockOperation, setBlockOperation] = useState<'block' | 'unblock'>('block');
  const [blockCustomerId, setBlockCustomerId] = useState('');
  const [blockReason, setBlockReason] = useState('');
  const [blockResult, setBlockResult] = useState<AccountBlockStatusResponse | null>(null);

  // Reconciliation
  const [billers, setBillers] = useState<BillerSummaryResponse[]>([]);
  const [reconBillerId, setReconBillerId] = useState('1');
  const [reconDate, setReconDate] = useState(() => new Date().toISOString().slice(0, 10));
  const [reconFileName, setReconFileName] = useState('settlement.csv');
  const [reconFileType, setReconFileType] = useState('CSV');
  const [reconContent, setReconContent] = useState(
    'tx_ref,biller_tx_ref,meter_ref,amount_piasters,currency,status,paid_at\n',
  );
  const [reconSubmitResult, setReconSubmitResult] = useState<{ status: number; file: SettlementFileResponse } | null>(null);
  const [reports, setReports] = useState<ReconciliationReportResponse[]>([]);
  const [selectedReport, setSelectedReport] = useState<ReconciliationReportResponse | null>(null);
  const [reviewNotes, setReviewNotes] = useState<Record<number, string>>({});

  // Admin Catalog
  const [selectedBillerDetail, setSelectedBillerDetail] = useState<BillerDetailResponse | null>(null);
  const [newBillerCode, setNewBillerCode] = useState('');
  const [newBillerName, setNewBillerName] = useState('');
  const [newBillerCategory, setNewBillerCategory] = useState('ELECTRICITY');
  const [newBillerMode, setNewBillerMode] = useState('SYNC');
  const [newBillerTimeout, setNewBillerTimeout] = useState('10');
  const [editBillerName, setEditBillerName] = useState('');
  const [editBillerCategory, setEditBillerCategory] = useState('');
  const [editBillerMode, setEditBillerMode] = useState('SYNC');
  const [editBillerTimeout, setEditBillerTimeout] = useState('10');

  // Add Service form
  const [svcName, setSvcName] = useState('');
  const [svcMin, setSvcMin] = useState('5.00');
  const [svcMax, setSvcMax] = useState('10000.00');
  const [svcFieldName, setSvcFieldName] = useState('accountNumber');
  const [svcFieldLabel, setSvcFieldLabel] = useState('Account Number');
  const [svcFieldRegex, setSvcFieldRegex] = useState('^[A-Za-z0-9-]{4,20}$');

  // Admin Promotions
  const [promotions, setPromotions] = useState<PromotionResponse[]>([]);
  const [promoBillerId, setPromoBillerId] = useState('1');
  const [promoDesc, setPromoDesc] = useState('Zero-fee promo window');
  const [promoStart, setPromoStart] = useState(() => new Date().toISOString().slice(0, 10));
  const [promoEnd, setPromoEnd] = useState(() => {
    const d = new Date();
    d.setDate(d.getDate() + 14);
    return d.toISOString().slice(0, 10);
  });
  const [promoActive, setPromoActive] = useState(true);

  async function loadBillers() {
    try {
      const res = await api.listBillers(token);
      setBillers(res.billers);
      if (res.billers[0] && !reconBillerId) setReconBillerId(String(res.billers[0].id));
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function loadReports() {
    try {
      setReports(await api.listReconciliationReports(token));
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function loadPromotions() {
    if (!isAdmin) return;
    try {
      setPromotions(await api.listPromotions(token));
    } catch (err) {
      setError(formatError(err));
    }
  }

  useEffect(() => {
    void loadBillers();
    void loadReports();
    if (isAdmin) void loadPromotions();
  }, [token, isAdmin]);

  async function handleLookupPayment(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      setPayDetail(await api.getSupportPayment(token, payRef.trim()));
    } catch (err) {
      setPayDetail(null);
      setError(formatError(err));
    } finally {
      setBusy(false);
    }
  }

  async function handleLookupWallet(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      setWalletLookup(await api.getCustomerWallet(token, Number(lookupCustomerId)));
    } catch (err) {
      setWalletLookup(null);
      setError(formatError(err));
    } finally {
      setBusy(false);
    }
  }

  async function handleAccountBlockAction(e: FormEvent) {
    e.preventDefault();
    const targetId = Number(blockCustomerId);
    const trimmedReason = blockReason.trim();
    if (!Number.isInteger(targetId) || targetId < 1) {
      setError('Enter a valid numeric Customer User ID.');
      return;
    }
    if (!trimmedReason) {
      setError('Enter a mandatory audit reason before applying this action.');
      return;
    }
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      const result = blockOperation === 'block'
        ? await api.blockCustomerAccount(token, targetId, trimmedReason)
        : await api.unblockCustomerAccount(token, targetId, trimmedReason);
      setBlockResult(result);
      setNotice(
        blockOperation === 'block'
          ? `Customer #${result.customerId} (${result.fullName}) is now BLOCKED with full audit logging.`
          : `Customer #${result.customerId} (${result.fullName}) is now ACTIVE (manual and velocity blocks cleared).`,
      );
      setBlockReason('');
    } catch (err) {
      setError(formatError(err));
    } finally {
      setBusy(false);
    }
  }

  async function handleRunRecon(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      const res = await api.runReconciliation(token, {
        billerId: Number(reconBillerId),
        businessDate: reconDate,
        content: reconContent,
        fileName: reconFileName.trim() || undefined,
        fileType: reconFileType.trim() || undefined,
      });
      setReconSubmitResult({ status: res.status, file: res.data });
      setNotice(
        res.status === 202
          ? `Settlement file #${res.data.settlementFileId} queued via Kafka (202 Accepted).`
          : `Settlement file #${res.data.settlementFileId} rejected as FAILED (422): ${res.data.errorMessage ?? 'malformed'}`,
      );
      setTimeout(() => void loadReports(), 1200);
    } catch (err) {
      setError(formatError(err));
    } finally {
      setBusy(false);
    }
  }

  async function handleOpenReport(id: number) {
    setError(null);
    try {
      setSelectedReport(await api.getReconciliationReport(token, id));
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function handleReviewItem(itemId: number) {
    const note = (reviewNotes[itemId] ?? '').trim();
    if (!note) {
      setError('Enter a review note before marking REVIEWED.');
      return;
    }
    setError(null);
    setNotice(null);
    try {
      const updated = await api.reviewReconciliationItem(token, itemId, note);
      setNotice(`Discrepancy item #${updated.id} marked REVIEWED.`);
      if (selectedReport) {
        await handleOpenReport(selectedReport.id);
      }
      await loadReports();
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function inspectBiller(id: number) {
    setError(null);
    try {
      const d = await api.getBiller(token, id);
      setSelectedBillerDetail(d);
      setEditBillerName(d.name);
      setEditBillerCategory(d.category);
      setEditBillerMode(d.integrationType);
      setEditBillerTimeout(String(d.timeoutSeconds));
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function handleCreateBiller(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setNotice(null);
    try {
      const created = await api.createBiller(token, {
        code: newBillerCode.trim().toUpperCase(),
        name: newBillerName.trim(),
        category: newBillerCategory.trim().toUpperCase(),
        integrationType: newBillerMode,
        timeoutSeconds: Number(newBillerTimeout),
        reason: 'Created via PayLink UI',
      });
      setNotice(`Biller ${created.code} (#${created.id}) created.`);
      setNewBillerCode('');
      setNewBillerName('');
      await loadBillers();
      setSelectedBillerDetail(created);
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function handleUpdateBiller(e: FormEvent) {
    e.preventDefault();
    if (!selectedBillerDetail) return;
    setError(null);
    setNotice(null);
    try {
      const updated = await api.updateBiller(token, selectedBillerDetail.id, {
        code: selectedBillerDetail.code,
        name: editBillerName.trim(),
        category: editBillerCategory.trim().toUpperCase(),
        integrationType: editBillerMode,
        timeoutSeconds: Number(editBillerTimeout),
        reason: 'Updated via PayLink UI',
      });
      setSelectedBillerDetail(updated);
      setNotice(`Biller ${updated.code} updated.`);
      await loadBillers();
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function handleDisableBiller(id: number) {
    setError(null);
    setNotice(null);
    try {
      const res = await api.disableBiller(token, id, 'Disabled via PayLink UI');
      setNotice(`Biller ${res.code} disabled.`);
      setSelectedBillerDetail(null);
      await loadBillers();
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function handleAddService(e: FormEvent) {
    e.preventDefault();
    if (!selectedBillerDetail) return;
    setError(null);
    setNotice(null);
    try {
      await api.addService(token, selectedBillerDetail.id, {
        name: svcName.trim(),
        minAmount: Number(svcMin),
        maxAmount: Number(svcMax),
        inputFields: [
          {
            fieldName: svcFieldName.trim(),
            displayName: svcFieldLabel.trim(),
            dataType: 'STRING',
            required: true,
            validationRule: svcFieldRegex.trim() || undefined,
            displayOrder: 1,
          },
        ],
        reason: 'Added via PayLink UI',
      });
      setNotice(`Service "${svcName}" added to ${selectedBillerDetail.code}.`);
      setSvcName('');
      await inspectBiller(selectedBillerDetail.id);
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function handleDisableService(serviceId: number) {
    setError(null);
    setNotice(null);
    try {
      await api.disableService(token, serviceId, 'Disabled via PayLink UI');
      setNotice(`Service #${serviceId} disabled.`);
      if (selectedBillerDetail) await inspectBiller(selectedBillerDetail.id);
    } catch (err) {
      setError(formatError(err));
    }
  }

  async function handleCreatePromotion(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setNotice(null);
    try {
      const created = await api.createPromotion(token, {
        billerId: Number(promoBillerId),
        description: promoDesc.trim() || undefined,
        startDate: promoStart,
        endDate: promoEnd,
        active: promoActive,
        reason: 'Created via PayLink UI',
      });
      setNotice(`Promotion #${created.id} created for biller #${created.billerId}.`);
      await loadPromotions();
    } catch (err) {
      setError(formatError(err));
    }
  }

  return (
    <>
      <div className="tabs">
        {isAdmin && (
          <button className={`tab ${subTab === 'catalog' ? 'active' : ''}`} onClick={() => setSubTab('catalog')}>
            <Building2 size={15} /> Biller Catalog (Admin)
          </button>
        )}
        {isAdmin && (
          <button
            className={`tab ${subTab === 'promotions' ? 'active' : ''}`}
            onClick={() => { setSubTab('promotions'); void loadPromotions(); }}
          >
            <Percent size={15} /> Promotions (Admin)
          </button>
        )}
        <button className={`tab ${subTab === 'support' ? 'active' : ''}`} onClick={() => setSubTab('support')}>
          <Search size={15} /> Payment &amp; Wallet Lookup
        </button>
        <button className={`tab ${subTab === 'accounts' ? 'active' : ''}`} onClick={() => setSubTab('accounts')}>
          <ShieldAlert size={15} /> Account Controls
        </button>
        <button
          className={`tab ${subTab === 'reconciliation' ? 'active' : ''}`}
          onClick={() => { setSubTab('reconciliation'); void loadReports(); }}
        >
          <FileSpreadsheet size={15} /> Reconciliation ({reports.length})
        </button>
      </div>

      {error && <div className="alert error">{error}</div>}
      {notice && <div className="alert success">{notice}</div>}

      {subTab === 'support' && (
        <>
          <div className="grid-2" style={{ marginBottom: 16 }}>
            <div className="card">
              <div className="card-title">
                <span className="row"><Search size={17} /> Support Payment Audit Lookup</span>
                <span className="badge navy">GET /support/payments/{'{ref}'}</span>
              </div>
              <form onSubmit={handleLookupPayment} className="row">
                <input
                  style={{ flex: 1, padding: '9px 11px', borderRadius: 8, border: '1px solid var(--border)' }}
                  className="mono"
                  value={payRef}
                  onChange={(e) => setPayRef(e.target.value)}
                  placeholder="PAY-XXXXXXXXXXXX"
                  required
                />
                <button className="btn btn-primary" disabled={busy}>Search</button>
              </form>
            </div>

            <div className="card">
              <div className="card-title">
                <span className="row"><Wallet size={17} /> Customer Wallet Balance</span>
                <span className="badge plum">SUPPORT only</span>
              </div>
              {isAdmin && (
                <div className="muted" style={{ marginBottom: 8 }}>
                  Note: Backend restricts <code>GET /api/v1/wallets/{'{customerId}'}</code> to <code>CUSTOMER</code> &amp; <code>SUPPORT</code> (returns 403 for <code>ADMIN</code>).
                </div>
              )}
              <form onSubmit={handleLookupWallet} className="row">
                <input
                  type="number"
                  min={1}
                  style={{ flex: 1, padding: '9px 11px', borderRadius: 8, border: '1px solid var(--border)' }}
                  value={lookupCustomerId}
                  onChange={(e) => setLookupCustomerId(e.target.value)}
                  placeholder="Customer User ID (e.g. 4)"
                  required
                />
                <button className="btn btn-accent" disabled={busy}>Inspect</button>
              </form>
              {walletLookup && (
                <div className="alert info" style={{ marginTop: 12, marginBottom: 0 }}>
                  Wallet #{walletLookup.walletId} (User #{walletLookup.userId}) · Available:{' '}
                  <strong>{formatEgp(walletLookup.availableBalance)}</strong> · Held:{' '}
                  <strong>{formatEgp(walletLookup.heldBalance)}</strong>
                </div>
              )}
            </div>
          </div>

          {payDetail && (
            <div className="card">
              <div className="card-title">
                <span className="mono">{payDetail.payment.reference}</span>
                <span className="badge ok">{payDetail.payment.state}</span>
              </div>
              <div className="grid-3" style={{ marginBottom: 14 }}>
                <div><div className="muted">Customer / Biller</div><strong>#{payDetail.payment.customerId} → Biller #{payDetail.payment.billerId}</strong></div>
                <div><div className="muted">Bill + Fee = Total</div><strong>{formatEgp(payDetail.payment.billAmount)} + {formatEgp(payDetail.payment.serviceFee)} = {formatEgp(payDetail.payment.totalAmount)}</strong></div>
                <div><div className="muted">Biller Reference</div><strong className="mono">{payDetail.payment.billerReference ?? '—'}</strong></div>
              </div>

              <h4 style={{ margin: '12px 0 8px', color: 'var(--navy)' }}>State Transitions ({payDetail.transitions.length})</h4>
              <div className="table-wrap" style={{ marginBottom: 14 }}>
                <table>
                  <thead><tr><th>ID</th><th>From → To</th><th>Event</th><th>Reason</th><th>Time</th></tr></thead>
                  <tbody>
                    {payDetail.transitions.map((t) => (
                      <tr key={t.transitionId}>
                        <td className="mono">{t.transitionId}</td>
                        <td className="mono">{t.fromState ?? 'START'} → <strong>{t.toState}</strong></td>
                        <td className="mono">{t.event}</td>
                        <td>{t.reason ?? '—'}</td>
                        <td className="muted">{new Date(t.transitionedAt).toLocaleString()}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>

              <h4 style={{ margin: '12px 0 8px', color: 'var(--navy)' }}>Linked Immutable Ledger Entries ({payDetail.ledgerEntries.length})</h4>
              <div className="table-wrap">
                <table>
                  <thead><tr><th>ID</th><th>Wallet</th><th>Type</th><th>Bucket</th><th>Amount</th><th>Reason</th></tr></thead>
                  <tbody>
                    {payDetail.ledgerEntries.map((l) => (
                      <tr key={l.entryId}>
                        <td className="mono">{l.entryId}</td>
                        <td className="mono">{l.walletId}</td>
                        <td><span className="badge navy">{l.entryType}</span></td>
                        <td><span className="badge plum">{l.balanceType}</span></td>
                        <td className="mono">{formatEgp(l.amount)}</td>
                        <td>{l.reason}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}
        </>
      )}

      {subTab === 'accounts' && (
        <>
          <div className="card" style={{ marginBottom: 16 }}>
            <div className="row" style={{ justifyContent: 'space-between', alignItems: 'flex-start' }}>
              <div>
                <span className="badge plum" style={{ marginBottom: 6 }}>
                  FR-21 · MANUAL BLOCK &amp; UNBLOCK · AUDITED
                </span>
                <h2 style={{ margin: '4px 0 6px', color: 'var(--navy)', fontSize: '1.35rem' }}>
                  Customer Account Block Controls
                </h2>
                <div className="muted">
                  Manually suspend suspicious accounts (persistent until unblocked) or clear both manual
                  and 10-minute velocity blocks with full audit logging.
                </div>
              </div>
              <span className="badge navy">
                PATCH /support/accounts/{'{customerId}'}/{blockOperation}
              </span>
            </div>
          </div>

          <div className="grid-2">
            <div className="card">
              <div className="card-title">
                <span>Account Status Action</span>
                <span className={`badge ${blockOperation === 'block' ? 'err' : 'ok'}`}>
                  {blockOperation === 'block' ? 'BLOCK' : 'UNBLOCK'}
                </span>
              </div>

              <form onSubmit={handleAccountBlockAction}>
                <div className="field">
                  <label>Operation</label>
                  <div className="row" style={{ gap: 8 }}>
                    <button
                      type="button"
                      className={`btn ${blockOperation === 'block' ? 'btn-accent' : 'btn-outline'}`}
                      style={{ flex: 1 }}
                      onClick={() => setBlockOperation('block')}
                    >
                      <Lock size={14} /> Manual Block Account
                    </button>
                    <button
                      type="button"
                      className={`btn ${blockOperation === 'unblock' ? 'btn-primary' : 'btn-outline'}`}
                      style={{ flex: 1 }}
                      onClick={() => setBlockOperation('unblock')}
                    >
                      <Unlock size={14} /> Unblock Account
                    </button>
                  </div>
                </div>

                <div className="field">
                  <label>Target Customer User ID</label>
                  <input
                    type="number"
                    min={1}
                    className="mono"
                    value={blockCustomerId}
                    onChange={(e) => setBlockCustomerId(e.target.value)}
                    placeholder="Customer User ID (e.g. 4)"
                    required
                  />
                </div>

                <div className="field">
                  <label>Mandatory Audit Reason</label>
                  <textarea
                    rows={3}
                    maxLength={500}
                    value={blockReason}
                    onChange={(e) => setBlockReason(e.target.value)}
                    placeholder={
                      blockOperation === 'block'
                        ? 'e.g., Suspicious burst activity escalated by fraud monitoring...'
                        : 'e.g., Customer identity verified and dispute resolved by support...'
                    }
                    required
                  />
                </div>

                <button
                  type="submit"
                  className={`btn ${blockOperation === 'block' ? 'btn-accent' : 'btn-primary'}`}
                  style={{ width: '100%', padding: '11px 15px' }}
                  disabled={busy}
                >
                  {blockOperation === 'block' ? (
                    <><Lock size={15} /> {busy ? 'Applying...' : 'Apply Manual Block'}</>
                  ) : (
                    <><Unlock size={15} /> {busy ? 'Applying...' : 'Unblock Customer Account'}</>
                  )}
                </button>
              </form>
            </div>

            <div className="card">
              <div className="card-title">
                <span>API Response &amp; Policy</span>
                <span className="badge navy">SUPPORT / ADMIN</span>
              </div>

              <div className="alert info" style={{ marginBottom: 14 }}>
                <div style={{ fontWeight: 600, marginBottom: 6 }}>
                  Blocked customers keep read-only access to their wallet balance and history,
                  while all outgoing payments and top-ups are blocked.
                </div>
                <ul style={{ margin: 0, paddingLeft: 18, fontSize: '0.84rem' }}>
                  <li>In-flight holds remain untouched until biller callbacks or reconciliation complete.</li>
                  <li>Unblocking clears both manual blocks and active 10-minute velocity locks.</li>
                  <li>Every block and unblock writes an immutable entry to <code>audit_log</code>.</li>
                </ul>
              </div>

              {blockResult ? (
                <div
                  style={{
                    border: '1px solid var(--border)',
                    borderRadius: 10,
                    padding: 14,
                    background: 'var(--surface-muted)',
                  }}
                >
                  <div className="row" style={{ justifyContent: 'space-between', marginBottom: 10 }}>
                    <strong>
                      Customer #{blockResult.customerId} — {blockResult.fullName}
                    </strong>
                    <span className={`badge ${blockResult.status === 'ACTIVE' ? 'ok' : 'err'}`}>
                      {blockResult.status}
                    </span>
                  </div>
                  <div className="grid-2" style={{ gap: 10, fontSize: '0.84rem' }}>
                    <div>
                      <div className="muted">Phone</div>
                      <strong className="mono">{blockResult.phoneNumber}</strong>
                    </div>
                    <div>
                      <div className="muted">Action Applied</div>
                      <strong className="mono">{blockResult.action}</strong>
                    </div>
                    <div>
                      <div className="muted">Manually Blocked</div>
                      <strong className="mono">{String(blockResult.manuallyBlocked)}</strong>
                    </div>
                    <div>
                      <div className="muted">Blocked Until (Velocity)</div>
                      <strong className="mono">{blockResult.blockedUntil ?? 'None'}</strong>
                    </div>
                    <div>
                      <div className="muted">Performed By</div>
                      <strong className="mono">User #{blockResult.performedByUserId}</strong>
                    </div>
                    <div>
                      <div className="muted">Updated At</div>
                      <strong>{new Date(blockResult.updatedAt).toLocaleString()}</strong>
                    </div>
                  </div>
                  <div style={{ marginTop: 10, fontSize: '0.84rem' }}>
                    <div className="muted">Audit Reason</div>
                    <div>{blockResult.reason}</div>
                  </div>
                </div>
              ) : (
                <div className="muted" style={{ padding: '12px 4px' }}>
                  Submit a block or unblock action to inspect the live audited API response here.
                </div>
              )}
            </div>
          </div>
        </>
      )}

      {subTab === 'reconciliation' && (
        <>
          <div className="grid-2" style={{ marginBottom: 16 }}>
            <div className="card">
              <div className="card-title">
                <span>Submit Settlement File (Kafka)</span>
                <span className="badge rose">POST /reconciliation/run</span>
              </div>
              <form onSubmit={handleRunRecon}>
                <div className="form-grid">
                  <div className="field">
                    <label>Biller</label>
                    <select value={reconBillerId} onChange={(e) => setReconBillerId(e.target.value)}>
                      {billers.map((b) => (
                        <option key={b.id} value={b.id}>{b.code} — {b.name}</option>
                      ))}
                    </select>
                  </div>
                  <div className="field">
                    <label>Business Date</label>
                    <input type="date" value={reconDate} onChange={(e) => setReconDate(e.target.value)} required />
                  </div>
                  <div className="field">
                    <label>File Name</label>
                    <input value={reconFileName} onChange={(e) => setReconFileName(e.target.value)} />
                  </div>
                  <div className="field">
                    <label>File Type</label>
                    <select value={reconFileType} onChange={(e) => setReconFileType(e.target.value)}>
                      <option value="CSV">CSV (ElectroCo)</option>
                      <option value="XML">XML (AquaCo)</option>
                      <option value="JSON">JSON (TopUpNet)</option>
                    </select>
                  </div>
                </div>
                <div className="field">
                  <label>Settlement Content (raw CSV / XML / JSON)</label>
                  <textarea
                    rows={4}
                    className="mono"
                    value={reconContent}
                    onChange={(e) => setReconContent(e.target.value)}
                    required
                  />
                </div>
                <button className="btn btn-accent" disabled={busy}>Run Reconciliation</button>
              </form>
              {reconSubmitResult && (
                <div className={`alert ${reconSubmitResult.status === 202 ? 'info' : 'error'}`} style={{ marginTop: 12, marginBottom: 0 }}>
                  HTTP {reconSubmitResult.status} · File #{reconSubmitResult.file.settlementFileId} · Status: <strong>{reconSubmitResult.file.status}</strong> · Records: {reconSubmitResult.file.recordCount ?? 0}
                </div>
              )}
            </div>

            <div className="card">
              <div className="card-title">
                <span>Reconciliation Reports</span>
                <button className="btn btn-outline btn-sm" onClick={() => void loadReports()}>
                  <RefreshCw size={13} /> Refresh
                </button>
              </div>
              <div className="table-wrap">
                <table>
                  <thead><tr><th>ID</th><th>Date</th><th>Matched</th><th>Mismatch</th><th>Missing</th><th>Action</th></tr></thead>
                  <tbody>
                    {reports.map((r) => (
                      <tr key={r.id}>
                        <td className="mono">{r.id}</td>
                        <td className="mono">{r.businessDate}</td>
                        <td><span className="badge ok">{r.matchedCount}</span></td>
                        <td><span className="badge err">{r.mismatchCount}</span></td>
                        <td><span className="badge warn">{r.missingCount}</span></td>
                        <td>
                          <button className="btn btn-outline btn-sm" onClick={() => void handleOpenReport(r.id)}>
                            Open
                          </button>
                        </td>
                      </tr>
                    ))}
                    {reports.length === 0 && (
                      <tr><td colSpan={6} className="muted">No reconciliation reports yet.</td></tr>
                    )}
                  </tbody>
                </table>
              </div>
            </div>
          </div>

          {selectedReport && (
            <div className="card">
              <div className="card-title">
                <span>Report #{selectedReport.id} — {selectedReport.businessDate}</span>
                <span className="muted">Items: {selectedReport.items.length}</span>
              </div>
              <div className="table-wrap">
                <table>
                  <thead>
                    <tr>
                      <th>Item</th>
                      <th>Payment Ref</th>
                      <th>Discrepancy</th>
                      <th>Internal / Biller</th>
                      <th>Review Status</th>
                      <th>Action</th>
                    </tr>
                  </thead>
                  <tbody>
                    {selectedReport.items.map((item) => (
                      <tr key={item.id}>
                        <td className="mono">#{item.id}</td>
                        <td className="mono">{item.paymentReference ?? '—'}</td>
                        <td><span className="badge rose">{item.discrepancyType}</span></td>
                        <td className="mono">{item.internalStatus ?? '—'} / {item.billerStatus ?? '—'}</td>
                        <td>
                          <span className={`badge ${item.reviewStatus === 'REVIEWED' ? 'ok' : 'warn'}`}>
                            {item.reviewStatus}
                          </span>
                          {item.reviewNote && <div className="muted">{item.reviewNote}</div>}
                        </td>
                        <td>
                          {item.reviewStatus === 'OPEN' ? (
                            <div className="row">
                              <input
                                style={{ padding: '5px 8px', borderRadius: 6, border: '1px solid var(--border)', width: 170 }}
                                placeholder="Review note..."
                                value={reviewNotes[item.id] ?? ''}
                                onChange={(e) => setReviewNotes({ ...reviewNotes, [item.id]: e.target.value })}
                              />
                              <button className="btn btn-primary btn-sm" onClick={() => void handleReviewItem(item.id)}>
                                <CheckCircle2 size={13} /> Mark Reviewed
                              </button>
                            </div>
                          ) : (
                            <span className="muted">By #{item.reviewedBy}</span>
                          )}
                        </td>
                      </tr>
                    ))}
                    {selectedReport.items.length === 0 && (
                      <tr><td colSpan={6} className="muted">All payments matched cleanly — 0 discrepancies.</td></tr>
                    )}
                  </tbody>
                </table>
              </div>
            </div>
          )}
        </>
      )}

      {subTab === 'catalog' && isAdmin && (
        <>
          <div className="grid-2" style={{ marginBottom: 16 }}>
            <div className="card">
              <div className="card-title">
                <span>Active Billers</span>
                <button className="btn btn-outline btn-sm" onClick={() => void loadBillers()}>
                  <RefreshCw size={13} /> Refresh
                </button>
              </div>
              <div className="table-wrap">
                <table>
                  <thead><tr><th>ID</th><th>Code</th><th>Name</th><th>Mode</th><th>Actions</th></tr></thead>
                  <tbody>
                    {billers.map((b) => (
                      <tr key={b.id}>
                        <td className="mono">{b.id}</td>
                        <td className="mono"><strong>{b.code}</strong></td>
                        <td>{b.name}</td>
                        <td><span className="badge plum">{b.integrationType}</span></td>
                        <td className="row">
                          <button className="btn btn-outline btn-sm" onClick={() => void inspectBiller(b.id)}>Manage</button>
                          <button className="btn btn-accent btn-sm" onClick={() => void handleDisableBiller(b.id)}>Disable</button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>

            <div className="card">
              <div className="card-title">
                <span>Create New Biller</span>
                <span className="badge navy">POST /admin/billers</span>
              </div>
              <form onSubmit={handleCreateBiller}>
                <div className="form-grid">
                  <div className="field">
                    <label>Code *</label>
                    <input value={newBillerCode} onChange={(e) => setNewBillerCode(e.target.value)} placeholder="GASCO" required />
                  </div>
                  <div className="field">
                    <label>Name *</label>
                    <input value={newBillerName} onChange={(e) => setNewBillerName(e.target.value)} placeholder="GasCo Egypt" required />
                  </div>
                  <div className="field">
                    <label>Category *</label>
                    <input value={newBillerCategory} onChange={(e) => setNewBillerCategory(e.target.value)} required />
                  </div>
                  <div className="field">
                    <label>Integration Type *</label>
                    <select value={newBillerMode} onChange={(e) => setNewBillerMode(e.target.value)}>
                      <option value="SYNC">SYNC</option>
                      <option value="ASYNC_CALLBACK">ASYNC_CALLBACK</option>
                      <option value="BATCH">BATCH</option>
                    </select>
                  </div>
                  <div className="field">
                    <label>Timeout (1–120s)</label>
                    <input type="number" min={1} max={120} value={newBillerTimeout} onChange={(e) => setNewBillerTimeout(e.target.value)} required />
                  </div>
                </div>
                <button className="btn btn-primary">Create Biller</button>
              </form>
            </div>
          </div>

          {selectedBillerDetail && (
            <div className="grid-2">
              <div className="card">
                <div className="card-title">
                  <span>Edit Biller — {selectedBillerDetail.code}</span>
                  <span className="badge plum">PUT /admin/billers/{selectedBillerDetail.id}</span>
                </div>
                <form onSubmit={handleUpdateBiller}>
                  <div className="form-grid">
                    <div className="field">
                      <label>Name</label>
                      <input value={editBillerName} onChange={(e) => setEditBillerName(e.target.value)} required />
                    </div>
                    <div className="field">
                      <label>Category</label>
                      <input value={editBillerCategory} onChange={(e) => setEditBillerCategory(e.target.value)} required />
                    </div>
                    <div className="field">
                      <label>Integration Type</label>
                      <select value={editBillerMode} onChange={(e) => setEditBillerMode(e.target.value)}>
                        <option value="SYNC">SYNC</option>
                        <option value="ASYNC_CALLBACK">ASYNC_CALLBACK</option>
                        <option value="BATCH">BATCH</option>
                      </select>
                    </div>
                    <div className="field">
                      <label>Timeout (s)</label>
                      <input type="number" min={1} max={120} value={editBillerTimeout} onChange={(e) => setEditBillerTimeout(e.target.value)} required />
                    </div>
                  </div>
                  <button className="btn btn-primary">Save Biller</button>
                </form>

                <h4 style={{ margin: '16px 0 8px', color: 'var(--navy)' }}>Active Services ({selectedBillerDetail.services.length})</h4>
                <div className="table-wrap">
                  <table>
                    <thead><tr><th>ID</th><th>Name</th><th>Range</th><th>Fields</th><th>Action</th></tr></thead>
                    <tbody>
                      {selectedBillerDetail.services.map((s) => (
                        <tr key={s.id}>
                          <td className="mono">{s.id}</td>
                          <td>{s.name}</td>
                          <td className="mono">{s.minAmount}–{s.maxAmount}</td>
                          <td className="mono">{s.inputFields.map((f) => f.fieldName).join(', ')}</td>
                          <td>
                            <button className="btn btn-accent btn-sm" onClick={() => void handleDisableService(s.id)}>
                              Disable
                            </button>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>

              <div className="card">
                <div className="card-title">
                  <span>Add Service to {selectedBillerDetail.code}</span>
                  <span className="badge rose">POST /admin/billers/{selectedBillerDetail.id}/services</span>
                </div>
                <form onSubmit={handleAddService}>
                  <div className="field">
                    <label>Service Name *</label>
                    <input value={svcName} onChange={(e) => setSvcName(e.target.value)} placeholder="Prepaid Meter Recharge" required />
                  </div>
                  <div className="form-grid">
                    <div className="field">
                      <label>Min Amount (EGP)</label>
                      <input type="number" step="0.01" value={svcMin} onChange={(e) => setSvcMin(e.target.value)} required />
                    </div>
                    <div className="field">
                      <label>Max Amount (EGP)</label>
                      <input type="number" step="0.01" value={svcMax} onChange={(e) => setSvcMax(e.target.value)} required />
                    </div>
                    <div className="field">
                      <label>Input Field Key</label>
                      <input value={svcFieldName} onChange={(e) => setSvcFieldName(e.target.value)} required />
                    </div>
                    <div className="field">
                      <label>Input Display Label</label>
                      <input value={svcFieldLabel} onChange={(e) => setSvcFieldLabel(e.target.value)} required />
                    </div>
                  </div>
                  <div className="field">
                    <label>Validation Regex</label>
                    <input className="mono" value={svcFieldRegex} onChange={(e) => setSvcFieldRegex(e.target.value)} />
                  </div>
                  <button className="btn btn-accent">Add Service</button>
                </form>
              </div>
            </div>
          )}
        </>
      )}

      {subTab === 'promotions' && isAdmin && (
        <div className="grid-2">
          <div className="card">
            <div className="card-title">
              <span>Create Zero-Fee Promotion</span>
              <span className="badge rose">POST /admin/promotions</span>
            </div>
            <form onSubmit={handleCreatePromotion}>
              <div className="field">
                <label>Biller</label>
                <select value={promoBillerId} onChange={(e) => setPromoBillerId(e.target.value)}>
                  {billers.map((b) => (
                    <option key={b.id} value={b.id}>{b.code} — {b.name}</option>
                  ))}
                </select>
              </div>
              <div className="field">
                <label>Description</label>
                <input value={promoDesc} onChange={(e) => setPromoDesc(e.target.value)} maxLength={255} />
              </div>
              <div className="form-grid">
                <div className="field">
                  <label>Start Date</label>
                  <input type="date" value={promoStart} onChange={(e) => setPromoStart(e.target.value)} required />
                </div>
                <div className="field">
                  <label>End Date</label>
                  <input type="date" value={promoEnd} onChange={(e) => setPromoEnd(e.target.value)} required />
                </div>
              </div>
              <label className="row muted" style={{ marginBottom: 12, cursor: 'pointer' }}>
                <input type="checkbox" checked={promoActive} onChange={(e) => setPromoActive(e.target.checked)} />
                Active immediately
              </label>
              <button className="btn btn-primary">Create Promotion</button>
            </form>
          </div>

          <div className="card">
            <div className="card-title">
              <span>All Promotions</span>
              <button className="btn btn-outline btn-sm" onClick={() => void loadPromotions()}>
                <RefreshCw size={13} /> Refresh
              </button>
            </div>
            <div className="table-wrap">
              <table>
                <thead><tr><th>ID</th><th>Biller</th><th>Window</th><th>Active</th><th>Description</th></tr></thead>
                <tbody>
                  {promotions.map((p) => (
                    <tr key={p.id}>
                      <td className="mono">{p.id}</td>
                      <td className="mono">#{p.billerId}</td>
                      <td className="mono">{p.startDate} → {p.endDate}</td>
                      <td><span className={`badge ${p.active ? 'ok' : 'err'}`}>{p.active ? 'ACTIVE' : 'OFF'}</span></td>
                      <td>{p.description ?? '—'}</td>
                    </tr>
                  ))}
                  {promotions.length === 0 && (
                    <tr><td colSpan={5} className="muted">No promotions configured yet.</td></tr>
                  )}
                </tbody>
              </table>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
