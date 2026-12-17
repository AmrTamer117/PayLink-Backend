import { useState, type FormEvent } from 'react';
import { LogIn, UserPlus, Wallet } from 'lucide-react';
import { api, formatError } from '../api';
import type { AuthResponse, PreferredLanguage } from '../types';

interface Props {
  onAuthenticated: (auth: AuthResponse) => void;
}

const DEMO_ACCOUNTS = [
  { label: 'Admin', phone: '01000000001', pass: 'Admin@PayLink2026!' },
  { label: 'Support', phone: '01000000002', pass: 'Support@PayLink2026!' },
  { label: 'Agent', phone: '01000000003', pass: 'Agent@PayLink2026!' },
];

export function AuthView({ onAuthenticated }: Props) {
  const [mode, setMode] = useState<'login' | 'register'>('login');
  const [phoneNumber, setPhoneNumber] = useState('');
  const [password, setPassword] = useState('');
  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('');
  const [preferredLanguage, setPreferredLanguage] = useState<PreferredLanguage>('EN');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setLoading(true);
    try {
      const auth =
        mode === 'login'
          ? await api.login(phoneNumber.trim(), password)
          : await api.register({
              fullName: fullName.trim(),
              phoneNumber: phoneNumber.trim(),
              email: email.trim(),
              password,
              preferredLanguage,
            });
      onAuthenticated(auth);
    } catch (err) {
      setError(formatError(err));
    } finally {
      setLoading(false);
    }
  }

  return (
    <div className="auth-shell">
      <div className="card card-hero" style={{ marginBottom: 16 }}>
        <div className="row" style={{ marginBottom: 6 }}>
          <Wallet size={22} />
          <strong style={{ fontSize: '1.25rem' }}>PayLink Console</strong>
        </div>
        <div className="muted">
          Sign in as a Customer, Agent, Support, or Admin — or register a new Customer wallet to test every API flow.
        </div>
      </div>

      <div className="card">
        <div className="tabs" style={{ marginBottom: 16 }}>
          <button
            type="button"
            className={`tab ${mode === 'login' ? 'active' : ''}`}
            onClick={() => { setMode('login'); setError(null); }}
          >
            <LogIn size={15} /> Login
          </button>
          <button
            type="button"
            className={`tab ${mode === 'register' ? 'active' : ''}`}
            onClick={() => { setMode('register'); setError(null); }}
          >
            <UserPlus size={15} /> Register Customer
          </button>
        </div>

        {mode === 'login' && (
          <div style={{ marginBottom: 14 }}>
            <div className="muted" style={{ marginBottom: 6 }}>Quick-fill seeded demo accounts:</div>
            <div className="row">
              {DEMO_ACCOUNTS.map((acc) => (
                <button
                  key={acc.label}
                  type="button"
                  className="chip"
                  onClick={() => {
                    setPhoneNumber(acc.phone);
                    setPassword(acc.pass);
                    setError(null);
                  }}
                >
                  {acc.label} ({acc.phone})
                </button>
              ))}
            </div>
          </div>
        )}

        {error && <div className="alert error">{error}</div>}

        <form onSubmit={handleSubmit}>
          {mode === 'register' && (
            <>
              <div className="field">
                <label>Full Name (letters &amp; spaces only)</label>
                <input
                  value={fullName}
                  onChange={(e) => setFullName(e.target.value)}
                  placeholder="Ahmed Hassan"
                  required
                />
              </div>
              <div className="field">
                <label>Email</label>
                <input
                  type="email"
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  placeholder="ahmed@paylink.eg"
                  required
                />
              </div>
            </>
          )}

          <div className="field">
            <label>Egyptian Phone Number (010/011/012/015 + 8 digits)</label>
            <input
              value={phoneNumber}
              onChange={(e) => setPhoneNumber(e.target.value)}
              placeholder="01012345678"
              required
            />
          </div>

          <div className="field">
            <label>Password {mode === 'register' ? '(8+ chars, upper, lower, digit)' : ''}</label>
            <input
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              placeholder="Pass1234!"
              required
            />
          </div>

          {mode === 'register' && (
            <div className="field">
              <label>Preferred Notification Language</label>
              <select
                value={preferredLanguage}
                onChange={(e) => setPreferredLanguage(e.target.value as PreferredLanguage)}
              >
                <option value="EN">English (EN)</option>
                <option value="AR">Arabic (AR)</option>
              </select>
            </div>
          )}

          <button className="btn btn-accent" style={{ width: '100%', marginTop: 6 }} disabled={loading}>
            {loading ? 'Submitting...' : mode === 'login' ? 'Sign In' : 'Create Customer Account'}
          </button>
        </form>
      </div>
    </div>
  );
}
