import { useId, useRef, useState, type ReactNode } from "react";
import * as DropdownMenu from "@radix-ui/react-dropdown-menu";
import { ArrowLeft, Check, ChevronDown, ChevronLeft, MoreHorizontal, Play, Square, Trash2 } from "lucide-react";
import type { DeliveryTask } from "../api";
import { cn } from "@/shared/ui/utils";
import { Refusal, type RefusedProps } from "@/shared/ui/Refusal";
import { ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { DANGER_BUTTON, ExternalRunChip, GO_BUTTON, IdleBadge, PLAIN_BUTTON, RUN_BUTTON, SourceBadge, TaskKeyLabel } from "./parts";
import type { ActionId, NowState, TaskAction, TaskActions } from "./state";
import { PILL } from "./model";

const TONE: Record<TaskAction["tone"], string> = { go: GO_BUTTON, run: RUN_BUTTON, plain: PLAIN_BUTTON, danger: DANGER_BUTTON };

/**
 * Opens what [id] opens, after a menu has closed and given its focus back: a dialog opened at once would have its focus
 * taken by that late hand-back. [from] is the element focus returns to when the dialog closes.
 */
export type ActionHandler = (id: ActionId, from: HTMLElement | null) => void;

function icon(action: TaskAction) {
  if (action.id === "stop") return <Square className="h-3.5 w-3.5 fill-current" aria-hidden="true" />;
  if (action.tone === "run") return <Play className="h-3.5 w-3.5 fill-current" aria-hidden="true" />;
  if (action.tone === "go") return <Check className="h-4 w-4" strokeWidth={2.5} aria-hidden="true" />;
  return null;
}

/** One header button — or a split that opens its choices. Inert with its reason when the person may not press it. */
function ActionButton({ action, onAction, tall, wide }: { action: TaskAction; onAction: ActionHandler; tall?: boolean; wide?: boolean }) {
  const blocked = !!action.disabledReason;
  const classes = cn(
    "inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded-lg border text-sm font-medium",
    wide ? "px-3" : "px-4",
    tall ? "h-11" : "h-10",
    wide && "w-full min-w-0",
    (action.tone === "go" || action.tone === "run") && "font-semibold",
    TONE[action.tone],
    blocked && "cursor-not-allowed opacity-50",
  );
  // In the phone's bar the button shares the width — the tooltip's wrapper, when there is one, is what the bar lays out.
  const stretch = wide ? "min-w-0 flex-1" : undefined;
  if (action.items && !blocked) {
    return (
      <div className={stretch}>
      <DropdownMenu.Root>
        <DropdownMenu.Trigger asChild>
          <button type="button" className={classes}>
            {action.label}
            <ChevronDown className="h-4 w-4" aria-hidden="true" />
          </button>
        </DropdownMenu.Trigger>
        <DropdownMenu.Portal>
          <DropdownMenu.Content align="end" sideOffset={6} collisionPadding={8} className="z-50 min-w-56 rounded-xl border border-gray-200 bg-surface p-1.5 shadow-lg">
            {action.items.map((item) => (
              <DropdownMenu.Item key={item.id} className={MENU_ITEM} onSelect={() => onAction(item.id, null)}>
                {item.label}
              </DropdownMenu.Item>
            ))}
          </DropdownMenu.Content>
        </DropdownMenu.Portal>
      </DropdownMenu.Root>
      </div>
    );
  }
  const button = (refused: RefusedProps) => (
    // aria-disabled, not disabled: a disabled button gets no hover, and its tooltip is the reason it is inert.
    <button type="button" {...refused} onClick={(e) => !blocked && onAction(action.id, e.currentTarget)} className={classes}>
      {icon(action)}
      <span className="truncate">{action.label}</span>
    </button>
  );
  if (!action.disabledReason && !action.hint) return wide ? <div className={stretch}>{button({})}</div> : button({});
  return (
    <Refusal reason={action.disabledReason} hint={action.hint} side="bottom" className={stretch}>
      {button}
    </Refusal>
  );
}

const MENU_ITEM =
  "flex h-9 cursor-default select-none items-center gap-2.5 rounded-md px-2.5 text-[13px] text-gray-800 outline-none data-[highlighted]:bg-gray-100 data-[disabled]:opacity-50";

/** ⋯: a dropdown on a computer, a sheet of large rows on a phone. Delete comes last, in red. */
function MoreMenu({ items, onAction, phone, tall }: { items: TaskAction[]; onAction: ActionHandler; phone: boolean; tall?: boolean }) {
  const button = useRef<HTMLButtonElement>(null);
  const reasonId = useId();
  const [sheet, setSheet] = useState(false);
  const later = (id: ActionId) => requestAnimationFrame(() => setTimeout(() => onAction(id, button.current), 0));
  if (items.length === 0) return null;
  const trigger = (
    <button
      ref={button}
      type="button"
      aria-label="More actions"
      onClick={phone ? () => setSheet(true) : undefined}
      className={cn(
        "grid shrink-0 place-items-center rounded-lg border data-[state=open]:bg-sunken",
        PLAIN_BUTTON,
        tall ? "h-11 w-11" : "h-10 w-10",
      )}
    >
      <MoreHorizontal className="h-[18px] w-[18px]" aria-hidden="true" />
    </button>
  );
  // A split's choices are rows of their own in the sheet and the menu.
  const flat = items.flatMap((item) => item.items ?? [item]);
  if (phone) {
    return (
      <>
        {trigger}
        {sheet && (
          <ResponsiveDialog title="More actions" onClose={() => setSheet(false)} returnFocus={button.current}>
            <div className="flex flex-col gap-2">
              {flat.map((item) => (
                <button
                  key={item.id}
                  type="button"
                  aria-disabled={!!item.disabledReason}
                  onClick={() => {
                    if (item.disabledReason) return;
                    setSheet(false);
                    later(item.id);
                  }}
                  className={cn(
                    "flex min-h-12 flex-col items-start justify-center rounded-lg border px-4 py-2 text-left text-sm font-medium",
                    item.tone === "danger" ? "border-border-strong text-red-700" : "border-border-strong text-fg",
                    item.disabledReason && "cursor-not-allowed opacity-50",
                  )}
                >
                  <span className="inline-flex items-center gap-2">
                    {item.id === "delete" && <Trash2 className="h-4 w-4" aria-hidden="true" />}
                    {item.label}
                  </span>
                  {(item.disabledReason ?? item.hint) && <span className="text-xs font-normal text-muted">{item.disabledReason ?? item.hint}</span>}
                </button>
              ))}
            </div>
          </ResponsiveDialog>
        )}
      </>
    );
  }
  return (
    <DropdownMenu.Root>
      <DropdownMenu.Trigger asChild>{trigger}</DropdownMenu.Trigger>
      <DropdownMenu.Portal>
        <DropdownMenu.Content align="end" sideOffset={6} collisionPadding={8} className="z-50 min-w-56 rounded-xl border border-gray-200 bg-surface p-1.5 shadow-lg">
          {flat.map((item, i) => (
            <div key={item.id}>
              {item.id === "delete" && i > 0 && <DropdownMenu.Separator className="my-1 h-px bg-gray-200" />}
              <DropdownMenu.Item
                disabled={!!item.disabledReason}
                title={item.disabledReason ?? item.hint}
                aria-describedby={item.disabledReason ? `${reasonId}-${item.id}` : undefined}
                className={cn(MENU_ITEM, item.tone === "danger" && "text-red-700")}
                onSelect={() => later(item.id)}
              >
                {item.id === "delete" && <Trash2 className="h-4 w-4" aria-hidden="true" />}
                {item.label}
                {item.disabledReason && (
                  <span id={`${reasonId}-${item.id}`} hidden>
                    {item.disabledReason}
                  </span>
                )}
              </DropdownMenu.Item>
            </div>
          ))}
        </DropdownMenu.Content>
      </DropdownMenu.Portal>
    </DropdownMenu.Root>
  );
}

/**
 * The task's header: back, the key with its repositories and state, the title, and the buttons of the state — at the
 * right on a computer, under the title on a tablet; a phone has them in the bar at the bottom ([PhoneActionBar]).
 */
export function TaskHeader({
  task,
  now,
  jiraHref,
  actions,
  onAction,
  onBack,
  mode,
  running,
}: {
  task: DeliveryTask;
  now: NowState;
  jiraHref: string | undefined;
  actions: TaskActions;
  onAction: ActionHandler;
  onBack: () => void;
  mode: "phone" | "tablet" | "desktop";
  running: boolean;
}) {
  const repos = task.repoTargets.map((rt) => rt.repo);
  const keyLine: ReactNode = (
    <div className="flex flex-wrap items-center gap-x-2 gap-y-1.5 text-[13px] text-muted">
      <TaskKeyLabel task={task} jiraHref={jiraHref} className="font-semibold" />
      {repos.length > 0 && (
        <>
          <span aria-hidden="true">/</span>
          <span className="font-mono [overflow-wrap:anywhere]">{repos.length > 2 ? `${repos.length} repositories` : repos.join(", ")}</span>
        </>
      )}
      <SourceBadge task={task} />
      <span className={cn("inline-flex items-center gap-1.5 rounded-full px-2 text-xs font-semibold leading-5", PILL[now.tone])}>
        <span aria-hidden="true" className="h-[7px] w-[7px] rounded-full bg-current" />
        {now.label}
      </span>
      {task.externalRun && <ExternalRunChip run={task.externalRun} />}
      {running && <IdleBadge since={task.lastActivityAt ?? task.updatedAt} />}
    </div>
  );
  const title = (
    <h1 className={cn("font-bold tracking-tight text-fg [overflow-wrap:anywhere]", mode === "phone" ? "text-[19px] leading-[26px]" : "text-2xl")}>
      {task.summary ?? task.issueKey}
    </h1>
  );
  if (mode === "phone") {
    return (
      <header className="flex flex-col gap-1">
        <button type="button" onClick={onBack} className="-ml-1.5 inline-flex h-9 items-center gap-0.5 self-start font-medium text-link">
          <ChevronLeft className="h-5 w-5" aria-hidden="true" />
          Delivery
        </button>
        <div className="flex flex-col gap-1">
          {keyLine}
          {title}
        </div>
      </header>
    );
  }
  return (
    <header className="flex flex-wrap items-start gap-x-4 gap-y-3">
      <button
        type="button"
        onClick={onBack}
        aria-label="Back to Delivery"
        className="-ml-1 mt-0.5 grid h-9 w-9 shrink-0 place-items-center rounded-lg text-muted hover:bg-sunken hover:text-fg"
      >
        <ArrowLeft className="h-5 w-5" aria-hidden="true" />
      </button>
      <div className="flex min-w-0 flex-[1_1_420px] flex-col gap-1">
        {keyLine}
        {title}
      </div>
      <div className={cn("flex flex-wrap items-center gap-2", mode === "tablet" ? "basis-full pl-[52px]" : "shrink-0")}>
        {actions.secondary.map((a) => (
          <ActionButton key={a.id} action={a} onAction={onAction} />
        ))}
        {actions.primary && <ActionButton action={actions.primary} onAction={onAction} />}
        <MoreMenu items={actions.menu} onAction={onAction} phone={false} />
      </div>
    </header>
  );
}

/**
 * The phone's buttons, fixed at the bottom of the screen: the main one, the first secondary one (Request changes, most
 * often) and ⋯ with the rest — all 44 px.
 */
export function PhoneActionBar({ actions, onAction }: { actions: TaskActions; onAction: ActionHandler }) {
  const [first, ...rest] = actions.secondary;
  const menu = [...rest, ...actions.menu];
  return (
    <div className="fixed inset-x-0 bottom-0 z-30 flex gap-2 border-t border-border bg-surface px-4 pb-[max(16px,env(safe-area-inset-bottom))] pt-3 shadow-[0_-6px_16px_rgba(0,0,0,0.06)]">
      {first && <ActionButton action={first} onAction={onAction} tall wide />}
      {actions.primary && <ActionButton action={actions.primary} onAction={onAction} tall wide />}
      <MoreMenu items={menu} onAction={onAction} phone tall />
    </div>
  );
}
