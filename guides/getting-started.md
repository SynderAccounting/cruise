# Getting started

From an empty portal to an AI agent's first pull request. This guide assumes Cruise is running and you made the first
administrator ([Install](install.md)).

> **Just looking?** The hosted demo needs no install: sign in with one of the [demo accounts](../README.md#try-the-demo).

You will need:

- **A GitHub account** that can push to the repositories Cruise will work on, and its
  [personal access token (classic)](https://github.com/settings/tokens).
- **An AI engine key**: an [Anthropic API key](https://console.anthropic.com/) for Claude, or an OpenAI or Gemini API
  key.
- **About 20 minutes**, plus the time the agents take to run.

The steps:

1. [Create your organization](#1-create-your-organization)
2. [Connect GitHub](#2-connect-github)
3. [Connect an AI engine](#3-connect-an-ai-engine)
4. [Point the project at its repositories](#4-point-the-project-at-its-repositories)
5. [Save your own GitHub token](#5-save-your-own-github-token)
6. [Create your first task](#6-create-your-first-task)
7. [Run it, one phase at a time](#7-run-it-one-phase-at-a-time)
8. [Invite your team](#8-invite-your-team)

## 1. Create your organization

Everything in Cruise belongs to an organization: its connections, its people and its projects.

Right after the setup page, Cruise offers **Create your organization**. Press it. You become the organization's
manager.

The wizard asks for the organization's name and, on the next step, its first project. A project is one product your team
works on; its **key** becomes part of every address (`/o/acme/p/web-app`) and never changes.

![The wizard: the organization's name, then the first project's name and key](images/new-organization.png)

The third step invites your team. **Skip for now**: you will do it in step 8.

> A new installation starts with sign-up **Open**: whoever can sign in may make an organization of their own. To have
> people join only by invitation, set **Platform admin → Platform settings → Sign-up → Sign-up mode** to **Closed**.

You land on **Get started**, a checklist of what the organization still needs. The steps below follow it; the
checklist ticks each one off as you go.

![The Get started checklist: profile, GitHub, the first project, an AI engine and the team](images/get-started.png)

## 2. Connect GitHub

Agents read the repositories and open pull requests on GitHub. Open **Organization settings → GitHub** (or press
**Connect GitHub** on the checklist):

- **Personal Access Token** — the organization's own token, used to read the repositories and manage pull requests. A
  [classic token](https://github.com/settings/tokens) with the `repo` scope, ideally of a bot account that can reach every
  repository of your projects.
- **GitHub org** — the GitHub organization or user that owns the repositories, as in `github.com/<org>/<repository>`.

Press **Set for Acme** on each, then **Test connection**.

![Organization settings: the GitHub connection](images/org-github.png)

Jira is optional. Without it you write tasks in Cruise itself, or take them from GitHub issues. To connect it later, see
**Organization settings → Jira**.

## 3. Connect an AI engine

Every phase is an agent session of Claude Code, Codex or Gemini CLI. One engine is enough.

Every engine's key is on one page, **Organization settings → Connections → AI Engine API**:

- **Claude**: **Anthropic API key → Set key**.
- **Codex or Gemini**: an OpenAI or a Gemini API key, below Claude's.

![Organization settings → AI Engine API: Claude's API key and subscription, then the other engines' keys](images/org-ai-engine-api.png)

## 4. Point the project at its repositories

Open the project's **Settings → Repositories & branches** (or **Open project settings** on the checklist) and set three
values. No phase starts until all three are set.

| Setting | What to put there |
|---|---|
| **Target repos** | The repositories tasks may work in, by their names on GitHub: `web`, `api`. |
| **Primary repo** | The repository a task's phases run in first, and whose branch keeps the phase documents. |
| **Base branch** | The branch every task branch starts from and every pull request goes to: `main`, `develop`… |

Then press **Initialize repositories** in the **Repositories** panel below them. Cruise clones each repository; the
panel shows when it is done.

![Project settings: Repositories & branches](images/project-repositories.png)

While you are there, look at **Agent guide** in the same panel. Every session starts by reading the repository's
`AGENTS.md`. If the repository has none, **Generate** has the AI engine write one from the code. A good guide (how to
build, how to test, the conventions) makes every phase better.

## 5. Save your own GitHub token

The organization's token reads; **your** token writes. A task's branches, commits and pull requests are made under the
account of the person who runs it, so GitHub shows who is responsible.

Click your email at the bottom of the sidebar to open **My profile**. Under **GitHub tokens**, press **Add token** next
to the project and paste a [personal access token (classic)](https://github.com/settings/tokens) with these scopes:
`repo`, `read:packages`, `user`, `write:discussion`, `audit_log` and `read:project`. **Save a token**, on the
organization's row, saves the same token for several of its projects at once.

![My profile: GitHub tokens per project](images/profile-tokens.png)

Without your token, your tasks run under the organization's shared token, and the task's page warns you before
Implement opens a pull request.

## 6. Create your first task

Open **Delivery** in the sidebar and press **Add Task**.

- **Title** — what should be built or fixed.
- **Description** — everything the agents should know: context, acceptance criteria, links. Markdown works. This is
  what the agents read, so write it as you would for a new colleague.
- **Type** — Task, Story or Bug.
- **Repositories** — which of the project's repositories the task touches. Not sure? Leave them empty: the task asks
  before its first phase.

Press **Create**. Leave **Start now** off for the first task, so you can see the task's page before anything runs.

![The New task dialog, filled in](images/new-task.png)

Pick something small for the first task: a bug with a clear reproduction, or a small feature with two or three
acceptance criteria. You will see the whole flow in under an hour.

## 7. Run it, one phase at a time

The task's page shows what is happening now, whose turn it is, the pull requests and the phases.

![A task waiting for approval: the Now card, the pull requests and the Progress panel](images/task-card.png)

1. Press **Start Research**. The status reads **Preparing…**, then **Running**. The **Phase output** tab streams what the
   agent is doing.
2. When the agent finishes, the status turns to **Awaiting Approval** and the band says **your turn**. Read the phase's
   document on the **Documents** tab.
3. Decide:
   - **Approve & run Design** — accept it and start the next phase at once.
   - **Approve only** — accept it, and start the next phase yourself later.
   - **Request changes** — write what is wrong; the agent runs the phase again with your feedback.
4. Repeat for **Design** and **Plan**. They are documents, so a wrong turn costs minutes, not a pull request.
5. **Implement** writes the code, runs the build and the tests, pushes a branch and opens a pull request in each
   repository. The **Pull requests** block shows conflicts, the build and approvals.
6. **Review** asks for reviews on GitHub, from the reviewers the project names under **Settings → PR & Review**. The
   agent answers their comments and pushes fixes where a comment asks for a real change. When every pull request is
   approved, press **Approve & close**: the task is done.

![A task in Review: a pull request waits for a person's approval](images/task-review.png)

The phases, what each one writes and every button are in the [user guide](../cruise-ui/src/features/delivery/delivery-guide.md#2-the-phases).

## 8. Invite your team

Open **Members** (under **Organization** in the sidebar) and press **Invite people**. Each invitation names one email
address, a role in the organization (**Member** or **Manager**) and, project by project, access and roles:

- **Developer** — drives tasks through the phases. Needs their own GitHub token (step 5).
- **Lead** — a developer who also manages the project's settings and people.
- **Product Owner** — writes tasks and takes them as far as Review.

Without email set up, the invitation's link can be copied and sent by hand. See
[Your account and roles](../cruise-ui/src/features/delivery/delivery-guide.md#your-account-and-roles) for every role.

## What next

- **Take tasks from Jira or GitHub issues** instead of writing them in Cruise:
  [The task list](../cruise-ui/src/features/delivery/delivery-guide.md#1-the-task-list).
- **Let a task run on its own**: with **Autopilot** on (the task page's **Details**), each phase starts the next one
  without waiting for you.
- **Add QA**: deploy to a test environment and test before a task is done:
  [Starting QA](../cruise-ui/src/features/delivery/delivery-guide.md#6-starting-qa).
- **Work from a terminal**: the [command line](../cruise-cli/README.md) does what the task page does.
- **When something fails**: [When something goes wrong](../cruise-ui/src/features/delivery/delivery-guide.md#7-when-something-goes-wrong).
