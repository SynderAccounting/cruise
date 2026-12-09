import { Fragment, useMemo, useState, type ReactNode } from "react";
import type { To } from "react-router-dom";
import { AlertTriangle, Lock, Plus } from "lucide-react";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { cn } from "@/shared/ui/utils";
import type { SettingsViewEntry } from "../api";
import { ViewStatus } from "../ViewStatus";
import type { WorkspaceSection } from "../workspace/sections";
import { Segmented } from "../workspace/SettingsSection";
import type { SettingsDraft } from "../workspace/useSettingsDraft";
import type { NotificationCatalog } from "./api";
import { useNotificationCatalog } from "./hooks";
import { MessagePanel, type PanelTarget } from "./MessagePanel";
import {
  NOTIFICATIONS_KEY,
  SLACK,
  builtInMessage,
  channelOf,
  channelOn,
  eventOf,
  groupMessages,
  messageProblem,
  newMessage,
  overrideEntry,
  parseNotifications,
  roleLabel,
  serializeNotifications,
  type Message,
  type NotificationsModel,
} from "./model";
import { Badge, Card, Chip, Dot, Row, SetUpLink, Switch, type CardProps } from "./parts";
import { SlackChannelCard } from "./SlackChannelCard";

/** How a chip names a channel's choice: "Slack · task channel", "Slack · DM"; any other choice by its own label. */
const SHORT_CHOICES: Record<string, string> = { CHANNEL: "task channel", DM: "DM" };

/**
 * Project settings → Notifications: the channels Cruise writes to, its messages — each a rule: on an event, this text
 * to these channels, mentioning these people in each — with a panel to edit one or add one, the task's Slack
 * channel, and the section's other settings ([field]: a setting's row as the page draws it). Every list comes from the
 * catalog, so a channel Cruise gains shows up here by itself. A change goes into the page's changes and waits for Save
 * changes, as everywhere on the page.
 */
export function NotificationsSection({
  section,
  draft,
  field,
  organization,
  linkTo,
}: {
  section: WorkspaceSection;
  draft: SettingsDraft;
  field: (key: string, first?: boolean) => ReactNode;
  organization: string;
  /** Where Set up leads for a connection's section; null when the person has no way there. */
  linkTo: (sectionId: string) => To | null;
}) {
  const catalog = useNotificationCatalog();
  const entry = section.entries.find((item) => item.key === NOTIFICATIONS_KEY);
  const others = section.entries.filter((item) => item.key !== NOTIFICATIONS_KEY);
  return (
    <>
      {entry &&
        (catalog.data ? (
          <NotificationsEditor entry={entry} draft={draft} catalog={catalog.data} organization={organization} linkTo={linkTo} />
        ) : (
          <ViewStatus error={catalog.error} retry={() => void catalog.refetch()} what="the notifications catalog" />
        ))}
      {others.length > 0 && (
        <div className="rounded-xl border border-gray-200 bg-surface">
          {others.map((item, index) => (
            <Fragment key={item.key}>{field(item.key, index === 0)}</Fragment>
          ))}
        </div>
      )}
    </>
  );
}

function NotificationsEditor({
  entry,
  draft,
  catalog,
  organization,
  linkTo,
}: {
  entry: SettingsViewEntry;
  draft: SettingsDraft;
  catalog: NotificationCatalog;
  organization: string;
  linkTo: (sectionId: string) => To | null;
}) {
  const touch = useShellMode() === "phone";
  const state = draft.state(entry);
  const { model, problem } = useMemo(() => parseNotifications(state.value, catalog), [state.value, catalog]);
  const start = useMemo(() => parseNotifications(state.before, catalog).model, [state.before, catalog]);
  const [editing, setEditing] = useState<PanelTarget | null>(null);
  const disabled = state.readOnly;

  /** [next] into the page's changes; back where it started, the change goes. */
  const commit = (next: NotificationsModel) => {
    const value = serializeNotifications(next, catalog);
    draft.setValue(entry, value === serializeNotifications(start, catalog) ? state.before : value);
  };

  const apply = (message: Message) => {
    const known = model.messages.some((m) => m.id === message.id);
    commit({ ...model, messages: known ? model.messages.map((m) => (m.id === message.id ? message : m)) : [...model.messages, message] });
    setEditing(null);
  };
  const remove = (id: string) => {
    commit({ ...model, messages: model.messages.filter((m) => m.id !== id) });
    setEditing(null);
  };
  const reset = (id: string) => {
    const base = catalog.builtIns.find((item) => item.id === id);
    if (base) commit({ ...model, messages: model.messages.map((m) => (m.id === id ? builtInMessage(base, catalog) : m)) });
    setEditing(null);
  };

  return (
    // Where the search's pick of this setting lands.
    <div id={`field-${NOTIFICATIONS_KEY}`} tabIndex={-1} className="flex scroll-mt-24 flex-col gap-[clamp(12px,calc(var(--row-py)*1.4),20px)] outline-none">
      <OriginNote entry={entry} draft={draft} organization={organization} />
      {problem && <Note tone="amber">{problem}</Note>}
      {state.error && (
        <p role="alert" className="text-sm font-medium text-red-700">
          {state.error}
        </p>
      )}
      <ChannelsCard model={model} start={start} catalog={catalog} disabled={disabled} touch={touch} organization={organization} linkTo={linkTo} onChange={commit} />
      <MessagesCard model={model} start={start} catalog={catalog} disabled={disabled} touch={touch} onEdit={setEditing} />
      {channelOf(catalog, SLACK) && (
        <SlackChannelCard model={model} start={start} catalog={catalog} disabled={disabled} touch={touch} organization={organization} linkTo={linkTo} onChange={commit} />
      )}
      <MessagePanel
        target={editing}
        catalog={catalog}
        model={model}
        phone={touch}
        onApply={apply}
        onDelete={remove}
        onReset={reset}
        onClose={() => setEditing(null)}
      />
    </div>
  );
}

/** Where the value comes from when it is not only the project's: the organization's default, a reset waiting, who changes it. */
function OriginNote({ entry, draft, organization }: { entry: SettingsViewEntry; draft: SettingsDraft; organization: string }) {
  const state = draft.state(entry);
  const link = "ml-1 font-medium text-link hover:underline";
  if (state.readOnlyNote) return <Note tone="gray">{state.readOnlyNote}.</Note>;
  if (state.orgManaged) return <Note tone="gray">Changed by an organization manager.</Note>;
  if (state.resetPending) {
    return (
      <Note tone="gray">
        Back to {organization}'s notifications once the changes are saved.
        <button type="button" onClick={() => draft.undoReset(entry)} className={link}>
          Undo
        </button>
      </Note>
    );
  }
  if (state.canReset) {
    return (
      <Note tone="gray">
        This project has notifications of its own; {organization} sets them for its projects too.
        <button type="button" onClick={() => draft.reset(entry)} className={link}>
          Reset to {organization}
        </button>
      </Note>
    );
  }
  if (state.fromOrganization && !state.own && !state.dirty) return <Note tone="gray">These are {organization}'s; a change here makes them this project's own.</Note>;
  return null;
}

function Note({ tone, children }: { tone: "gray" | "amber"; children: ReactNode }) {
  return (
    <div
      role="note"
      className={cn(
        "flex items-start gap-2.5 rounded-xl border px-4 py-3 text-[13px] leading-relaxed",
        tone === "amber" ? "border-changed-border bg-changed-soft text-gray-800" : "border-gray-200 bg-surface text-gray-700",
      )}
    >
      {tone === "amber" && <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-changed" aria-hidden="true" />}
      <div className="min-w-0 flex-1">{children}</div>
    </div>
  );
}


/** Every channel of the registry: whether it is connected, and the project's switch of it. */
function ChannelsCard({
  model,
  start,
  catalog,
  disabled,
  touch,
  organization,
  linkTo,
  onChange,
}: CardProps & { organization: string; linkTo: (sectionId: string) => To | null; onChange: (next: NotificationsModel) => void }) {
  return (
    <Card id="notifications-channels" title="Channels" description="Every connection Cruise can tell people through is listed by itself. A channel switched off gets no message of this project.">
      {catalog.channels.map((channel) => {
        const on = channelOn(model, channel.id);
        const whyId = `notification-channel-${channel.id}-why`;
        return (
          <Row key={channel.id}>
            <div className="min-w-0 flex-[1_1_240px]">
              <div className="flex flex-wrap items-center gap-2 text-[length:var(--label-size)] font-medium text-gray-900">
                <Dot on={channel.connected} />
                {channel.title}
                {!channel.connected && <Badge tone="off">Not connected</Badge>}
              </div>
              <p className="mt-0.5 text-[length:var(--help-size)] leading-snug text-gray-600">{channel.description}</p>
              {!channel.connected && (
                <p id={whyId} className="mt-1 flex items-start gap-1.5 text-xs font-medium text-amber-800 dark:text-amber-300">
                  <Lock className="mt-px h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  <span>{channel.why ?? `${channel.title} is not connected`}: no message goes there until it is.</span>
                </p>
              )}
            </div>
            <div className="flex items-center gap-3">
              {!channel.connected && <SetUpLink to={linkTo(channel.connectionSection)} organization={organization} touch={touch} />}
              <Switch
                on={channel.connected && on}
                label={`Send messages to ${channel.title}`}
                disabled={disabled || !channel.connected}
                changed={on !== channelOn(start, channel.id)}
                describedBy={channel.connected ? undefined : whyId}
                touch={touch}
                onChange={(next) => onChange({ ...model, channels: { ...model.channels, [channel.id]: next } })}
              />
            </div>
          </Row>
        );
      })}
    </Card>
  );
}

/** The messages, built-in and the project's own, under their event's group: a filter by channel, Add message, Edit. */
function MessagesCard({ model, start, catalog, disabled, touch, onEdit }: CardProps & { onEdit: (target: PanelTarget) => void }) {
  const [filter, setFilter] = useState("all");
  const builtIns = model.messages.filter((m) => m.builtIn).length;
  const custom = model.messages.length - builtIns;
  const shown = filter === "all" ? model.messages : model.messages.filter((m) => m.to[filter]);
  const before = new Map(start.messages.map((m) => [m.id, JSON.stringify(m)]));
  const kept = model.kept.length;

  return (
    <Card
      id="notifications-messages"
      title="Messages"
      description={
        <>
          {builtIns} built-in · {custom} custom. The built-in ones are what Cruise sends with no settings: change them, switch them off, or add your own on any
          event.
        </>
      }
    >
      <div className="flex flex-wrap items-center gap-2.5 px-[var(--row-px)] pb-3">
        <div className={cn("max-w-full overflow-x-auto", touch && "w-full")}>
          <Segmented
            label="Show messages for"
            grow={touch}
            touch={touch}
            value={filter}
            onChange={setFilter}
            options={[
              { id: "all", label: "All", count: model.messages.length },
              ...catalog.channels.map((channel) => ({ id: channel.id, label: channel.title, count: model.messages.filter((m) => m.to[channel.id]).length })),
            ]}
          />
        </div>
        <button
          id="notification-add"
          type="button"
          disabled={disabled}
          onClick={() => onEdit({ message: newMessage(model), isNew: true })}
          className={cn(
            "inline-flex items-center justify-center gap-1.5 rounded-lg bg-accent px-3 text-[13px] font-semibold text-white hover:opacity-90 disabled:opacity-50",
            touch ? "h-11 w-full" : "ml-auto h-8",
          )}
        >
          <Plus className="h-3.5 w-3.5" aria-hidden="true" />
          Add message
        </button>
      </div>
      {kept > 0 && (
        <p className="border-t border-gray-100 px-[var(--row-px)] py-2 text-xs text-gray-600">
          {kept === 1 ? "1 saved message names" : `${kept} saved messages name`} an event or a form this page does not know; kept as {kept === 1 ? "it is" : "they are"}.
        </p>
      )}
      {shown.length === 0 && <p className="border-t border-gray-100 px-[var(--row-px)] py-3 text-sm text-gray-500">No message goes there yet.</p>}
      {groupMessages(shown, catalog).map((group) => (
        <Fragment key={group.title}>
          <h4 className="border-t border-gray-100 px-[var(--row-px)] pb-1 pt-3 text-[11px] font-semibold uppercase tracking-wider text-gray-600">{group.title}</h4>
          {group.messages.map((message) => (
            <MessageRow
              key={message.id}
              message={message}
              model={model}
              catalog={catalog}
              edited={before.get(message.id) !== JSON.stringify(message)}
              disabled={disabled}
              touch={touch}
              onEdit={() => onEdit({ message, isNew: false })}
            />
          ))}
        </Fragment>
      ))}
    </Card>
  );
}

function MessageRow({
  message,
  model,
  catalog,
  edited,
  disabled,
  touch,
  onEdit,
}: {
  message: Message;
  model: NotificationsModel;
  catalog: NotificationCatalog;
  /** Changed on this page and not saved yet. */
  edited: boolean;
  disabled: boolean;
  touch: boolean;
  onEdit: () => void;
}) {
  const event = eventOf(catalog, message.event);
  const base = message.builtIn ? catalog.builtIns.find((item) => item.id === message.id) : undefined;
  const changed = !!base && overrideEntry({ ...message, enabled: true }, base, catalog) !== null;
  const problem = messageProblem(message, model, catalog);
  const phases = message.phases.map((phase) => catalog.phases.find((p) => p.value === phase)?.label ?? phase);
  return (
    <Row className={cn(edited && "bg-changed-soft/40")}>
      <div className="min-w-0 flex-[1_1_240px]">
        <div className="flex flex-wrap items-center gap-2 text-[length:var(--label-size)] font-medium text-gray-900">
          {event?.title ?? message.event}
          <Badge tone={message.builtIn ? "gray" : "blue"}>{message.builtIn ? "Built-in" : "Custom"}</Badge>
          {changed && <Badge>Changed</Badge>}
          {!message.enabled && <Badge tone="off">Off</Badge>}
          {edited && <Badge tone="changed">edited</Badge>}
        </div>
        <p className="mt-0.5 text-[length:var(--help-size)] leading-snug text-gray-600">
          {event?.description}
          {phases.length > 0 && ` · only in ${phases.join(", ")}`}
        </p>
        {problem && (
          <p className="mt-1 flex items-start gap-1.5 text-xs font-medium text-red-700">
            <AlertTriangle className="mt-px h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{problem}</span>
          </p>
        )}
      </div>
      <div className={cn("flex flex-wrap items-center gap-1.5", touch && "basis-full")}>
        <Destinations message={message} model={model} catalog={catalog} />
      </div>
      <button
        id={`notification-edit-${message.id}`}
        type="button"
        disabled={disabled}
        onClick={onEdit}
        aria-label={`Edit ${event?.title ?? message.event}${message.builtIn ? "" : " (custom)"}`}
        className={cn("shrink-0 rounded-lg border border-gray-300 bg-surface px-3 text-[13px] font-medium text-gray-900 hover:bg-gray-50 disabled:opacity-50", touch ? "h-11" : "h-8")}
      >
        Edit
      </button>
    </Row>
  );
}

/** The channels a message goes to, each followed by whom it mentions there; a channel it cannot reach now struck through. */
function Destinations({ message, model, catalog }: { message: Message; model: NotificationsModel; catalog: NotificationCatalog }) {
  if (!message.enabled) return <Chip>Not sent</Chip>;
  const ids = catalog.channels.map((channel) => channel.id).filter((id) => message.to[id]);
  if (ids.length === 0) return <Chip>No channel</Chip>;
  return (
    <>
      {ids.map((id) => {
        const channel = channelOf(catalog, id)!;
        const destination = message.to[id];
        const choice = channel.options
          .map((option) => {
            const value = destination.options[option.name];
            return SHORT_CHOICES[value] ?? option.values.find((v) => v.value === value)?.label;
          })
          .filter(Boolean)
          .join(" · ");
        const why = !channel.connected ? (channel.why ?? `${channel.title} is not connected`) : !channelOn(model, id) ? `${channel.title} is off for the project` : undefined;
        return (
          <Fragment key={id}>
            <Chip dim={!!why} title={why}>
              {channel.title}
              {choice && ` · ${choice}`}
              {why && <span className="sr-only"> — {why}</span>}
            </Chip>
            {destination.mention.map((role) => (
              <Chip key={role} mention>
                @ {roleLabel(catalog, role)}
              </Chip>
            ))}
          </Fragment>
        );
      })}
    </>
  );
}

/** The task's Slack channel ([SlackChannelCard]): whether the project opens one, who sees it, whom it invites, how people ask there. */
