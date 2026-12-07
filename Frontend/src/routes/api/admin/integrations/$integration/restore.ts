import { createFileRoute } from "@tanstack/react-router";
import { createProxyPostHandler } from "#/lib/proxy/proxy-get-handler";

const INTEGRATIONS = new Set(["dsb", "calendar"]);
const INTEGRATION_WRITE_TIMEOUT_MS = 55_000;

export const Route = createFileRoute(
  "/api/admin/integrations/$integration/restore",
)({
  server: {
    handlers: {
      POST: ({ request, params }) => {
        if (!INTEGRATIONS.has(params.integration)) {
          return Response.json(
            { code: "INVALID_REQUEST", message: "Unbekannte Integration." },
            { status: 404 },
          );
        }

        return createProxyPostHandler(
          `/admin/integrations/${params.integration}/restore`,
          `admin-integration-${params.integration}-restore`,
          INTEGRATION_WRITE_TIMEOUT_MS,
        )({ request });
      },
    },
  },
});
