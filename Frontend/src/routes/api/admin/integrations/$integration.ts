import { createFileRoute } from "@tanstack/react-router";
import { createProxyPutHandler } from "#/lib/proxy/proxy-get-handler";

const INTEGRATIONS = new Set(["dsb", "calendar"]);
const INTEGRATION_WRITE_TIMEOUT_MS = 55_000;

export const Route = createFileRoute("/api/admin/integrations/$integration")({
  server: {
    handlers: {
      PUT: ({ request, params }) => {
        if (!INTEGRATIONS.has(params.integration)) {
          return Response.json(
            { code: "INVALID_REQUEST", message: "Unbekannte Integration." },
            { status: 404 },
          );
        }

        return createProxyPutHandler(
          `/admin/integrations/${params.integration}`,
          `admin-integration-${params.integration}-update`,
          INTEGRATION_WRITE_TIMEOUT_MS,
        )({ request });
      },
    },
  },
});
