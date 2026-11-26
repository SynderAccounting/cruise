import { useRef, useState, type ReactNode } from "react";
import * as Dialog from "@radix-ui/react-dialog";
import { Check, Lock, X } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import type { NotificationCatalog, NotificationChannelInfo } from "./api";
import {
  MAX_TEXT,
  SLACK,
  VIA,
  VIA_CHANNEL,
  channelOn,
  eventOf,
  messageProblem,
  overrideEntry,
  readsAnswerIn,
  roleLabel,
  sampleText,
  startingDestination,
  unknownFields,
  type Destination,
  type Message,
  type NotificationsModel,
} from "./model";
import { Badge, Switch } from "./parts";

/** What the panel edits: a message of the list, or a new one ([isNew]) that Apply adds. */
export interface PanelTarget {
  message: Message;
  isNew: boolean;
}

/**
 * The side panel (a bottom sheet on a phone) where one message is edited: 1 · When — its event, fixed for a built-in one,
 * and the phases of a phase's event; 2 · Text, with its event's fields to insert; 3 · Send to — each channel with whom it
 * mentions there; and a preview with sample values. Apply puts it into the page's changes (nothing is saved until Save
 * changes); Delete takes a message of the project's own away, Reset to built-in brings a built-in one back as it ships.
 */
export function MessagePanel({
  target,
  catalog,
  model,
  phone,
  onApply,
  onDelete,
  onReset,
  onClose,
}: {
  target: PanelTarget | null;
  catalog: NotificationCatalog;
  /** The page's value around the message: where an answer is read depends on its channels and the task's Slack channel. */
  model: NotificationsModel;
  phone: boolean;
  onApply: (message: Message) => void;
  onDelete: (id: string) => void;
  onReset: (id: string) => void;
  onClose: () => void;
}) {
  return (
    <Dialog.Root open={target !== null} onOpenChange={(open) => !open && onClose()}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-40 bg-black/40 dark:bg-black/70" />
        {target && (
          <Dialog.Content
            aria-describedby={undefined}
            // Back to the row's Edit (or Add message) that opened it: nothing else marks where the person was.
            onCloseAutoFocus={(event) => {
              event.preventDefault();
              (document.getElementById(`notification-edit-${target.message.id}`) ?? document.getElementById("notification-add"))?.focus();
            }}
            className={cn(
              "fixed z-50 flex flex-col bg-surface shadow-xl focus:outline-none",
              phone ? "inset-x-0 bottom-0 max-h-[92dvh] rounded-t-2xl" : "inset-y-0 right-0 w-[520px] max-w-full border-l border-gray-200",
            )}
          >
            <PanelBody
              key={target.message.id}
              target={target}
              catalog={catalog}
              model={model}
              phone={phone}
              onApply={onApply}
              onDelete={onDelete}
              onReset={onReset}
            />
          </Dialog.Content>
        )}
      </Dialog.Portal>
    </Dialog.Root>
  );
}

function PanelBody({
  target,
  catalog,
  model,
  phone,
  onApply,
  onDelete,
  onReset,
}: {
  target: PanelTarget;
  catalog: NotificationCatalog;
  model: NotificationsModel;
  phone: boolean;
  onApply: (message: Message) => void;
  onDelete: (id: string) => void;
  onReset: (id: string) => void;
}) {
  const [message, setMessage] = useState(target.message);
  const textRef = useRef<HTMLTextAreaElement>(null);
  const event = eventOf(catalog, message.event);
  const base = message.builtIn ? catalog.builtIns.find((item) => item.id === message.id) : undefined;
  // The message checked as the page would hold it once applied.
  const problem = messageProblem(message, { ...model, messages: model.messages.map((m) => (m.id === message.id ? message : m)) }, catalog);
  const unknown = unknownFields(message.text, event);
  const changedFromBuiltIn = !!base && (overrideEntry(target.message, base, catalog) !== null || overrideEntry(message, base, catalog) !== null);
  const fields = event?.fields ?? catalog.taskFields;
  const button = cn("rounded-lg px-4 text-sm", phone ? "h-11" : "h-9");
  const groups = [...new Set(catalog.events.map((item) => item.groupTitle))];

  const update = (change: Partial<Message>) => setMessage((current) => ({ ...current, ...change }));

  /** `{{name}}` where the cursor is (in place of what is selected), the cursor after it. */
  const insert = (name: string) => {
    const area = textRef.current;
    const token = `{{${name}}}`;
    const from = area?.selectionStart ?? message.text.length;
    const to = area?.selectionEnd ?? message.text.length;
    update({ text: message.text.slice(0, from) + token + message.text.slice(to) });
    requestAnimationFrame(() => {
      area?.focus();
      area?.setSelectionRange(from + token.length, from + token.length);
    });
  };

  const setDestination = (id: string, destination: Destination | null) => {
    const next = { ...message.to };
    if (destination) next[id] = destination;
    else delete next[id];
    update({ to: next });
  };

  const switchChannel = (channel: NotificationChannelInfo, on: boolean) =>
    setDestination(channel.id, on ? startingDestination(message.to, channel, catalog) : null);

  return (
    <>
      {phone && <span aria-hidden="true" className="mx-auto mt-2 h-1 w-10 shrink-0 rounded-full bg-gray-300" />}
      <div className="flex items-start gap-3 border-b border-gray-200 py-4 pl-5 pr-3">
        <div className="flex min-w-0 flex-1 flex-col gap-1">
          <div className="flex flex-wrap items-center gap-2">
            <Dialog.Title className="text-[17px] font-semibold text-gray-900">{target.isNew ? "New message" : (event?.title ?? message.event)}</Dialog.Title>
            <Badge tone={message.builtIn ? "gray" : "blue"}>{message.builtIn ? "Built-in" : "Custom"}</Badge>
          </div>
          {event && <p className="text-[13px] leading-snug text-gray-600">{event.description}</p>}
        </div>
        <Dialog.Close aria-label="Close" className="grid h-11 w-11 shrink-0 place-items-center rounded-lg text-gray-600 hover:bg-gray-100 hover:text-gray-900">
          <X className="h-5 w-5" aria-hidden="true" />
        </Dialog.Close>
      </div>

      <div className="min-h-0 flex-1 space-y-5 overflow-y-auto px-5 py-4">
        <div className="flex items-center gap-3">
          <div className="min-w-0 flex-1">
            <p className="text-sm font-medium text-gray-900">Send this message</p>
            <p className="text-[13px] text-gray-600">Off: nothing goes out for it, and what it says stays for later.</p>
          </div>
          <Switch on={message.enabled} onChange={(enabled) => update({ enabled })} label="Send this message" touch={phone} />
        </div>

        <Step title="1 · When">
          {message.builtIn ? (
            <p className="text-sm text-gray-900">
              {event?.title ?? message.event} <span className="text-[13px] text-gray-600">— a built-in message stays on its event.</span>
            </p>
          ) : (
            <>
              <label htmlFor="notification-event" className="sr-only">
                Event
              </label>
              <select
                id="notification-event"
                value={message.event}
                onChange={(e) => {
                  const next = eventOf(catalog, e.target.value);
                  update({ event: e.target.value, phases: next?.byPhase ? message.phases : [] });
                }}
                className={cn("input", phone && "h-11")}
              >
                <option value="" disabled>
                  Choose an event…
                </option>
                {groups.map((group) => (
                  <optgroup key={group} label={group}>
                    {catalog.events
                      .filter((item) => item.groupTitle === group)
                      .map((item) => (
                        <option key={item.id} value={item.id}>
                          {item.title}
                        </option>
                      ))}
                  </optgroup>
                ))}
              </select>
            </>
          )}
          {event?.byPhase && (
            <fieldset className="mt-2">
              <legend className="text-[13px] text-gray-700">Only in these phases — none ticked: every phase</legend>
              <div className="mt-1.5 flex flex-wrap gap-2">
                {catalog.phases.map((phase) => {
                  const checked = message.phases.includes(phase.value);
                  return (
                    <label key={phase.value} className={cn("inline-flex cursor-pointer items-center gap-2 rounded-lg border border-gray-200 px-2.5 text-[13px] text-gray-800", phone ? "h-11" : "h-8")}>
                      <input
                        type="checkbox"
                        checked={checked}
                        onChange={() =>
                          update({
                            phases: catalog.phases.map((p) => p.value).filter((value) => (value === phase.value ? !checked : message.phases.includes(value))),
                          })
                        }
                        className="h-4 w-4 accent-blue-600"
                      />
                      {phase.label}
                    </label>
                  );
                })}
              </div>
            </fieldset>
          )}
        </Step>

        <Step title="2 · Text" htmlFor="notification-text">
          <textarea
            id="notification-text"
            ref={textRef}
            value={message.text}
            onChange={(e) => update({ text: e.target.value })}
            rows={5}
            spellCheck={false}
            aria-invalid={unknown.length > 0 || message.text.length > MAX_TEXT}
            aria-describedby="notification-text-help"
            className="input resize-y font-mono text-[13px] leading-relaxed"
          />
          <div id="notification-text-help" className="flex flex-wrap items-center justify-between gap-2 text-xs">
            <span className="text-gray-600">Insert a field where the cursor is:</span>
            <span className={cn("tabular-nums", message.text.length > MAX_TEXT ? "font-semibold text-red-700" : "text-gray-500")}>
              {message.text.length} / {MAX_TEXT}
            </span>
          </div>
          <div className="flex flex-wrap gap-1.5">
            {fields.map((name) => (
              <button
                key={name}
                type="button"
                onClick={() => insert(name)}
                className={cn("rounded-full bg-gray-100 px-2.5 font-mono text-xs text-gray-800 hover:bg-gray-200", phone ? "h-9" : "h-6")}
              >
                {`{{${name}}}`}
              </button>
            ))}
          </div>
          {unknown.length > 0 && (
            <p role="alert" className="text-xs font-medium text-red-700">
              {unknown.map((name) => `{{${name}}}`).join(", ")} {unknown.length === 1 ? "is not a field" : "are not fields"} of{" "}
              {event ? `"${event.title}"` : "any event yet — choose the event first"}.
            </p>
          )}
          {base && message.text !== base.text && (
            <button type="button" onClick={() => update({ text: base.text })} className="self-start text-xs font-medium text-link hover:underline">
              Reset to built-in text
            </button>
          )}
        </Step>

        <Step title="3 · Send to">
          {catalog.channels.map((channel) => (
            <ChannelBlock
              key={channel.id}
              channel={channel}
              message={message}
              catalog={catalog}
              model={model}
              phone={phone}
              question={!!event?.question}
              onSwitch={(on) => switchChannel(channel, on)}
              onChange={(destination) => setDestination(channel.id, destination)}
            />
          ))}
        </Step>

        <Step title="Preview">
          <Preview message={message} catalog={catalog} />
        </Step>
      </div>

      <div className="border-t border-gray-200 px-5 py-3">
        {problem && (
          <p role="status" className="mb-2 flex items-start gap-1.5 text-xs font-medium text-amber-800 dark:text-amber-300">
            <Lock className="mt-px h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{problem}</span>
          </p>
        )}
        <div className="flex flex-wrap items-center gap-2">
          {!message.builtIn && !target.isNew && (
            <button type="button" onClick={() => onDelete(message.id)} className={cn(button, "border border-red-200 font-medium text-red-700 hover:bg-red-50")}>
              Delete
            </button>
          )}
          {base && changedFromBuiltIn && (
            <button type="button" onClick={() => onReset(message.id)} className={cn(button, "border border-gray-300 font-medium text-gray-800 hover:bg-gray-50")}>
              Reset to built-in
            </button>
          )}
          <span className="ml-auto flex gap-2">
            <Dialog.Close type="button" className={cn(button, "border border-gray-300 bg-surface font-medium text-gray-800 hover:bg-gray-50")}>
              Cancel
            </Dialog.Close>
            <button type="button" disabled={!!problem} onClick={() => onApply(message)} className={cn(button, "bg-fg font-semibold text-surface disabled:opacity-50")}>
              Apply
            </button>
          </span>
        </div>
      </div>
    </>
  );
}

function Step({ title, htmlFor, children }: { title: string; htmlFor?: string; children: ReactNode }) {
  const heading = "text-xs font-semibold uppercase tracking-wide text-gray-600";
  return (
    <div className="flex flex-col gap-2">
      {htmlFor ? (
        <label htmlFor={htmlFor} className={heading}>
          {title}
        </label>
      ) : (
        <span className={heading}>{title}</span>
      )}
      {children}
    </div>
  );
}

/** Why a built-in message's channel cannot be taken off. */
function fixedWhy(destination: Destination | undefined): string {
  return destination?.mention.includes("OWNER") ? "Always told to the owner" : "Always sent here";
}

/**
 * Why an answer given in Slack is not read, for a question sent there; null where it is. A channel off for the project
 * says so by itself.
 */
function unreadWhy(channel: string, destination: Destination, model: NotificationsModel): string | null {
  if (channel !== SLACK || !channelOn(model, channel)) return null;
  if ((destination.options[VIA] || VIA_CHANNEL) !== VIA_CHANNEL) return "An answer to a direct message is not read: send it to the task's channel.";
  if (!model.slackChannel.enabled) return "The project opens no task channel, so this goes as a direct message and its answer is not read.";
  if (!model.slackChannel.answers) return "Answers given in the task's channel are not counted: Task channel in Slack.";
  return null;
}

/** One channel of Send to: its switch, its options (Slack's To), whom it mentions, and whether an answer is read there. */
function ChannelBlock({
  channel,
  message,
  catalog,
  model,
  phone,
  question,
  onSwitch,
  onChange,
}: {
  channel: NotificationChannelInfo;
  message: Message;
  catalog: NotificationCatalog;
  model: NotificationsModel;
  phone: boolean;
  question: boolean;
  onSwitch: (on: boolean) => void;
  onChange: (destination: Destination) => void;
}) {
  const destination = message.to[channel.id];
  const on = !!destination;
  const fixed = message.fixed.includes(channel.id);
  // A channel that is not connected can be taken off a message, never put on one.
  const blocked = fixed || (!on && !channel.connected);
  const why = fixed ? fixedWhy(destination) : !channel.connected ? (channel.why ?? `${channel.title} is not connected`) : null;
  const whyId = `notification-${channel.id}-why`;
  const reads = on && question && readsAnswerIn(model, channel.id, destination);
  const unread = on && question && !reads ? unreadWhy(channel.id, destination, model) : null;
  const control = cn("rounded-lg border border-control-border bg-surface px-2.5 text-[13px] text-gray-900 disabled:cursor-not-allowed disabled:opacity-60", phone ? "h-11" : "h-8");

  return (
    <div className={cn("flex flex-col gap-2 rounded-xl border border-gray-200 px-3 py-2.5", !on && "bg-surface-2")}>
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
        <Switch on={on} onChange={onSwitch} label={`Send to ${channel.title}`} disabled={blocked} touch={phone} describedBy={why ? whyId : undefined} />
        <span className="text-sm font-medium text-gray-900">{channel.title}</span>
        {why && (
          <span id={whyId} className="ml-auto flex items-center gap-1 text-xs font-medium text-gray-600">
            <Lock className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            {why}
          </span>
        )}
      </div>
      {on && !channelOn(model, channel.id) && (
        <p className="text-xs text-gray-600">Off for the project under Channels: nothing goes here until it is switched on there.</p>
      )}
      {on &&
        channel.options.map((option) => (
          <label key={option.name} className="flex flex-wrap items-center gap-2 text-[13px] text-gray-700">
            <span className="w-16 shrink-0">{option.label}</span>
            <select
              value={destination.options[option.name] ?? ""}
              disabled={fixed}
              onChange={(e) => onChange({ ...destination, options: { ...destination.options, [option.name]: e.target.value } })}
              className={cn(control, "min-w-0 flex-[1_1_180px]")}
            >
              {option.values.map((value) => (
                <option key={value.value} value={value.value}>
                  {value.label}
                </option>
              ))}
            </select>
          </label>
        ))}
      {on && channel.roles.length > 0 && (
        <fieldset className="flex flex-wrap items-center gap-2 text-[13px] text-gray-700">
          <legend className="sr-only">Mention in {channel.title}</legend>
          <span aria-hidden="true" className="w-16 shrink-0">
            Mention
          </span>
          {channel.roles.map((role) => {
            const checked = destination.mention.includes(role);
            return (
              <label
                key={role}
                className={cn(
                  "inline-flex items-center gap-2 rounded-lg border border-gray-200 px-2.5",
                  phone ? "h-11" : "h-8",
                  fixed ? "cursor-not-allowed opacity-60" : "cursor-pointer",
                )}
              >
                <input
                  type="checkbox"
                  checked={checked}
                  disabled={fixed}
                  onChange={() =>
                    onChange({ ...destination, mention: channel.roles.filter((r) => (r === role ? !checked : destination.mention.includes(r))) })
                  }
                  className="h-4 w-4 accent-blue-600"
                />
                {roleLabel(catalog, role)}
              </label>
            );
          })}
        </fieldset>
      )}
      {reads && (
        <p className="flex items-center gap-1.5 text-xs font-medium text-green-700">
          <Check className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          The answer is read here
        </p>
      )}
      {unread && <p className="text-xs text-gray-600">{unread}</p>}
    </div>
  );
}

/** The message as each channel it goes to would show it, with sample values in its fields. */
function Preview({ message, catalog }: { message: Message; catalog: NotificationCatalog }) {
  const channels = catalog.channels.filter((channel) => message.to[channel.id]);
  if (message.text.trim() === "") return <p className="text-[13px] text-gray-500">Type the text to see it here.</p>;
  if (channels.length === 0) return <p className="text-[13px] text-gray-500">Switch a channel on to see the message there.</p>;
  const text = sampleText(message.text);
  return (
    <div className="flex flex-col gap-2">
      {channels.map((channel) => {
        const destination = message.to[channel.id];
        const where = channel.options
          .map((option) => option.values.find((value) => value.value === destination.options[option.name])?.label)
          .filter(Boolean)
          .join(" · ");
        return (
          <div key={channel.id} className="rounded-lg border border-gray-200 bg-surface-2 px-3 py-2.5 text-[13px] leading-relaxed">
            <p className="text-xs font-semibold text-gray-700">
              {channel.title}
              {where && ` · ${where}`}
            </p>
            <p className="mt-1 whitespace-pre-wrap break-words text-gray-900">
              {destination.mention.map((role) => (
                <span key={role} className="mr-1 rounded bg-accent-soft px-1 font-medium text-link">
                  @{roleLabel(catalog, role)}
                </span>
              ))}
              {text}
            </p>
          </div>
        );
      })}
    </div>
  );
}
