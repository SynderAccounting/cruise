# Security policy

## Reporting a vulnerability

Please do not open a public issue for a security problem.

Write to **hello@trycruise.ai**, or use GitHub's **Report a vulnerability** on this repository (Security → Advisories).
Say what you found, how to reproduce it, the version (the sidebar's footer shows it, or the image tag) and whether it is
public already.

You will get an answer within three working days: whether we can reproduce it, what we plan to do and when. We credit
you in the advisory unless you ask us not to.

## Supported versions

Fixes go into the latest release. Older releases are not patched.

## What the portal holds, so you know what matters

- **Credentials of other services.** Tokens for Jira, GitHub, Slack, Figma and the AI engines, each organization's,
  each project's and each person's own. They are stored encrypted with `DATA_ENCRYPTION_KEY` (AES-256-GCM). A stored
  value is never shown again: the settings pages say only whether one is set.
- **Source code.** Clones of the repositories of organizations whose sessions run on the server, and everything an agent
  session writes there.
- **Agent sessions run code.** A session is an AI coding agent's CLI started by the server with a project's credentials.
  It can run anything the repository's own scripts run. What stands between one organization's session and another's
  files is the session sandbox (bubblewrap) and the per-project home — see the platform setting **Session sandbox**. With
  the sandbox off, a session reads what the server's OS user reads: turn local sessions on only for organizations you
  trust.
- **Outbound requests.** An organization's connections may name any address unless the outbound checks hold it to public
  https ones. A way around those checks to reach the server's own network is a vulnerability.

## In scope

Reading or changing another organization's or project's data; reading a stored secret; running code on the server
outside a session's sandbox; a session escaping its sandbox or reading the server's process; signing in as someone
else; bypassing a role (ADMIN, MANAGER, the project roles); request forgery against the server's network.

## Out of scope

What an agent does inside its own project's repositories and sandbox — that is what it is for; findings that need a
platform ADMIN's own account; denial of service by volume; the content an AI engine produces.
