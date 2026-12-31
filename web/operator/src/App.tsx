import { useEffect, useState } from "react";
import { beginOperatorLogin, endOperatorLogin, finishOperatorLogin, isOperatorCallback, type OperatorSession } from "./operatorOidc";

function App() {
  const [session, setSession] = useState<OperatorSession | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [callback, setCallback] = useState(isOperatorCallback);

  useEffect(() => {
    if (!session) return;
    const delay = Math.max(0, session.expires_at * 1000 - Date.now());
    const timer = window.setTimeout(() => {
      setSession(null);
      setError("La sesión del operador venció. Inicia sesión nuevamente.");
    }, Math.min(delay, 2_147_483_647));
    return () => window.clearTimeout(timer);
  }, [session]);

  useEffect(() => {
    if (!callback) return;
    let active = true;
    setBusy(true);
    finishOperatorLogin().then((verified) => {
      if (active) setSession(verified);
    }).catch((reason: unknown) => {
      if (active) setError(reason instanceof Error ? reason.message : "No fue posible validar la sesión del operador.");
    }).finally(() => {
      if (!active) return;
      window.history.replaceState({}, document.title, "/");
      setCallback(false);
      setBusy(false);
    });
    return () => { active = false; };
  }, [callback]);

  async function login() {
    setError(null);
    setBusy(true);
    try { await beginOperatorLogin(); }
    catch (reason) {
      setBusy(false);
      setError(reason instanceof Error ? reason.message : "No fue posible iniciar sesión.");
    }
  }

  async function logout() {
    await endOperatorLogin();
    setSession(null);
    setError(null);
  }

  return <main>
    <header className="hero"><div><p className="eyebrow">CholoPay Network · CholoNet</p><h1>Panel del operador</h1><p className="status">Acceso de solo lectura mediante identidad verificada</p></div>
      {session && <div className="identity" aria-label="Sesión de operador"><span className="role-badge">Operador autenticado</span><span>{session.subject}</span><button type="button" onClick={logout}>Cerrar sesión</button></div>}
    </header>
    {!session ? <section className="notice" aria-labelledby="login-heading"><h2 id="login-heading">Iniciar sesión</h2><p>Autentícate con el proveedor de identidad para comprobar el acceso de operador.</p>{error && <p role="alert">{error}</p>}<button type="button" onClick={login} disabled={busy}>{busy ? "Validando sesión…" : "Iniciar sesión"}</button></section> : <section className="notice" aria-labelledby="unavailable-heading"><h2 id="unavailable-heading">Datos de transferencias no disponibles</h2><p>La sesión y el rol de operador se validaron correctamente. La red no expone una vista de transferencias autorizada para esta interfaz; no se muestran datos de ejemplo.</p></section>}
  </main>;
}
export default App;
