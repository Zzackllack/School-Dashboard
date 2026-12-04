import { getAdminCsrfHeaders } from "./displays";
import { fetchJson } from "./http";

export type IntegrationSource = "ENVIRONMENT" | "MANAGED" | "UNCONFIGURED";
export type IntegrationStatus = "UNKNOWN" | "HEALTHY" | "FAILED";

export interface IntegrationHealth {
  source: IntegrationSource;
  revision: number;
  lastSuccessAt: string | null;
  lastAttemptAt: string | null;
  status: IntegrationStatus;
  issue: string | null;
}

export interface AdminIntegrationsResponse {
  dsb: IntegrationHealth;
  calendar: IntegrationHealth;
  writesEnabled: boolean;
}

export interface IntegrationStatusResponse {
  lastSuccessAt: string | null;
  lastAttemptAt: string | null;
  status: IntegrationStatus;
  issue: string | null;
}

const ERROR_MESSAGES: Record<string, string> = {
  UNAUTHENTICATED: "Die Sitzung ist abgelaufen. Bitte erneut anmelden.",
  FORBIDDEN: "Dieses Konto darf keine Integrationen verwalten.",
  INVALID_REQUEST: "Die Eingaben sind ungültig. Bitte prüfe die Angaben.",
  SETTINGS_DISABLED: "Einstellungen können derzeit nicht geändert werden.",
  REVISION_CONFLICT:
    "Die Einstellungen wurden zwischenzeitlich geändert. Bitte neu laden.",
  REFRESH_BUSY:
    "Eine Aktualisierung läuft bereits. Bitte später erneut versuchen.",
  SOURCE_NOT_CONFIGURED: "Für diese Integration ist keine Quelle konfiguriert.",
  SOURCE_UNAVAILABLE: "Die Quelle ist derzeit nicht erreichbar.",
  DSB_AUTH_REJECTED: "Die DSB-Anmeldung wurde abgelehnt. Zugangsdaten prüfen.",
  INVALID_SOURCE_DATA: "Die Quelle hat ungültige Daten geliefert.",
  CALENDAR_URL_NOT_ALLOWED: "Diese Kalender-Adresse ist nicht zugelassen.",
  SETTINGS_UNAVAILABLE: "Die Integrationseinstellungen sind nicht verfügbar.",
};

function safeIntegrationError(error: unknown): Error {
  if (error instanceof Error) {
    if (/^API error: 504(?: |$)/.test(error.message)) {
      return new Error(
        "Die Anfrage hat zu lange gedauert. Prüfe den geladenen Status vor einem erneuten Versuch.",
      );
    }
    const body = error.message.split(" - ").at(-1);
    if (body) {
      try {
        const parsed: unknown = JSON.parse(body);
        if (
          parsed &&
          typeof parsed === "object" &&
          "code" in parsed &&
          typeof parsed.code === "string" &&
          ERROR_MESSAGES[parsed.code]
        ) {
          return new Error(ERROR_MESSAGES[parsed.code]);
        }
      } catch {
        // Never expose arbitrary backend text on this credentials screen.
      }
    }
  }
  return new Error("Die Änderung konnte nicht gespeichert werden.");
}

async function writeIntegration(
  path: string,
  method: "PUT" | "POST",
  payload?: Record<string, string | number>,
): Promise<AdminIntegrationsResponse> {
  try {
    const headers = await getAdminCsrfHeaders(
      payload ? { "Content-Type": "application/json" } : undefined,
    );
    const response = await fetchJson<AdminIntegrationsResponse>(path, {
      method,
      headers,
      ...(payload ? { body: JSON.stringify(payload) } : {}),
      cache: "no-store",
    });
    if (!response) {
      throw new Error("Empty response");
    }
    return response;
  } catch (error) {
    throw safeIntegrationError(error);
  }
}

export async function getAdminIntegrations(): Promise<AdminIntegrationsResponse> {
  const response = await fetchJson<AdminIntegrationsResponse>(
    "/admin/integrations",
    { cache: "no-store" },
  );
  if (!response) {
    throw new Error("Integrationen konnten nicht geladen werden.");
  }
  return response;
}

export function updateDsbIntegration(payload: {
  revision: number;
  username: string;
  password: string;
}) {
  return writeIntegration("/admin/integrations/dsb", "PUT", payload);
}

export function updateCalendarIntegration(payload: {
  revision: number;
  url: string;
}) {
  return writeIntegration("/admin/integrations/calendar", "PUT", payload);
}

export function restoreIntegration(
  integration: "dsb" | "calendar",
  revision: number,
) {
  return writeIntegration(
    `/admin/integrations/${integration}/restore`,
    "POST",
    {
      revision,
    },
  );
}

export function refreshIntegration(integration: "dsb" | "calendar") {
  return writeIntegration(`/admin/integrations/${integration}/refresh`, "POST");
}

export async function getSubstitutionStatus(): Promise<IntegrationStatusResponse | null> {
  try {
    return (
      (await fetchJson<IntegrationStatusResponse>("/substitution/status", {
        cache: "no-store",
      })) ?? null
    );
  } catch (error) {
    // Older backend versions may not expose this endpoint yet. Transient
    // failures must stay errors so Query can keep its last successful status.
    if (error instanceof Error && error.message.startsWith("API error: 404")) {
      return null;
    }
    throw error;
  }
}
