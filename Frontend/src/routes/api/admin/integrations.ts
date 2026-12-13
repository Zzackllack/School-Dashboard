import { createFileRoute } from "@tanstack/react-router";
import { createProxyGetHandler } from "#/lib/proxy/proxy-get-handler";

export const Route = createFileRoute("/api/admin/integrations")({
  server: {
    handlers: {
      GET: createProxyGetHandler("/admin/integrations", "admin-integrations"),
    },
  },
});
