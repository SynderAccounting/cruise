import { useState, type ReactNode } from "react";
import { Eye, EyeOff } from "lucide-react";
import { CruiseLogo } from "@/shared/ui/CruiseLogo";
import { cn } from "@/shared/ui/utils";
import type { SignInProvider } from "@/shared/api/auth";
import { PROVIDER_NAMES, providerSignInUrl } from "./api";

/**
 * The pages of signing in and of an account — SignIn, Signup and their links' pages, outside the app's shell: a card
 * centred on the grey ground under the stacked logo; on a phone (below 700px) no card — the form runs the width of the
 * screen under the logo's line, so its frame and padding give their room to the fields.
 */
export function AuthLayout({ children }: { children: ReactNode }) {
  return (
    <div className="flex min-h-dvh flex-col items-center gap-6 bg-gray-50 px-5 pb-10 pt-8 tablet:justify-center tablet:gap-7 tablet:px-4 tablet:py-12">
      <div className="w-full max-w-[400px] tablet:hidden">
        <CruiseLogo />
      </div>
      <CruiseLogo variant="stacked" className="hidden tablet:flex" />
      {children}
    </div>
  );
}

/** One card of [AuthLayout], with its heading: framed on a computer, the bare form on a phone. */
export function AuthCard({ title, children }: { title: string; children: ReactNode }) {
  return (
    <main className="w-full max-w-[400px] tablet:rounded-xl tablet:border tablet:border-gray-200 tablet:bg-surface tablet:p-8">
      <h1 className="mb-5 text-[26px] font-semibold leading-8 text-gray-900 tablet:mb-6 tablet:text-center tablet:text-2xl">{title}</h1>
      {children}
    </main>
  );
}

/** "Continue with Google": the portal's Google sign-in, which a new address may also sign up with. */
export function GoogleButton() {
  return <ProviderButton provider="GOOGLE" />;
}

/**
 * "Continue with …" for each service this portal signs in with ([providers], from `/api/auth/options`), stacked in their
 * order. Nothing for a portal with no service set up — it signs people in by password alone. Until the services are known
 * a button's place is kept, empty: no service is assumed, and the form below does not jump when they arrive.
 */
export function ProviderButtons({ providers }: { providers?: SignInProvider[] }) {
  if (!providers) return <div aria-hidden="true" className="h-11 rounded-lg border border-gray-200 bg-gray-50" />;
  if (providers.length === 0) return null;
  return (
    <div className="flex flex-col gap-2.5">
      {providers.map((provider) => (
        <ProviderButton key={provider} provider={provider} />
      ))}
    </div>
  );
}

/** "Continue with [provider]": the browser leaves for the service and comes back signed in, or to an account to make. */
export function ProviderButton({ provider }: { provider: SignInProvider }) {
  return (
    <a
      href={providerSignInUrl(provider)}
      className="flex h-11 w-full items-center justify-center gap-2.5 rounded-lg border border-gray-300 bg-surface px-4 text-sm font-medium text-gray-700 hover:bg-gray-50"
    >
      <ProviderMark provider={provider} />
      Continue with {PROVIDER_NAMES[provider]}
    </a>
  );
}

/** The service's mark, one colour (the text's), 18 px. */
export function ProviderMark({ provider, className }: { provider: SignInProvider; className?: string }) {
  const size = { width: 18, height: 18, "aria-hidden": true as const, className };
  switch (provider) {
    case "GOOGLE":
      return (
        <svg {...size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.25" strokeLinecap="round" strokeLinejoin="round">
          <path d="M17.66 6.34A8 8 0 1 0 20 12h-7.5" />
        </svg>
      );
    case "GITHUB":
      return (
        <svg {...size} viewBox="0 0 16 16" fill="currentColor">
          <path d="M8 0C3.58 0 0 3.58 0 8c0 3.54 2.29 6.53 5.47 7.59.4.07.55-.17.55-.38 0-.19-.01-.82-.01-1.49-2.01.37-2.53-.49-2.69-.94-.09-.23-.48-.94-.82-1.13-.28-.15-.68-.52-.01-.53.63-.01 1.08.58 1.23.82.72 1.21 1.87.87 2.33.66.07-.52.28-.87.51-1.07-1.78-.2-3.64-.89-3.64-3.95 0-.87.31-1.59.82-2.15-.08-.2-.36-1.02.08-2.12 0 0 .67-.21 2.2.82.64-.18 1.32-.27 2-.27s1.36.09 2 .27c1.53-1.04 2.2-.82 2.2-.82.44 1.1.16 1.92.08 2.12.51.56.82 1.27.82 2.15 0 3.07-1.87 3.75-3.65 3.95.29.25.54.73.54 1.48 0 1.07-.01 1.93-.01 2.2 0 .21.15.46.55.38A8.01 8.01 0 0 0 16 8c0-4.42-3.58-8-8-8Z" />
        </svg>
      );
    case "ATLASSIAN":
      return (
        <svg {...size} viewBox="0 0 24 24" fill="currentColor">
          <path d="M7.4 11.2c-.3-.4-.9-.3-1.1.1L1.1 21.6c-.3.6.1 1.2.7 1.2h7.2c.3 0 .6-.2.7-.5 1.6-3.3.6-8.3-2.3-11.1Z" />
          <path d="M11.5 2.6c-2.4 3.9-2.2 8.2.1 12.6l3.6 7c.2.4.6.6 1 .6h5.3c.6 0 1-.6.7-1.2L13 2.6c-.3-.6-1.1-.6-1.5 0Z" />
        </svg>
      );
  }
}

/** The "or" between the services and the form. */
export function OrDivider() {
  return (
    <div className="my-5 flex items-center gap-3">
      <span aria-hidden="true" className="h-px flex-1 bg-gray-200" />
      <span className="text-xs text-gray-500">or</span>
      <span aria-hidden="true" className="h-px flex-1 bg-gray-200" />
    </div>
  );
}

/** A line over the form: what happened, or what to do. */
export function Notice({ tone, children }: { tone: "info" | "success" | "warning" | "error"; children: ReactNode }) {
  const tones = {
    info: "text-blue-800 bg-blue-50 border-blue-200",
    success: "text-green-800 bg-green-50 border-green-200",
    warning: "text-yellow-800 bg-yellow-50 border-yellow-200",
    error: "text-red-700 bg-red-50 border-red-200",
  };
  return (
    <div role={tone === "error" ? "alert" : "status"} className={cn("mb-4 rounded-lg border p-3 text-sm whitespace-pre-line", tones[tone])}>
      {children}
    </div>
  );
}

interface FieldProps {
  id: string;
  label: string;
  value: string;
  onChange: (value: string) => void;
  type?: "text" | "email";
  autoComplete?: string;
  disabled?: boolean;
  placeholder?: string;
  /** Under the field while it has no error. */
  hint?: string;
  error?: string;
  /** Beside the label, on its right: "Forgot password?". */
  aside?: ReactNode;
}

/** A labelled field of an account form, its error under it. */
export function TextField({ id, label, value, onChange, type = "text", autoComplete, disabled, placeholder, hint, error, aside }: FieldProps) {
  return (
    <div>
      <FieldLabel id={id} label={label} aside={aside} />
      <input
        id={id}
        type={type}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        autoComplete={autoComplete}
        disabled={disabled}
        placeholder={placeholder}
        aria-invalid={error ? true : undefined}
        aria-describedby={error || hint ? `${id}-note` : undefined}
        className="input h-11 tablet:h-10"
      />
      <FieldNote id={id} hint={hint} error={error} />
    </div>
  );
}

/** A password field with Show / Hide. */
export function PasswordField({ id, label, value, onChange, autoComplete, disabled, hint, error, aside }: Omit<FieldProps, "type" | "placeholder">) {
  const [shown, setShown] = useState(false);
  return (
    <div>
      <FieldLabel id={id} label={label} aside={aside} />
      <div className="relative">
        <input
          id={id}
          type={shown ? "text" : "password"}
          value={value}
          onChange={(e) => onChange(e.target.value)}
          autoComplete={autoComplete}
          disabled={disabled}
          aria-invalid={error ? true : undefined}
          aria-describedby={error || hint ? `${id}-note` : undefined}
          className="input h-11 pr-11 tablet:h-10"
        />
        <button
          type="button"
          onClick={() => setShown((s) => !s)}
          aria-label={shown ? "Hide password" : "Show password"}
          className="absolute right-0.5 top-0.5 inline-grid h-10 w-10 place-items-center rounded-md text-gray-500 hover:text-gray-700 tablet:h-9 tablet:w-9"
        >
          {shown ? <EyeOff className="h-[18px] w-[18px]" /> : <Eye className="h-[18px] w-[18px]" />}
        </button>
      </div>
      <FieldNote id={id} hint={hint} error={error} />
    </div>
  );
}

function FieldLabel({ id, label, aside }: { id: string; label: string; aside?: ReactNode }) {
  return (
    <div className="mb-1.5 flex items-baseline justify-between gap-3">
      <label htmlFor={id} className="text-[13px] font-medium text-gray-700">
        {label}
      </label>
      {aside}
    </div>
  );
}

function FieldNote({ id, hint, error }: { id: string; hint?: string; error?: string }) {
  if (error) {
    return (
      <p id={`${id}-note`} className="mt-1.5 text-xs text-red-700">
        {error}
      </p>
    );
  }
  if (!hint) return null;
  return (
    <p id={`${id}-note`} className="mt-1.5 text-xs text-gray-500">
      {hint}
    </p>
  );
}

/** The form's main button: busy while it is sent. */
export function SubmitButton({ busy, label, busyLabel }: { busy: boolean; label: string; busyLabel: string }) {
  return (
    <button
      type="submit"
      disabled={busy}
      className="mt-2 h-12 w-full rounded-lg border border-blue-600 tablet:h-11 bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
    >
      {busy ? busyLabel : label}
    </button>
  );
}
