import { Outlet, createFileRoute, redirect } from "@tanstack/react-router";
import { getAdminAuthStatus } from "#/lib/api/displays";

function AdminDisplaysLayout() {
  return <Outlet />;
}

export const Route = createFileRoute("/admin/displays")({
  beforeLoad: async () => {
    if (typeof window === "undefined") {
      return;
    }
    const authStatus = await getAdminAuthStatus();
    if (!authStatus.authenticated) {
      throw redirect({ to: "/admin/login" });
    }
    if (!authStatus.roles.includes("ROLE_ADMIN")) {
      throw redirect({ to: "/admin/integrations" });
    }
  },
  component: AdminDisplaysLayout,
});
