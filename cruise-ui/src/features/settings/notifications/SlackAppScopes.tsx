import type { ReactNode } from "react";
import type { ChannelVisibility } from "./model";

function Scope({ children }: { children: ReactNode }) {
  return <code className="rounded border border-changed-border bg-surface px-1 font-mono text-xs text-gray-900">{children}</code>;
}

/** What the Slack app needs for the task's channels — those of the kind the project opens — said once, beside the settings. */
export function SlackAppScopes({ visibility }: { visibility: ChannelVisibility }) {
  const channels =
    visibility === "PUBLIC" ? (
      <>
        Public task channels need <Scope>channels:manage</Scope>, and reading what is written there <Scope>channels:history</Scope> with the{" "}
        <Scope>message.channels</Scope> event
      </>
    ) : (
      <>
        Private task channels need <Scope>groups:write</Scope>, and reading what is written there <Scope>groups:history</Scope> with the{" "}
        <Scope>message.groups</Scope> event
      </>
    );
  return (
    <span>
      <b className="text-gray-900">The Slack app needs more permissions.</b> {channels} sent to Cruise; every channel needs <Scope>chat:write</Scope>, the
      pinned status <Scope>pins:write</Scope>, and mentions <Scope>users:read.email</Scope>. Asking Cruise for a status needs <Scope>app_mentions:read</Scope>{" "}
      with the <Scope>app_mention</Scope> event, and in its direct messages <Scope>im:history</Scope> with the <Scope>message.im</Scope> event and the
      Messages tab of its App Home on. Add them to the app, set its Event Subscriptions' Request URL and its Interactivity Request URL to the
      addresses below — the second is what Post decision to Jira answers on — and reinstall it in Slack.
    </span>
  );
}
