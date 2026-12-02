<p align="center">
  <img src="cruise-ui/public/favicon.svg" width="72" alt="Cruise">
</p>

<h1 align="center">Cruise</h1>

<p align="center">
  AI agents take a task from the ticket to a reviewed pull request, one phase at a time.<br>
  Your team approves every step.
</p>

<p align="center">
  <a href="#try-the-demo">Try the demo</a> ·
  <a href="guides/install.md">Install</a> ·
  <a href="guides/getting-started.md">Getting started</a> ·
  <a href="cruise-ui/src/features/delivery/delivery-guide.md">User guide</a> ·
  <a href="cruise-cli/README.md">Command line</a>
</p>

![A task in Cruise: Implement is done, two pull requests are open, and the task waits for a person's approval](cruise-ui/src/features/delivery/guide-images/task-card.png)

## Try the demo

Sign in at **[app.trycruise.ai](https://app.trycruise.ai)** with one of the demo accounts. Both open the Cruise Demo
organization and its sample project, voyage. The demo is shared: whatever you start there, everyone sees.

| Account | Password | What it can do |
|---|---|---|
| `demo.user@trycruise.ai` | `cruiseUserPass!` | Look around: tasks, their phases and documents, pull requests and settings. Actions show, each saying why it is off. |
| `demo.product.owner@trycruise.ai` | `cruiseProductOwnerPass!` | A product owner: create a task and take it from Research through Implement, approving each phase — the agents run for real. From Review on, it only looks. |

## What Cruise does

Cruise runs each task through the phases a careful developer would, with an AI coding agent doing the work and a
person deciding at every step:

```mermaid
flowchart LR
    task([Task]) --> research[Research] --> design[Design] --> plan[Plan] --> implement[Implement] --> review[Review] --> done([Done])
    review -.-> qa[QA, optional] -.-> done
```

- **Tasks from anywhere.** Write a task in Cruise, or take it from Jira or GitHub issues.
- **Every phase is an agent session** of Claude Code, Codex or Gemini CLI. Research, Design and Plan write documents;
  Implement writes the code, runs the tests and opens pull requests, in one repository or several.
- **Skills per phase.** An organization installs skills once, in its settings: every `SKILL.md` of a public GitHub
  repository, such as [gstack](https://github.com/garrytan/gstack) or [superpowers](https://github.com/obra/superpowers),
  of a Claude Code plugin from a marketplace, or of a .zip, read and shown before anything is installed. Each project
  gives them to its phases, offered or required, and a task turns them on phase by phase or skill by skill. A Claude Code
  session uses the ones that fit the task, and what they turn up is listed in the task's Insights. See
  [Skills](guides/install.md#skills).
- **A person approves each phase**, or sends it back with feedback. Autopilot runs a task hands-off when you trust it.
- **Review is handled.** Cruise asks the reviewers, answers their comments, pushes the fixes, repairs a failing build
  and merges the base branch in when the pull request conflicts.
- **Work stays attributed.** Pushes and pull requests run under the GitHub account of the person who drives the task.
- **Self-hosted.** Your server, your keys, your repositories. Each agent session can be confined to its own project
  in a sandbox.
- **A web portal, a command line and Slack**, all on the same API.

## Quick start

You need Docker with Compose v2 and about 4 GB of free memory. From the repository's root folder:

```bash
docker compose -f docker/quickstart/docker-compose.yml up -d --build
docker compose -f docker/quickstart/docker-compose.yml logs cruise-service | grep "Setup code"
```

When the backend is up (the first build takes a few minutes), open <http://localhost:3000/setup>, enter the setup code
and make the first administrator. Then follow [Getting started](guides/getting-started.md) to connect GitHub and an AI
engine and run your first task.

[Install](guides/install.md) covers configuration, opening Cruise to your team, backups and troubleshooting.

## Documentation

| Guide | What it covers |
|---|---|
| [Install](guides/install.md) | Running Cruise with Docker: configuration, sign-in providers, the sandbox, backups, troubleshooting. |
| [Getting started](guides/getting-started.md) | From an empty portal to the first pull request: organization, GitHub, AI engine, project, first task. |
| [User guide](cruise-ui/src/features/delivery/delivery-guide.md) | Every page, button and setting. The portal shows the same guide under **How to use**. |
| [Command line](cruise-cli/README.md) | The `cruise` CLI: start, approve and watch tasks from a terminal. |
| [Session sandbox](docker/session-sandbox.md) | How agent sessions are confined, and what the host needs. |

## Security

Please report vulnerabilities privately, as [SECURITY.md](SECURITY.md) describes.

## License

MIT — see [LICENSE](LICENSE). One file is under another license: `docker/seccomp-sessions.json`, Docker's seccomp
profile with one rule added, is under the Apache License 2.0 (`docker/seccomp-sessions.LICENSE`, and
`docker/seccomp-sessions.README.md` says what was changed).
