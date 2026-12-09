import { useState } from "react";
import type { To } from "react-router-dom";
import { AlertTriangle, Lock } from "lucide-react";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { cn } from "@/shared/ui/utils";
import { CopyRow } from "../workspace/ConnectionBanner";
import { Segmented } from "../workspace/SettingsSection";
import { ASKED, SLACK, channelOf, type ChannelVisibility, type NotificationsModel } from "./model";
import { InviteRoles } from "./InviteRoles";
import { Card, Row, SetUpLink, Switch, type CardProps } from "./parts";
import { SlackAppScopes } from "./SlackAppScopes";

const LABEL = "text-[length:var(--label-size)] font-medium text-gray-900";
const HELP = "mt-0.5 text-[length:var(--help-size)] leading-snug text-gray-600";
const FACT = "text-[13px] text-gray-700";

const VISIBILITY: { id: ChannelVisibility; label: string }[] = [
  { id: "PUBLIC", label: "Everyone in the workspace" },
  { id: "PRIVATE", label: "Only the people invited" },
];

/** The words typed, as the setting keeps them: lower case, each once, none empty. */
function wordsOf(text: string): string[] {
  return [...new Set(text.split(/[,\s]+/).map((word) => word.trim().toLowerCase()).filter((word) => word.length > 0))];
}

/**
 * Project settings → Notifications → Task channel in Slack: whether a task gets its own channel, who sees it, who is invited,
 * whether answers given there count, which words ask Cruise for the task's status, and what the Slack app needs for all that.
 */
export function SlackChannelCard({
  model,
  start,
  catalog,
  disabled,
  touch,
  organization,
  linkTo,
  onChange,
}: CardProps & { organization: string; linkTo: (sectionId: string) => To | null; onChange: (next: NotificationsModel) => void }) {
  const orgSlug = useOrgSlug();
  const slack = channelOf(catalog, SLACK)!;
  const settings = model.slackChannel;
  const set = (change: Partial<NotificationsModel["slackChannel"]>) => onChange({ ...model, slackChannel: { ...settings, ...change } });
  const roles = slack.roles.filter((role) => role !== ASKED);
  const origin = import.meta.env.VITE_API_URL || window.location.origin;
  // Typed as it is, so a comma or a space being typed is not taken away; what the setting holds is the words in it.
  const [typed, setTyped] = useState(settings.statusWords.join(", "));
  const words = wordsOf(typed).join(",") === settings.statusWords.join(",") ? typed : settings.statusWords.join(", ");
  const wordsChanged = settings.statusWords.join(",") !== start.slackChannel.statusWords.join(",");

  return (
    <Card
      id="notifications-slack-channel"
      title="Task channel in Slack"
      description="A channel named after the task's key, opened by Cruise the first time a message goes there, with everyone an answer is expected from; archived when the task is done in Cruise. Messages to Slack's task channel land there, mentioning whom each names."
    >
      {!slack.connected && (
        <Row>
          <p className="flex min-w-0 flex-[1_1_240px] items-start gap-1.5 text-[13px] font-medium text-amber-800 dark:text-amber-300">
            <Lock className="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{slack.why ?? "Slack is not connected"}: no channel opens until it is. What is set here waits for it.</span>
          </p>
          <SetUpLink to={linkTo(slack.connectionSection)} organization={organization} touch={touch} />
        </Row>
      )}
      <Row>
        <div className="min-w-0 flex-[1_1_240px]">
          <p className={LABEL}>Open a Slack channel per task</p>
          <p className={HELP}>Off: Slack messages to the task's channel go as direct messages.</p>
        </div>
        <Switch
          on={settings.enabled}
          label="Open a Slack channel per task"
          disabled={disabled}
          changed={settings.enabled !== start.slackChannel.enabled}
          touch={touch}
          onChange={(enabled) => set({ enabled })}
        />
      </Row>
      <Row>
        <div className="min-w-0 flex-[1_1_240px]">
          <p className={LABEL}>Who sees the channel</p>
          <p className={HELP}>Set when a channel opens: a channel already open stays as it is.</p>
        </div>
        <div className={cn("rounded-[11px]", settings.visibility !== start.slackChannel.visibility && "ring-3 ring-changed-ring")}>
          <Segmented
            label="Who sees the channel"
            options={VISIBILITY}
            value={settings.visibility}
            touch={touch}
            onChange={(id) => !disabled && set({ visibility: id as ChannelVisibility })}
          />
        </div>
      </Row>
      <Row>
        <div className="min-w-0 basis-full">
          <p className={LABEL}>Invite</p>
          <p className={HELP}>
            Everyone a message asks for an answer is invited as it is sent; the roles ticked here, when the channel opens. People are found in Slack by
            their email; anyone not found is named in the task's log.
          </p>
        </div>
        <InviteRoles roles={roles} invite={settings.invite} was={start.slackChannel.invite} catalog={catalog} disabled={disabled} touch={touch} onChange={(invite) => set({ invite })} />
      </Row>
      <Row>
        <div className="min-w-0 flex-[1_1_240px]">
          <p className={LABEL}>Count answers given in the channel</p>
          <p className={HELP}>
            A reply in the thread of Cruise's question answers it, as a Jira comment does; Cruise says in the thread how to answer and what happens next.
          </p>
        </div>
        <Switch
          on={settings.answers}
          label="Count answers given in the channel"
          disabled={disabled}
          changed={settings.answers !== start.slackChannel.answers}
          touch={touch}
          onChange={(answers) => set({ answers })}
        />
      </Row>
      <Row>
        <div className="min-w-0 flex-[1_1_240px]">
          <label htmlFor="notifications-status-words" className={LABEL}>
            Words that ask for the status
          </label>
          <p id="notifications-status-words-help" className={HELP}>
            One of them posted alone in the channel gets the task's status in its thread; so does mentioning Cruise with any words. None: only a mention
            asks.
          </p>
        </div>
        <input
          id="notifications-status-words"
          type="text"
          value={words}
          placeholder="status, info"
          disabled={disabled}
          aria-describedby="notifications-status-words-help"
          onChange={(event) => {
            setTyped(event.target.value);
            set({ statusWords: wordsOf(event.target.value) });
          }}
          className={cn(
            "h-[var(--ctrl-h)] rounded-lg border bg-surface px-2.5 font-mono text-[13px] text-gray-900 disabled:cursor-not-allowed",
            touch ? "w-full" : "w-64 max-w-full",
            wordsChanged ? "border-amber-500 ring-3 ring-changed-ring" : "border-control-border",
          )}
        />
      </Row>
      <Row>
        <div className="min-w-0 flex-[1_1_240px]">
          <p className={LABEL}>Channel name</p>
          <p className={HELP}>The task's key in lower case; a name already taken gets -2, -3.</p>
        </div>
        <code className="rounded-md bg-gray-100 px-2 py-1 font-mono text-[13px] text-gray-900">acme-142</code>
      </Row>
      <Row>
        <div className="min-w-0 flex-[1_1_240px]">
          <p className={LABEL}>Opens</p>
          <p className={HELP}>A task nobody has to be told about gets no channel.</p>
        </div>
        <span className={FACT}>At the first message that goes there</span>
      </Row>
      <Row>
        <div className="min-w-0 flex-[1_1_240px]">
          <p className={LABEL}>The task's status</p>
          <p className={HELP}>
            Posted first when the channel opens and pinned: the phase, the pull requests, why Cruise stopped, whom the task waits on, what comes next. Cruise
            edits it within a minute of a change; it mentions nobody. The Jira issue gets one comment with a link to it. On a Jira task, Post decision to
            Jira on it puts what was agreed into the issue, for a member of the task's project.
          </p>
        </div>
        <span className={FACT}>Pinned, kept up to date</span>
      </Row>
      <Row>
        <div className="min-w-0 flex-[1_1_240px]">
          <p className={LABEL}>When the task is done</p>
          <p className={HELP}>Archived the moment the task is done in Cruise; an archived channel is never reopened — a later message opens a new one.</p>
        </div>
        <span className={FACT}>Archived</span>
      </Row>
      <div className="border-t border-gray-100 p-[var(--row-px)]">
        <div role="note" className="flex flex-col gap-2 rounded-xl border border-changed-border bg-changed-soft px-4 py-3 text-[13px] leading-relaxed text-gray-800">
          <p className="flex items-start gap-2">
            <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-changed" aria-hidden="true" />
            <SlackAppScopes visibility={settings.visibility} />
          </p>
          <CopyRow label="Events" url={`${origin}/api/slack/${orgSlug}/events`} />
          <CopyRow label="Interactivity" url={`${origin}/api/slack/${orgSlug}/interactive`} />
        </div>
      </div>
    </Card>
  );
}
