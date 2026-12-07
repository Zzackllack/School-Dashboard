// @vitest-environment jsdom
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { RouterProvider } from "@tanstack/react-router";
import { afterEach, describe, expect, it, vi } from "vitest";
import { getRouter } from "../../router";

const getAdminAuthStatusMock = vi.fn();
const getAdminIntegrationsMock = vi.fn();

vi.mock("#/lib/api/displays", () => ({
  adminLogout: vi.fn(),
  getAdminAuthStatus: () => getAdminAuthStatusMock(),
  updateAdminCredentials: vi.fn(),
}));

vi.mock("#/lib/api/integrations", () => ({
  getAdminIntegrations: () => getAdminIntegrationsMock(),
  getSubstitutionStatus: vi.fn().mockResolvedValue(null),
  refreshIntegration: vi.fn(),
  restoreIntegration: vi.fn(),
  updateCalendarIntegration: vi.fn(),
  updateDsbIntegration: vi.fn(),
}));

describe("admin integrations route integration", () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it("admits a scoped integrations admin and loads current source status", async () => {
    getAdminAuthStatusMock.mockResolvedValue({
      authenticated: true,
      username: "settings-admin",
      roles: ["ROLE_INTEGRATIONS_ADMIN"],
    });
    getAdminIntegrationsMock.mockResolvedValue({
      dsb: {
        source: "MANAGED",
        revision: 3,
        lastSuccessAt: "2026-12-03T08:30:00Z",
        lastAttemptAt: "2026-12-03T08:30:00Z",
        status: "HEALTHY",
        issue: null,
      },
      calendar: {
        source: "ENVIRONMENT",
        revision: 1,
        lastSuccessAt: null,
        lastAttemptAt: null,
        status: "UNKNOWN",
        issue: null,
      },
      writesEnabled: true,
    });
    window.history.pushState({}, "", "/admin/integrations");

    render(<RouterProvider router={getRouter()} />);

    await waitFor(() => {
      expect(
        screen.getByRole("heading", { name: "Integrationen" }),
      ).toBeDefined();
    });
    expect(screen.getByText("Verwaltete Einstellungen")).toBeDefined();
    expect(screen.getByText("Server-Umgebung")).toBeDefined();
    expect(screen.queryByRole("link", { name: "Displays" })).toBeNull();
    expect(getAdminIntegrationsMock).toHaveBeenCalledOnce();
  });

  it("allows reading and restoring a managed source while new secrets cannot be saved", async () => {
    getAdminAuthStatusMock.mockResolvedValue({
      authenticated: true,
      username: "settings-admin",
      roles: ["ROLE_INTEGRATIONS_ADMIN"],
    });
    const status = {
      revision: 1,
      lastSuccessAt: null,
      lastAttemptAt: null,
      status: "UNKNOWN",
      issue: null,
    };
    getAdminIntegrationsMock.mockResolvedValue({
      dsb: { ...status, source: "MANAGED" },
      calendar: { ...status, source: "UNCONFIGURED" },
      writesEnabled: false,
    });
    window.history.pushState({}, "", "/admin/integrations");
    render(<RouterProvider router={getRouter()} />);

    const restoreButtons = await screen.findAllByRole<HTMLButtonElement>(
      "button",
      { name: "Umgebungswerte wieder aktivieren" },
    );
    expect(restoreButtons.map((button) => button.disabled)).toEqual([
      false,
      true,
    ]);
    const refreshButtons = screen.getAllByRole<HTMLButtonElement>("button", {
      name: "Jetzt aktualisieren",
    });
    expect(refreshButtons.every((button) => !button.disabled)).toBe(true);
    expect(
      screen.getByRole<HTMLButtonElement>("button", {
        name: "Zugangsdaten speichern",
      }).disabled,
    ).toBe(true);
  });
});
