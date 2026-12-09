import { apiClient } from "@/shared/api/client";

/** A value of a list and how the page names it: a mention role, a phase, a channel option's choice. */
export interface LabelledValue {
  value: string;
  label: string;
}

/** A moment Cruise announces: what a message is sent on, and the fields its text may use. */
export interface NotificationEventInfo {
  id: string;
  title: string;
  description: string;
  group: string;
  groupTitle: string;
  /** Every name its texts may use, as `{{name}}`. */
  fields: string[];
  /** TASK or ISSUE: what an issue-addressed channel (Jira, GitHub) writes on. */
  subject: "TASK" | "ISSUE";
  /** A question whose answer Cruise reads back; null for any other event. */
  question: "RESEARCH" | "QA_CLARIFICATION" | null;
  /** A phase's event: a message on it may be narrowed to some phases. */
  byPhase: boolean;
}

/** A choice a channel offers a message besides whom it mentions: Slack's "To". */
export interface ChannelOptionInfo {
  name: string;
  label: string;
  values: LabelledValue[];
}

/** A connection Cruise can tell people through, as the registry has it for the open project. */
export interface NotificationChannelInfo {
  id: string;
  title: string;
  description: string;
  connected: boolean;
  /** Why it cannot be used now; null when it can. */
  why: string | null;
  /** The mention roles it resolves, in the order the page lists them. */
  roles: string[];
  options: ChannelOptionInfo[];
  /** The settings section of its connection: where Set up leads. */
  connectionSection: string;
}

/** A built-in message's destination in one channel. */
export interface BuiltInDestination {
  mention: string[];
  via: string | null;
}

/** A message Cruise sends with no settings at all: what a reset goes back to. */
export interface BuiltInMessageInfo {
  id: string;
  event: string;
  text: string;
  to: Record<string, BuiltInDestination>;
  /** Channels it always goes to, whatever the settings say. */
  fixed: string[];
}

/** What the Notifications section builds every list from (`GET /api/notifications/catalog`). */
export interface NotificationCatalog {
  events: NotificationEventInfo[];
  channels: NotificationChannelInfo[];
  /** The mention roles: ASKED, OWNER, ASSIGNEE, REPORTER, PRODUCT_OWNER, QA, APPROVER, REVIEWERS. */
  roles: LabelledValue[];
  builtIns: BuiltInMessageInfo[];
  phases: LabelledValue[];
  /** The names every event carries. */
  taskFields: string[];
}

export const notificationsApi = {
  catalog: () => apiClient.get<NotificationCatalog>("/api/notifications/catalog").then((r) => r.data),
};
