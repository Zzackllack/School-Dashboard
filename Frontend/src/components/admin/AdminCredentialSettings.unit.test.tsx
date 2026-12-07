// @vitest-environment jsdom
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AdminCredentialSettings } from "./AdminCredentialSettings";

vi.mock("#/lib/api/displays", () => ({
  updateAdminCredentials: vi.fn(),
}));

describe("AdminCredentialSettings", () => {
  afterEach(cleanup);

  it("masks the new password field", () => {
    render(
      <AdminCredentialSettings
        currentUsername="admin"
        onUsernameChange={() => {}}
      />,
    );

    const newPassword = screen.getByLabelText("Neues Passwort");
    expect(newPassword.getAttribute("type")).toBe("password");
    expect(newPassword.getAttribute("autocomplete")).toBe("new-password");
  });
});
