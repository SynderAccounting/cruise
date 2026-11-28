import { useEffect, useMemo, useRef, useState } from "react";
import { ChevronDown, Loader2, Search, X } from "lucide-react";
import { useGithubMembers } from "./hooks";
import { normalizeLogin } from "./githubLogins";
import type { GitHubMember } from "./api";
import { cn } from "@/shared/ui/utils";

const BOT_NOTE = "portal bot — never requested";
const STRAY_NOTE = "Not in the organization";

function Avatar({ login, member }: { login: string; member?: GitHubMember }) {
  if (member?.avatarUrl) {
    return <img src={member.avatarUrl} alt="" className="w-4 h-4 rounded-full flex-shrink-0" />;
  }
  return (
    <span className="w-4 h-4 rounded-full bg-gray-200 text-[9px] font-medium text-gray-600 flex items-center justify-center flex-shrink-0">
      {login.charAt(0).toUpperCase()}
    </span>
  );
}

/**
 * Picks GitHub logins out of the organization's member list.
 *
 * Typing stays possible on purpose: a reviewer can be a bot or an outside collaborator that org membership
 * does not cover, and when GitHub cannot be read at all the field must not become a dead end. Logins that
 * are already saved but absent from the list are never dropped — they are shown under their own heading, so
 * a stale entry is visible instead of being silently honoured or silently removed.
 */
export function GithubUserSelect({
  value,
  onChange,
  disabled = false,
  placeholder = "Pick reviewers…",
}: {
  value: string[];
  onChange: (next: string[]) => void;
  disabled?: boolean;
  placeholder?: string;
}) {
  const [open, setOpen] = useState(false);
  const [search, setSearch] = useState("");
  const rootRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const { data, isLoading } = useGithubMembers();

  // Memoised for its identity, not its cost: a fresh `[]` every render would defeat the lookup map below.
  const members = useMemo(() => data?.members ?? [], [data]);
  const botLogin = data?.botLogin ?? null;
  // Covers both ways the list can be unusable — a read that threw, and one that came back empty because the
  // token may not see the organization's members. Either way the operator has to be told, not left guessing
  // at an empty dropdown.
  const problem = data?.problem ?? null;

  useEffect(() => {
    if (!open) return;
    const onDocClick = (e: MouseEvent) => {
      if (!rootRef.current?.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpen(false);
    };
    document.addEventListener("mousedown", onDocClick);
    document.addEventListener("keydown", onKey);
    inputRef.current?.focus();
    return () => {
      document.removeEventListener("mousedown", onDocClick);
      document.removeEventListener("keydown", onKey);
    };
  }, [open]);

  const byLogin = useMemo(() => new Map(members.map((m) => [m.login.toLowerCase(), m])), [members]);
  const memberOf = (login: string) => byLogin.get(login.toLowerCase());
  const isSelected = (login: string) => value.some((v) => v.toLowerCase() === login.toLowerCase());
  const isBot = (login: string) => !!botLogin && login.toLowerCase() === botLogin.toLowerCase();

  const typed = normalizeLogin(search);
  const hit = (login: string) => !typed || login.toLowerCase().includes(typed.toLowerCase());
  const matches = members.filter((m) => hit(m.login));
  // Saved logins the org list does not know: a bot account, an outside collaborator, or a typo. Shown
  // apart rather than dropped — dropping them would rewrite the setting behind the operator's back.
  const strays = value.filter((v) => !memberOf(v) && hit(v));
  const offerTyped = typed !== "" && !memberOf(typed) && !isSelected(typed);

  const toggle = (login: string) => {
    const clean = normalizeLogin(login);
    if (!clean) return;
    onChange(
      isSelected(clean) ? value.filter((v) => v.toLowerCase() !== clean.toLowerCase()) : [...value, clean],
    );
  };

  const commitTyped = () => {
    if (!typed || isSelected(typed)) return;
    onChange([...value, typed]);
    setSearch("");
  };

  const row = (login: string) => {
    const member = memberOf(login);
    const bot = isBot(login);
    return (
      <button
        key={login}
        type="button"
        onClick={() => toggle(login)}
        className="flex w-full items-center gap-2 px-3 py-1.5 text-left text-sm hover:bg-blue-50"
        title={bot ? BOT_NOTE : undefined}
      >
        <input
          type="checkbox"
          checked={isSelected(login)}
          readOnly
          tabIndex={-1}
          className="rounded border-gray-300 pointer-events-none"
        />
        <Avatar login={login} member={member} />
        <span className={cn("truncate", bot ? "text-gray-400" : "text-gray-700")}>{login}</span>
        {bot && <span className="ml-auto text-[10px] text-gray-400 flex-shrink-0">{BOT_NOTE}</span>}
      </button>
    );
  };

  return (
    <div className="relative" ref={rootRef}>
      <button
        ref={triggerRef}
        type="button"
        disabled={disabled}
        onClick={() => setOpen((v) => !v)}
        className={cn(
          "input flex min-h-[38px] flex-wrap items-center gap-1.5 text-left",
          disabled && "opacity-60 cursor-not-allowed",
        )}
      >
        {value.length === 0 && <span className="text-gray-400">{placeholder}</span>}
        {value.map((login) => {
          const member = memberOf(login);
          const bot = isBot(login);
          const stray = !member;
          return (
            <span
              key={login}
              title={bot ? BOT_NOTE : stray ? STRAY_NOTE : undefined}
              className={cn(
                "inline-flex items-center gap-1 rounded-full border px-1.5 py-0.5 text-xs",
                bot
                  ? "border-gray-200 bg-gray-50 text-gray-400"
                  : stray
                    ? "border-amber-200 bg-amber-50 text-amber-800"
                    : "border-gray-200 bg-surface text-gray-700",
              )}
            >
              <Avatar login={login} member={member} />
              {login}
              {!disabled && (
                <X
                  className="w-3 h-3 text-gray-400 hover:text-gray-700"
                  onClick={(e) => {
                    // The chip lives inside the button that opens the list; removing must not also open it.
                    e.stopPropagation();
                    toggle(login);
                  }}
                />
              )}
            </span>
          );
        })}
        <ChevronDown className="ml-auto w-4 h-4 text-gray-400 flex-shrink-0" />
      </button>

      {open && (
        <div className="absolute z-30 mt-1 w-full rounded-lg border border-gray-200 bg-surface shadow-lg">
          <div className="flex items-center gap-2 border-b border-gray-100 px-2 py-1.5">
            <Search className="w-4 h-4 text-gray-400 flex-shrink-0" />
            <input
              ref={inputRef}
              type="text"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault();
                  commitTyped();
                }
                // Escape closes this list and gives the focus back to its button — marked handled, so a form around it
                // does not take it too.
                if (e.key === "Escape") {
                  e.preventDefault();
                  setOpen(false);
                  triggerRef.current?.focus();
                }
              }}
              placeholder="Search people…"
              className="w-full py-1 text-sm outline-none"
            />
            {isLoading && <Loader2 className="w-4 h-4 text-gray-400 animate-spin flex-shrink-0" />}
          </div>

          {problem && (
            <p className="border-b border-amber-100 bg-amber-50 px-3 py-2 text-[11px] leading-snug text-amber-800">
              {problem} Type a login to add someone anyway.
            </p>
          )}

          <div className="max-h-64 overflow-y-auto py-1">
            {matches.map((m) => row(m.login))}

            {strays.length > 0 && (
              <>
                <p className="border-t border-gray-100 px-3 pt-1.5 pb-0.5 text-[11px] uppercase tracking-wide text-gray-400">
                  {STRAY_NOTE}
                </p>
                {strays.map((login) => row(login))}
              </>
            )}

            {/* With a problem on screen the banner above already explains the emptiness; this line is for
                the ordinary case where the list is fine and the search simply matched nobody. */}
            {!isLoading && !problem && matches.length === 0 && strays.length === 0 && (
              <p className="px-3 py-2 text-xs text-gray-400">Nobody matches “{typed}”.</p>
            )}

            {offerTyped && (
              <button
                type="button"
                onClick={commitTyped}
                className="flex w-full items-center gap-2 border-t border-gray-100 px-3 py-1.5 text-left text-sm text-blue-700 hover:bg-blue-50"
              >
                Use “{typed}”
              </button>
            )}
          </div>

          <div className="flex items-center justify-between border-t border-gray-100 px-3 py-1">
            {/* "0 of 0 people" next to a problem banner reads as a fact about the org; it is not one. */}
            <span className="text-[11px] text-gray-400">
              {members.length > 0 ? `${value.length} of ${members.length} people` : `${value.length} selected`}
            </span>
            {value.length > 0 && (
              <button
                type="button"
                onClick={() => onChange([])}
                className="text-[11px] text-gray-500 hover:text-gray-700"
              >
                Clear all
              </button>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
