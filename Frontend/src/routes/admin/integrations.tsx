import { createFileRoute, Link, redirect } from "@tanstack/react-router";
import { useEffect, useState } from "react";
import type { FormEvent } from "react";
import { adminLogout, getAdminAuthStatus } from "#/lib/api/displays";
import { AdminCredentialSettings } from "#/components/admin/AdminCredentialSettings";
import {
  getAdminIntegrations,
  refreshIntegration,
  restoreIntegration,
  updateCalendarIntegration,
  updateDsbIntegration,
  type AdminIntegrationsResponse,
  type IntegrationHealth,
} from "#/lib/api/integrations";

export const Route = createFileRoute("/admin/integrations")({
  beforeLoad: async () => {
    if (typeof window === "undefined") {
      return { isFullAdmin: false, adminUsername: "" };
    }
    const auth = await getAdminAuthStatus();
    if (!auth.authenticated) throw redirect({ to: "/admin/login" });
    if (
      !auth.roles.includes("ROLE_ADMIN") &&
      !auth.roles.includes("ROLE_INTEGRATIONS_ADMIN")
    ) {
      throw redirect({ to: "/admin/login" });
    }
    return {
      isFullAdmin: auth.roles.includes("ROLE_ADMIN"),
      adminUsername: auth.username ?? "",
    };
  },
  component: AdminIntegrationsPage,
});

export function AdminIntegrationsPage() {
  const { isFullAdmin, adminUsername: initialAdminUsername } =
    Route.useRouteContext();
  const [adminUsername, setAdminUsername] = useState(initialAdminUsername);
  const [settings, setSettings] = useState<AdminIntegrationsResponse | null>(
    null,
  );
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [actionMessage, setActionMessage] = useState<string | null>(null);
  const [logoutError, setLogoutError] = useState<string | null>(null);
  const [isLoggingOut, setIsLoggingOut] = useState(false);
  const [dsbUsername, setDsbUsername] = useState("");
  const [dsbPassword, setDsbPassword] = useState("");
  const [calendarUrl, setCalendarUrl] = useState("");

  async function loadSettings() {
    setLoading(true);
    try {
      setSettings(await getAdminIntegrations());
      setLoadError(null);
    } catch {
      setLoadError("Integrationsstatus konnte nicht geladen werden.");
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    let cancelled = false;
    getAdminIntegrations()
      .then((response) => {
        if (!cancelled) {
          setSettings(response);
          setLoadError(null);
        }
      })
      .catch(() => {
        if (!cancelled) {
          setLoadError("Integrationsstatus konnte nicht geladen werden.");
        }
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, []);

  async function runAction(
    key: string,
    action: () => Promise<AdminIntegrationsResponse>,
    successMessage: string,
  ): Promise<boolean> {
    setBusy(key);
    setActionMessage(null);
    try {
      setSettings(await action());
      setActionMessage(successMessage);
      setLoadError(null);
      return true;
    } catch (error) {
      setActionMessage(
        error instanceof Error
          ? error.message
          : "Die Änderung konnte nicht gespeichert werden.",
      );
      await loadSettings();
      return false;
    } finally {
      setBusy(null);
    }
  }

  async function submitDsb(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!settings) return;
    const username = dsbUsername;
    const password = dsbPassword;
    const saved = await runAction(
      "dsb-save",
      () =>
        updateDsbIntegration({
          revision: settings.dsb.revision,
          username,
          password,
        }),
      "DSB-Zugangsdaten wurden gespeichert.",
    );
    if (saved) {
      setDsbUsername("");
      setDsbPassword("");
    }
  }

  async function submitCalendar(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!settings) return;
    const url = calendarUrl.trim();
    const saved = await runAction(
      "calendar-save",
      () =>
        updateCalendarIntegration({
          revision: settings.calendar.revision,
          url,
        }),
      "Kalender-Adresse wurde gespeichert.",
    );
    if (saved) {
      setCalendarUrl("");
    }
  }

  async function restore(integration: "dsb" | "calendar") {
    if (!settings) return;
    await runAction(
      `${integration}-restore`,
      () => restoreIntegration(integration, settings[integration].revision),
      `${integration === "dsb" ? "DSB" : "Kalender"}: Umgebungswerte wurden wieder aktiviert.`,
    );
  }

  async function refresh(integration: "dsb" | "calendar") {
    await runAction(
      `${integration}-refresh`,
      () => refreshIntegration(integration),
      `${integration === "dsb" ? "DSB" : "Kalender"}: Aktualisierung abgeschlossen.`,
    );
  }

  async function handleLogout() {
    setLogoutError(null);
    setIsLoggingOut(true);
    try {
      await adminLogout();
      window.location.href = "/admin/login";
    } catch {
      setLogoutError("Abmeldung fehlgeschlagen. Bitte erneut versuchen.");
    } finally {
      setIsLoggingOut(false);
    }
  }

  const writesDisabled = !settings?.writesEnabled;

  return (
    <main className="min-h-screen bg-slate-100 p-6 text-slate-900">
      <section className="mx-auto max-w-4xl space-y-6">
        <header className="rounded-2xl bg-white p-6 shadow-lg">
          <div className="flex flex-wrap items-start justify-between gap-4">
            <div>
              <p className="font-mono text-xs font-bold uppercase tracking-[0.18em] text-slate-500">
                Administration
              </p>
              <h1 className="mt-1 text-3xl font-bold">Integrationen</h1>
              <p className="mt-2 max-w-2xl text-sm text-slate-600">
                Verwalte den Abruf des Vertretungsplans und des Schulkalenders.
                Zugangsdaten werden beim Speichern nicht erneut angezeigt.
              </p>
            </div>
            <nav aria-label="Admin Navigation" className="flex flex-wrap gap-2">
              {isFullAdmin ? (
                <Link
                  className="rounded-md border border-slate-300 px-3 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50"
                  to="/admin/displays"
                >
                  Displays
                </Link>
              ) : null}
              <button
                className="rounded-md border border-slate-300 px-3 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50"
                type="button"
                onClick={() => void loadSettings()}
                disabled={loading || busy !== null}
              >
                Neu laden
              </button>
              <button
                className="rounded-md border border-slate-300 px-3 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50"
                type="button"
                onClick={() => void handleLogout()}
                disabled={isLoggingOut}
              >
                {isLoggingOut ? "Melde ab…" : "Abmelden"}
              </button>
            </nav>
          </div>
        </header>

        {logoutError ? (
          <p
            role="alert"
            className="rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-800"
          >
            {logoutError}
          </p>
        ) : null}

        {settings && writesDisabled && !loading ? (
          <p className="rounded-xl border border-amber-300 bg-amber-50 px-4 py-3 text-sm text-amber-950">
            Dem Server fehlt der Verschlüsselungsschlüssel für neue Zugangsdaten
            und Kalender-Adressen. Die aktuelle Quelle lässt sich weiterhin
            prüfen oder auf die Server-Umgebung zurücksetzen.
          </p>
        ) : null}
        {loadError ? (
          <p
            role="alert"
            className="rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-800"
          >
            {loadError}
          </p>
        ) : null}
        {actionMessage ? (
          <p
            role="status"
            className="rounded-xl border border-slate-200 bg-white px-4 py-3 text-sm text-slate-700 shadow-sm"
          >
            {actionMessage}
          </p>
        ) : null}
        <AdminCredentialSettings
          currentUsername={adminUsername}
          onUsernameChange={setAdminUsername}
        />
        {loading ? (
          <p className="rounded-xl bg-white p-6 text-sm text-slate-600 shadow-lg">
            Lade Integrationsstatus…
          </p>
        ) : settings ? (
          <>
            <IntegrationCard
              title="DSBmobile · Vertretungsplan"
              description="Anmeldung und Abruf der aktuellen Vertretungspläne."
              status={settings.dsb}
              saving={busy === "dsb-save"}
              refreshing={busy === "dsb-refresh"}
              restoring={busy === "dsb-restore"}
              disabled={busy !== null}
              onRefresh={() => void refresh("dsb")}
              onRestore={() => void restore("dsb")}
            >
              <form className="grid gap-4 sm:grid-cols-2" onSubmit={submitDsb}>
                <label className="text-sm font-semibold text-slate-700">
                  Neuer Benutzername
                  <input
                    className="mt-2 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 font-normal"
                    autoComplete="off"
                    value={dsbUsername}
                    onChange={(event) => setDsbUsername(event.target.value)}
                    required
                  />
                </label>
                <label className="text-sm font-semibold text-slate-700">
                  Neues Passwort
                  <input
                    className="mt-2 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 font-normal"
                    type="password"
                    autoComplete="new-password"
                    value={dsbPassword}
                    onChange={(event) => setDsbPassword(event.target.value)}
                    required
                  />
                </label>
                <div className="sm:col-span-2">
                  <button
                    className="rounded-lg bg-slate-900 px-4 py-2 text-sm font-semibold text-white hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-50"
                    type="submit"
                    disabled={
                      writesDisabled ||
                      busy !== null ||
                      !dsbUsername ||
                      !dsbPassword
                    }
                  >
                    {busy === "dsb-save"
                      ? "Wird geprüft und gespeichert…"
                      : "Zugangsdaten speichern"}
                  </button>
                </div>
              </form>
            </IntegrationCard>

            <IntegrationCard
              title="Schulkalender"
              description="iCalendar-Adresse für Termine im Dashboard."
              status={settings.calendar}
              saving={busy === "calendar-save"}
              refreshing={busy === "calendar-refresh"}
              restoring={busy === "calendar-restore"}
              disabled={busy !== null}
              onRefresh={() => void refresh("calendar")}
              onRestore={() => void restore("calendar")}
            >
              <form className="space-y-4" onSubmit={submitCalendar}>
                <label className="block text-sm font-semibold text-slate-700">
                  Neue Kalender-Adresse
                  <input
                    className="mt-2 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 font-normal"
                    type="url"
                    autoComplete="url"
                    placeholder="https://…"
                    value={calendarUrl}
                    onChange={(event) => setCalendarUrl(event.target.value)}
                    required
                  />
                </label>
                <button
                  className="rounded-lg bg-slate-900 px-4 py-2 text-sm font-semibold text-white hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-50"
                  type="submit"
                  disabled={
                    writesDisabled || busy !== null || !calendarUrl.trim()
                  }
                >
                  {busy === "calendar-save"
                    ? "Wird geprüft und gespeichert…"
                    : "Adresse speichern"}
                </button>
              </form>
            </IntegrationCard>
          </>
        ) : null}
      </section>
    </main>
  );
}

function IntegrationCard({
  title,
  description,
  status,
  disabled,
  saving,
  refreshing,
  restoring,
  onRefresh,
  onRestore,
  children,
}: {
  title: string;
  description: string;
  status: IntegrationHealth;
  disabled: boolean;
  saving: boolean;
  refreshing: boolean;
  restoring: boolean;
  onRefresh: () => void;
  onRestore: () => void;
  children: React.ReactNode;
}) {
  return (
    <section className="overflow-hidden rounded-2xl bg-white shadow-lg">
      <div className="border-b border-slate-200 px-6 py-5">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h2 className="text-xl font-semibold">{title}</h2>
            <p className="mt-1 text-sm text-slate-600">{description}</p>
          </div>
          <span
            className={`rounded-full px-3 py-1 text-xs font-bold ${statusTone(status.status)}`}
          >
            {statusLabel(status.status)}
          </span>
        </div>
        <dl className="mt-4 grid gap-3 text-sm sm:grid-cols-3">
          <div>
            <dt className="text-slate-500">Aktive Quelle</dt>
            <dd className="mt-0.5 font-semibold">
              {sourceLabel(status.source)}
            </dd>
          </div>
          <div>
            <dt className="text-slate-500">Letzter erfolgreicher Abruf</dt>
            <dd className="mt-0.5 font-semibold">
              {formatDate(status.lastSuccessAt)}
            </dd>
          </div>
          <div>
            <dt className="text-slate-500">Letzter Versuch</dt>
            <dd className="mt-0.5 font-semibold">
              {formatDate(status.lastAttemptAt)}
            </dd>
          </div>
        </dl>
        {status.issue ? (
          <p className="mt-3 rounded-lg bg-amber-50 px-3 py-2 text-sm text-amber-900">
            {integrationIssueLabel(status.issue)}
          </p>
        ) : null}
      </div>
      <div className="space-y-5 px-6 py-5">
        {children}
        <div className="flex flex-wrap gap-2 border-t border-slate-100 pt-4">
          <button
            className="rounded-lg border border-slate-300 px-3 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50"
            type="button"
            onClick={onRefresh}
            disabled={disabled}
          >
            {refreshing ? "Wird geprüft…" : "Jetzt aktualisieren"}
          </button>
          <button
            className="rounded-lg border border-slate-300 px-3 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50"
            type="button"
            onClick={onRestore}
            disabled={disabled || status.source !== "MANAGED"}
            title="Aktiviert die auf dem Server hinterlegten Umgebungswerte."
          >
            {restoring
              ? "Wird wiederhergestellt…"
              : "Umgebungswerte wieder aktivieren"}
          </button>
          {saving ? (
            <span className="self-center text-sm text-slate-500">
              Änderungen werden geprüft…
            </span>
          ) : null}
        </div>
      </div>
    </section>
  );
}

function statusLabel(status: IntegrationHealth["status"]) {
  return status === "HEALTHY"
    ? "Verbunden"
    : status === "FAILED"
      ? "Fehler"
      : "Ungeprüft";
}

function statusTone(status: IntegrationHealth["status"]) {
  return status === "HEALTHY"
    ? "bg-emerald-100 text-emerald-800"
    : status === "FAILED"
      ? "bg-rose-100 text-rose-800"
      : "bg-slate-100 text-slate-700";
}

function sourceLabel(source: IntegrationHealth["source"]) {
  return source === "ENVIRONMENT"
    ? "Server-Umgebung"
    : source === "MANAGED"
      ? "Verwaltete Einstellungen"
      : "Nicht konfiguriert";
}

function integrationIssueLabel(issue: string) {
  const labels: Record<string, string> = {
    SOURCE_UNAVAILABLE: "Quelle derzeit nicht erreichbar.",
    DSB_AUTH_REJECTED: "Anmeldung an DSBmobile abgelehnt.",
    INVALID_SOURCE_DATA: "Quelle hat ungültige Daten geliefert.",
    SETTINGS_UNAVAILABLE: "Einstellungen derzeit nicht verfügbar.",
    CALENDAR_URL_NOT_ALLOWED: "Kalender-Adresse ist nicht erlaubt.",
    SOURCE_NOT_CONFIGURED: "Keine Quelle konfiguriert.",
    REFRESH_BUSY: "Aktualisierung läuft bereits.",
  };
  return labels[issue] ?? "Letzter Abruf fehlgeschlagen.";
}

function formatDate(value: string | null) {
  if (!value) return "Noch nicht verfügbar";
  const date = new Date(value);
  return Number.isNaN(date.getTime())
    ? "Noch nicht verfügbar"
    : date.toLocaleString("de-DE", { dateStyle: "medium", timeStyle: "short" });
}
