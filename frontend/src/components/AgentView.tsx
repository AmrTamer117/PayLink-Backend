import { useEffect, useState, type FormEvent } from 'react';
import { Banknote, Building2, RefreshCw } from 'lucide-react';
import { api, formatEgp, formatError } from '../api';
import type { BillerSummaryResponse, TopUpResponse } from '../types';

interface Props {
  token: string;
}

export function AgentView({ token }: Props) {
  const [customerId, setCustomerId] = useState('');
  const [amount, setAmount] = useState('250.00');
  const [reason, setReason] = useState('Cash deposit at PayLink kiosk');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [receipt, setReceipt] = useState<TopUpResponse | null>(null);
  const [billers, setBillers] = useState<BillerSummaryResponse[]>([]);

  async function loadBillers() {
    try {
      const res = await api.listBillers(token);
      setBillers(res.billers);
    } catch {
      // ignore initial error
    }
  }

  useEffect(() => {
    void loadBillers();
  }, [token]);

  async function handleCashDeposit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setReceipt(null);
    setLoading(true);
    try {
      const res = await api.topUpByAgentCash(token, Number(customerId), {
        amount: Number(amount),
        reason: reason.trim() || undefined,
      });
      setReceipt(res);
    } catch (err) {
      setError(formatError(err));
    } finally {
      setLoading(false);
    }
  }

  return (
    <div className="grid-2">
      <div className="card">
        <div className="card-title">
          <span className="row"><Banknote size={18} /> Agent Cash Deposit</span>
          <span className="badge plum">POST /agent/wallets/{'{id}'}/top-up/cash</span>
        </div>
        <p className="muted" style={{ marginTop: 0 }}>
          Credit a customer&apos;s wallet with cash (bounds: 10.00 – 10,000.00 EGP).
        </p>

        {error && <div className="alert error">{error}</div>}
        {receipt && (
          <div className="alert success">
            <strong>Deposit Credited!</strong> Entry #{receipt.entryId} · Wallet #{receipt.walletId} ·{' '}
            +{formatEgp(receipt.amount)} · New Available: <strong>{formatEgp(receipt.availableBalance)}</strong>
          </div>
        )}

        <form onSubmit={handleCashDeposit}>
          <div className="field">
            <label>Customer User ID</label>
            <input
              type="number"
              min={1}
              value={customerId}
              onChange={(e) => setCustomerId(e.target.value)}
              placeholder="e.g. 4"
              required
            />
          </div>
          <div className="field">
            <label>Amount (EGP)</label>
            <input
              type="number"
              step="0.01"
              value={amount}
              onChange={(e) => setAmount(e.target.value)}
              required
            />
          </div>
          <div className="field">
            <label>Reason (optional)</label>
            <input value={reason} onChange={(e) => setReason(e.target.value)} maxLength={255} />
          </div>
          <button className="btn btn-accent" disabled={loading}>
            {loading ? 'Processing...' : 'Deposit Cash'}
          </button>
        </form>
      </div>

      <div className="card">
        <div className="card-title">
          <span className="row"><Building2 size={18} /> Active Biller Catalog</span>
          <button type="button" className="btn btn-outline btn-sm" onClick={() => void loadBillers()}>
            <RefreshCw size={13} /> Refresh
          </button>
        </div>
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>ID</th>
                <th>Code</th>
                <th>Name</th>
                <th>Category</th>
                <th>Mode</th>
              </tr>
            </thead>
            <tbody>
              {billers.map((b) => (
                <tr key={b.id}>
                  <td className="mono">{b.id}</td>
                  <td className="mono"><strong>{b.code}</strong></td>
                  <td>{b.name}</td>
                  <td><span className="badge navy">{b.category}</span></td>
                  <td><span className="badge plum">{b.integrationType}</span></td>
                </tr>
              ))}
              {billers.length === 0 && (
                <tr><td colSpan={5} className="muted">No active billers found.</td></tr>
              )}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
