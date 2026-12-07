import { afterEach, describe, expect, it, vi } from "vitest";
import {
  getAdminIntegrations,
  getSubstitutionStatus,
  restoreIntegration,
  updateDsbIntegration,
} from "./integrations";

const integrationFixture = {
  dsb: {
    source: "MANAGED" as const,
    revision: 3,
    lastSuccessAt: null,
    lastAttemptAt: null,
    status: "UNKNOWN" as const,
    issue: null,
  },
  calendar: {
    source: "ENVIRONMENT" as const,
    revision: 1,
    lastSuccessAt: null,
    lastAttemptAt: null,
    status: "HEALTHY" as const,
    issue: null,
  },
  writesEnabled: true,
};

afterEach(() => vi.restoreAllMocks());

describe("integration API client", () => {
  it("loads state without caching it in the browser", async () => {
    const fetchSpy = vi.spyOn(globalThis, "fetch").mockResolvedValue(
      new Response(JSON.stringify(integrationFixture), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      }),
    );

    await expect(getAdminIntegrations()).resolves.toEqual(integrationFixture);
    expect(fetchSpy).toHaveBeenCalledWith(
      "/api/admin/integrations",
      expect.objectContaining({ cache: "no-store" }),
    );
  });

  it("sends DSB settings with the revision and CSRF header", async () => {
    const fetchSpy = vi
      .spyOn(globalThis, "fetch")
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            headerName: "X-CSRF-TOKEN",
            parameterName: "_csrf",
            token: "csrf-123",
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      )
      .mockResolvedValueOnce(
        new Response(JSON.stringify(integrationFixture), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        }),
      );

    await updateDsbIntegration({
      revision: 3,
      username: "teacher",
      password: "secret",
    });

    const [, init] = fetchSpy.mock.calls[1] ?? [];
    expect(init?.method).toBe("PUT");
    expect(JSON.parse(String(init?.body))).toEqual({
      revision: 3,
      username: "teacher",
      password: "secret",
    });
    expect(new Headers(init?.headers).get("x-csrf-token")).toBe("csrf-123");
    expect(init?.cache).toBe("no-store");
  });

  it("maps backend error codes without exposing backend detail", async () => {
    vi.spyOn(globalThis, "fetch")
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({ headerName: "X-CSRF-TOKEN", token: "csrf-123" }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      )
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            code: "DSB_AUTH_REJECTED",
            message: "secret detail",
          }),
          { status: 400, headers: { "Content-Type": "application/json" } },
        ),
      );

    let message = "";
    try {
      await updateDsbIntegration({ revision: 1, username: "x", password: "y" });
    } catch (error) {
      message = error instanceof Error ? error.message : String(error);
    }
    expect(message).toBe(
      "Die DSB-Anmeldung wurde abgelehnt. Zugangsdaten prüfen.",
    );
    expect(message).not.toContain("secret detail");
  });

  it("restores an environment source through the explicit revisioned action", async () => {
    const fetchSpy = vi
      .spyOn(globalThis, "fetch")
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({ headerName: "X-CSRF-TOKEN", token: "csrf-123" }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      )
      .mockResolvedValueOnce(
        new Response(JSON.stringify(integrationFixture), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        }),
      );

    await restoreIntegration("calendar", 7);

    expect(fetchSpy).toHaveBeenNthCalledWith(
      2,
      "/api/admin/integrations/calendar/restore",
      expect.objectContaining({
        method: "POST",
        body: JSON.stringify({ revision: 7 }),
      }),
    );
  });

  it("treats a missing public status endpoint as an older backend", async () => {
    vi.spyOn(globalThis, "fetch").mockResolvedValue(
      new Response("Not Found", { status: 404 }),
    );

    await expect(getSubstitutionStatus()).resolves.toBeNull();
  });

  it("keeps transient status endpoint failures as query errors", async () => {
    vi.spyOn(globalThis, "fetch").mockResolvedValue(
      new Response(JSON.stringify({ message: "Backend unavailable" }), {
        status: 503,
        headers: { "Content-Type": "application/json" },
      }),
    );

    await expect(getSubstitutionStatus()).rejects.toThrow("API error: 503");
  });
});
