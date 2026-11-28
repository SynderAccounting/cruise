import { useState, type ReactNode } from "react";
import { KeyRound } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import type { SignInProvider } from "@/shared/api/auth";
import { apiAddress, PROVIDER_NAMES } from "@/features/account/api";
import { ProviderMark } from "@/features/account/AuthLayout";
import { signInMethodsApi, type SignInMethod } from "./api";
import { useSignInMethods, useUnlinkSignInMethod } from "./hooks";
import { buttonClass } from "./profileParts";
import { Foot, ProfileCard } from "./profileUi";

/** What came back from linking a service: the service, and why it failed when it did (`?signInMethods=github&linkError=…`). */
export interface LinkResult {
  provider: SignInProvider;
  error?: string;
}

/**
 * My profile → Sign-in methods: the password and each service this portal signs in with — linked, with what the service
 * calls the person, or not, with Link. Google signs in by the address itself, so it is shown and never unlinked; the last
 * way into the account is never unlinked either (the server refuses it regardless). Back from linking a service, the
 * outcome shows on top.
 */
export function SignInMethodsSection({ linkResult }: { linkResult?: LinkResult }) {
  const { data, isLoading, isError, refetch } = useSignInMethods();
  const unlink = useUnlinkSignInMethod();
  const [confirming, setConfirming] = useState<SignInProvider | null>(null);
  const [linking, setLinking] = useState<SignInProvider | null>(null);
  const [error, setError] = useState<string | null>(null);

  const startLink = async (provider: SignInProvider) => {
    setError(null);
    setLinking(provider);
    try {
      window.location.assign(apiAddress(await signInMethodsApi.link(provider)));
    } catch (err) {
      setLinking(null);
      setError(apiErrorMessage(err, `Could not start linking ${PROVIDER_NAMES[provider]}.`));
    }
  };

  const confirmUnlink = async (provider: SignInProvider) => {
    setError(null);
    try {
      await unlink.mutateAsync(provider);
      setConfirming(null);
    } catch (err) {
      setError(apiErrorMessage(err, `Could not unlink ${PROVIDER_NAMES[provider]}.`));
    }
  };

  return (
    <ProfileCard id="sign-in-methods" title="Sign-in methods">
      {linkResult && <LinkNotice result={linkResult} />}
      {error && (
        <p role="alert" className="whitespace-pre-line text-sm text-danger">
          {error}
        </p>
      )}
      {isLoading && <p className="text-sm text-muted">Loading…</p>}
      {isError && (
        <p className="text-sm text-danger">
          Could not load your sign-in methods —{" "}
          <button type="button" onClick={() => void refetch()} className="font-medium text-link hover:underline">
            try again
          </button>
          .
        </p>
      )}
      {data && (
        <ul className="flex flex-col">
          <li className="flex items-center gap-3 py-2.5 first:pt-0">
            <Mark>
              <KeyRound className="h-[18px] w-[18px]" aria-hidden="true" />
            </Mark>
            <div className="min-w-0 flex-1">
              <p className="font-semibold text-fg">Password</p>
              <p className="text-[13px] text-faint">{data.hasPassword ? "Set" : "Not set — Forgot password? on the sign-in page sets one"}</p>
            </div>
          </li>
          {data.methods.map((method) => (
            <MethodRow
              key={method.provider}
              method={method}
              busy={linking === method.provider || (unlink.isPending && confirming === method.provider)}
              confirming={confirming === method.provider}
              onLink={() => void startLink(method.provider)}
              onAskUnlink={() => setConfirming(method.provider)}
              onUnlink={() => void confirmUnlink(method.provider)}
              onCancel={() => setConfirming(null)}
            />
          ))}
        </ul>
      )}
      <Foot>The last way in can't be unlinked.</Foot>
    </ProfileCard>
  );
}

function Mark({ children }: { children: ReactNode }) {
  return <span className="grid h-8 w-8 shrink-0 place-items-center rounded-lg bg-sunken text-fg">{children}</span>;
}

function MethodRow({
  method,
  busy,
  confirming,
  onLink,
  onAskUnlink,
  onUnlink,
  onCancel,
}: {
  method: SignInMethod;
  busy: boolean;
  confirming: boolean;
  onLink: () => void;
  onAskUnlink: () => void;
  onUnlink: () => void;
  onCancel: () => void;
}) {
  const name = PROVIDER_NAMES[method.provider];
  return (
    <li className="flex flex-wrap items-center gap-x-3 gap-y-2 border-t border-border-soft py-2.5">
      <Mark>
        <ProviderMark provider={method.provider} />
      </Mark>
      <div className="min-w-0 flex-[1_1_120px]">
        <p className="font-semibold text-fg">{name}</p>
        <p className="text-[13px] text-faint [overflow-wrap:anywhere]">{describe(method)}</p>
      </div>
      {confirming ? (
        <div className="flex flex-none items-center gap-2">
          <span className="text-[13px] text-muted">Unlink?</span>
          <button type="button" onClick={onCancel} disabled={busy} className={buttonClass("ghost")}>
            Cancel
          </button>
          <button type="button" onClick={onUnlink} disabled={busy} className={buttonClass("solidDanger")}>
            {busy ? "Unlinking…" : "Unlink"}
          </button>
        </div>
      ) : method.linked ? (
        method.canUnlink && (
          <button type="button" onClick={onAskUnlink} className={buttonClass("secondary")} aria-label={`Unlink ${name}`}>
            Unlink
          </button>
        )
      ) : (
        method.provider !== "GOOGLE" && (
          <button type="button" onClick={onLink} disabled={busy} className={buttonClass("secondary")} aria-label={`Link ${name}`}>
            {busy ? "Opening…" : "Link"}
          </button>
        )
      )}
    </li>
  );
}

/** The row's second line: who the service knows them as and since when, or what linking would give. */
function describe(method: SignInMethod): string {
  if (!method.linked) {
    return method.provider === "GOOGLE" ? "Not used yet — Continue with Google signs in with this address" : "Not linked";
  }
  const parts = [method.name, method.lastUsedAt ? `last used ${day(method.lastUsedAt)}` : method.linkedAt ? `linked ${day(method.linkedAt)}` : null];
  return parts.filter(Boolean).join(" · ");
}

function day(iso: string): string {
  return new Date(iso).toLocaleDateString(undefined, { day: "numeric", month: "short", year: "numeric" });
}

function LinkNotice({ result }: { result: LinkResult }) {
  const name = PROVIDER_NAMES[result.provider];
  if (!result.error) {
    return (
      <p role="status" className="rounded-[10px] border border-green-200 bg-green-50 px-3.5 py-2.5 text-[13px] text-green-800">
        {name} is linked — you can sign in with it from now on.
      </p>
    );
  }
  return (
    <p role="alert" className="rounded-[10px] border border-red-200 bg-red-50 px-3.5 py-2.5 text-[13px] text-red-700">
      {linkErrorText(result.error, name)}
    </p>
  );
}

/** Why linking [name] failed, from the code the server sent the browser back with. */
function linkErrorText(error: string, name: string): string {
  switch (error) {
    case "identity_taken":
      return `That ${name} account is already linked to another Cruise account. Unlink it there first.`;
    case "link_expired":
      return `Linking ${name} took too long — try again.`;
    case "address_unconfirmed":
      return `Confirm your email address first, then link ${name}.`;
    case "link_failed":
      return `Linking ${name} didn't finish on ${name}'s side — try again.`;
    default:
      return `Linking ${name} failed — try again in a moment.`;
  }
}
