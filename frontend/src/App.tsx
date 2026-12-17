import { useEffect, useState } from 'react';
import { ExternalLink, LogOut, ShieldCheck, User, Wallet } from 'lucide-react';
import { api, formatEgp } from './api';
import { AgentView } from './components/AgentView';
import { AuthView } from './components/AuthView';
import { CustomerView } from './components/CustomerView';
import { SupportAdminView } from './components/SupportAdminView';
import type { AccountProfileResponse, AuthResponse } from './types';

const STORAGE_KEY = 'paylink_auth_session';

export function App() {
  const [auth, setAuth] = useState<AuthResponse | null>(() => {
    try {
      const saved = sessionStorage.getItem(STORAGE_KEY);
      return saved ? (JSON.parse(saved) as AuthResponse) : null;
    } catch {
      return null;
    }
  });
  const [profile, setProfile] = useState<AccountProfileResponse | null>(null);
  const [backendUp, setBackendUp] = useState<boolean | null>(null);

  useEffect(() => {
    api.health()
      .then((h) => setBackendUp(h.status === 'UP'))
      .catch(() => setBackendUp(false));
  }, []);

  useEffect(() => {
    if (!auth) {
      setProfile(null);
      return;
    }
    api.getMe(auth.accessToken)
      .then(setProfile)
      .catch(() => {
        // Expired JWT — clear session
        sessionStorage.removeItem(STORAGE_KEY);
        setAuth(null);
        setProfile(null);
      });
  }, [auth]);

  function handleAuthenticated(session: AuthResponse) {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify(session));
    setAuth(session);
  }

  function handleLogout() {
    sessionStorage.removeItem(STORAGE_KEY);
    setAuth(null);
    setProfile(null);
  }

  return (
    <>
      <header className="topbar">
        <div className="brand">
          <Wallet size={22} />
          <span>PayLink</span>
          <span className="brand-badge">Test Console</span>
        </div>

        <div className="topbar-right">
          <span className="pill-light">
            <span className={`dot ${backendUp ? 'up' : 'down'}`} />
            API {backendUp === null ? '...' : backendUp ? 'UP' : 'DOWN'}
          </span>

          <a
            href="/swagger-ui/index.html"
            target="_blank"
            rel="noreferrer"
            className="pill-light"
            style={{ textDecoration: 'none' }}
          >
            Swagger <ExternalLink size={12} />
          </a>

          {auth && (
            <>
              <span className="pill-light">
                <User size={13} />
                {profile?.fullName ?? auth.fullName} · <strong>{auth.role}</strong>
                {profile?.verificationLevel ? ` (${profile.verificationLevel})` : ''}
              </span>
              <button className="btn btn-ghost-light btn-sm" onClick={handleLogout}>
                <LogOut size={13} /> Sign Out
              </button>
            </>
          )}
        </div>
      </header>

      <main className="container">
        {!auth ? (
          <AuthView onAuthenticated={handleAuthenticated} />
        ) : (
          <>
            {profile && (
              <div className="card" style={{ marginBottom: 18, padding: '12px 16px' }}>
                <div className="row" style={{ justifyContent: 'space-between' }}>
                  <div className="row">
                    <ShieldCheck size={17} color="var(--berry)" />
                    <strong>{profile.fullName}</strong>
                    <span className="muted mono">User #{profile.userId}</span>
                    <span className="muted mono">{profile.phoneNumber}</span>
                    <span className="badge plum">{profile.role}</span>
                    <span className={`badge ${profile.status === 'ACTIVE' ? 'ok' : 'err'}`}>{profile.status}</span>
                  </div>
                  <div className="row muted">
                    {profile.walletId && <span>Wallet #{profile.walletId}</span>}
                    {profile.dailyLimit !== null && (
                      <span>Daily Limit: <strong>{formatEgp(profile.dailyLimit)}</strong></span>
                    )}
                    <span>Lang: <strong>{profile.preferredLanguage}</strong></span>
                  </div>
                </div>
              </div>
            )}

            {auth.role === 'CUSTOMER' && <CustomerView token={auth.accessToken} />}
            {auth.role === 'AGENT' && <AgentView token={auth.accessToken} />}
            {(auth.role === 'SUPPORT' || auth.role === 'ADMIN') && (
              <SupportAdminView token={auth.accessToken} role={auth.role} />
            )}
          </>
        )}
      </main>
    </>
  );
}

export default App;
