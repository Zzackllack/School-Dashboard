import type { QueryClient } from "@tanstack/react-query";
import {
  calendarEventsQueryOptions,
  substitutionPlansQueryOptions,
} from "../api/dashboard";
import { getSubstitutionStatus } from "../api/integrations";

export async function prefetchDashboardData(queryClient: QueryClient) {
  const results = await Promise.allSettled([
    queryClient.prefetchQuery(substitutionPlansQueryOptions),
    queryClient.prefetchQuery(calendarEventsQueryOptions(5)),
  ]);

  for (const result of results) {
    if (result.status === "rejected") {
      // Keep route rendering resilient: module-level query UIs handle errors.
      console.warn("[dashboard-loader] prefetch failed", result.reason);
    }
  }
}

export const substitutionStatusQueryOptions = {
  queryKey: ["substitution-status"],
  queryFn: getSubstitutionStatus,
  refetchInterval: 5 * 60 * 1000,
  refetchIntervalInBackground: true,
  retry: false,
};
