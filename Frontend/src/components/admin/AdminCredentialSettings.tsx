import { useState } from "react";
import type { FormEvent } from "react";
import { updateAdminCredentials } from "#/lib/api/displays";

export function AdminCredentialSettings({
  currentUsername,
  onUsernameChange,
}: {
  currentUsername: string;
  onUsernameChange: (username: string) => void;
}) {
  const [newUsername, setNewUsername] = useState("");
  const [currentPassword, setCurrentPassword] = useState("");
  const [newPassword, setNewPassword] = useState("");
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [successMessage, setSuccessMessage] = useState<string | null>(null);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSuccessMessage(null);
    setErrorMessage(null);
    if (newUsername.trim().length === 0 && newPassword.trim().length === 0) {
      setErrorMessage(
        "Bitte neuen Benutzernamen oder ein neues Passwort eingeben.",
      );
      return;
    }
    setIsSubmitting(true);

    try {
      const response = await updateAdminCredentials({
        currentPassword,
        newUsername: newUsername.trim() || undefined,
        newPassword: newPassword.trim() || undefined,
      });

      onUsernameChange(response.username ?? "");
      setNewUsername("");
      setCurrentPassword("");
      setNewPassword("");
      setSuccessMessage("Zugangsdaten erfolgreich aktualisiert.");
    } catch (error) {
      setErrorMessage(
        error instanceof Error
          ? error.message
          : "Zugangsdaten konnten nicht aktualisiert werden.",
      );
    } finally {
      setIsSubmitting(false);
    }
  }

  return (
    <section className="rounded-2xl bg-white p-6 shadow-lg">
      <h2 className="text-xl font-semibold">Admin-Zugangsdaten</h2>
      <form className="mt-4 grid gap-4 sm:grid-cols-2" onSubmit={handleSubmit}>
        <label className="text-sm font-semibold text-slate-700 sm:col-span-2">
          Aktueller Benutzername
          <input
            className="mt-2 w-full rounded-lg border border-slate-300 bg-slate-50 px-3 py-2 text-slate-600"
            value={currentUsername}
            readOnly
          />
        </label>

        <label className="text-sm font-semibold text-slate-700">
          Neuer Benutzername
          <input
            className="mt-2 w-full rounded-lg border border-slate-300 px-3 py-2"
            value={newUsername}
            onChange={(event) => setNewUsername(event.target.value)}
            placeholder="Optional"
            autoComplete="username"
          />
        </label>

        <label className="text-sm font-semibold text-slate-700">
          Neues Passwort
          <input
            className="mt-2 w-full rounded-lg border border-slate-300 px-3 py-2"
            value={newPassword}
            onChange={(event) => setNewPassword(event.target.value)}
            type="password"
            placeholder="Optional"
            autoComplete="new-password"
          />
        </label>

        <label className="text-sm font-semibold text-slate-700 sm:col-span-2">
          Aktuelles Passwort (Bestätigung)
          <input
            className="mt-2 w-full rounded-lg border border-slate-300 px-3 py-2"
            value={currentPassword}
            onChange={(event) => setCurrentPassword(event.target.value)}
            type="password"
            autoComplete="current-password"
            required
          />
        </label>

        <div className="sm:col-span-2">
          <button
            type="submit"
            className="rounded-lg bg-slate-900 px-4 py-2 text-sm font-semibold text-white disabled:opacity-60"
            disabled={isSubmitting}
          >
            {isSubmitting ? "Wird aktualisiert…" : "Zugangsdaten aktualisieren"}
          </button>
        </div>
      </form>

      {successMessage ? (
        <p className="mt-3 text-sm text-emerald-700">{successMessage}</p>
      ) : null}
      {errorMessage ? (
        <p role="alert" className="mt-3 text-sm text-rose-700">
          {errorMessage}
        </p>
      ) : null}
    </section>
  );
}
