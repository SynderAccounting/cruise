import { useState } from "react";
import { AlertTriangle, ChevronRight, CircleDot, CircleHelp, CircleX, Clock, FolderGit2, GitMerge, Info, KeyRound, MessageSquare, Server, Ticket, type LucideIcon } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { Refusal } from "@/shared/ui/Refusal";
import type { DeliveryPhase } from "../api";
import { phaseHint } from "../phaseHints";
import { phaseLabels } from "../phaseLabels";
import { PhaseHintDialog } from "./PhaseHintDialog";
import type { AttentionAction, AttentionIcon, AttentionItem, AttentionTone, NowState, NowTone } from "./state";

/** The band's look per tone: the card's border, the band's fill, its text and its rule. */
const BAND: Record<NowTone, { card: string; band: string }> = {
  blue: { card: "border-blue-200", band: "bg-blue-50 text-blue-700 border-blue-100" },
  amber: { card: "border-amber-300", band: "bg-amber-50 text-amber-800 border-amber-200" },
  red: { card: "border-red-200", band: "bg-red-50 text-red-700 border-red-100" },
  gray: { card: "border-border", band: "bg-sunken text-muted border-border-soft" },
  green: { card: "border-green-200", band: "bg-green-50 text-green-700 border-green-100" },
};

const ICON_TONE: Record<AttentionTone, string> = {
  red: "bg-red-100 text-red-700",
  amber: "bg-amber-100 text-amber-800",
  gray: "bg-gray-100 text-gray-600",
};

const ICONS: Record<AttentionIcon, LucideIcon> = {
  merge: GitMerge,
  build: CircleX,
  chat: MessageSquare,
  warning: AlertTriangle,
  key: KeyRound,
  jira: Ticket,
  repo: FolderGit2,
  question: CircleHelp,
  server: Server,
  issue: CircleDot,
};

/**
 * The Now card: a band with the state and how long it has lasted, one sentence of what is going on, what needs
 * attention — each row with at most one action — and whom the task waits on, or what runs next.
 */
export function NowCard({
  now,
  attention,
  phone,
  hint,
  onAttention,
  onChangeExecutor,
}: {
  now: NowState;
  attention: AttentionItem[];
  phone: boolean;
  /** The task's phase and the one after it, for the ⓘ that says what the phase is; a phase with no hint has no ⓘ. */
  hint: { phase: DeliveryPhase; next: DeliveryPhase | null; qa: boolean };
  onAttention: (action: Extract<AttentionAction, { kind: "button" }>) => void;
  onChangeExecutor: () => void;
}) {
  const tone = BAND[now.tone];
  const [hintOpen, setHintOpen] = useState(false);
  return (
    <section aria-label="Now" className={cn("overflow-hidden rounded-xl border bg-surface", tone.card)}>
      <div className={cn("flex flex-wrap items-center justify-between gap-x-3 gap-y-1 border-b px-4 py-2.5 text-[13px]", tone.band)}>
        <span className="inline-flex items-center gap-1.5">
          <b className="inline-flex items-center gap-2 text-xs font-bold uppercase tracking-wider">
            <span aria-hidden="true" className="h-[7px] w-[7px] rounded-full bg-current" />
            Now · {now.label}
          </b>
          {phaseHint(hint.phase) && (
            <button
              type="button"
              aria-label={`What happens in ${phaseLabels[hint.phase]}`}
              title={`What happens in ${phaseLabels[hint.phase]}`}
              onClick={() => setHintOpen(true)}
              className={cn("inline-flex items-center justify-center rounded-full opacity-80 hover:opacity-100", phone ? "h-8 w-8" : "h-6 w-6")}
            >
              <Info className="h-3.5 w-3.5" aria-hidden="true" />
            </button>
          )}
        </span>
        {(now.since || now.duration) && (
          <span>
            {!phone && now.since}
            {!phone && now.since && now.duration && " · "}
            {now.duration && <strong className="font-semibold">{now.duration}</strong>}
          </span>
        )}
      </div>
      <div className="flex flex-col gap-1.5 px-4 pb-1 pt-4">
        <h2 className={cn("font-semibold text-fg", phone ? "text-[17px] leading-6" : "text-[19px] leading-[26px]")}>{now.headline}</h2>
        {now.body && <p className="text-sm text-fg-2 [overflow-wrap:anywhere]">{now.body}</p>}
        {now.list && now.list.length > 0 && (
          <ul className="list-disc pl-5 text-sm text-fg-2">
            {now.list.map((item, i) => (
              <li key={i}>{item}</li>
            ))}
          </ul>
        )}
        {now.answer && (
          <div className="mt-1 rounded-lg border border-border-soft bg-surface-2 px-3 py-2.5 text-sm">
            <p className="text-xs font-semibold text-muted">
              Answered in Slack{now.answer.by && ` by ${now.answer.by}`}
              {now.answer.at && ` on ${new Date(now.answer.at).toLocaleString()}`}
            </p>
            <p className="mt-1 whitespace-pre-wrap text-fg [overflow-wrap:anywhere]">{now.answer.text}</p>
          </div>
        )}
      </div>
      {attention.length > 0 && (
        <div className="px-4 pt-3">
          <h3 className="text-xs font-bold uppercase tracking-wider text-muted">Needs attention · {attention.length}</h3>
          <ul className="mt-1.5">
            {attention.map((item) => {
              const Icon = ICONS[item.icon];
              return (
                <li key={item.key} className="flex flex-wrap items-center gap-x-3 gap-y-2 border-t border-border-soft py-2.5">
                  <span aria-hidden="true" className={cn("grid h-7 w-7 shrink-0 place-items-center rounded-md", ICON_TONE[item.tone])}>
                    <Icon className="h-4 w-4" />
                  </span>
                  <div className={cn("min-w-0", phone ? "flex-1" : "flex-[1_1_280px]")}>
                    <p className="text-sm font-semibold text-fg [overflow-wrap:anywhere]">{item.title}</p>
                    {item.detail && <p className="mt-px text-[13px] text-muted [overflow-wrap:anywhere]">{item.detail}</p>}
                  </div>
                  {item.action && <AttentionButton action={item.action} phone={phone} onClick={onAttention} />}
                </li>
              );
            })}
          </ul>
        </div>
      )}
      {now.footer ? (
        <div className="mt-3 flex flex-wrap items-center gap-2 border-t border-border-soft bg-surface-2 px-4 py-3 text-[13px] text-fg-2">
          {now.footer.kind === "next" ? <ChevronRight className="h-4 w-4 shrink-0" aria-hidden="true" /> : <Clock className="h-4 w-4 shrink-0" aria-hidden="true" />}
          <span>
            <strong className="font-semibold text-fg">{now.footer.strong}</strong> {now.footer.text}
            {now.footer.canChange && (
              <>
                {" · "}
                <button type="button" onClick={onChangeExecutor} className="font-medium text-link hover:underline">
                  Change
                </button>
              </>
            )}
          </span>
        </div>
      ) : (
        <div className="h-3" />
      )}
      {hintOpen && <PhaseHintDialog phase={hint.phase} next={hint.next} qa={hint.qa} onClose={() => setHintOpen(false)} />}
    </section>
  );
}

function AttentionButton({
  action,
  phone,
  onClick,
}: {
  action: AttentionAction;
  phone: boolean;
  onClick: (action: Extract<AttentionAction, { kind: "button" }>) => void;
}) {
  const classes = cn(
    "inline-flex items-center justify-center rounded-lg border border-border-strong bg-surface px-3.5 text-[13px] font-semibold text-fg hover:bg-sunken",
    phone ? "h-11 basis-full" : "h-9",
  );
  if (action.kind === "link") {
    return (
      <a href={action.href} target="_blank" rel="noopener noreferrer" className={classes}>
        {action.label}
      </a>
    );
  }
  const blocked = !!action.disabledReason;
  return (
    <Refusal reason={action.disabledReason} side="top">
      {(refused) => (
        // aria-disabled, not disabled: a disabled button gets no hover, and its tooltip is the reason it is inert.
        <button type="button" {...refused} onClick={() => !blocked && onClick(action)} className={cn(classes, blocked && "cursor-not-allowed opacity-50")}>
          {action.label}
        </button>
      )}
    </Refusal>
  );
}
