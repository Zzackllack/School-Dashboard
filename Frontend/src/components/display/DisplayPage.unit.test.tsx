// @vitest-environment jsdom
import { cleanup, render, screen } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { DisplayPage } from "./DisplayPage";

const useParamsMock = vi.fn();
const resolveDisplayThemeMock = vi.fn();
const getSubstitutionStatusMock = vi.fn();

vi.mock("@tanstack/react-router", () => ({
  useParams: () => useParamsMock(),
}));

vi.mock("#/components/display/themes/registry", () => ({
  resolveDisplayTheme: (...args: unknown[]) => resolveDisplayThemeMock(...args),
}));

vi.mock("#/components/display/WarningOverlay", () => ({
  WarningOverlay: () => null,
}));

vi.mock("#/lib/api/integrations", () => ({
  getSubstitutionStatus: () => getSubstitutionStatusMock(),
}));

describe("DisplayPage", () => {
  function renderDisplay(themeId: string | null) {
    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    return render(
      <QueryClientProvider client={queryClient}>
        <DisplayPage themeId={themeId} />
      </QueryClientProvider>,
    );
  }

  beforeEach(() => {
    useParamsMock.mockClear();
    getSubstitutionStatusMock.mockReset().mockResolvedValue(null);
    resolveDisplayThemeMock.mockReset();
    resolveDisplayThemeMock.mockReturnValue({
      theme: {
        id: "default",
        Renderer: () => <div data-testid="dashboard-page">Dashboard</div>,
      },
      fallbackUsed: false,
      requestedThemeId: "default",
    });
  });

  afterEach(() => {
    cleanup();
  });

  it("renders dashboard content without the removed display overlay", () => {
    useParamsMock.mockReturnValue({ displayId: "display-42" });

    renderDisplay("default");

    expect(screen.getByTestId("dashboard-page")).toBeDefined();
    expect(screen.queryByText(/Display:/)).toBeNull();
  });

  it("keeps the dashboard visible when the status endpoint is offline", async () => {
    useParamsMock.mockReturnValue({ displayId: "display-42" });
    getSubstitutionStatusMock.mockRejectedValue(
      new Error("Service unavailable"),
    );

    renderDisplay("default");

    expect(
      await screen.findByText("Status des Vertretungsplans nicht erreichbar"),
    ).toBeDefined();
    expect(screen.getByTestId("dashboard-page")).toBeDefined();
  });

  it("renders gracefully when displayId is empty", () => {
    useParamsMock.mockReturnValue({ displayId: "" });

    renderDisplay(null);

    expect(screen.getByTestId("dashboard-page")).toBeDefined();
    expect(screen.queryByText(/Display:/)).toBeNull();
  });
});
