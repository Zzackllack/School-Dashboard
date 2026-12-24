import { createFileRoute, useNavigate } from "@tanstack/react-router";
import { useEffect, useRef, useState } from "react";
import type { FormEvent } from "react";
import {
  adminLogin,
  adminLogout,
  getAdminAuthStatus,
} from "#/lib/api/displays";

export const Route = createFileRoute("/admin/login")({
  component: AdminLoginPage,
});

function AdminLoginPage() {
  const navigate = useNavigate();
  const [username, setUsername] = useState("");
  const [password, setPasswordValue] = useState("");
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [isLoggingOut, setIsLoggingOut] = useState(false);
  const [hasUnsupportedRole, setHasUnsupportedRole] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const authProbeSuperseded = useRef(false);

  useEffect(() => {
    let cancelled = false;

    async function checkAuth() {
      try {
        const authStatus = await getAdminAuthStatus();
        if (cancelled || authProbeSuperseded.current) return;

        if (authStatus.authenticated && hasAdminRole(authStatus.roles)) {
          await navigate({
            to: getAdminHome(authStatus.roles),
            replace: true,
          });
        } else if (authStatus.authenticated) {
          setHasUnsupportedRole(true);
          setErrorMessage(
            "Dieses Konto hat keinen Zugriff auf die Administration. Melde dich ab, um ein anderes Konto zu verwenden.",
          );
        }
      } catch {
        if (!cancelled && !authProbeSuperseded.current) {
          setErrorMessage("Anmeldestatus konnte nicht geprüft werden.");
        }
      }
    }

    void checkAuth();

    return () => {
      cancelled = true;
    };
  }, [navigate]);

  async function handleLogin(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    authProbeSuperseded.current = true;
    setErrorMessage(null);
    setIsSubmitting(true);

    try {
      const authStatus = await adminLogin(username, password);
      if (!authStatus.authenticated) {
        setErrorMessage("Admin-Anmeldung fehlgeschlagen.");
        return;
      }

      if (!hasAdminRole(authStatus.roles)) {
        setHasUnsupportedRole(true);
        setErrorMessage(
          "Dieses Konto hat keinen Zugriff auf die Administration. Melde dich ab, um ein anderes Konto zu verwenden.",
        );
        return;
      }

      await navigate({ to: getAdminHome(authStatus.roles), replace: true });
    } catch (error) {
      setErrorMessage(
        error instanceof Error
          ? error.message
          : "Admin-Anmeldung fehlgeschlagen.",
      );
    } finally {
      setIsSubmitting(false);
    }
  }

  async function handleLogout() {
    authProbeSuperseded.current = true;
    setErrorMessage(null);
    setIsLoggingOut(true);
    try {
      await adminLogout();
      setHasUnsupportedRole(false);
      setUsername("");
      setPasswordValue("");
    } catch {
      setErrorMessage("Abmeldung fehlgeschlagen. Bitte erneut versuchen.");
    } finally {
      setIsLoggingOut(false);
    }
  }

  return (
    <main className="flex min-h-screen items-center justify-center bg-slate-100 p-6 text-slate-900">
      <section className="w-full max-w-xl rounded-2xl bg-white p-8 shadow-xl">
        <h1 className="text-3xl font-bold">Admin Login</h1>
        <p className="mt-3 text-slate-600">
          Zugriff nur mit Admin-Benutzername und Passwort.
        </p>

        <form className="mt-8 space-y-5" onSubmit={handleLogin}>
          <label className="block">
            <span className="text-sm font-semibold text-slate-700">
              Benutzername
            </span>
            <input
              className="mt-2 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm focus:border-slate-500 focus:outline-none"
              value={username}
              onChange={(event) => setUsername(event.target.value)}
              placeholder="Benutzername"
              required
              autoComplete="username"
              disabled={hasUnsupportedRole}
            />
          </label>

          <label className="block">
            <span className="text-sm font-semibold text-slate-700">
              Passwort
            </span>
            <input
              className="mt-2 w-full rounded-lg border border-slate-300 px-3 py-2 focus:border-slate-500 focus:outline-none"
              value={password}
              onChange={(event) => setPasswordValue(event.target.value)}
              placeholder="Passwort"
              type="password"
              required
              autoComplete="current-password"
              disabled={hasUnsupportedRole}
            />
          </label>

          {errorMessage ? (
            <p
              role="alert"
              className="rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-sm text-rose-700"
            >
              {errorMessage}
            </p>
          ) : null}

          {hasUnsupportedRole ? (
            <button
              type="button"
              onClick={() => void handleLogout()}
              disabled={isLoggingOut}
              className="rounded-lg border border-slate-300 px-4 py-2 text-sm font-semibold text-slate-700 disabled:cursor-not-allowed disabled:opacity-60"
            >
              {isLoggingOut
                ? "Melde ab…"
                : "Abmelden und anderes Konto verwenden"}
            </button>
          ) : null}

          <button
            type="submit"
            disabled={isSubmitting || hasUnsupportedRole}
            className="inline-flex items-center rounded-lg bg-slate-900 px-4 py-2 text-sm font-semibold text-white transition hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60"
          >
            {isSubmitting ? "Prüfe Zugang..." : "Anmelden"}
          </button>
        </form>
      </section>
    </main>
  );
}

function getAdminHome(
  roles: string[],
): "/admin/displays" | "/admin/integrations" {
  return roles.includes("ROLE_ADMIN")
    ? "/admin/displays"
    : "/admin/integrations";
}

function hasAdminRole(roles: string[]) {
  return (
    roles.includes("ROLE_ADMIN") || roles.includes("ROLE_INTEGRATIONS_ADMIN")
  );
}
