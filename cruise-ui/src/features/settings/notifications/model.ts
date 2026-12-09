import type { BuiltInMessageInfo, NotificationCatalog, NotificationChannelInfo, NotificationEventInfo } from "./api";

/**
 * `delivery.notifications` as the Notifications section edits it. The stored value holds the project's changes only —
 * switches of channels, a built-in message's changed fields under its id, the project's own messages (`c-…`), the task's
 * Slack channel — and the section works on the messages as they apply: read, the changes are laid over the catalog's
 * built-in messages; written, only what differs from them is kept, in a stable order.
 */

export const NOTIFICATIONS_KEY = "delivery.notifications";

/** The longest text a message may have. */
export const MAX_TEXT = 2000;

/** The id of a project's own message. */
const CUSTOM_ID = /^c-[A-Za-z0-9-]{1,40}$/;

/** `{{name}}` in a message's text, as the server reads it. */
const PLACEHOLDER = /\{\{\s*([A-Za-z][A-Za-z0-9]*)\s*\}\}/g;

/** The channels Cruise reads an answer back from: a comment on the Jira issue, a reply in the task's Slack channel. */
export const JIRA = "JIRA";
export const SLACK = "SLACK";

/** Slack's "To", and its value for the task's channel. */
export const VIA = "via";
export const VIA_CHANNEL = "CHANNEL";

/** The person a question is for: invited into the task's channel whatever the project ticks. */
export const ASKED = "ASKED";

/** What a message does in one channel: whom it mentions there, and the channel's own choices (Slack's "To"). */
export interface Destination {
  mention: string[];
  options: Record<string, string>;
}

/** One message of the project as it applies: a built-in one with the project's changes, or one of its own. */
export interface Message {
  id: string;
  builtIn: boolean;
  event: string;
  text: string;
  enabled: boolean;
  /** The phases a phase's event sends it in; none: every phase. */
  phases: string[];
  to: Record<string, Destination>;
  /** Channels a built-in message always goes to. */
  fixed: string[];
}

export type ChannelVisibility = "PUBLIC" | "PRIVATE";

export interface SlackChannelSettings {
  enabled: boolean;
  invite: string[];
  answers: boolean;
  /** Who sees the channel: everyone in the workspace, or only the people invited. */
  visibility: ChannelVisibility;
  /** The words that, posted alone in the channel, ask Cruise for the task's status; lower case. */
  statusWords: string[];
}

export interface NotificationsModel {
  /** The channels the project names; one it does not name is on. */
  channels: Record<string, boolean>;
  /** The built-in messages in the catalog's order, then the project's own. */
  messages: Message[];
  slackChannel: SlackChannelSettings;
  /** Message entries the page cannot read — an event Cruise no longer has, say: kept as they are. */
  kept: unknown[];
  /** Any other part of the value: kept as it is. */
  rest: Record<string, unknown>;
}

export const DEFAULT_SLACK_CHANNEL: SlackChannelSettings = {
  enabled: false,
  invite: ["OWNER", "ASSIGNEE", "PRODUCT_OWNER", "QA"],
  answers: true,
  visibility: "PUBLIC",
  statusWords: ["status", "info"],
};

const TOP_KEYS = new Set(["channels", "messages", "slackChannel"]);

type Json = Record<string, unknown>;

const isObject = (value: unknown): value is Json => typeof value === "object" && value !== null && !Array.isArray(value);

const strings = (value: unknown): string[] | undefined =>
  Array.isArray(value) ? [...new Set(value.filter((item): item is string => typeof item === "string"))] : undefined;

/** [values] in the order of [order]; one it does not name goes after, as it came. */
function ordered(values: string[], order: string[]): string[] {
  const rank = (value: string) => {
    const at = order.indexOf(value);
    return at === -1 ? order.length : at;
  };
  return [...values].sort((a, b) => rank(a) - rank(b));
}

export const channelOf = (catalog: NotificationCatalog, id: string) => catalog.channels.find((channel) => channel.id === id);

export const eventOf = (catalog: NotificationCatalog, id: string) => catalog.events.find((event) => event.id === id);

export function roleLabel(catalog: NotificationCatalog, role: string): string {
  return catalog.roles.find((item) => item.value === role)?.label ?? role;
}

/** [raw] as a destination of [channel]: the mentions the channel can make, each of its options a value it offers (else its first). */
export function destinationOf(raw: unknown, channel: NotificationChannelInfo | undefined): Destination {
  const given = isObject(raw) ? raw : {};
  const mention = strings(given.mention) ?? [];
  if (!channel) {
    // A channel the registry does not have (any more): its destination stays as it is.
    const options = Object.fromEntries(Object.entries(given).filter((pair): pair is [string, string] => pair[0] !== "mention" && typeof pair[1] === "string"));
    return { mention, options };
  }
  const options: Record<string, string> = {};
  for (const option of channel.options) {
    const value = given[option.name];
    options[option.name] = typeof value === "string" && option.values.some((v) => v.value === value) ? value : (option.values[0]?.value ?? "");
  }
  return { mention: channel.roles.filter((role) => mention.includes(role)), options };
}

function destinationsOf(raw: unknown, catalog: NotificationCatalog): Record<string, Destination> {
  if (!isObject(raw)) return {};
  return Object.fromEntries(Object.entries(raw).map(([id, given]) => [id, destinationOf(given, channelOf(catalog, id))]));
}

function phasesOf(raw: unknown, event: NotificationEventInfo | undefined, catalog: NotificationCatalog): string[] {
  if (!event?.byPhase) return [];
  const known = catalog.phases.map((phase) => phase.value);
  return ordered((strings(raw) ?? []).filter((phase) => known.includes(phase)), known);
}

/** A built-in message as Cruise sends it with no settings. */
export function builtInMessage(base: BuiltInMessageInfo, catalog: NotificationCatalog): Message {
  return { id: base.id, builtIn: true, event: base.event, text: base.text, enabled: true, phases: [], to: destinationsOf(base.to, catalog), fixed: base.fixed };
}

/** Every channel and built-in message as Cruise ships them: the value of a project that changed nothing. */
export function defaultModel(catalog: NotificationCatalog): NotificationsModel {
  return { channels: {}, messages: catalog.builtIns.map((base) => builtInMessage(base, catalog)), slackChannel: { ...DEFAULT_SLACK_CHANNEL }, kept: [], rest: {} };
}

/** A built-in message with the project's changes; its fixed channels stay as they are. Null when the entry cannot be read. */
function overridden(base: BuiltInMessageInfo, entry: Json, catalog: NotificationCatalog): Message | null {
  if (typeof entry.event === "string" && entry.event !== base.event) return null;
  const message = builtInMessage(base, catalog);
  const fixed = Object.fromEntries(Object.entries(message.to).filter(([id]) => base.fixed.includes(id)));
  return {
    ...message,
    text: typeof entry.text === "string" && entry.text.trim() !== "" ? entry.text : message.text,
    to: isObject(entry.to) ? { ...destinationsOf(entry.to, catalog), ...fixed } : message.to,
    enabled: typeof entry.enabled === "boolean" ? entry.enabled : true,
    phases: phasesOf(entry.phases, eventOf(catalog, base.event), catalog),
  };
}

/** One of the project's own messages; null when the entry cannot be read. */
function own(id: string, entry: Json, catalog: NotificationCatalog): Message | null {
  const event = typeof entry.event === "string" ? eventOf(catalog, entry.event) : undefined;
  if (!CUSTOM_ID.test(id) || !event || typeof entry.text !== "string" || entry.text.trim() === "") return null;
  return {
    id,
    builtIn: false,
    event: event.id,
    text: entry.text,
    enabled: typeof entry.enabled === "boolean" ? entry.enabled : true,
    phases: phasesOf(entry.phases, event, catalog),
    to: destinationsOf(entry.to, catalog),
    fixed: [],
  };
}

function slackChannelOf(raw: unknown): SlackChannelSettings {
  if (!isObject(raw)) return { ...DEFAULT_SLACK_CHANNEL };
  return {
    enabled: typeof raw.enabled === "boolean" ? raw.enabled : DEFAULT_SLACK_CHANNEL.enabled,
    invite: strings(raw.invite) ?? DEFAULT_SLACK_CHANNEL.invite,
    answers: typeof raw.answers === "boolean" ? raw.answers : DEFAULT_SLACK_CHANNEL.answers,
    visibility: raw.visibility === "PRIVATE" || raw.visibility === "PUBLIC" ? raw.visibility : DEFAULT_SLACK_CHANNEL.visibility,
    statusWords: strings(raw.statusWords) ?? DEFAULT_SLACK_CHANNEL.statusWords,
  };
}

/** The stored value read over the catalog; [problem] says why a value that is no JSON object shows the built-in messages. */
export function parseNotifications(value: string, catalog: NotificationCatalog): { model: NotificationsModel; problem: string | null } {
  const trimmed = value.trim();
  if (trimmed === "") return { model: defaultModel(catalog), problem: null };
  let root: unknown;
  try {
    root = JSON.parse(trimmed);
  } catch (e) {
    return { model: defaultModel(catalog), problem: `The saved value is not JSON (${(e as Error).message}): the built-in messages are shown, and a change here replaces it.` };
  }
  if (!isObject(root)) return { model: defaultModel(catalog), problem: "The saved value is not a JSON object: the built-in messages are shown, and a change here replaces it." };

  const channels: Record<string, boolean> = {};
  if (isObject(root.channels)) {
    for (const [id, on] of Object.entries(root.channels)) if (typeof on === "boolean") channels[id] = on;
  }
  const overrides = new Map<string, Message>();
  const custom: Message[] = [];
  const kept: unknown[] = [];
  for (const raw of Array.isArray(root.messages) ? root.messages : []) {
    const id = isObject(raw) && typeof raw.id === "string" ? raw.id.trim() : "";
    const base = catalog.builtIns.find((message) => message.id === id);
    const twice = overrides.has(id) || custom.some((message) => message.id === id);
    const message = !isObject(raw) || id === "" || twice ? null : base ? overridden(base, raw, catalog) : own(id, raw, catalog);
    if (!message) kept.push(raw);
    else if (base) overrides.set(id, message);
    else custom.push(message);
  }
  return {
    model: {
      channels,
      messages: [...catalog.builtIns.map((base) => overrides.get(base.id) ?? builtInMessage(base, catalog)), ...custom],
      slackChannel: slackChannelOf(root.slackChannel),
      kept,
      rest: Object.fromEntries(Object.entries(root).filter(([key]) => !TOP_KEYS.has(key))),
    },
    problem: null,
  };
}

/** A message's destinations as stored: the channels in the catalog's order, each with its options, then whom it mentions. */
function destinationsEntry(to: Record<string, Destination>, catalog: NotificationCatalog): Json {
  const ids = ordered(Object.keys(to), catalog.channels.map((channel) => channel.id));
  return Object.fromEntries(
    ids.map((id) => {
      const channel = channelOf(catalog, id);
      const destination = to[id];
      const optionNames = channel ? channel.options.map((option) => option.name) : Object.keys(destination.options);
      const entry: Json = {};
      for (const name of optionNames) if (destination.options[name]) entry[name] = destination.options[name];
      if (destination.mention.length > 0) entry.mention = channel ? ordered(destination.mention, channel.roles) : destination.mention;
      return [id, entry];
    }),
  );
}

const withoutFixed = (to: Record<string, Destination>, fixed: string[]) => Object.fromEntries(Object.entries(to).filter(([id]) => !fixed.includes(id)));

/** What a built-in message's entry holds: the fields that differ from the built-in; null when none does (nothing to store). */
export function overrideEntry(message: Message, base: BuiltInMessageInfo, catalog: NotificationCatalog): Json | null {
  const entry: Json = { id: message.id };
  if (!message.enabled) entry.enabled = false;
  if (message.phases.length > 0) entry.phases = message.phases;
  if (message.text !== base.text) entry.text = message.text;
  const to = destinationsEntry(withoutFixed(message.to, base.fixed), catalog);
  const builtIn = destinationsEntry(withoutFixed(builtInMessage(base, catalog).to, base.fixed), catalog);
  if (JSON.stringify(to) !== JSON.stringify(builtIn)) entry.to = to;
  return Object.keys(entry).length > 1 ? entry : null;
}

function customEntry(message: Message, catalog: NotificationCatalog): Json {
  const entry: Json = { id: message.id, event: message.event };
  if (!message.enabled) entry.enabled = false;
  if (message.phases.length > 0) entry.phases = message.phases;
  entry.text = message.text;
  entry.to = destinationsEntry(message.to, catalog);
  return entry;
}

/** The project's value as stored: only its changes — no channel that is on, no built-in message as it ships, no empty part. */
export function serializeNotifications(model: NotificationsModel, catalog: NotificationCatalog): string {
  const out: Json = {};
  const off = ordered(
    Object.keys(model.channels).filter((id) => model.channels[id] === false),
    catalog.channels.map((channel) => channel.id),
  );
  if (off.length > 0) out.channels = Object.fromEntries(off.map((id) => [id, false]));

  const entries: unknown[] = [];
  for (const message of model.messages) {
    const base = message.builtIn ? catalog.builtIns.find((item) => item.id === message.id) : undefined;
    const entry = base ? overrideEntry(message, base, catalog) : message.builtIn ? null : customEntry(message, catalog);
    if (entry) entries.push(entry);
  }
  entries.push(...model.kept);
  if (entries.length > 0) out.messages = entries;

  const slack: Json = {};
  const { enabled, invite, answers, visibility, statusWords } = model.slackChannel;
  if (enabled !== DEFAULT_SLACK_CHANNEL.enabled) slack.enabled = enabled;
  const sameInvite = invite.length === DEFAULT_SLACK_CHANNEL.invite.length && invite.every((role) => DEFAULT_SLACK_CHANNEL.invite.includes(role));
  if (!sameInvite) slack.invite = ordered(invite, catalog.roles.map((role) => role.value));
  if (answers !== DEFAULT_SLACK_CHANNEL.answers) slack.answers = answers;
  if (visibility !== DEFAULT_SLACK_CHANNEL.visibility) slack.visibility = visibility;
  if (statusWords.join(",") !== DEFAULT_SLACK_CHANNEL.statusWords.join(",")) slack.statusWords = statusWords;
  if (Object.keys(slack).length > 0) out.slackChannel = slack;

  return JSON.stringify({ ...out, ...model.rest });
}

/** Whether the project lets Cruise write to channel [id]; one it never named is on. */
export function channelOn(model: NotificationsModel, id: string): boolean {
  return model.channels[id] ?? true;
}

/** Whether an answer given to a message in channel [id] is read: on Jira, or in the task's Slack channel while it counts replies. */
export function readsAnswerIn(model: NotificationsModel, id: string, destination: Destination): boolean {
  if (!channelOn(model, id)) return false;
  if (id === JIRA) return true;
  if (id !== SLACK) return false;
  return model.slackChannel.enabled && model.slackChannel.answers && (destination.options[VIA] || VIA_CHANNEL) === VIA_CHANNEL;
}

export function readsAnswers(model: NotificationsModel, to: Record<string, Destination>): boolean {
  return Object.entries(to).some(([id, destination]) => readsAnswerIn(model, id, destination));
}

/** The names [text] uses as `{{name}}`, each once. */
export function placeholders(text: string): string[] {
  return [...new Set([...text.matchAll(PLACEHOLDER)].map((match) => match[1]))];
}

/** The names [text] uses that [event] does not carry. */
export function unknownFields(text: string, event: NotificationEventInfo | undefined): string[] {
  return placeholders(text).filter((name) => !event?.fields.includes(name));
}

/**
 * Why [message] cannot be kept as it is — the server would refuse it on Save changes; null when it can. [model] is the
 * page's value around it: the channels and the task's Slack channel decide where an answer is read.
 */
export function messageProblem(message: Message, model: NotificationsModel, catalog: NotificationCatalog): string | null {
  const event = eventOf(catalog, message.event);
  if (!event) return "Choose the event it is sent on.";
  if (message.text.trim() === "") return "Type the message's text.";
  if (message.text.length > MAX_TEXT) return `The text is ${message.text.length} characters long; ${MAX_TEXT} at most.`;
  const unknown = unknownFields(message.text, event);
  if (unknown.length > 0) {
    return `${unknown.map((name) => `{{${name}}}`).join(", ")} ${unknown.length === 1 ? "is not a field" : "are not fields"} of "${event.title}".`;
  }
  if (!message.enabled) return null;
  if (Object.keys(message.to).length === 0) return "Send it to a channel, or switch it off.";
  if (event.question && !readsAnswers(model, message.to)) {
    return `"${event.title}" asks a question: send it to Jira, or to the task's Slack channel with answers counted, so the answer can be read.`;
  }
  return null;
}

/**
 * Where a channel switched on for a message starts: whom the first channel already on mentions — as far as this one can
 * mention them — and the channel's first choice of each option. Changed freely after.
 */
export function startingDestination(to: Record<string, Destination>, channel: NotificationChannelInfo, catalog: NotificationCatalog): Destination {
  const first = catalog.channels.find((other) => other.id !== channel.id && to[other.id]);
  return destinationOf({ mention: first ? to[first.id].mention : [] }, channel);
}

/** An id for a new message of the project's own, none of [model]'s. */
export function newCustomId(model: NotificationsModel): string {
  for (;;) {
    const id = `c-${Math.random().toString(36).slice(2, 8)}`;
    if (!model.messages.some((message) => message.id === id)) return id;
  }
}

/** A new message of the project's own: no event chosen yet, no text, no channel. */
export function newMessage(model: NotificationsModel): Message {
  return { id: newCustomId(model), builtIn: false, event: "", text: "", enabled: true, phases: [], to: {}, fixed: [] };
}

/** What the preview puts in a field's place. */
const SAMPLE: Record<string, string> = {
  issueKey: "ACME-142",
  summary: "Refund reason in the memo",
  taskUrl: "https://cruise.example/acme/backend/ACME-142",
  project: "Backend",
  phase: "Review",
  nextPhase: "QA",
  approver: "Lena",
  count: "2",
  conflicts: "- The ticket asks for the reason; the design shows the order number.\n- The memo is cut at 40 characters; a reason can be longer.",
  repo: "api",
  prUrl: "https://github.com/acme/api/pull/7602",
  prUrls: "https://github.com/acme/api/pull/7610",
  prNumber: "7602",
  testServer: "test-3",
  verdict: "PASSED",
  note: " — refunds keep their reason in the memo",
  audience: "the mentor",
  round: "1",
  maxRounds: "3",
  question: "May a refund be made with no reason?",
  reason: "The QA agent could not finish on the test server",
  detail: "api#7602 has had 10 of its 10 review rounds.",
  closes: "",
  outcome: "the fixes are pushed",
  bugKey: "ACME-150",
  attempts: "3",
  approvals: "2",
  gate: "QA",
  foldedKey: "ACME-139",
  what: "Omar changed the task's Implement prompt",
};

/** [text] with a sample value in each field's place: what the preview shows. */
export function sampleText(text: string): string {
  return text.replace(PLACEHOLDER, (_, name: string) => SAMPLE[name] ?? `‹${name}›`);
}

/** The messages under their event's group, in the catalog's order of events; a built-in one before the project's own. */
export function groupMessages(messages: Message[], catalog: NotificationCatalog): { title: string; messages: Message[] }[] {
  const rank = (message: Message) => {
    const at = catalog.events.findIndex((event) => event.id === message.event);
    return (at === -1 ? catalog.events.length : at) * 2 + (message.builtIn ? 0 : 1);
  };
  const groups = new Map<string, Message[]>();
  for (const message of [...messages].sort((a, b) => rank(a) - rank(b))) {
    const title = eventOf(catalog, message.event)?.groupTitle ?? "Other";
    groups.set(title, [...(groups.get(title) ?? []), message]);
  }
  return [...groups.entries()].map(([title, list]) => ({ title, messages: list }));
}

/**
 * A stored value said in a few lines, with no catalog at hand: the channels switched off, the built-in messages changed
 * or off, the project's own messages, the task's Slack channel. Null when it is no JSON object.
 */
export function describeNotifications(value: string): string[] | null {
  if (value.trim() === "") return ["Every connected channel gets the built-in messages; no task channel opens in Slack."];
  let root: unknown;
  try {
    root = JSON.parse(value);
  } catch {
    return null;
  }
  if (!isObject(root)) return null;
  const lines: string[] = [];
  const channels = isObject(root.channels) ? root.channels : {};
  const off = Object.keys(channels).filter((id) => channels[id] === false);
  if (off.length > 0) lines.push(`Switched off: ${off.join(", ")}`);
  const entries = (Array.isArray(root.messages) ? root.messages : []).filter(isObject);
  const own = entries.filter((entry) => typeof entry.id === "string" && CUSTOM_ID.test(entry.id));
  const builtIn = entries.filter((entry) => !own.includes(entry));
  const builtInOff = builtIn.filter((entry) => entry.enabled === false).length;
  if (builtIn.length > 0) lines.push(`${builtIn.length} built-in ${builtIn.length === 1 ? "message" : "messages"} changed${builtInOff > 0 ? `, ${builtInOff} of them off` : ""}`);
  if (own.length > 0) lines.push(`${own.length} ${own.length === 1 ? "message" : "messages"} of the project's own`);
  if (isObject(root.slackChannel) && root.slackChannel.enabled === true) lines.push("A task channel opens in Slack");
  return lines.length > 0 ? lines : ["As Cruise ships: every connected channel, the built-in messages."];
}
