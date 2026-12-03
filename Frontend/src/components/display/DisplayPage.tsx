import { useParams } from "@tanstack/react-router";
import { useMemo } from "react";
import { useQuery } from "@tanstack/react-query";
import { resolveDisplayTheme } from "#/components/display/themes/registry";
import { WarningOverlay } from "#/components/display/WarningOverlay";
import type { IntegrationStatusResponse } from "#/lib/api/integrations";
import { substitutionStatusQueryOptions } from "#/lib/query/dashboard";

interface DisplayPageProps {
  themeId: string | null;
}

export function DisplayPage({ themeId }: DisplayPageProps) {
  const { displayId } = useParams({ from: "/display/$displayId" });
  const resolvedTheme = useMemo(() => resolveDisplayTheme(themeId), [themeId]);
  const ThemeRenderer = resolvedTheme.theme.Renderer;
  const {
    data: substitutionStatus,
    dataUpdatedAt,
    errorUpdatedAt,
    isError,
  } = useQuery(substitutionStatusQueryOptions);
  const statusText = getSubstitutionStatusMessage(
    substitutionStatus,
    isError,
    Math.max(dataUpdatedAt, errorUpdatedAt),
  );

  return (
    <main className="relative" data-display-theme={resolvedTheme.theme.id}>
      <ThemeRenderer displayId={displayId} />
      {statusText ? (
        <div
          className="fixed inset-x-0 top-0 z-[60] px-3 pt-2 sm:px-6"
          role="status"
          aria-live="polite"
          data-testid="substitution-status-banner"
        >
          <div className="mx-auto flex max-w-5xl flex-wrap items-center justify-between gap-x-4 gap-y-1 rounded-lg border border-amber-300 bg-amber-50/95 px-4 py-2 text-sm text-amber-950 shadow-md backdrop-blur dark:border-amber-800 dark:bg-amber-950/95 dark:text-amber-100">
            <span className="font-semibold">{statusText.title}</span>
            <span>{statusText.detail}</span>
          </div>
        </div>
      ) : null}
      <WarningOverlay />
    </main>
  );
}

const STALE_AFTER_MS = 15 * 60 * 1000;
const ISSUE_LABELS: Record<string, string> = {
  SOURCE_UNAVAILABLE: "Die Quelle ist derzeit nicht erreichbar.",
  DSB_AUTH_REJECTED: "Die Anmeldung an der Quelle ist fehlgeschlagen.",
  INVALID_SOURCE_DATA: "Die Quelle hat ungültige Daten geliefert.",
};

function getSubstitutionStatusMessage(
  status: IntegrationStatusResponse | null | undefined,
  statusUnavailable: boolean,
  checkedAt: number,
) {
  const lastSuccessMs = Date.parse(status?.lastSuccessAt ?? "");
  const hasLastSuccess = Number.isFinite(lastSuccessMs);
  const isStale = hasLastSuccess && checkedAt - lastSuccessMs > STALE_AFTER_MS;
  if (status?.status !== "FAILED" && !isStale && !statusUnavailable)
    return null;

  const issue = status?.issue ? ISSUE_LABELS[status.issue] : undefined;
  const lastSuccessLabel = hasLastSuccess
    ? `Letzter erfolgreicher Abruf: ${new Date(lastSuccessMs).toLocaleString("de-DE", { dateStyle: "short", timeStyle: "short" })}.`
    : "Zeitpunkt des letzten erfolgreichen Abrufs unbekannt.";

  let title = "Aktualisierung des Vertretungsplans fehlgeschlagen";
  if (isStale) {
    title = "Vertretungsplan möglicherweise veraltet";
  } else if (statusUnavailable) {
    title = "Status des Vertretungsplans nicht erreichbar";
  }

  return {
    title,
    detail: `${issue ?? "Die zuletzt geladenen Pläne bleiben sichtbar."} ${lastSuccessLabel}`,
  };
}
