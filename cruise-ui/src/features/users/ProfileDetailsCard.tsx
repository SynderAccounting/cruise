import { useState, type FormEvent } from "react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useToast } from "@/shared/hooks/useToast";
import type { MyProfile } from "./api";
import { useUpdateMyProfile } from "./hooks";
import { buttonClass, INPUT_CLASS, LABEL_CLASS } from "./profileParts";
import { ProfileCard } from "./profileUi";

/**
 * My profile → Profile: the name, saved with Save, and the address the account signs in with — read-only, marked
 * Verified once it is confirmed.
 */
export function ProfileDetailsCard({ profile, emailVerified }: { profile: MyProfile; emailVerified: boolean }) {
  const update = useUpdateMyProfile();
  const addToast = useToast((s) => s.add);
  // Uncontrolled-until-touched: null is "whatever the server says", so a value read after the first render still shows.
  const [firstName, setFirstName] = useState<string | null>(null);
  const [lastName, setLastName] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const first = firstName ?? profile.firstName ?? "";
  const last = lastName ?? profile.lastName ?? "";
  const changed = first.trim() !== (profile.firstName ?? "") || last.trim() !== (profile.lastName ?? "");

  const save = (event: FormEvent) => {
    event.preventDefault();
    if (!changed) return;
    setError(null);
    update.mutate(
      { data: { firstName: first.trim(), lastName: last.trim() } },
      {
        onSuccess: () => {
          setFirstName(null);
          setLastName(null);
          addToast({ type: "success", title: "Name saved", message: "Your name is saved." });
        },
        onError: (err) => setError(apiErrorMessage(err, "Could not save your name.")),
      },
    );
  };

  return (
    <ProfileCard id="profile-details" title="Profile">
      <form onSubmit={save} className="flex flex-col gap-4">
        <div className="flex flex-wrap gap-4">
          <div className="flex min-w-0 flex-[1_1_160px] flex-col gap-1.5">
            <label htmlFor="profile-first-name" className={LABEL_CLASS}>
              First name
            </label>
            <input
              id="profile-first-name"
              type="text"
              autoComplete="given-name"
              value={first}
              onChange={(e) => setFirstName(e.target.value)}
              className={INPUT_CLASS}
            />
          </div>
          <div className="flex min-w-0 flex-[1_1_160px] flex-col gap-1.5">
            <label htmlFor="profile-last-name" className={LABEL_CLASS}>
              Last name
            </label>
            <input
              id="profile-last-name"
              type="text"
              autoComplete="family-name"
              value={last}
              onChange={(e) => setLastName(e.target.value)}
              className={INPUT_CLASS}
            />
          </div>
        </div>
        <div className="flex flex-col gap-1.5">
          <span id="profile-email-label" className={LABEL_CLASS}>
            Email
          </span>
          <div
            aria-labelledby="profile-email-label"
            className="flex min-h-11 flex-wrap items-center gap-2 rounded-lg bg-sunken px-3 py-2 text-muted desktop:min-h-9 desktop:py-1"
          >
            <span className="min-w-0 [overflow-wrap:anywhere]">{profile.email}</span>
            {emailVerified && (
              <span className="inline-flex h-[26px] items-center rounded-full border border-green-200 bg-green-50 px-2.5 text-xs font-medium text-success">
                Verified
              </span>
            )}
          </div>
        </div>
        {error && (
          <p role="alert" className="whitespace-pre-line text-sm text-danger">
            {error}
          </p>
        )}
        <div className="flex justify-end">
          <button type="submit" disabled={!changed || update.isPending} className={buttonClass("primary", "w-full tablet:w-auto")}>
            {update.isPending ? "Saving…" : "Save"}
          </button>
        </div>
      </form>
    </ProfileCard>
  );
}
