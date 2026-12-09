# AI Delivery Pipeline — how it works

This page runs tasks — written in Cruise, or taken from Jira or GitHub issues — through AI agents, one phase at a
time. Each phase is a separate agent session that reads the repositories, writes a document, and — from Implement
onwards — commits code and opens pull requests. You decide when the task moves to the next phase.

This guide is the reference: every page, button and setting. Setting up a new organization goes step by step on the
**Get started** page, under **Organization** in the sidebar.

---

## ⚠️ Before you start: your GitHub token

**Do this once, before you run your first task.** Every developer who drives tasks through this portal needs
their own GitHub token for each project they work in — saved on **My profile** (your email at the bottom of the
sidebar) under **GitHub tokens**, where each project has a **Test** button. The **DEVELOPER** role's work in a project
is pushes and pull requests under your own account, and the project's **People** page warns whoever gives you the role
while you have no token for it.
Without it the agent's pushes and pull requests either fall back to a shared account or fail outright, and
you find out halfway through a phase.

It must be a **personal access token (classic)** — GitHub → Settings → Developer settings → Personal access
tokens → *Tokens (classic)* → **Generate new token (classic)** — not a fine-grained one, with all of these
scopes ticked:

- **`repo`** — tick the whole group
- **`read:packages`**
- **`user`** — tick the whole group
- **`write:discussion`**
- **`audit_log`**
- **`read:project`**

`repo` is what pushes branches, opens and merges pull requests, requests reviews and sets assignees in
private repositories; `user` is what lets GitHub link the agent's commits to your profile. The token also
has to reach **every** repository the tasks it drives touch — an inaccessible one is reported on the card
rather than worked around.

Once saved it keeps working until it expires or is revoked. After that the phase fails visibly with the
reason in the Log — it is never quietly retried under the shared account — so a token approaching its expiry
date is worth re-issuing before it strands a running task. Which account a given task runs under, and what
happens when it has none, is covered in *The task card → Details*.

Tokens are per project — there is no token on the account itself, and none carries across organizations. **My profile →
GitHub tokens** lists every project you reach, by organization: a saved one has **Test**, **Replace** and **Clear**, a
project without one **Add token**, which saves the token and tests it at once. **Save one token for all** (one per
organization) saves the same token for the projects of that organization you tick — stored once per project, so you can
replace one later without touching the rest — and then tests each; a project it can't reach says so in its row. The last
test of each token shows there until you leave the page. A project without your token runs your tasks under the shared
account. When tokens moved to projects, the account's old token was copied into the projects of your oldest
organization; My profile says so once, in a blue notice, until you dismiss it (✕) — save one for your other
organizations' projects then. Leaving an organization deletes your tokens for its projects.

---

## 1. The task list

![The task list: each task's key, source, summary, repositories, phase and status](guide-images/task-list.png)

| Column | What it shows |
|---|---|
| **Issue** | The task's key — a Jira key opens Jira; a task made in Cruise has a key of its own and no link — a `Jira`/`Slack`/`Cruise` badge showing where the task came from, the summary, and underneath it a chip per repository the task touches. An amber **No repos** chip means none are set yet and no phase can start. |
| **Assignee** | The Jira assignee. Hover for their email when Jira exposes it. |
| **Type** | The Jira issue type. It decides which phases the task runs, together with the dev-testing Jira label — see *The phases*. |
| **Phase** | How far the task has moved: Research → Design → Plan → Implement → Review → Preparation → Testing → Test result → Done. The three QA steps are framed as one stage on the card. |
| **Status** | The state of the *current* phase (see below), plus any warning badges. |
| **Created** | When the task was added. |
| **⋯** | Delete task. |

Click a row to open the task. The table never scrolls sideways. When it is narrower — a tablet, or a computer
window under 1100 px or so — Type and Created move to a line under the summary, which then takes two lines. On a
phone the list is a card per task: key, source and status on top, the summary in two lines, the phases and
repositories, then the assignee, type, date and any warning badges; the whole card opens the task.

- **Sync sources** pulls the work every source of the project has ready and creates pipeline tasks for the new items: Jira
  issues in the ready status, and — where the project takes them (Settings → Project → **GitHub Issues**) — open GitHub
  issues (with its label, when one is set). Each source is switched on its own: Jira by its project key (and **Scheduled Jira sync** for the
  timer), GitHub issues by **Take tasks from GitHub issues**. Both are polled on one timer (**Sources sync interval**).
  With neither on there is nothing to sync: **Sync sources** is greyed, saying so, and a run asked for anyway answers the
  same.
  The banner reports how many were created, how many already existed, how many were **ignored**, and how
  many the search found in total. Ignored means the pipeline does not own the issue: `[POLICY]` in the
  title, or an **Acceptance Bug** (those are delivered from their parent task's Bugs tab). A result of
  `0 in Jira` almost always means the project key or the ready status is misconfigured, not an empty
  board — the banner turns amber and says so.
- **Add Task** → **New task** makes a task in Cruise, with no Jira issue behind it: a title, its description
  (Markdown; context, acceptance criteria, links — everything the agents should know), a type (Task, Story or Bug,
  which picks its phases as a Jira issue's type does), its repositories, and **Tested by the developer** (no QA
  phases). A project with one repository gives the task that one; with several, they are optional — an author who
  does not know yet leaves them, and the card's **Start** asks for them before the first phase. **Start now** starts
  its first phase at once, once the task has repositories. **From Jira** — shown while the project has a Jira project —
  adds a single task by Jira key (e.g. `ACME-123`).
- **⋯ → Delete task** deletes a task (on a phone, from the task's own ⋯). You are asked to type the issue key to confirm, and there is an
  opt-in checkbox to also close the pull request and delete the branches and local files. Without it only
  the pipeline task is removed — the Jira issue and the code are untouched.

### Tasks made in Cruise

A task made in Cruise gets the project's key prefix and the project's next number — `ACME-12` — set under
Settings → Project → **Tasks → Task key prefix** (2 to 10 letters, never the project's Jira key; empty, it is made from
the project's key). It reports to no tracker: its phase is its status, so nothing moves in Jira, nothing is labelled or
commented there. Its **Description** sits on its card, with **Edit**: a phase reads it as it is when the phase starts,
as a Jira task's phases read the issue. Where a Jira task's people answer on the issue, a task made in Cruise has its
card: Research's conflicts show there, and a QA agent's question hands the task to people. The QA hand-over's notes stay
on the card instead of going into Jira fields. **Start QA** deploys it by hand only: the QA app deploys a Jira issue by
its key, so the autopilot leaves such a task for a person to deploy, and its documents have no **Send to Jira**. Its
acceptance bugs live in Cruise too: its QA agent files the bugs a
FAILED report lists, and a person files one with **Report bug** on the **Bugs** tab while the task is in QA; each gets
the project's next key, and the bug-fix flow fixes it as it fixes a Jira bug. Slack's `/cruise` and a chat's
**Create task** make their tasks where **Tasks → New tasks go to** says: `CRUISE` (the default) or `JIRA_AND_CRUISE` — a
Jira issue first, as before; every project with a Jira project was set to `JIRA_AND_CRUISE`, so nothing changed for it.
**Add Task** opens on the same place: **From Jira** for a project set to `JIRA_AND_CRUISE`, **New task** otherwise.
`cruise new "<title>" -d "<text>" [--repo <repo>]` makes one from the command line. Jira is optional: a project without it
makes all its tasks this way, and **Get started** no longer asks for it.

### Tasks from GitHub Issues

Switch this on in **Settings → Project → GitHub Issues**: the open issues of the project's own repositories become tasks
of the project's key, polled together with the Jira sync — every one of them while **Issue label** is empty, only those
carrying it (for example `cruise`) once it is set.
**Labels to task types** maps an issue's other labels to a task type, which picks its phases; none named, it is a
Task. The task's text and people's comments are read live from its issue, and the task reports back to it: a comment
when picked up, when its pull request opens, a QA agent's verdict, and when the task is done — every pull request ends
with a line closing the issue, and Done closes it. **Sync sources** runs the Jira and GitHub intakes together, one
pass. An issue closed or deleted while its task still runs puts "needs attention" on the card, so a person decides
whether the work goes on or the task stops.

**Instant updates from GitHub**, in the same section, makes the project take an issue as soon as it is opened,
labelled, edited, reopened or closed, rather than at the next sync: the Cruise GitHub App's webhook tells the portal,
and the project runs its GitHub pass within seconds — one pass for a burst of changes. The regular sync goes on as the
safety net. It needs the platform's webhook: a platform administrator puts the app's webhook secret in **Platform
settings → Integrations**, and in GitHub the app gets the Webhook URL `https://<the portal>/api/github/webhook`, the
Issues permission (read) and the **Issues** event. Then the organization connects the app: install it on your GitHub
organization, and in **Organization settings → GitHub** press **Connect GitHub App** and authorize the app on GitHub's
page. Each installation your GitHub account reaches on the GitHub organization of one of your projects is connected;
GitHub's events reach your organization's projects only through an installation connected to it, never another
organization's, whatever GitHub organization a project names. The project section says whether the app is connected
and shows the last event GitHub sent for the project's repositories, so you can tell it works.

### One piece of work, one task

An open GitHub issue whose title names a Jira task of the project, or whose text carries a Jira issue's address, is
linked to that task instead of becoming a second one of its own — and a synced Jira issue naming a GitHub issue
already taken works the other way round. Several items claiming the same work at once is a sync warning rather than a
guess; link them by hand with **Link…** on the card. **Unlink** says two linked items are different work after all,
kept apart for good. **Duplicate of…**, on a task nothing has touched yet, folds it into another already doing the
same work and deletes it, moving its issues across.

### Finding tasks

Filtering, search and paging all happen on the server, so they apply to **every** task, not just the rows
currently on screen. `N matching` next to the filters is the size of the whole filtered set.

| Control | What it does |
|---|---|
| **Search** | Matches the issue key or the summary. Applied shortly after you stop typing. |
| **Only mine** | **On by default.** Keeps tasks assigned to you in Jira or started by you here. Turn it off to see the whole board. |
| **Phase**, **Pipeline status**, **Jira status**, **Issue type**, **Repository** | Multi-select; several values inside one filter mean "any of these", and different filters combine. |
| **Completed: _days_** | Appears when you open the list from the Dashboard's **Over time** — a month's or a week's bar, a number of the table, or **Open them in Delivery**: only the tasks completed on those days (UTC), the same ones the Dashboard counted — Only mine is off, so the number matches. Its × removes it. |
| **Clear** | Resets everything, including Only mine. |
| **Per page** | 10 (default), 25, 50 or 100, with Prev/Next and `1–10 of N`. |

On a tablet and a phone the search and **Only mine** stay in sight, and every other filter — Queued, Stage, Phase,
Pipeline status, Jira status, Issue type, Repository — is behind one **Filters** button, with how many are on: a panel
under the button on a tablet, a sheet from the bottom on a phone, whose **Show N tasks** closes it (Per page is there
too on a phone). The filters that are on show as chips under the bar: each × takes one off, **Clear all** every one but
Only mine.

The filters live in the address bar, so a filtered list is a link you can share.

### The Dashboard

A project's first page. Its top half is **now**; everything under **Over time** is counted for the period you pick.
Each part loads by itself, so what is ready shows at once and the rest follows.

![The Dashboard: what waits for a person, the counts and today's activity](guide-images/dashboard.png)

- **The first line** says how many tasks wait for a person and since when the oldest has waited, and what is running
  or failed. Beside it, the connections: *All 10 connections up*, or which are down — open it for every connection
  and why one is down (a connection's own sentence for every member; what an unexpected failure threw, which may name
  an address, for a manager). They are checked at most once a minute, all at once, so a slow service holds up only
  this line.
- **The counts** — Waiting for a person, Running, Queued, Failed, Not started — each open those tasks in Delivery.
- **Waiting for a person** lists every task a person has to act on, the longest-waiting first: how long it has waited
  (amber from three days, red from a week), what it waits for — an approval, people testing, a failed phase to look
  at, a GitHub issue that went away — and a button to it. **Mine** keeps the ones assigned to you, started by you or
  run under your name, as the Delivery list's Only mine does.
- **Today** folds the audit log since midnight into a line per person and task (a manager sees everybody's, anybody
  else their own); **Open audit log** has the rest.
- **Over time**: **Month**, **3 months**, **6 months**, **Year** — each back to the first day of its first month — or
  **Custom**, two dates picked on a calendar with quick ranges (on a phone, a sheet with two date fields). **Tasks by
  month** has a bar per month of the tasks finished in it, and a table of the tasks started and done and their
  average time from start to finish; a period of two months or less is counted by week. A month the period cuts, or
  the one still going, is lighter. A bar or a number opens those tasks in Delivery. **Where the time goes** splits the
  average time of the tasks finished in the period into the time inside their phases and the time between them —
  waiting for an approval, a runner or a person — and names the longest phases. A phase run again counts its last run.

The period is in the address (`?period=m6`, or `?from=2026-07-15&to=2026-10-31`), so a Dashboard is a link you can
share too.

### Pipeline status

| Status | Meaning |
|---|---|
| **Pending** | The phase has not been started yet. |
| **Running** | An agent session is working right now. |
| **Preparing…** | The portal accepted a start and is getting it ready — reading Jira, preparing the workspaces — before the agent session begins. The status filter counts it as Running. |
| **Awaiting Approval** | The agent finished; the phase is waiting for your decision. |
| **Completed** | The phase is done (also the state of a finished task). |
| **Failed** | The session ended with an error, or a watchdog stopped it. |

Badges you may see next to the status:

- **idle** — while a phase is Running, the time since the session last produced output. If it keeps
  climbing the session is stalled; a watchdog restarts it automatically after the idle timeout. Not shown while
  Preparing…: no session runs yet.
- **Jira ahead** — the Jira issue is further along than the phase here. Usually that means somebody moved the
  ticket in Jira by hand; the portal's own statuses are set as each phase is entered. Open the task to see
  which status Jira is in and what closes the gap.
- **QA deploy needs you** — the autopilot could not deploy to QA by itself; the reason is on the card.
- **Needs a person** — Cruise stopped the task and waits for someone to decide how it goes on; hover the badge for why,
  open the task to decide (see *When Cruise stops for a person* under The task card).

---

## 2. The phases

Every phase produces a markdown document under `docs/{ISSUE-KEY}/` in each target repository, which you
can read in the **Documents** tab.

<!-- phase-table -->
| Phase | What Cruise does | What you do | Document |
|---|---|---|---|
| **Research** | Explores the codebase and the issue, and describes what exists today and what is affected. | Read research.md and approve it. When Research found conflicts between the task's sources, answer them first: it runs again with your answer. | `research.md` |
| **Design** | Proposes the technical solution — approach, components, trade-offs. | Read design.md, then approve it or ask for changes. | `design.md` |
| **Plan** | Turns the design into an implementation plan: target files, breaking changes, unit-test plan, definition of done, and a scope estimate. | Check the plan and its scope, then approve it or ask for changes. | `plan.md` |
| **Implement** | Writes the code, runs the build and tests, pushes the branch and opens the pull request. Its early reviewers — two review bots and the people who lead the task — are asked as soon as it opens; the reviewers per repository wait for Review. The tests run only while Run tests in agent sessions is on. | Look at the pull request, then approve Implement to send it to review, or ask for changes. | `implement.md` |
| **Review** | Requests the reviewers when the phase starts, then watches the pull request: it answers every review comment — on the code, in a review, or in the conversation — and pushes a fix where the ask is real and inside the task. | Read the pull request and approve it in GitHub, say no to changes outside the ticket, then approve Review. | `review.md` |
| **Preparation** | Human-driven: the change is deployed to a QA environment — Start QA lives here. | Press Start QA to deploy the task to a test server. | — |
| **Testing** | Human-driven: the environment is tested; bugs found here come back as acceptance bugs. | Test the change on the test server and report the bugs you find. | — |
| **Test result** | Human-driven: the run is reviewed and the task is closed. | Review the run and close the task. | — |
| **Done** | The task is finished. | Nothing: the task is done. | — |
<!-- /phase-table -->

The same two columns are on a task's page: **ⓘ** beside *Now* opens what Cruise does in the task's phase and what it
needs from you, with the phase that comes next, and hovering a phase under **Progress** shows them too. *Early
reviewers* and *Tests in agent sessions* below say more about Implement.

Each phase can also run with skills: ready-made know-how such as an investigation routine, a plan review or test-driven
development, which the organization installs under Organization settings → **Skills** and the project gives to its
phases (see *Skills* under *Settings*, and *Run settings* below).

**Preparation**, **Testing** and **Test result** are the QA phases, and they are off until somebody turns them on. An
organization gets QA by its manager's switch (Organization settings → Profile → **QA phases**) or a platform
administrator's (Platform admin → Organizations → the organization → **QA phases**). A project follows its
organization from the day it is made, and the setting can be changed in the project itself: **Settings → QA → QA
phases** switches QA off for that project alone, and on again to follow the organization. The same switch is in
**Projects** → the project's **⋯**, where a project without QA shows **QA off**. Without QA every task ends at Review, and
no page shows a QA phase — not the task list, the task card, the dashboard or the settings. QA cannot be switched off,
for an organization or for a project, while one of its tasks is in a QA phase; the page says which task holds it.

Which phases a task runs is settled when the task is created, by two things: its **issue type** (the
**Phases per issue type** setting) and whether the Jira issue carries the **dev-testing Jira label**
(**Settings → QA → Dev-testing Jira label**; a project that named no label has none). A labelled issue is one the team has
said a developer tests themselves, so its task gets **no QA phases at all**: Review is its last phase, and
approving that is what closes the task. The label is read once, at creation — adding it to an issue whose task
already exists changes nothing. Leaving the setting empty turns the label off entirely — this effect and the
QA permission it also grants (see *Starting QA*). Either way you can change the phases per task afterwards —
see *Skipping phases* below.

### Tests in agent sessions

**Settings → PR & Review → Run tests in agent sessions** decides whether agent sessions write and run tests.
It is on by default: Implement writes tests from the acceptance criteria and runs them red, then green; an
acceptance-bug fix starts from a failing test; review and QA rounds re-run the tests. Turned off, no session
writes or runs a test — Implement, acceptance-bug fixes, review rounds and QA reworks check the build and the
linter only, and your CI runs the tests on the pull request. A red build then goes to the CI-fix session
(**Auto-fix failing CI on PRs**), which still runs the tests CI reported; with that switch off as well, a red
build waits for a person. So does a build still red after **CI-fix sessions per PR** of them in a row (**Settings →
PR & Review**, 3 by default): the Log says so, and a green build or Request Changes — on a bug fix, Retry too — gives
the pull request the full number again. An acceptance bug always follows the same setting as its task, and external agents
follow it too. A test a reviewer asks for by name is still written, just not run. **Require TDD** has no
effect while the setting is off.

### Several repositories

A task can target more than one repository. Each phase runs once **per repository**, in order (the
primary repository first, then the rest alphabetically). While a phase runs you see
`running target 2/3` in the Repositories block, and each repository gets its own copy of the phase
document. The primary repository is the project's **Primary repo** (Settings → Project → Repositories & branches), and
so are the repositories to choose from (**Target repos**): neither has a default, and no phase starts — nor **Retry &
continue** — until the primary one is set, saying so (*Set the primary repository in Project settings → Repositories &
branches*); a queued task waits with the same line. The same holds for the **Base branch** — the branch every task
branch starts from and every pull request goes to (`main`, `develop`…): Cruise assumes none, and no phase starts until it
is set (*Set the base branch in Project settings → Repositories & branches*). A new project starts with none of the
three: set them in Repositories & branches before its first task; the Get started checklist names what is left.

### PR size guardrail

During Plan the agent estimates the scope. If it exceeds the configured limits on files and lines, the
plan gets a **Decomposition** section proposing sub-tasks, and the task card shows a
**PR Size Guardrail Triggered** warning. Read that section before letting the task continue — the work is
probably worth splitting into several tasks.

---

## 3. How a task moves through the flow

1. The task appears (from Jira sync, Slack or manually) with the first enabled phase **Pending**.
2. You press **Start** — the status reads **Preparing…** while the portal gets the workspaces ready, then the agent
   session begins and it reads **Running**. Live output streams into the **Phase output** tab.
3. When the session finishes, the status becomes **Awaiting Approval**. Read the document it produced.
4. You either approve it or send it back:
   - **Approve & Run Next** — accept the phase and immediately start the next one.
   - **Approve Only** — accept the phase and stop. The next phase stays Pending until you start it.
   - **Request Changes** — send feedback and re-run (see below).

   On **Review** there is one **Approve** instead of the pair: what comes after it is Preparation, which has no
   agent session — or, on a task with no QA phases, nothing at all — so "Run Next" would have nothing to run.
   Approving Review first hands the task over to QA — the issue's Notes for QA and Migration config are written —
   and only then moves it on; see *The QA hand-over* below (a portal can switch that step off).
5. Repeat until Preparation. The QA phases have no agent session: deploy, test, review the result, and approve
   each one.
6. Approving **Test result** moves the task to **Done** — or, on a task with no QA phases, approving
   **Review** does, because there is nothing after it.

![A task in Review: the agent watches the pull requests, and one waits for a person's approval](guide-images/task-review.png)

The Jira issue is moved for you as the task progresses — there is no status picker to press. Which status is
set at which milestone is the **Jira status map** in Settings, and the **Auto Jira transitions** toggle right
above it decides whether the portal sets any of them at all; with the toggle off you move tickets yourself. Its
pickers list the statuses of the **Jira project key** on the page — just picked or saved — and say why under them
when Jira does not list them: Jira not connected, or no such project for its account.
Entering **Review** is what announces the work: that is when the portal requests the reviewers on every pull
request and sets the map's *ready for review* status. The reviewers are the ones
**Reviewers per repository** names, plus anybody an external agent recommended for that pull request in its result
— each asked in a request of their own, so a recommendation GitHub refuses costs nobody else theirs (the Log says
who was not asked and why). Somebody an agent recommends in a later round of review fixes is asked as
soon as that round lands; nobody already asked is asked again. With **Assignee from the recommended reviewer** on (Settings → Jira, off as
Cruise ships), an issue that has no assignee when Implement's result arrives gets the reviewer the implement agent
recommended first: the member of the project who has that GitHub account — by their GitHub sign-in, matched by
GitHub's own id, or by the token they saved for the project — found in Jira by their email. The issue gets a comment
saying why (the built-in message **Assignee set from the recommendation**); a link of that chain not found is a line
in the task's log, and the issue keeps no assignee. Only the issue's assignee changes: the task's owner in Cruise
stays who it is. Cruise's Jira account needs the *Assign issues* and *Browse users and groups* permissions. Finishing **Implement**
announces nothing to Jira and asks none of those reviewers — the phase does not move until you accept it, and asking
people for a review before that pulled them into a pull request nobody had approved. The map's *review bots finished*
status follows the bots instead: it is set in Review once every review bot asked on the pull requests has reviewed them
— once, on any commit — and Cruise owes no answer to a comment, or once **Wait for review bots** (120 minutes from the
start of Review; 0 waits for nothing) is over, the task's log naming who did not review. It moves the issue only from a
status Cruise left it in — none yet, *work started*, *ready for review* — so a project that wants the issue to read
*Ready for Review* only after the bots leaves *ready for review* empty and names it for *review bots finished*. The
first review or comment on the code by a person then moves the issue to the map's *in review* status: a review bot,
Cruise's own account, the pull request's author and a reply Cruise posted are no person reviewing.

**Early reviewers.** A pull request gets a first round of reviewers before that: by default as soon as Implement opens
it, while the phase waits for your approval. They are **Bot reviewers per pull request** accounts of **Bot PR reviewers**
(2 by default), picked at random for each pull request — from the bots a repository's entry in **Reviewers per
repository** names, when it names any, else from all of them — and, with **Ask the task's people early** on, the task's
owner and its Jira assignee, when Cruise knows their GitHub account from their personal GitHub token or their GitHub
sign-in. The bots' comments are answered while Implement waits, as on any open pull request, so their findings are in
before a person looks. A bot GitHub refuses (not a collaborator of the repository) gets its place taken by another,
and the Log says which and why; whoever opened the pull request is never asked. The Log names everyone asked: the people
leading the task, and the bots with the list they were picked from. **Early reviewers asked** (Settings →
PR & Review) moves the moment to entering Review, together with the reviewers per repository. Each pull request is
asked once; a new one — after a Full rework — is asked again, and nobody asked early is asked again on entering Review.

**Limits on a review.** **Review rounds per pull request** (10 by default) and **Pull request growth allowed (%)** (50 by
default), in Settings → PR & Review → Approval, stop a task for a person when a pull request goes back and forth too
often or grows past what Implement left — see *When Cruise stops for a person* under The task card. **Files not counted
in PR growth**, next to them, names the files a pull request's growth leaves out.
Approving **Review** counts as the review being complete: once the QA hand-over has written the issue's Notes for QA
and Migration config (at once, when the hand-over is switched off), the issue goes to the map's *Ready / approved*
status — on a task that has QA phases. Nothing else moves it there: the end of a review session no longer does, however many approvals
are in. A task with none will never join a test
queue, so it never passes through that status: approving its Review closes it, and the issue goes straight to
the map's *done* status. If a transition fails (a workflow without it, or a
permission), the card says so in Needs attention instead of leaving the ticket quietly behind.

**Every status in the map is the project's own.** Workflows differ between organizations, so the portal assumes none:
a step the map names no status for is skipped, and the issue stays where it is. The same goes for the status ready
issues are in (with none chosen, nothing is taken from Jira), the label put on an issue when work starts, the
dev-testing label and the rules that drop templated review comments.

### The QA hand-over

Approving **Review** — by hand, with `cruise approve`, or by the autopilot — no longer moves the task at once. It
starts the hand-over to QA: a session that may only read files goes through the ticket and the final pull requests —
after every round of review fixes, CI fix and merge — and works out what goes into the issue's hand-over fields.
It runs on the engine the phase runs on (Model per phase). Claude is held to reading by its CLI's own list of tools;
Codex and Gemini run inside the session sandbox with the project's directory mounted read-only and no GitHub token in
their environment — whether or not **Session sandbox** is switched on for sessions. On a server where the sandbox
cannot run at all the hand-over goes to Claude, as it always did.
The card reads **Handing over to QA** meanwhile; **Stop** cancels it, and the review stays approved and waiting.

- **Notes for QA** always has exactly two sections, *What to test on top of the ticket:* and *What else could be
  affected:*. Each lists facts — what behaves differently, what else uses what changed — never how to test it, and
  never code, file names or links. A section with nothing in it says *Nothing to add.*
- **Migration config changes** lists what the release needs — database migrations, settings, environment variables,
  feature flags, manual steps — one line each, or says just *None*.

Once the fields are on the issue the task moves on — to Preparation, with the issue in the map's *Ready / approved* status, or, on a
task with no QA phases, to Done. What was written is in Jira, and the new phase's Log opens with it; the card does
not repeat it.

A task with no QA phases after Review — a dev-tested issue, say — hands over to the release instead, and the card
reads **Handing over to release**. Nobody tests it, so the session is asked for **Migration config** alone, for
whoever deploys the release, and **Notes for QA** just says *QA was skipped.* With the Migration config field off
there is nothing to ask, and the note is written at once.

The fields go to the task's Jira issue. A task made in Cruise or taken from a GitHub issue writes them to the Jira
issue linked to it — the one its status moves already follow — and one with no Jira issue linked is not handed over
at all: approving Review moves it on at once. A task an external agent implemented has that agent answer; one that does not take it within the wait
below, fails, or goes quiet hands it to a local session. Implement no longer writes these fields, and a task whose
phases have no Review hands over the same way when Implement is approved.

A field is written only while it is empty on the issue or still holds what Cruise's own hand-over wrote there last.
One somebody wrote or edited in Jira — or filled in by hand — is left exactly as it is, with nothing added, so whatever
reads Migration config finds one author's text. The card then shows **Hand-over fields kept as written in Jira** with
Cruise's version of each: **Replace in Jira** writes it over theirs, **Keep as it is** leaves theirs; either ends it. A
later hand-over — after a Jira Rework, say — writes the fields again by the same rule.

If the hand-over fails — no answer, an answer that cannot be read, Jira refusing the fields — nothing is written, the
task stays in Review and the card says why, with two ways on:

- **Retry hand-over** (or Approve) asks again, from the code as it is now.
- **Fill in by hand** opens the fields — with what the failed attempt made, or their empty shape — for you to correct
  and send. They are written to Jira exactly as you leave them, and the task then moves on as your approval would; a
  field left empty says there is nothing to add. If Jira refuses them, the form stays open with Jira's words.

Now and then Jira takes the fields and the task still cannot move on — the database refusing the move, say. The card
then says the fields are on the issue, and either way on writes them again and moves the task.

Every attempt is kept on record — who approved, who made the texts, what they were and how it ended — so a retry
never hides what the attempt before it did.

**Settings → Project → QA** decides whether the step runs at all, and where its texts go — they are custom
fields of one Jira, and most Jiras have neither:

- **QA hand-over** — the switch. Off: approving Review moves the task on at once and nothing is written.
- **QA hand-over: Notes for QA field** and **QA hand-over: Migration config field** — the Jira custom field each
  is written into (an id such as `customfield_10000`), or `off` to leave that one out. Only custom
  fields are accepted, so a typo is refused when you save and no setting can point the hand-over at the description.
  The Jira fields inspector lists the two among the fields the portal uses.
- **QA hand-over: wait for the agent** — how long an external agent has to take the work order (15 minutes by
  default) before a local session does it.

**Reaching Done leaves a name in Jira.** Every status the portal sets is set with its own shared Jira
credentials, so the issue history reads "<bot> changed Status" and says nothing about who decided it. When a
task reaches Done, the portal therefore comments on the issue naming whoever approved the phase that closed
it — "QA approved by …" for a task that ran the QA phases, "Review approved by …" for one that had none, so the
note names a step that actually ran. The transition itself cannot carry their name without their personal Jira
token, which the portal does not use.

**Leaving Review needs a person, unless Autopilot is on.** Reaching the approval threshold on every pull
request is not by itself enough: the portal keeps the task in Review, waiting for you to press **Approve** —
which is also what moves the Jira issue. With **Autopilot** on, the same approvals take the task to Preparation
and move the issue without asking — but only where there is a Preparation to take it to. When Review is the
task's last phase, leaving it closes the task, and that the autopilot will not do: it waits for you, however
many approvals landed (see below). Either way the review documents are written first, and the approval counts
on the card keep refreshing while the task waits. Approving stops that watching: the pull requests are no longer
polled for reviews, so a comment left on them afterwards gets no automatic reply.

**A standing change request holds Review too.** If a reviewer has requested changes and has not since approved
or dismissed their own review, the task stays in Review whatever the approval count says — the autopilot
included. Approvals from other people no longer carry a task past somebody's open objection. A *review bot's*
requested changes deliberately do not hold anything: its verdict is treated as an opinion in both directions,
exactly as its approval has never counted towards the threshold. When the portal cannot read a pull request's
reviews at all, it holds as well and says so in the log — not knowing is not permission.

**How the agent weighs a comment.** Every comment a person leaves gets an answer; not every comment gets a code change.
The agent is told, per comment, who wrote it (a person or a configured review bot) and whether that author is
blocking the pull request, and it is given the task's own boundary — the Jira summary, the description, the
mapped context fields and the list of files the pull request touches. Then:

- **A blocking request inside the task** is dealt with the usual way: fixed, or declined with reasons.
- **A blocking request outside the task** is *not* quietly implemented. The agent replies that it is out of
  scope, says what a separate ticket would have to do, and flags it for you — the task stays in Review, so the
  call is yours.
- **A person's passing remark** becomes a change only where the problem is real, visible in this pull
  request's code, and inside the task. Otherwise it gets a reasoned answer.
- **A review bot's remark** has the highest bar. Bots routinely describe failures that cannot happen here, so
  the agent has to find the caller, the path or the input that would actually produce the case before touching
  a line; finding none, it answers `Not reproducible:` with what it checked and changes nothing.
- **A person always gets an answer**, in the same session. A question — "any feedback?", "why?" — is answered
  with where its thread stands; an acknowledgement gets a one-line `Noted:`; and a fix the agent agreed to but
  could not commit or push is answered anyway, with `Agreed, not pushed:` and what stopped it. Only a review
  bot's comment that asks for nothing — "LGTM", an FYI — goes without a reply.

Replies are terse and always one of seven: `Fixed in <sha>:`, `Agreed, not pushed:`, `Declined:`,
`Out of scope of <KEY>:`, `Not reproducible:`, `Answer:` or `Noted:`. Each carries a hidden marker, so the
portal knows its own replies when it reads the pull request again and never takes them for new comments.
Review bots are also never asked for a re-review after their comments are answered — asking produced fresh
comments, which produced another session, round and round.

The portal checks that the answer is really there. After a session it reads the pull request again: a person's
comment with no reply from the agent after it goes to the next session once more, marked as still unanswered,
and the task does not leave Review meanwhile. If that session leaves it unanswered too, the portal replies on
the pull request itself that a person has to answer, and says so in the task's Log. A QA bug-fix pull request
works the same way, within its review attempts.

**Autopilot** does steps 2–4 for you: the task auto-advances and auto-starts every next phase without
manual approvals — including handing a reviewed task to Preparation once its pull requests are approved, which
is the one phase that otherwise always waits for you. It stops at Preparation, because the QA phases need a
human, and before Done. It moves on only from a phase that finished; a failed one waits for you, and **Approve
anyway** stays your button. Turn it off to approve each phase yourself.

**The autopilot hands a task onward; it never closes one.** Carrying a reviewed task into Preparation is safe
because QA still stands between it and Done, with a person on every one of those approvals. Closing a task is
not: that is the "merge to prod" call on the ticket, and it stays yours. So the autopilot stops at a task's last
phase, whichever it is, and waits for you to press **Approve**: Review on a task with no QA phases, however many
approvals the pull requests collected, or Research or Implement on an issue type whose phases end there. The Log
says when it stopped for this reason.

**The queue.** Only a limited number of agent sessions run at once: the server's limit (Platform settings → Execution
& paths → **Max concurrent sessions**, 2 as Cruise ships), every organization's together, and within it each
organization's own — a new organization runs **1** session at a time, one given no limit of its own is held by the
server's alone, and a platform administrator sets it on the organization's page (Platform admin → Organizations → the organization →
**Concurrent sessions**, with how many it holds now). Every session counts — a phase, a review round, a CI fix, a merge,
a bug fix, a QA hand-over — and so does a start being prepared. A Start or **Retry & continue** past a limit says which:
*No free session slot: all 2 session slots of the server are in use*, or *… your organization's 1 concurrent session
is in use*. A review round, a CI fix or a bug fix that finds no slot free is not prepared and waits for the next pass of
whatever starts it. A task put in the queue — by auto-start, or with `cruise run KEY --queue` — while the slots are
busy waits there and shows a **Queued — waiting for session slot** banner. The queue takes turns by organization: on
each pass the organizations go first in turn, and inside each one its projects, so an organization with many projects
does not take every free slot from one with a few. A project whose organization is at its own limit starts none of its
queued tasks that would run on Cruise's servers, with nothing in their Log, until one of the organization's sessions
ends; a queued task whose phase goes to the organization's own agent takes no slot here, and starts all the same. A queued task that may
not start on Cruise's servers at all for now — its project archived, its Claude subscription paused, or an organization
whose sessions don't run here — shows **Queued, not started:** and why instead, and its Log says so once for each new
reason. Queueing a task the queue could never start (the CLI's `cruise run KEY --queue`) is refused with that sentence. A task with
no repositories cannot be queued or started at all: there would be nowhere to run the agent. A start from the
queue that fails is tried again on the next pass; after five failures in a row the task leaves the queue and its
phase fails, with the last error in the Log (`AUTO-START GAVE UP`). **Retry & continue** starts it again.

---

## 4. The task card

### The page at a glance

![A task waiting for approval of Implement: the Now card, the pull requests, Progress and Details](guide-images/task-card.png)

At the top: the task's key, its repositories, a pill with its state, its title — and the buttons of that state. On a
computer, the left column holds the **Now** card, the pull requests and the tabs; the right column holds **Progress**,
**Details** and **Run settings**. Below 1100 px everything is one column, Progress turns into a line of the phases, and
Details and Run settings move under the tabs. On a phone the buttons move to a bar at the bottom of the screen and
every dialog rises from the bottom as a sheet.

**Now** says what is going on in one sentence, under a band whose colour says whose move it is: blue — work is going
on; amber — your turn; red — something failed; grey — the task waits on someone else; green — done. The band says
since when, and for how long. Under the sentence, **Needs attention** lists what wants a look, one row each with at
most one button: red rows block (a pull request with conflicts — **Resolve conflicts**; a failed build; a token GitHub
refused; a question that never reached Jira), amber ones want a look (unresolved review threads, Jira ahead of the
portal or refusing a move, the PR size guardrail before Implement, work that would run on the shared token, an
autopilot that could not deploy to QA), grey ones are for the record. A row goes away by itself once its cause does.
At the bottom, whom the task waits on — *Waiting on reviewers: PR #1255 has 1 of 2 approvals* — or what runs next —
*Next: Implement runs on Forge*, with **Change** while that can still be changed.

### When Cruise stops for a person

A task that goes off track stops by itself and calls a person, instead of running on. Above everything else the card
then says **Cruise stopped: this task needs a person**, one line a reason, each with who or what stopped it:

- **Review round limit reached** — a pull request had every review round the project allows (**Review rounds per pull
  request**, 10 by default). A round is a reviewer's questions, then the answer of Cruise or of the account that opened
  the pull request; Cruise counts them from the pull request's comments and PR Info shows them. At the limit no new
  round starts, and Cruise says so on the pull request in a comment of its own.
- **The pull request grew past its plan** — a pull request changes more files than when Implement was approved, by more
  than the project allows (**Pull request growth allowed (%)**, 50 by default), with the new files named. Files that
  grow with a change rather than with its scope are not counted: those that match **Files not counted in PR growth** —
  patterns like `*.lock`, `go.sum` or `migrations/`; lock files, generated code and migrations of the usual tools
  unless the organization or the project changed the list, and with the list empty every file counts. A pull request
  already in Review when this came is measured from Cruise's first look at it.
- **The change departs from the plan** — the agent wrote a line that begins `PLAN CONFLICT:` in implement.md, in
  review.md after a round of review comments, or in its result.
- **The agent asks for a person** — the agent wrote a line that begins `NEEDS HUMAN:` in its phase's document or its
  result: access it does not have, a decision only a person can take. Each line stops the task once, however often its
  document is read again.
- **The QA agent went silent** — a QA agent at work on the task has not been heard from for longer than **QA agent
  silence**. Cruise clears this one itself once the agent is heard from again or no longer works on the task.

While one stands, the autopilot does not move the task and Cruise starts no work of its own on its pull requests: no
round of review comments, no CI fix, no review summary. Its people are told (**Needs a person** in Settings →
Notifications), and the task list marks it **Needs a person**. Two ways on:

- **Continue with Cruise…** — Cruise goes on as if nothing had stopped it: the autopilot moves on, and in Review the
  next round of comments goes out at the review monitor's next look. A pull request at its round limit gets as many
  rounds again; one that grew counts from the files it has now. A note, when you write one, is in the Log and among the
  task's change requests: the next round of review comments reads it, and an external agent gets it with the task's
  earlier requests.
- **Take over…** — the task is closed in Cruise, by whoever may close it at its phase, and whatever runs on it stops.
  Its pull requests, its Jira issue, its labels and its GitHub issues stay as they are, for you to carry on by hand.

### The header's buttons

One main button sits at the right (green to approve, blue to start or retry), the others to its left, and ⋯ holds
what is rarely needed. A button that would do nothing now is not shown; one you may not press is shown greyed, with
the reason on hover. Who may press them at all is one rule on every page — see *Who may act on a task* under *Your
account and roles*: somebody with no role in the project sees every button greyed with *View only: ask the project's
Lead or Project Manager for a role*, and a Product Owner sees them greyed from Review on.

| Button | When it appears | What it does |
|---|---|---|
| **Start _phase_** | The phase has not started | Runs the current phase. With no repositories yet it says **Set repositories**: a picker opens first, then the phase starts. |
| **Start QA** | Phase is Preparation, before the deploy | Opens the Start QA popup. Greyed, with the reason, if you may not start QA (see below). |
| **Stop** | A session runs, a start is being prepared, or the QA hand-over is in progress | Kills the running session, or cancels the start or the hand-over. |
| **Retry & continue** | The phase failed — in ⋯ while a session runs | Resumes the phase from where it stopped, keeping the work already committed, instead of starting over. On QA it re-runs the QA rework of the open pull request. **Start _phase_ over** in ⋯ runs a failed phase from the beginning instead. |
| **Approve & run _next_** / **Approve only** | The phase waits for approval, and it is not Review or a QA phase | Accept the phase, with or without starting the next one. |
| **Approve & hand to QA** / **Approve & close** | On Review | Accept the review: the portal writes Notes for QA and Migration config to the Jira issue and moves the task to QA — or, with no QA phases after it, closes the task. Nothing that follows runs an agent session, so there is no second button. |
| **Retry hand-over** / **Fill in by hand** | The QA hand-over failed | Try writing the hand-over to Jira again, or correct its fields yourself and send them. |
| **Approve & close** | On Testing and Test result, and on Preparation once the deploy has happened | Close the task. A QA agent may press it on a QA phase for a QA person who decided; the next phase's Log then opens with *Approved by <name> (<email>) through QA agent <agent>*, and the approval is in that person's own activity. While a QA agent is at work it is a secondary button. |
| **Approve anyway ▾** | The Implement phase is Failed but every repository has a pull request or its `implement.md`, and at least one pull request exists | Accepts an effectively-finished phase that ended in an error — and runs the next phase, or not. |
| **Request changes** | Once anything has run — in ⋯ while a session runs | Sends feedback and re-runs, or starts over — see below. |
| ⋯ → **Close as done…** | To whom the project lets close a task at its phase — see below | Ends the task now, at whatever phase it is in: it goes to Done. |
| ⋯ → **Duplicate of…** | Before anything has run | Folds the task into another one that already does the work. |
| ⋯ → **Delete task** | Always | Deletes the task (same confirmation as in the list). |

Every action answers with a short message at the corner of the screen — what was done, or what went wrong and why.

**Close as done…** asks first: *Close ACME-1290 as done?* with the phase the task is in. Whatever runs on the task — a
session, a start being prepared, the QA hand-over, an external agent's run — is stopped first, as **Stop** stops it, and
the dialog says so while something runs. On a Jira task, **Move the Jira issue to Done** (ticked) moves the issue to the
status the project's Jira status map names for Done and says in the ticket who closed it and why; a project that names
none has the task closed anyway, and the answer and the Log say the issue stayed where it was. With open pull requests,
choose **Leave them open** or **Close them on GitHub and delete their branches** — as the task's owner, the way a Full
rework clears them; a merged pull request stays as it is. **Why** is required. The task then reads as any Done task — in
the list, on the Dashboard and here — and its Log opens with *Closed as done at Implement by <you>: <why>*, followed by
what was done; the audit has the same. From Done, **Request changes** can still start it over with a Full rework. A QA bug
fix still pending or running is left as it is — a bug fix has no Stop of its own — and the answer names it. Who may close
is the project's choice (**Project settings → Tasks → Who may close a task as done**): a matrix of roles — Developer, QA,
Lead, Project Manager, Product Owner — and phases, a tick for each role at each phase it may close a task in; the QA phases
only where the project has QA. **Fill with defaults** ticks Developer up to Review, QA in the QA phases, Lead and Project
Manager in every phase, Product Owner in Research, Design, Plan and Implement. The organization's manager always may; with
nothing ticked nobody else may, and the item is not in their ⋯. Close as done follows this matrix alone: a Product Owner
ticked at Review may close a task there, though every other button of it is theirs only before Review.

When **Approve on GitHub at these phases** (Project settings → PR & Review) names the phase, a developer's or lead's
Approve of it — any of the buttons above — also approves each of the task's pull requests on GitHub, under their own
GitHub token for the project (My profile). The Log says per pull request whether it was approved there, and why not. None
is named until a project picks them.

### Run settings

At the bottom of the right column (below the tabs on a tablet or phone), open while it can still change something
and folded with a word of why once it cannot; gone once the task is done.

**Skills** has a row per phase: its state — *Done, with 2 skills*, *Running, no skills*, *Project's choice: 2 skills*,
*This task only: 1 of 2 skills*, *Off for this task* — and the skills the project gives it under Settings → **Phases &
skills**, each one the phase skips struck through with why: the phase runs on another engine than Claude Code, the
skill needs tests the project's sessions do not run, or the task turned it off. Until a phase starts, its switch turns
its skills on or off, and **Change** opens them for this task only: an offered skill with a switch, a required one on
(*Required by the project*), and **Back to the project's choice** while the task differs from it. Each change saves at
once; one the server refuses says why beside its phase. The session is told to use the required skills, and uses an
offered one when it fits the task; what they turn up becomes the entries in
the **Insights** tab. A new task starts with Skills on for its Research, Design, Plan and Implement phases that have
skills, while the project's **New tasks run with skills** is on. A phase an external agent runs uses the skills installed on
the agent's machine. You cannot change Skills for a phase that is running or already completed.

Which of those an agent has is in its row of Settings → **Agents**, under **Skills**: *All 6 the phases use*, or the ones
it lacks per phase — that phase runs without them on the agent — *Runs without skills* for an agent on Codex or Gemini,
and *Not reported yet* until its claim or heartbeat names its skills; with when it reported them. A missing skill never
stops a run, and the task's log says which ones the agent lacked.

### Progress

Every phase in its group — Analysis, Development, QA — with a tick when done, a ring for the current one (blue while
work goes on, amber when it is your turn, red when it failed), hollow for the ones ahead and dashed for a skipped one.
Each says how long it took (and counts up while it runs) and who ran it: *Local* for a session on this server, the
agent's name for an agent, *<name> · queued* while no agent has taken the work yet; hover it for how the run ended
and, for a local one, which engine ran it. Under each agent phase a quiet line names the engine and model it ran
on, or will run on next — *Claude · opus*. A QA agent's verdict shows under the phase it reported on — *handed to
people*, *agent passed*, *agent failed*. While a QA agent is at work the card names it and its last note; once it has
not been heard from for the project's **QA agent silence** (30 minutes unless set otherwise), the card says how long it
has been silent and when it was last heard, in amber, until it is heard again, and the task stops for a person (*When
Cruise stops for a person*). A task handed to people is not watched. A phase with a document opens it on the Documents tab. On a tablet the phases
are one line; on a phone the current group shows, with **Show all** for the rest.

**Skipping phases.** When nothing is running, **Edit phases** puts a switch beside every phase: turn one off to skip
it, or on to bring it back — for example to jump straight to Implement on a trivial change. Nothing a phase already produced is
deleted. At least one phase stays on, and a phase that ran or started is locked — its switch says why. A skipped
phase is struck through, and its switch says *Skipped*. A skipped phase before the current one — a bug's Research, when its issue type starts
it at Plan — can be put back as long as nothing has run yet: the current phase has not started, and no phase in
between has either. The task then goes back to it. Once something has run, going back would run it again; that is
a **Full rework**.

**Who runs a phase.** In Run settings, *Who runs it* chooses per phase whether Research, Design, Plan and Implement
run here or on an external agent. *Default* follows **Settings → Project → Phase execution** — *Implement
executor* for Implement, *Analyst executor* for Research, Design and Plan — and names what that is now, e.g.
*Default — Forge (global setting)*. *Local (this server)* keeps this task's phase here whatever that setting says.
*Any external agent* lets whichever agent serving the phase pick it up first; a named agent is the only one that may
take it. The task's owner, managers and the project's Lead can change it, before the phase starts; once it has, the
row says who ran it instead. Every active agent that serves the phase is listed, whoever registered it, with its owner's name: the work
then runs on that person's machine, and its pull request comes from their GitHub account. Review follows the agent
that ran Implement. Settings offers the same choices; for the analysis phases only agents serving all three are
listed, and an agent named there that is later disabled, or stops serving the phase, hands the work to whichever agent
picks it up first.

### Details: Started by, GitHub, Jira, Autopilot

**Started by** names who set this task in motion, and is recorded **once**. It begins as whoever created the
task — `jira-sync` for one pulled from Jira, which names nobody — and the first person to launch any phase
takes it from there. After that it never changes, however many people run phases, approve them or hand the
task over: it answers "who got this going", not "who touched it last".

**GitHub** is worth a look before you start a phase: it is the account this task's GitHub work
runs under — the pull requests, the pushes, the review requests, and the **author** of every commit the
agent makes. Three possible values:

- **an email** — that person's saved GitHub token is used, and commits are authored under their GitHub
  account. The commit *author* is the person; the committer stays the automation, so GitHub shows
  "authored by them, committed by the bot". `· from Jira's assignee` means nobody has claimed the task, so
  it simply belongs to whoever the issue is assigned to.
- **Shared token**, in amber — hover it: either the owner saved no GitHub token for this project, so the work runs under
  the shared token instead of their account (they fix that on My profile → GitHub tokens), or nobody has claimed the task and the Jira
  issue has no assignee, so nothing tells GitHub whose work this is. Before a pull request exists, Needs attention says
  the same. A person's own token also stays unused where the project's GitHub addresses (Sources → git) name a host the
  platform does not list for people's tokens (Platform settings → GitHub hosts for a person's own token): it is never sent to
  a server an organization chose. The task's log says so at the session's start.

Beside it, **Run as me** takes the task over: from that moment its GitHub work runs under your token.
**Clear owner** drops the claim, so Jira's assignee owns the task again. Pull requests already opened keep
the account that created them — GitHub does not allow an author to be changed afterwards.

Who may do that: anybody with a role in the project may run a task **nobody owns** as themselves — a Product Owner
before Review. A task somebody owns is handed over
only by its owner, a manager of the organization or the project's manager — the agent of the next phase works
under the owner's token, so taking somebody's task, or giving a task to somebody, is not anybody's call. A task
is given only to somebody who works in its project.

Things to watch:

1. **The owner is the first person who started or continued a phase**, and it does not move afterwards.
   Approving a phase does *not* take the task over: reviewing someone's work is not driving it. A task
   nobody has driven belongs to Jira's assignee. Hand-overs are explicit — **Run as me**, by whoever may hand it over.
2. **Every session start writes the identity into the Log**, with a `WARNING:` line when it fell back to the
   shared token. That is the fastest way to see why a pull request came out under the wrong account.
3. **Their token needs access to every target repository.** A personal token that GitHub rejects is
   deliberately *not* retried under the bot — the operation fails visibly (the phase goes Failed with the
   reason in the Log) rather than being quietly attributed to a shared account. Fixing or re-issuing the
   token is that person's job; My profile → GitHub tokens is where it is saved, per project, with a Test button.
4. **Commit authorship needs the token to be allowed to read its own account** (the `user` scope — see
   *Before you start: your GitHub token* at the top). Without it the commit still carries the right name,
   but with the portal email, so GitHub cannot link it to a profile.
5. **Autopilot and the background monitors keep using the recorded owner** — the bot does not take over
   between phases.
6. **A token saved while a phase is running arrives too late for that phase.** The agent's process is handed
   its token once, when it starts; the next phase picks up the new one.
7. Only authorship changes. Commit messages and pull-request titles follow the same rules as before.

**Jira** shows the issue's current Jira status (a reason a Jira transition failed is a row in Needs attention), **QA
tester** who tests a task handed to people, and **Test server** the link once QA has one. The link's address comes from the issue's Jira label (`Stage-12`) by the
organization's **Test server address** (Organization settings → Connections → Test Server, with `{name}` and
`{number}`); without one, the card shows the label alone. **Autopilot** switches hands-off mode on and off.

### Pull requests

One row per target repository: its name (a pulsing blue dot marks the one the running session is working in), the
pull request link — or *no PR yet* — and the branch; then what the portal last read about the pull request on GitHub,
as chips — **Conflicts**, **_n_ unresolved** (review conversations nobody has resolved — the number GitHub's merge box
shows), **Review round 3/10** (rounds so far against the limit; amber at the limit), **Build passed / failed / running**
or **No CI**, and **Approvals 1/2 · 1 human** — or just **Merged** or
**Closed**; and when it was read, with a pulsing green dot while the review monitor watches it. A repository a running
rework leaves alone says **out of scope**. Before any pull request the card says which repositories Implement opens
them in.

**Refresh** re-reads every pull request of the task on GitHub right away — approvals, conflicts, threads and the build — instead of
waiting for the review monitor's next pass. It works after the monitor has stopped as well: once QA starts, or
once the pull request is merged. What the card shows of an open pull request the monitor no longer watches is still re-read
every few minutes while the task is not done, so a merge after QA started shows on its own; its approvals are not
re-read. A merged or closed pull request, or one of a task that is done, keeps its last reading, dated in
**Last check**, until someone presses Refresh.

**Resolve conflicts** appears in Needs attention when a pull request conflicts with the base branch. After a confirmation it
merges the base branch into the task's branch in an agent session: the base wins every conflict, the task's change is
carried over on top where it still fits, and the session's log lists what it had to drop. The merge commit goes to
the same pull request — if the repository dismisses approvals on new commits, they have to be given again. The task
shows as running meanwhile, and gets its status back when the session ends, whether the merge worked or not — the log
says which. A pull request an external agent owns gets the same request as a round on that agent's queue. Not
available while something runs on the task, or once it is Done; a pull request aimed at a branch other than the base
branch is refused — merge that one by hand.

**Merge** and **Merge all (_n_)** are the project's Lead's, where the project merges from Cruise (**Project settings → PR &
Review → Merge pull requests from Cruise**, off until turned on), from the moment the review is approved — every pull
request with the approvals the project asks for, one of them a person's — through the QA phases, never once the task is
Done. Each open pull request gets **Merge**, and the card's header **Merge all** with the number of those ready: open,
approved by that rule, with no conflicts and no failing build at the last check. One that is not ready shows its button
greyed, with why on hover (*web #881 has conflicts with its base: resolve them first*). A merge asks first — *Merge api #1255
into main (squash)?* — and runs on GitHub under your own GitHub token for the project (My profile; without one it is
refused and says so), with the project's **Merge method** — squash (default), a merge commit or rebase. **Delete the branch
after merging** (off by default) deletes the branch on GitHub afterwards, and the dialog says so: QA deploys from the
task's branches, so a branch deleted before QA is over can break the test environment. GitHub has the final word: a merge
it refuses — a branch protection rule, a check still required — is said in GitHub's own words. **Merge all** merges the
ready ones one after another and leaves the rest; the card then lists per repository what became of each — merged,
skipped and why, or not merged and why. Nothing moves the task: it stays in its phase, the pull request shows **Merged**,
and the Log has a line per pull request — *Merged api #1255 (squash) by <you>*. A QA rework leaves a merged pull request
alone. Everyone else sees the card as before.

**Edit repositories** changes the repository list. Adding a repository gives it the task's branch on the next run.
Removing one is destructive and irreversible: its pull request is closed on GitHub and its branch is
deleted. The popup lists exactly what will happen before you confirm. Not available while a phase is
running or after the task is Done.

If the list is empty, use **Set repositories** — usually because the Jira issue has no affected projects
filled in. A repository must also be prepared on the server before it can be used; if it is not, the
start is refused with a message naming it, and a manager has to initialize it.

### QA environment

On any QA phase, a card under Details shows the test server: its number and status, which branch is deployed in
which repository, and any failed deployments, with a **Refresh** button.

### Tabs

The tab needed now is open unless you picked one: **Sources** before anything has run, **Phase output** while a
session runs, **Documents** while a phase waits for approval and once the task is done, **Bugs** once QA found some.
Your pick is kept in the address (`?tab=docs`), so it can be linked to (`?tab=prompts`, the old Prompts tab, opens
**Settings**). On a phone the tabs scroll sideways.

- **Phase output** — live output of the current phase's agent session. The log is replaced whole when the task moves on,
  a phase starts again or a full rework starts the task over; the one replaced is kept, and the list above the
  output then offers it — whose phase it was, why it went (*moved on*, *started again*, *phases changed*, *full
  rework*), when, and how long it is. An earlier log is shown as it was, read-only; *current* is the live one.
- **Documents** — the phase documents. Pick a phase from the chips above the text — the current phase's document
  is open first — and a repository if the task has several. **Preview** opens the document full-screen; in ⋯ it can be
  attached to the Jira issue (**Send to Jira**) or downloaded. The badge says whether it was read from the server (`local`) or from
  the task's branch (`github`) — reading from the branch takes a moment, so the tab shows a spinner while
  it loads, and an error with a **Retry** button if it cannot. **A picture a document points at is not loaded** — nor
  one in a chat's reply: the text may be an agent's, and a picture's address is a request your browser would make by
  itself, to whatever server the text names. A picture on another site shows as a link with its caption and its host,
  yours to open; any other shows as its caption.
  **Summary** puts a short summary above the document — ten to twenty lines of its facts, decisions, risks and open
  questions, in the document's own language, written by Claude in some 10–30 seconds — with **Copy** and **Regenerate**.
  It is written afresh on every ask and kept nowhere; Claude reads only the document, with no tools — so it is there for
  an organization whose sessions do not run on Cruise's servers too, on the organization's own Claude subscription (no
  subscription: *Set the Claude subscription…*). When two are being written already, try again in a minute.
  While a phase waits for approval, its own document has an **Edit** button: fix a line or two by hand, **Save**,
  and the text is written everywhere the document lives — one commit naming you, committed under the task owner's
  GitHub account (the portal's if they have none) on the branch, or locally in the portal's working copy when the
  branch is not pushed yet, and the store — so the next phase and the pull request read it. A document somebody
  changed since you opened it is refused, and a save is refused while a session or an agent's run works on the task;
  the task log shows who changed what.
- **Sources** — what the source collector took for the task: a *snapshot* — the whole Jira issue as `ticket.md` (every
  field, every comment, the parent, the linked issues and web links), its attachments, the commit each repository's
  base branch was on, and what the ticket links to: other Jira issues, and Figma designs, each screen rendered and
  outlined — up to the collector's limits, past which a link is listed as *not tried* — and what it wanted and could not
  load, with the reason. Click a file to read it here; a picture
  in `ticket.md` shows in place. A snapshot never changes: **Refresh** collects the next one, the earlier ones stay
  in the list above. When Jira changed after a snapshot was taken, the tab says so — nothing is collected again by
  itself. *Partial* means something wanted is missing (a file over the size limit, a part Jira refused); *failed*
  means the issue itself could not be read. The collector is off until the platform's administrator switches it on under
  Platform admin → Platform settings → Sources → **Collector** (`enabled`); with `collectOnPhaseStart` too, a phase start collects a task that has no
  snapshot yet. External agents read the snapshot of the task they work on through the portal, and may ask for one
  more Jira issue or Figma design; what an agent asked for is listed with the run that asked, such as *RESEARCH #1*.
  An agent may also ask for a fresh snapshot when Jira changed — two a run unless the collector's setting says
  otherwise (`requests.refreshesPerRun`) — and the list shows it asked by *an agent*, with the run's name.
  Whether the task's phases read the snapshot is Settings → Project → Sources → **Phases**: *off* (the Jira excerpt alone, as
  before), *all*, or *per-task* — then a switch on this tab turns it on for the task, from its next phase start. A
  phase that reads it gets the Jira excerpt as before — read at its start, so a reply in Jira since the snapshot is
  never missed — and, after it, the snapshot's folder, with everything the ticket links to; with none finished, its
  start asks for one and waits for it, up to `waitSeconds`, then reads the excerpt alone, and the log says which it
  read. The agents' work orders and the QA agent's queue name the snapshot too, and a task's review rounds, QA
  reworks, bug fixes and QA hand-over may open it.
  Research that reads the snapshot names the **conflicts between the sources** — the description against the
  mock-ups, a linked page against the ticket, an ask the data already meets — at the top of `research.md`, and works
  on with the reading it states. Every conflict goes to the Jira issue in one comment that mentions the assignee (the
  reporter when there is none), the card shows **Research needs clarification** with the list, and the autopilot
  does not start Design: Approve once they are settled — or before — or Request Changes. An external analyst's
  conflicts are treated the same way. Open questions stay in the document; Design settles them.
- **Settings** — what the task runs on. **AI engine and model per phase**: each phase's engine and
  model, marked *ran* or *next* (a phase an agent will run names the agent). The header says which settings version the
  task has and when it was taken: the first time it started, or *mid-task* for a task that was already under way when
  this was added. The engine and model of each phase and the prompt templates are kept at that version: a saved change
  to the project's settings does not reach a task that is running — only tasks that start afterwards. Other settings
  follow the project. **Differences from {Project}** appears while something differs: the engine and model of the phases that differ,
  and a template newer in the project (*Implement — This task: Project v4 · Project now: Project v5*), each with **Use
  {Project}'s** (the task takes that one item as a new version), and under *Changed for this task* what was set for the task
  alone, each with **Reset to {Project}'s**. A Lead, Project Manager or manager can write a prompt for one task: **Prompt templates**, at the top of the Prompts section, has **Edit for this task** for each prompt (the project's own text stays as it is, and **Reset to {Project}'s** takes it back). **Use {Project}'s for all**, for the task's owner, its managers and admins, takes
  the project's current engine, models and prompts after a confirmation, as a new version (a session running now keeps its
  own); if nothing differs, it says so. **Edit** on *AI engine and model per phase* (same people) opens the editor for this
  task only — a running session keeps its model, the change applies from the next session — and saves it as a new version
  (*Saved as v4*); if the task's settings changed meanwhile, the server's sentence says so and the page reads them again.
  **History** (folded, with a line of where the task stands) lists every version, newest first: what it was (taken when a
  phase started, mid-task, took the project's, changed for this task, the project's change applied), when, by whom, how many
  sessions started on it, and which is current. **Apply to running tasks?** — after a save of the engine and model in Settings,
  or of a prompt template on the Prompts page (the project's, or the organization's for every project), the page asks whether
  the running tasks that keep another value should take it from their next session; tasks with their own value keep it, and
  nothing is asked when no running task differs. A start or run whose
  kept engine is no longer allowed or connected is refused with a sentence naming it and pointing to Use {Project}'s for all. **Prompts**: the exact
  prompt of each session the portal started on the task, newest first — what ran (a phase, a pull-request round, a QA
  rework, a bug fix), in which repository, when, on which engine and model, who ran it, which settings version it started
  on (with a note when some settings had changed since that version), and which template each part came from —
  *Implement · Project v3*, *Project rules · Organization v1*, *Research · Built-in*. **View prompt** opens it whole, with
  **Copy**. Sessions started before prompts were kept, external agents' runs, chats and document summaries have no prompt
  to show. Everyone in the project sees this tab; the link to the project's prompts themselves is shown to the
  organization's managers and the project's leads only. **This project's prompts** opens Settings → Prompts.
- **Bugs** — acceptance bugs linked to this task. Each shows its Jira status and assignee, and, when the
  agent is fixing it, the fix status, the attempt number, the pull requests with their approvals, the fix
  report, and a **Retry** (failed fix), **Rework** (fix merged but QA says it is still broken) or
  **Request Changes** button. **Refresh** above the list re-reads the fix pull requests on GitHub now instead of
  at the review monitor's next pass. A pull request somebody merged by hand counts like one the portal merged; one
  closed without merging is marked *closed* and no longer holds the bug back (Refresh also notices one that was
  reopened). Once none is open, the fix moves its bug to QA if at least one was merged; if every one was closed, the
  fix fails, and **Retry** deletes their branches and runs it again. A fix pull request that GitHub moved to another
  base — it does that when the task's branch is deleted — is no longer merged by the portal; the fix's log says so.
  A fix counts as merged from when its pull requests merged on GitHub, however late the portal notices.
- **Chat** — a chat with an agent that reads this task's repositories **on the task's own branch**, so
  it sees the phase documents in `docs/{KEY}/` and whatever code the pipeline has already written, not just
  the base branch. It also gets the Jira ticket: the description and the ticket's latest comments, and on
  later messages whatever has been commented since its previous reply (it has no Jira access of its own, so
  this is all it can know). Use it to think through the task; from its **⋯** menu you can export the
  conversation as a brief or start the current phase with that brief as extra context. The project's chats, the
  task's and the standalone ones, are also on the **Chat** page: the list on the left (search, **All / Mine / Tasks /
  Standalone**), the open chat on the right; **New** starts a standalone chat over the repositories you pick, visible to
  you alone, and its **Create task** turns the idea into a new task. **A chat answers on the model it was started
  on**: **New** asks for it under **Model**, and a task's chat, which its first message makes, beside **Send** before
  that message. The list holds the engines the project has connected — **Claude, Codex, Gemini**: a project with
  Gemini and Codex alone sees none of Claude's models — each with the models the platform offers for it (Platform
  settings → Execution & paths → **Models offered**) and, first, *default model*: the one the engine's CLI takes by
  itself. A chat keeps its engine and model from the first reply to the last, and shows them beside its title; a
  project with no engine able to answer is told what each one lacks. **Codex and Gemini answer a chat inside the
  session sandbox only**: their CLI has no mode that reads and nothing else, so the portal starts it with the
  project's directory mounted read-only — the kernel refuses every write there. Such a turn is confined whether or
  not **Session sandbox** is switched on for sessions; on a server where the sandbox cannot run at all (Platform
  settings → Execution & paths → **Session sandbox** says what it lacks) they are not offered. Their CLI keeps no conversation either:
  each message is handed the chat so far — its newest sixty thousand characters. A turn that ends with no reply says
  what its CLI reported: a quota it ran into, a key it was refused. **Edit mode is Claude's**: in a chat on Codex or
  Gemini the menu item says why it is off. An organization with a concurrent-session limit of its own may have
  only so many answers being written at once, across all its chats (Platform settings → Execution & paths →
  **Chat replies per organization**, 2 as Cruise ships): a message past it is refused — *2 chat replies are
  already running in your organization — send again when one finishes* — and its text stays in the message box. Two
  messages sent at the same moment for the last place: the one that loses it stays in the chat, marked failed, and is
  sent again like any failed one. An organization with the server's limit only is not capped.
  A brief handed to a phase is
  given to the agent as the phase's input — the decision to follow where it disagrees with the ticket —
  and recorded in the **Log** under a `CHAT BRIEF` marker, not in **Change requests**.
- **Change requests** — the history of every Request Changes you sent, with phase, author and comment.
  Appears only when there is at least one.
- **Insights** — findings extracted automatically from phases run with skills. Appears only when there are
  any.

---

## Your account and roles

**Signing in:** **Continue with Google**, or your email and password. Google signs you in only where it can vouch for the
address: a Gmail address or a Google Workspace account, verified by Google. Anyone else is turned away and told to
continue with their organization's Google Workspace account if it has one — someone of a company domain picked another
Google account than their Workspace one — or else to sign in with their email and password, which **Create an account**
or **Forgot password?** sets. A wrong password, an unknown address, an account with no password and a
disabled account get the same answer, and take as long. An address of a company domain is its Google Workspace's: the
form makes it no account and no link the portal mails — a confirmation or a reset — sets its password (one set earlier
still works), so its people sign in with Google using their Workspace account. For any other address, **Forgot password?** mails a link that sets a new password, valid for an hour;
a company domain's address gets the answer any other address gets and no link, but an email saying to sign in with
Google instead. Once your password changes, every other
session of yours ends — the CLI's and the portal's browser sessions included — and pages you have open stop receiving
live updates. Two things are not the portal's sessions and go on: the tokens of agents registered under your name, which
are their own, and your Google sign-in in the browser, which is Google's — **Continue with Google** still signs you in.

**GitHub and Atlassian:** where the server is set up for them, the sign-in page also offers **Continue with GitHub** and
**Continue with Atlassian**. One account can be reached several ways: **My profile → Sign-in methods** (your address at
the bottom of the sidebar opens My profile) lists your password, Google, GitHub and Atlassian, with **Link** and **Unlink**. Link takes you to the
service and back, and joins that service account to yours whatever address it has. Without a link, the address decides:
GitHub signs you in to the account of your **verified primary** GitHub address — linking it, and emailing you that it was
added — or makes an account as the sign-up mode allows, as Google does; GitHub with no verified primary address is turned
away. Atlassian does not say whether it verified its address, so a first Atlassian sign-in emails a link to it — valid for
30 minutes, and only in the browser you started in — and its page signs you in, linking Atlassian to the account of that
address or making one as the sign-up mode allows. The answer is the same whether or not the address has an account. While
the portal sends no email, link Atlassian from My profile instead. An address of a company domain (`acme.example`) is its
Google Workspace's: GitHub and Atlassian never sign into it by the address — sign in with Google once and link them from
My profile. Linking needs a confirmed address. Once linked, a service signs you in straight away, even if its address
changes later. Google cannot be unlinked — it signs in by the address itself — and neither can your last way
in: set a password with **Forgot password?** or link another service first. **Members** shows how each person signs in.

**A new account:** the sign-in page offers **Create an account** only while the server's **Sign-up mode** allows it
(Platform admin → Platform settings → Sign-up). A new installation starts with it **Open**: anybody the server lets
in makes an account and an organization of their own, the first administrator included; an installation in use keeps
the mode it has. **Closed** makes no new accounts, except for an address with an open invitation (by Google, or by the
form from the invitation's link), and a first Google sign-in of a company domain's address (`acme.example`) from a
Workspace whose primary domain is listed, which still makes one, in no organization. While it is open,
**Create an account** asks for a name and a work email — no password — and mails a link, valid for 24 hours (**Resend
email** sends another): its page confirms the address and lets you choose your password (12 to 64 characters). Until
then the account has no password to sign in with; the address's owner may still continue with Google. An address that
already has an account is sent an email saying so instead, and an address of a company domain one saying to sign in with
Google using the Workspace account — the form makes it no account. Either way the answer is the same: the form never tells
anybody which addresses have accounts. A link the portal mails — this one or a password reset — joins no organization,
and neither does a sign-in: people join an organization by invitation, or make their own while sign-up is open.

**Before you belong to an organization** the portal shows one page, `/welcome`, with what you wait for: your address to
confirm; an open invitation, shown as its own card with who invited you, your role and your projects, and **Accept
invitation** or **Decline**; while Cruise is invite-only and you have no invitation yet (**Copy email** gives your
manager the exact address); or that Cruise isn't open for new organizations yet. It checks by itself and takes you in
once you belong to an organization. A suspended organization's people see that it is suspended, and nothing of its
projects. Someone who already belongs to an organization sees their invitations to others here too — the switcher's
**Invitations (n)** opens it — with **Back to Cruise**.

Your email at the bottom of the sidebar opens **My profile** (`/profile`), a page of its own, whichever organization
you are in: your name (**Save**), your roles in the project you have open, your GitHub tokens per project, your sign-in
methods and your organizations — in two columns on a computer, one on a phone. There is no personal Jira token or Jira
email: every Jira call of a project runs on its organization's Jira connection (Organization settings → Connections →
Jira). Tokens are personal: a manager can grant roles but cannot type somebody else's credentials.

| Role | What it means |
|---|---|
| **USER** | The baseline every account has. |
| **DEVELOPER** | Drives tasks through the pipeline. Needs your GitHub token for the project — the work runs under your account. |
| **QA** | May press **Start QA** on any task, and approve the QA phases. |
| **PRODUCT_OWNER** | A Product Owner / Business Analyst: makes tasks — **Add Task**, and **Create task** from a chat — and takes them as far as Review. Before Review every button of a task is theirs: start, continue and stop a phase, approve Research, Design, Plan and Implement (approving Implement moves the task into Review), **Request changes** and Full rework, the task's phases, repositories, description and links, Skills and Autopilot. From Review on — Review, the QA phases, Done — they see everything and press nothing but **Close as done…**, where the project's matrix ticks them. They chat as a Developer does, read-only. Given and taken away on the project's **People** page by its Lead or Project Manager, as Developer and QA are. |
| **LEAD** | Developer access plus lead-only tools (a chat's edit mode, **Merge** on the pull requests where the project merges from Cruise, **Who runs it** in Run settings on anybody's task), the project's **Settings** and connections as its Project Manager has them — all but the Claude subscription, the AI engines' API keys and a connection's address, which stay the organization manager's — and the project's **People** page, where a Lead switches **Developer**, **QA** and **Product Owner** for people who have access to the project. Nothing else about people: no access to the project, no invitations, no renaming or archiving it. Granted by a Project Manager or an organization manager. |
| **PROJECT_MANAGER** | Everything a LEAD may in the project — its **Settings** and connections among it, all but the Claude subscription, the AI engines' API keys and a connection's address — plus on its **People** page who of the organization has access to it and every role there, and invitations into the organization with access to this project only. Granted by a manager or another Project Manager of the project. |
| **MANAGER** | Runs the organization — its projects, its members and their access to projects, the organization's and projects' settings, everything a LEAD may — and can close it (Organization settings → **Danger zone**). |
| **ADMIN** | The platform's administrator: the server's own settings. |
| **DEMO** | A shared demo account whose password is public, given by a platform admin (**Platform admin → People → Make demo account**), never to one. It sees what it reaches — the project's **Settings**, its **Prompts** and **Agents** too, read-only — and changes none of it: no setting, prompt or agent, nothing of its own on **My profile** (its name, GitHub tokens and ways to sign in), and no organization it leaves, makes or joins. The pages say so where it cannot act, and the server refuses the same calls. Its project roles still act on tasks: a demo account that is a Product Owner takes a task as far as Review; with no role it only looks. |

**Who may act on a task.** One rule, the same on the server and on every page. The organization's manager and anybody
holding **Project Manager**, **Lead**, **Developer** or **QA** in the project act on every task, in every phase — the QA
phases keep their own rule besides (see *Starting QA*). A **Product Owner** holding none of those acts on a task only
before Review. Somebody who has access to the project and **no role in it** only looks: the task list, every task's page
with its documents, logs and sources, the Dashboard and the project's chats are all theirs to read, and every action is
greyed with *View only: ask the project's Lead or Project Manager for a role* — **Add Task**, **Sync sources**, every
button of a task, a chat's **New** and **Send**. The server refuses the same calls with that sentence, from the CLI and
the API too. **Settings** is not in the project's menu for anyone none of it is for — somebody with no role, or a Product
Owner and nothing more: it holds what managers, Leads, Developers and QA change, and its address still says so. A demo
account (**DEMO**) sees it all, read-only. Roles add up: a Product Owner who is also a Developer acts as a Developer does.

Nobody picks a role for themselves: **My profile → My roles** shows the ones you hold in the project you have open,
read-only — roles are given by the project's Lead or Project Manager, and for them the line links to the project's
**People** page. A manager grants roles from **Members**, under **Organization** in the sidebar (the old **/users** address
opens it): pick a person to set their organization role — **Member**, or **Manager**, who reaches every project — and,
project by project, their access and their **Project Manager**, **Lead**, **Developer**, **QA** and **Product Owner** boxes. A Project Manager
does the same for one project on its **People** page (in the project's sidebar): an access switch and the role boxes per
person, **Save changes** at the foot, and **Invite to this project** with its own **Invitations** tab. A project's
**Lead** opens its People page too, and switches only **Developer**, **QA** and **Product Owner**, for people who already
have access to the project; access, **Lead** and **Project Manager** stay a manager's to give. On your own row you switch
your own **Developer**, **QA** and **Product Owner** only, and an organization manager's row is not the page's, since they
reach every project anyway.
**Save changes** writes all of it at once or, when anything is
refused — the organization would be left without an enabled manager, say — none of it, with the reason. To cut someone
off, **Disable** their account — on Members or through the API: they can no longer sign in, and pages they have open
stop receiving live updates — as do the pages of a project someone loses. Enabled again, they sign in anew: no session
of before comes back. **Delete account** removes the account with its membership and access. A Google sign-in makes it
again only where it would make an account for anyone new: while sign-up is **Closed**, only for an address with an open
invitation, or a company domain's address from its Google Workspace — in no organization, and with no session of the
deleted account.

People join through an invitation now: every organization's Members page has **Invite people** beside **People**, and
an **Invitations** tab next to it. Inviting asks for one address, an organization role and, project by project, access
and roles — Member picks its own; Manager reaches every project regardless, so its boxes just say so. Sending emails a
link valid for 7 days and, once it is sent, offers the same link to copy; when this Cruise has no email set up, the
modal says so and offers only the link. The **Invitations** tab lists every open and recently declined invitation,
each with who it is for, their role and projects, when it was sent and when it expires, and its own actions: **Resend
email** (a fresh link, mailed again), **Copy new link** (a fresh link, no email — the old one stops working either
way), **Revoke**, or, on a declined one, **Invite again** with the same address, role and projects to start from. The
link opens outside the app, at `/invite`: it names the organization, the inviter, the role and the projects, and lets
its addressee continue with Google, sign in, or create an account with that exact address — only the address it was
sent to may **Accept** or **Decline**, and only once its owner is signed in with a confirmed address. A person already
in another organization joins this one too, and keeps the other. The wizard a new organization's creator sees
offers the same **Invite people** form on its last step, before the checklist, with a running list of who has been
invited so far; the checklist's **Invite your team** step opens it the same way, and counts toward the checklist's
progress like every other step now.

**Where a new organization's work runs.** While the server's session sandbox is on and can run here (Platform admin →
Platform settings → Execution & paths), a new organization's work runs on Cruise's servers from its first minute — its
repositories are cloned, its phases and chats run here, each confined to the sandbox, one session at a time — with no
platform administrator asked. Where the sandbox is off or cannot run, its phases go to its own agents until a platform
administrator turns **Local sessions** on (Platform admin → Organizations). An organization made earlier keeps what it has.

## Organizations

One account can belong to several organizations: each invitation you accept adds one, and **Create organization** makes
another. Your rights are each organization's own — a manager of one is a member, or nobody, in another — and so are its
projects, its settings and its members.

The button under the logo shows the organization and the project you are in (`Acme / Backend`). Its panel lists your
organizations first — **Manager** beside the ones you run, the status of one that is not active — then **Create
organization** and **Invitations (n)** when you have either, then the projects of the organization you are in. Picking
an organization opens the project you used last in it. The search field finds organizations and projects alike.

**Create organization** opens the wizard, whatever the sign-up mode once you belong to an organization; a person in none
needs sign-up **Open**, as before. Each person may create up to the number the platform allows (**Organizations per
person**, 3 unless changed; a closed one frees its place). **My profile → My organizations** lists each of yours —
what you are there, how many projects you reach — with **Leave…**, which asks first, then leaves that organization; your
tokens for its projects go with it. You stay on My profile, or — left with no organization — go on to `/welcome`.

## Projects and their addresses

Every page lives under its organization's address, named by the organization's slug, which never changes:
`/o/acme/p/backend` is Backend's dashboard, `/o/acme/p/backend/delivery` its task list and
`/o/acme/p/backend/delivery/ACME-12` a task's card; `/o/acme/members`, `/o/acme/projects`, `/o/acme/settings` and
`/o/acme/get-started` are the organization's own pages. So a link says which organization and project it is about, and
two tabs can show two of them side by side. A project key is unique in its organization only. Pick a project in the
switcher to open the same page there (a task's card opens the other project's list). After you sign in, the portal opens
the project you used last.

Old links keep working. `/p/backend/…` opens the same page in your organization that has a project `backend` — and asks
which, when two of yours do — and `/org/members` and its siblings open the organization you are in, else the one of your
last project. `/delivery/ACME-12` in a Slack message or a bookmark opens the task in the project that has it — and asks
which, when two projects share the Jira key — and `/delivery?…`, `/chat`, `/settings`, `/audit` and `/`
open the same page of your last project, filters kept. An address of an organization you are not a member of says so,
with links to yours. If you lose a project or an organization while one of its pages is open, the page moves to one you
still have and says so.

### The Projects page

Managers find **Projects** under **Organization** in the sidebar, and **All projects** at the bottom of the project
switcher. It lists the organization's projects — their people (the managers, who reach every project, and everyone given
the project in **Members**), their tasks in progress, when they were made, and **New** for a project with no task yet —
and, below them, the **Archived** ones.

**New project** (in the switcher too) asks for a name and a key. The key is the project's address — `qa-automation`
makes `/o/{org}/p/qa-automation` — and never changes: lower-case letters, digits and hyphens, filled in from the name as
you type. The manager who makes it reaches it at once; give everyone else access in **Members**. The new project opens on its
**Settings**: choose its **Jira project key** (under Jira) and **Target repos** (under Repositories & branches), initialize
its repositories, then turn on **Jira sync** — a new project starts with it off. Its connections (Jira, GitHub, Figma and
the rest) are the organization's until it overrides one (see *Settings* below).

Every agent run of a project — its sessions, chats, AGENTS.md, document summaries — runs with a home of the
project's own: its HOME, the caches npm, Maven and Gradle keep there, and a temporary directory each run gets for itself and
loses when it ends, all inside the project's directory on the server. That keeps one project's caches and sign-ins out of
another's way; it keeps them out of another project's *reach* only with the **Session sandbox** on (Settings, below) —
without it, every run can still read the whole server. A Codex or Gemini sign-in by subscription lives in a home too, so a
project signs those engines in with their API keys (Organization settings → Connections → AI Engine API). Codex and Gemini by subscription run only in an organization
a platform administrator allows, one organization at a time (Platform admin → Organizations → the organization → **Codex
and Gemini by subscription**). Anywhere else **Engine auth** offers them by API key alone, a
save that names the subscription is refused, and a phase on one does not start, saying *Codex by subscription runs only in
organizations the platform allows — use an OpenAI API key (Organization settings → Connections → AI Engine API)*
(for Gemini, *… use a Gemini API key …*). Your own Codex or Gemini subscription runs through your own agent instead.

**Archive** stops a project without losing anything: nobody can open it, its background work stops and its agents are
refused, while its tasks, repositories and settings stay. It waits until none of the project's sessions is running —
stop them first — and the organization's last project cannot be archived. **Restore** it from
**Archived**, or from its address: a manager who opens an archived project's address is offered **Restore it**. **Rename**
changes the name only; the key and the address stay.

A platform administrator can then delete an archived project for good (Platform admin → Organizations → the organization →
**Projects** → **Delete…**, typing its key): its tasks, repositories, agents, chats, settings and folder on the server go, and
its documents in S3 too unless **Also delete documents in S3** is unticked. GitHub, Jira and Slack are not touched. To end
the whole organization, a manager closes it (Organization settings → **Danger zone**).

## Settings

**Settings** in the sidebar is the open project's. Its tabs:

- **Project** (managers, and the project's Project Managers and Leads — for whom the AI Engine API connection's keys are
  read-only, *Changed by an organization manager*, while its **Engine auth** stays theirs): every setting of the project, one
  row each, in sections — Jira, Repositories & branches, Phase execution (with **Model per phase**), Phases & skills (see
  *Skills* below), Agents, Prompts, PR & Review, QA, Tasks, Notifications, GitHub Issues, Sources — and, under **Connections**, the organization's connections the
  project uses. A row shows its value, where the value comes from, and what you can do with it:
  - **Project** — set for this project: **Edit** it.
  - **Not set** — the built-in default applies (the help names it where it is known): **Set** it.
  - **From organization** — the project follows the organization's connection: **Override** gives this project a value of
    its own, so two projects can use two Jiras, two GitHub organizations or two buckets. An overridden row says
    **Project**, shows the organization's value under it, and offers **Reset to organization** — and **Test** for a
    connection. **A connection's address is a manager's to change** — the Jira address, the test server's, the addresses
    in a source's settings: a project signs in there with the organization's credentials wherever it has none of its own,
    so a Project Manager or Lead saves the project's other values with the address as it is, and a save that changes it
    says *Only a manager of the organization changes the address…*. **Reset to organization** is theirs too. Slack's three
    keys are the organization's alone: **Edit in organization settings**. A project's own
    setting comes **From organization** too when the organization sets it for its projects (Organization settings →
    **Defaults for projects**) — a new organization starts with three such: **Model per phase**, **Engine auth** and
    **Max turns per phase**. **Override** gives this project its own value, which then shows the organization's under it,
    and **Reset to organization** takes it back.

  Each row is saved on its own; nothing else on the page is saved with it. **All** / **Set for this project** and the
  search box narrow the list. The **Repositories** panel is under Repositories & branches: **Initialize
  repositories**, **Refresh**, and for each repository its **Agent guide** — the repository's `AGENTS.md`, which every
  session is told to read first. **Generate** has an AI engine write it from the repository: the engine the project has
  connected — Default's under **Model per phase** when it has several — whichever of Claude, Codex and Gemini that is.
  It is a local file: no branch and no pull request ever carries it. On a generated guide, **↻** updates it: the engine
  checks what it says against the repository as it is now and corrects it in place. **(i)** shows the file's name,
  whose it is and when it last changed; the eye previews it, the arrow downloads it. A guide the repository commits
  — an `AGENTS.md`, or a `CLAUDE.md` where that is what it has — is its own: shown as *committed*, never written by
  Cruise. A refusal — no engine connected, one already being written — is said on the repository's row. The **Jira
  fields inspector** is under Jira. When another project of the organization syncs the same Jira
  project from the same Jira site with a sync label that meets this one's — the same label, or none on either side — a
  yellow note over the Jira section names it ("QA-Automation syncs SD with label AI too: both projects would take the
  same issues"): give one of them another Jira project or label, or switch its Jira sync off. The **Claude
  subscription** is one row: the token's last four characters and its owner, **From organization** — **Override** gives
  the project a token and an owner of its own, **Edit** changes them, **Reset to organization** takes both back.
- **Prompts** (the organization's managers, and the project's Project Managers and Leads only — they read and edit them): what each phase's
  session is told, and the project's rules — see *Prompts* below.
- **Server** (the platform's administrators only): the server's own settings, the same for every organization on the
  server — paths and binaries, agent builds, schedules, the watchdog, the source collector. Under **Execution & paths**,
  among others:
  - **Max concurrent sessions** — every organization's sessions together; each organization's own limit holds within it
    (see *The queue*).
  - **Models offered** — **Claude models**, **Codex models** and **Gemini models**: the model names **Model per phase**
    offers once that engine is picked, each list edited by itself — **Edit**, type a name (or paste several), **Add**,
    **Apply**, **Save changes**. They are what a row's **Model** list holds there, beside **Engine's default** — the
    model is left to the CLI — and **Other name…**, which takes any other name in a field of its own. **Model per
    phase** itself is three columns: the **Phase** (*Default*, then *Research* to *Review*, and *Bug fix*), its **AI
    engine**, picked first, and that engine's **Model**; a phase left on *As Default* runs Default's engine and model.
    Change a list when the vendor releases or retires a model — it applies at once, with no release
    of Cruise; what a project already saved under **Model per phase** stays as it is.
  - **Chat replies per organization** — how many chat answers one organization with a limit of its own may
    have under way at once (2); one with the server's limit only is not capped.

  Also under **Execution & paths**, the **Session sandbox** — **Off** as Cruise ships, or **On**: every agent run (a session, a chat reply or summary,
  AGENTS.md, a document summary, and the npm installs of a repository's init and refresh) runs in a sandbox of its own,
  which shows it its project's directory alone, the system read-only and a `/tmp` and a process list of its own, lets
  it make no namespace of its own, and takes everything it started with it when it stops. The panel under the section
  says whether the sandbox can run on this server — **Available**, or why not in the sandbox's own words — and, where it
  can, what a run as a project found from the inside, a tick or a cross per check; **Check again** runs
  it all now. While it is **On** and cannot run, every agent run is refused with that reason (red on the panel) and none
  runs unsandboxed. To switch it on: the server needs bubblewrap and the security options in `docker/session-sandbox.md`; then
  the panel says Available with every check ticked, the server's own check passes — the panel shows the command,
  `docker exec cruise-service sh /app/check-session-sandbox.sh` with the repositories' base, a PASS or FAIL per line — and
  you set **Session sandbox** to **On**; runs started from then on are sandboxed, and **Off** undoes it the same way. The
  network is still shared with the server: a sandboxed run reaches what the server reaches; under **Watchdog**, the
  **Session time limit** — the longest one agent session may run, however much it prints, counted from each start of
  the session: a watchdog restart or a restart of the portal starts it over (240 minutes by default, 0 for none; see
  *When something goes wrong*); under **Agent sessions**
  the patterns of a Claude subscription whose usage limit was reached or whose token was refused — and of an API key whose
  credit ran out, that was refused or whose rate limit held — and how long a pause lasts (below), and **Gemini quota patterns**: what a Gemini
  run prints when Google refuses a call for a quota of the key's plan. A match pauses nothing — the CLI retries by
  itself; the session's log and the chat say what the lines mean (see *When something goes wrong*). Under
  **Sign-up**: the **Sign-up mode** — **Closed** (nobody makes an account, but for the company domains' Google sign-ins
  and anyone with an open invitation), **Invite only** (anybody may make an account, and waits for an invitation) or
  **Open** (anybody may, and makes an organization of their own — how a new installation starts); the **Company domains**
  — an address of a listed domain (`acme.example`) is its Google Workspace's: the sign-up form makes it no account and no
  link the portal mails sets its password (one set earlier still works); while sign-up is **Closed**, a Google sign-in
  from a Workspace whose primary domain is listed too still makes an account; nobody joins an organization by domain —
  people join by invitation, or make their own; the **Google consumer domains** — `gmail.com` and `googlemail.com`, as Google
  documents them: **Continue with Google** takes a verified address of these, or a Google Workspace account, and turns
  anyone else away (an empty list: Workspace accounts only); and the **Terms page** and **Privacy Policy page** linked
  under **Create account** (no link while empty). Under **Integrations**, the **Restricted integrations** — those an
  organization may use only once a platform administrator allows them to it (below); the Data API, as Cruise ships. Ticking one
  names the organizations that saved settings of it and would lose it — allow it on their page first.
  Under **Email**, how the
  portal's messages leave — over SMTP, through the provider set there (Mailchimp Transactional, also called Mandrill):
  **Email sending** on or off, the SMTP host, port, security, user name and password, the **From address** and name,
  and a **Reply-to**. **Send test email** sends one
  message to you at once, on or off, and shows the server's answer — or what went wrong, with a hint. While sending is
  off, nothing is mailed: no confirmation link, no reset link. A manager who is not an administrator sees none of this.
- **Agents** — as before. Your GitHub tokens are not here any more: they are on My profile, per project.

**Organization settings** (managers, under **Organization** in the sidebar, or **Organization settings** at the top of
the Project tab) holds what every project starts from, in five tabs:

- **Profile** — the organization's name and website, saved together; its slug (used in its internal paths) and status,
  which do not change here.
- **Connections** — a card per connection: Jira, GitHub, CircleCI, Figma, Confluence, Data API, CloudWatch Logs, Slack,
  Test Server, Files and **AI Engine API**, every AI engine's credentials (below). Each says whether it is connected and
  which projects override it.
  **Test Server** is the application that manages your test servers: its address and account, the two paths the portal
  calls on it — **Status path** to see its servers, **Start path** to start a deploy — and the **Server number field**,
  the name the start call carries a picked server's number in. Until all of them are set, Start QA offers the manual mode
  only. It also holds the **Test server address**: where an issue's test server answers, from its Jira label
  (`{name}` its name in lower case, `{number}` its number).
  An integration the platform restricts — the Data API, which reads an organization's own data — is there only for the organizations a
  platform administrator allowed it to (Platform admin → Organizations → the organization → **Integrations**, where it can
  be allowed before it is restricted);
  anywhere else its card, its rows in project settings and its kinds on the Sources tab are not shown, and saving one of
  its settings is refused. Taken away later, what the organization saved for it stays, unused, until it is allowed
  again.
  **A card says whether its connection works now, not whether a value is saved**: opened with every value set, it runs the
  connection's check and shows *Checking…*, then **Connected** in green or **Not working** in red with the reason under
  it — for GitHub: *No GitHub token is set*, *GitHub refused the token (401: Bad credentials): it was revoked, has
  expired, or was regenerated on GitHub, which ends the value saved here*, *GitHub blocked the call (403 …)*, or *GitHub
  did not answer*. Jira, CircleCI, Slack, Figma and the Test Server say theirs the same way: what is not set
  (*Jira is not connected: the account's API token is not set*), credentials the service refused, with its own short
  words (*CircleCI refused the credentials (401: You must log in first)*), an address that does not lead to its API
  (*Jira answered 404*), a sign-in or a path the test server's application turned down, or a service that did not
  answer. No sentence names an address or a secret. A card with a value missing names it and checks nothing; one with
  changes typed and not saved waits for the save, and is checked again after it.
  **Test connection** asks again, of the organization's own (for Files, S3 — the local folder is each project's own). The
  Dashboard's connections line runs the same checks as the open project uses them, at most once a minute: open it for
  why one is down — a connection's own sentence for every member; what an unexpected failure threw, which may name an
  address, for a manager.
  **Files** keeps a phase's document in the portal's own folder (**Local System**) until something else is picked there —
  the task branch, an S3 bucket, or several at once — and a project may pick its own under its settings. **Every session
  is told which it is**: with the task branch not picked, its prompt says the task's documents — `docs/{KEY}/` — are the
  portal's to file and never to be committed, with `git add -f` named, and the folder is ignored in its working copy;
  with the branch picked, that they are committed with the work. IMPLEMENT's own steps follow the same setting.
  S3 can be picked once its keys, region and bucket are set: until then its option says what is missing;
  **Configure** opens its fields and its connector's JSON (what the Sources tab held), each saved on its own.
  **Jira** connects one of two ways. **Connect with Atlassian** sends you to Atlassian's page: sign in there as the
  account Cruise should work in Jira as — the bot's, not your own — and allow access to the site; back here the card
  says *Connected through Atlassian to {site} as {account}*, and every Jira call of the organization's projects goes
  through Atlassian as that account. The site is the one **Jira URL** names; with no Jira URL set, an account that
  reaches a single site sets it, and one that reaches several asks you to set the Jira URL first. **Reconnect** repeats
  it (another account, or after Atlassian stopped accepting the connection — a Jira call then says to connect again);
  **Disconnect** removes it, and Jira is reached with the **Jira email** and **API token** again, when they are set.
  While it is connected those two are not used; a project that set a Jira token of its own keeps its own account. The
  button shows only on a Cruise whose Atlassian app is set up.
- **AI Engine API** (under **Connections**) — what the organization's agent sessions sign in with, every engine's on one
  page; it counts as set once any engine is. First Claude, for every Claude run of the organization's projects — phase
  sessions, chats, document summaries, an AGENTS.md Claude writes: the **Anthropic API key**, shown by its last four
  characters, whose own credit and rate limits those runs draw on — or the **Claude subscription**, shown by its token's
  last four characters and its owner, whose Claude plan and usage limits they draw on. Which one is **Engine auth** →
  Claude, set in **Defaults for projects** (the page says which, with a link there) or on a project's own **AI Engine API**.
  A new organization starts on the API key; an organization whose Engine auth names neither runs on its subscription. A
  credential set where nothing would use it moves the method to it: a token set while the organization runs Claude by an
  API key it does not have — or a key while it runs by a subscription it does not have — becomes its default, and a
  project's own token or key makes the project run by it whatever its organization's default, unless the project chose a
  method itself and has that one's credential. When the method chosen is not set and the other one is, the page says so,
  with a button that runs Claude by the one that is. A run
  gets only the credential chosen, never both: Claude prefers a key it finds beside a token, so both would bill the key. A
  project without the credential its method needs — neither the organization's nor its own — runs no Claude session
  (*Claude is set to use an API key, and none is set — Organization settings → Connections → AI Engine API*). The
  Dashboard and the Delivery list say so in an amber banner — *No Claude subscription* or *No Claude API key* — while the
  project has no engine at all; with Codex or Gemini connected the banner stays silent, since the project's work has an
  engine to run on, and a phase still given to Claude says what it lacks when it is started. **Get started** counts the
  same way: its **AI engine** step is done by any one of them — Claude's API key or subscription, or a Codex or Gemini
  key — and names the ones connected. To set the key, make one in the Claude Console and press **Set key** / **Replace
  key**; to change the token, make a new one with `claude setup-token` while signed in to the owner's Claude account
  and press **Replace token** (no server change, no restart). Below Claude, the **OpenAI API key** (Codex) and the
  **Gemini API key**, for the projects whose Engine auth runs those engines by key. **Projects**, at the foot, lists
  each project with the Claude credential it runs on — from the organization, or its own — and whether its sessions run
  or are paused. A project's own key or token is on the same section of its settings.
- **Defaults for projects** — the project settings the organization sets for its projects: each project follows the value
  here until it sets its own (**Override** on its Project tab), and **Reset to organization** there brings it back. A row
  names the projects that set their own; **Edit** changes the default, **Remove** deletes it (projects without their own
  then use the built-in value). **Add default** offers any other project setting — not a Jira project, repositories,
  reviewers or a QA setting, which each project sets itself, nor **Jira sync** and Sources → **Phases**, which every
  project is given as it is made. The **Implement executor** and **Analyst executor** defaults are Local or
  External, never one agent: an agent serves one project, so name it in that project's settings. A default cannot be
  saved empty (**Remove** it instead), nor can a project's own value of it (**Reset to organization** instead) — unless
  empty means something of its own, as no Jira sync label does. Every new organization starts with **Model per phase**,
  **Engine auth** and **Max turns per phase** here.
- **Prompts** — the organization's prompts, the default for every project: the same cards as a project's (see *Prompts*
  below), **Organization** where the organization saved its own, **Built-in** where it did not; **Reset** brings back the
  built-in one. No Preview here — a preview renders a project's task.
- **Danger zone** — **Close organization**, any manager's, whatever number of projects it has: typing its name closes it for
  good. Everyone in it loses access at once, the managers too, its projects are archived and a session still running stops;
  nobody can open it again. People's accounts stay, and whoever has no other organization starts again from the welcome page.
  A platform administrator can then delete it with all it holds (Platform admin → Organizations → the organization →
  **Delete organization…**, offered for a closed or suspended organization, typing its slug): every project goes as a project's
  delete takes it, with the same choice about documents in S3, then the organization's settings, invitations and skills.
  A demo account sees the button and cannot use it.

**When a subscription's usage limit (5-hour or weekly) is reached**, the run that finds out says so in its task's log
("Claude's usage limit was reached — Backend's queue is paused; it resumes by itself at Oct 26, 14:02 UTC, or a manager
can resume it now") and costs no failed attempt: its phase goes back to the front of the queue ("Claude's limit was
reached — the task waits for the subscription to resume."), a review round, a CI fix or a QA rework gives the task back
the status it had, and a chat's reply says so in the chat. Every project on that token is paused: an amber banner on
the Delivery list, the task cards and the Dashboard says since when, until when and whose subscription it is; the queue
keeps its tasks without starting them, the review monitor answers no comments and fixes no CI, the watchdog and a
restart of the server fail a hung or interrupted Claude phase with the same sentence instead of starting it again, and a
Start or **Retry & continue** answers with the sentence. A project with a token of its own runs on. The pause ends by
itself — at the reset time Claude's message gives, else after the server's minutes (Platform admin → Platform settings → Agent sessions,
**Resume a paused Claude credential after**; twice as long each time the limit is found again within a day, at most a
day; 0 means only a manager ends it) — and the queue then continues the waiting phase where it stopped. A manager can
press **Resume** sooner — on the banner or on AI Engine API — or **Replace token**. What counts as the limit being
reached is the server's list of patterns (Platform admin → Platform settings → Agent sessions): a rate limit or an overload passes by
itself and pauses nothing.

**When an API key's credit runs out, the key is refused, or its rate limit holds** — for a project whose Claude runs by
the API key — the key pauses the same way, with its own sentence: *Claude's API key ran out of credit* (it resumes by
itself after the same minutes, twice as long each time it comes back soon after, up to a cap — or once the key is
replaced or a manager resumes it; top the credit up in the Claude Console first), *Claude's API key was refused as
invalid* (paused until a manager replaces the key or resumes it), or *Claude's API key hit its rate limit, or the API was
overloaded* — once Claude itself stopped retrying (paused for the same minutes, twice as long each time it comes back soon
after, up to a cap). The run that found it says *Claude's API key was paused — the task waits for the key to resume.*
Their wording is the server's two lists of patterns beside the credit's (**Claude API key refused patterns**, **Claude
API key rate-limit patterns**), read for API-key runs only.

**When the subscription's token is refused** — the run's log says *Failed to authenticate. API Error: 401 Invalid bearer
token* (the token is not an OAuth token at all: a bad paste, quotes or a `CLAUDE_CODE_OAUTH_TOKEN=` copied with it, a
token cut short) or *… OAuth access token is invalid.* (the right shape, but revoked, expired or mistyped) — the token
pauses the same way: *Claude's subscription token was refused as invalid*, and every project on it waits instead of
failing task after task. The run that found it says *Claude's subscription token was refused — the task waits for a
manager to replace the token.*; its phase goes back to the front of the queue and costs no failed attempt. Nothing ends
it by itself: a manager runs `claude setup-token` again, copies the whole token (it starts with `sk-ant-oat01-`) and
presses **Replace token** — on the banner or on Organization settings → Connections → AI Engine API, or, for a project's own token, in its
settings —, and the waiting phases continue. The token is always the one of the organization that owns the project (or
the project's own), never the token of whoever started the task: a person invited into another organization runs that
organization's Claude there. What counts as a refused token is the server's list **Claude subscription token refused
patterns** (Platform admin → Platform settings → Agent sessions), read from the CLI's own error reports only.

A stored setting none of these pages explains — a key the portal no longer knows — is listed under **Other settings** on
the page of its level, and can still be changed there. Your personal GitHub tokens are on My profile, one per project:
a project with a GitHub organization of its own needs your token for it to reach that organization — a classic token
reaches every organization you are in, so **Save one token for all** can save the same one for each project.

### Skills

A skill is ready-made know-how a phase's agent session can use — an investigation routine, a plan review, test-driven
development — written as a `SKILL.md` with a description that tells the session when it fits. Skills reach the Claude
Code sessions Cruise runs only.

Organization settings → **Skills**, right after AI Engine API, is the organization's library, its managers' to see and
change. While no project of the organization can run Claude, it says so and **Install skill** is off.

**Install skill** reads one of three sources: a public GitHub repository; a Claude Code plugin, picked from the list of
a marketplace on GitHub; or a .zip of up to 50 MB. **Read** shows what the source holds before anything is installed:
each skill with its description, the ones that *run a script*, the ones that could not be installed and why, and, for a
plugin, what Cruise leaves out — its commands, agents, hooks and MCP servers are never installed. There each skill can
be marked **Runs tests** and given the phases it suits, and the collection is for **All projects** or for **Chosen
projects** ticked. **Install** installs exactly what was read; a source that has moved on since is refused, and **Read
again** shows it as it is now. Cruise never runs a collection's setup script: such a collection is marked *May need
setup on the server*. A collection holds at most 200 skills in 200 MB, 20,000 files and 10,000 folders, 32 deep, a
repository is cloned within 80 seconds, and an organization holds at most 50 collections in 1 GB; a larger source is
refused, saying what is over, and the read already says when one would not fit. A description is cut at 1,536
characters.

Each collection is a card: its source and commit, who installed it, the projects it is for, its size, and its skills —
what each does, its marks, which projects' phases use it, and *Ready* or *Not installed* with the reason. **Check for
updates** looks up the newest commit of every GitHub and plugin collection without installing anything, and a card that
is behind offers **Update to commit …**. **Update**, or **Upload a new .zip**, first shows what would change — the skills
added, removed and kept, and the phases that would lose a removed one — and then applies exactly that, keeping the marks
and the projects' choices of the skills still in it; an update that fails leaves the collection as it was, and its card
says why. **Projects** changes which projects the collection is for: a project it stops being for loses its phases' uses
of its skills, listed before saving. **Remove** asks first, naming the phases that lose its skills. A phase already
running keeps the skills it started with until it ends, after an update or a removal too.

Settings → **Phases & skills** gives the project's phases the library's skills: per phase, each skill **Offered** — the
session uses it when the task fits — or **Required** — the session is told to use it. **Add a skill** picks a ready one,
and **Use suggested phases** gives skills the phases the organization's managers marked for them. Two collections may
hold skills of one name, and a project gives its phases one of a name. A phase on another engine than Claude Code, and a
skill marked **Runs tests** while the project's sessions run no tests, are skipped. **New tasks run with skills** (on
unless changed) starts each new task with Skills on for its Research, Design, Plan and Implement phases that have skills;
off, a task's card turns them on phase by phase (see *Run settings*). The changes wait for the page's **Save changes**;
the organization's managers and the project's Project Managers and Leads make them.

A project's sessions share one folder of its skills, holding every skill its phases are given: Skills off for a phase,
and a skill a task turns off, leave the phase's prompt without it, not the folder. A collection for chosen projects is
kept from other projects' sessions only while the session sandbox is on, and the Skills section says when it is off.
The task's log says which skills each phase started with, or why none.

### Notifications

Settings → **Notifications** says what Cruise tells people as a task goes, where, and whom it mentions. A **message** is a
rule: when an event happens — a phase starts, waits for approval or is approved, Research finds conflicts, a pull request opens or is merged,
QA starts, the QA agent gives its verdict or asks, a bug fix opens, the task is done or closed by hand, an issue is picked
up or linked, a task's prompt is changed — its text goes to the channels it names, mentioning there whom each names. Like
every setting of the page, a change waits for **Save changes**.

- **Channels** — every connection Cruise can tell people through, a row each: **Jira** (a comment on the task's issue, or
  the one linked to it), **Slack** (a direct message, or the task's channel) and **GitHub** (a comment on the task's GitHub
  issues). A channel switched off gets no message of the project. One that is not connected is grey, says why, and **Set
  up** leads to its connection. A channel Cruise gains later shows up here, and in every list of the section, by itself.
- **Messages** — the **Built-in** ones are what Cruise sends with no settings: each can be changed (**Changed**), switched
  off (**Off**) and brought back as it ships (**Reset to built-in**). **Add message** adds one of the project's own
  (**Custom**) on any event; **Delete** takes it away. A row names its event and shows the channels it goes to, each with
  whom it mentions there (`Jira`, `Slack · task channel` `@ Task owner`); **All** or a channel narrows the list. **Edit**
  opens the panel: **1 · When** — the event (a built-in message stays on its own), and for a phase's event the phases it is
  sent in (none ticked: every phase); **2 · Text** — with the event's fields to insert where the cursor is:
  `{{issueKey}}`, `{{summary}}`, `{{taskUrl}}` and `{{project}}` on every event, the event's own besides; a field the event
  does not carry is refused, and so is a text over 2000 characters; **3 · Send to** — a block per channel: its switch,
  **Mention** (the roles that channel can mention) and, for Slack, **To** — the task's channel or a direct message.
  **Whom a message mentions is each channel's own**: a channel switched on starts with whom the first channel already on
  mentions, as far as it can mention them, and is changed from there. The notice of a changed task prompt is always told
  to the task's owner in Slack: that channel is locked. **Preview** shows the message with sample values; **Apply** puts
  it into the page's changes.
- **Needs a person** — the event of a task Cruise stopped for a person (*When Cruise stops for a person*), with the
  reason and what it says. Two built-in messages answer it, apart by phase so a stop is one comment: in Research to
  Review a Jira comment to the issue's **Assignee**; in a QA phase to the **Assignee** and the people in its **QA**
  field. Like any built-in, each can be changed, switched off, or sent to Slack too.
- **Your turn: Phase waiting for approval** — the event of a phase whose run has ended and that waits for a person: after
  Research, Design, Plan, Implement or Review, never one the autopilot carries on. Cruise sends nothing on it by itself:
  **Add message**, pick the event and the phases it is sent in, Slack with **To** direct message and **Mention** whom it
  is for — the **Assignee** of the Jira issue, its **Reporter**, the people in its **QA** field, the **Task owner**. A QA
  phase has its own events: the QA agent's verdict and its questions.
- **QA** — the people in the Jira issue's QA field, the one the organization's Jira settings name (Organization settings →
  Jira, `fields.qa`), one person or several. Jira mentions them by their account; Slack finds them by the email the issue
  shows, as it does the **Reporter**, and **Invite** offers them for the task's channel. An issue with nobody in its QA
  field has nobody there to mention: the message goes without them, and one left with nobody to mention says so in the
  task's log.
- **Product owner** — the people in the Jira issue's PO field, named the same way (Organization settings → Jira,
  `fields.po`, a custom field id such as `customfield_10009`). While the organization names no PO field, the issue's
  **Reporter** stands for the product owner. Jira mentions them by their account, Slack finds them by their email, and
  **Invite** offers them for the task's channel.
- **A question needs a channel its answer is read from** — Research's conflicts and the QA agent's questions: Jira, or the
  task's Slack channel while it counts answers. The panel says *The answer is read here* under such a channel, and Apply is
  off, saying why, while none is left; Save changes refuses such a value too, with the same sentence.
- **Task channel in Slack** — off as Cruise ships. On, each task gets a Slack channel named after its key in lower case
  (`acme-142`; `acme-142-2` when that name is taken), opened the first time a message goes there — a task nobody has to be
  told about gets none — and archived the moment the task is done in Cruise; a later message opens a new one. **Who sees
  the channel** is everyone in the workspace (a public channel, as Cruise ships) or only the people invited (a private
  one); it is set when a channel opens, and one already open stays as it is.
  The first message in a channel is the task's status, which Cruise pins there: the phase and how it stands, each pull
  request with its approvals, review round and CI, why Cruise stopped the task if it did, the question it waits on,
  whom it waits on and what comes next, with **Open in Cruise** and **Open in Jira**. Cruise edits it within a minute of
  a change, and once more when the task is done; it names people and mentions nobody, so an edit pings no one. A status
  someone deleted is posted and pinned again at its next change; a channel a person archived in Slack is left alone. The task's Jira issue gets one comment saying where the channel is,
  with a link to the status — the built-in message **Task channel opened**, which can be changed or switched off.
- **Asking Cruise where a task stands** — in a task's channel, mention Cruise (`@Cruise`, with any words) or post one of
  the project's **Words that ask for the status** alone (`status` and `info` as Cruise ships; a project names its own on
  the card): Cruise answers with the task's status in that message's thread. Anyone in the channel may ask. Anywhere
  else, mention Cruise with the task's key (`@Cruise ACME-142`), or write the key to Cruise in a direct message: only a
  member of the task's project gets its status, and anybody else hears there is no task they can see, which does not
  say whether one exists. A status word in the thread of Cruise's question asks for the status and does not answer the
  question; any other reply there does, even one that mentions Cruise.
- **Post decision to Jira** — a button on the pinned status of a task with a Jira issue. A member of the task's project
  in Cruise writes what was agreed in the channel; it goes into the issue as Cruise's comment, *Decision agreed in
  Slack, posted by …*, the task's log keeps it, and the channel hears it was posted. Anybody else who presses it is told,
  in a message only they see, that only a member can; a decision Jira would not take is told to whoever posted it.
  Everyone an answer is expected from is invited as their message is sent, and the roles ticked under **Invite** when the
  channel opens. People are found in Slack by their email — the reporter's and the QA field's people's as the task's Jira
  issue shows them, which is how **Reporter** and **QA** can be invited and mentioned there; anyone not found is named in
  the task's log, and the message goes without mentioning them. Off, Slack messages to the task's channel go as direct messages.
- **Answers given in Slack** — with **Count answers given in the channel** on, a reply in the thread of Cruise's question
  answers it, as a Jira comment does, and Cruise says in the thread what happens next. A QA agent's question goes back to
  the agent with the answer. Research's answer goes onto the task — the card shows it under Research's conflicts, *Asked
  in the task's Slack channel* — and a task on autopilot waiting in Research runs Research again with it; any other waits
  for its owner. The answer is copied to the task's Jira issue when the question was asked there too; one asked in
  Slack alone leaves Jira alone. People talk in the channel as in any
  other: Cruise reads only replies in the threads of its own questions. Each question ends by saying so, in bold, and
  while one waits, a message in the channel itself gets a note in its own thread pointing to the question's thread —
  once a person. The message is never taken as an answer, whatever it says.
- **The Slack app needs** `chat:write`, `pins:write` and `users:read.email`; for public task channels `channels:manage` and
  `channels:history` with the `message.channels` event, for private ones `groups:write` and `groups:history` with the
  `message.groups` event; asking Cruise for a status needs `app_mentions:read` with the `app_mention` event, and in its
  direct messages `im:history` with the `message.im` event and the Messages tab of its App Home on; the events go to the
  Request URL `<portal address>/api/slack/<organization slug>/events`, and **Post decision to Jira** answers on the
  Interactivity Request URL `<portal address>/api/slack/<organization slug>/interactive` — the card and the Slack
  connection show both with **Copy**. Add them to the app, then reinstall it in Slack.
- **Tell authors in Slack** — a task with no tracker tells its author in Slack when a message about it (its pull request
  opened, its QA agent's verdict, done, closed by hand) reached nobody through the channels.

### Prompts

What a phase's session is told is no longer fixed in the code. Settings → **Prompts** has six prompts, a card each:
**Research**, **Design**, **Plan**, **Implement** and **Review** — the phase's own instructions — and **Project rules**,
the project's rules every code session follows, a phase's or a side session's (a pull-request round, a CI fix, a merge, a
QA rework, a bug fix): which tests to write and run, which builds and checks to pass before a commit. The rest of what a
session reads stays built in: the guidelines block, the scope rule, the rule for sessions that run no tests, how review
comments are weighed. Side sessions' own instructions, QA, chats, document summaries, AGENTS.md and external agents'
briefs are not edited here yet.

**Three levels.** A project uses its own prompt (**Project**), else its organization's (**From organization** — edited
under Organization settings → **Prompts**, the default for every project), else the one built into Cruise (**Built-in**).
A card says which applies, its version, who saved it and when, and whether it differs from the built-in one — **Show
built-in** opens that text, **Use in editor** starts from it. An organization that saved prompts of its own keeps them:
its sessions are told what its prompts say, and a later change to Cruise's built-in prompts changes nothing for it.
Every other organization starts from the built-in ones, whose Project rules only ask to follow the repository's own
contribution and testing rules.

**What the portal adds itself.** A prompt is a template. The placeholders above the editor — `{{NAME}}`; a click puts one
at the cursor — are filled in as a session starts. Those marked **\*** are required: the task's Jira and sources, the
earlier phases' documents to read, where the phase's document goes with its sections and whether it is committed, the
commit rule (no AI attribution), Implement's steps and its push and pull request, and Review's rule for *Ready to merge*.
The portal and the next phase depend on them, so each stays in the text exactly once and none can be removed — nor
written out by hand instead. Some rules are not in the text at all: the portal adds them after it — Implement's
pull-request title rule, its no-reviewers rule and the two outcomes a session must end with (DONE: an open pull request,
or *no change needed in this repo*), the repository's guidelines and the scope rule. Only a name in double braces is a
placeholder: `{{ISSUE_KEY}}` is, while `${{ secrets.TOKEN }}` or `{{ .Values.image }}` is plain text. **Save** refuses a
text that lacks a required one or repeats it, names one the prompt does not have or writes one another way
(`{{ issue_key }}` — the editor says which was meant), is empty or runs past 40,000 characters, and says why under the
editor. A saved prompt a later Cruise can no longer use — one a new required placeholder is missing from, say — is passed
over for the level above, and in the end the built-in one; the run records which it used. Its card says why, and its
editor holds that saved text to fix and save again — or **Reset** it.

**Who reads and edits.** A project's prompts are read and edited by the organization's managers and the project's leads,
the organization's by its managers; nobody else opens them (the tab is not shown, and the server refuses). Everyone in the
project sees a prompt as it was applied: the exact prompt each session of a task started with, in the **Prompts** section
of the task's **Settings** tab.

**Saving, history and reset.** Edit the text and **Save**: every save is a new version, used by tasks that start afterwards —
a task already running keeps the version it started with (and a session running keeps its prompt) until its owner presses
**Use {Project}'s settings** on the task's Settings tab. Blank lines before the first line or after the last are dropped. **Cancel** brings back
the saved text. A change not saved yet stays on its card while you visit another tab or page, and the browser asks before
the page is closed or reloaded with one. When somebody else saved or reset the same prompt since you began editing, your
Save — or Reset — is refused rather than overwriting theirs: the card loads theirs as the saved text and keeps yours in
the editor, with **Copy my text**; **Cancel** then loads theirs to work from. **History** lists the level's versions,
newest first, with who saved each and when: **View** opens one — **Use in editor** puts its text in the editor, **Restore**
saves it as a new version. **Reset** asks first and deletes nothing: the level follows the one above again — a project
its organization's, the organization the built-in one — and its versions stay in History.

**Preview** (a project's cards): pick one of the project's tasks and read the whole prompt it would get if its phase
started now — the prompt's phase, or for Project rules the task's current or next code phase — with the text being edited,
saved or not, and **Copy** it. When the picked task keeps another version of that prompt, one line under the task says
which (*Implement: this task keeps Project v4 from its settings v2.*).

**Each run's prompt.** Every session the portal starts on Cruise's servers keeps the exact prompt it was given, and which
template and version each part came from: the **Prompts** section of the task's **Settings** tab lists them (see *Tabs*
above).

---

## 5. Request Changes

Two modes:

**Changes by review** — reworks the current attempt *in place*. Same branch, same pull request; your
comment guides the changes and nothing is deleted. Available when a finished session is waiting for
approval. On the QA phases its button is **Apply to PR**: it adds commits to the open pull request on the
same branch — nothing is deleted or rewritten — stopping a stuck agent first if needed; your comment is
optional and the latest Jira comments are used when you leave it empty.

**Full rework** — the destructive restart, available at any moment. It closes the open pull requests,
deletes the branches on GitHub and locally, wipes the attempt's state and starts again from the base
branch. Pick which phase to redo from (Research, Design, Plan or Implement — the current phase or an earlier
one: a phase the task has not reached would skip the current one and its approval); the documents of the
phases *before* it are preserved. Guidance is optional.

**Repositories.** On a task with two or more repositories the popup asks which of them the rework is for.
All of them are selected when it opens, so submitting without touching it behaves exactly as before. A
repository you unselect does nothing at all: no agent session, no documents committed, no pull request
touched — and in Full rework its pull request stays open and its branch stays alive. At least one has to
stay selected. The phase log names the choice (`--- REQUEST CHANGES (api, web) by … ---`), the
Repositories panel greys out what is **out of scope** while the rework is in flight, and the Change
requests tab keeps the choice next to the comment.

On the QA phases the rework works on open pull requests, so a selection where none of the chosen
repositories has one is refused with a message naming them — pick a repository that has a pull request, or
widen the selection. **Retry** on a scoped QA rework keeps the same repositories rather than quietly
widening back to all of them.

One comment covers the whole selection; there is no per-repository text. The choice applies to the run you
launched — once the task moves on to the next phase, that phase starts in every repository again, because
Review and QA are task-wide by nature. On the last QA phase there is no next phase to reset it, so the
repositories you picked also scope any later *automatic* rework of the same task, until you widen the
selection again in the popup.

A scoped Full rework deliberately leaves the task in a mixed state: one repository starts over from the
base branch while another keeps its approved pull request. That is the point — the **out of scope** badge
and the log line are what make it legible.

**When an external agent runs the phase.** Neither mode runs anything on the portal for it — the phase
goes back on the agent's queue, and the chip on the card says what it was asked (`external · changes`,
`external · full rework`):

- **Changes by review** on Research, Design, Plan or Implement hands the phase back to the agent that did
  it, with your comment: it revises its document, or pushes the changes onto the same pull request.
- **Changes by review** on **Review** of a task an agent implemented becomes a round of fixes on each
  selected repository's pull request, for that agent. That Review has no **Start**: review comments reach the
  agent on their own, and a red build becomes a round too (once per commit).
- **Full rework** of work an agent did leaves its branch and pull request in place — the agent starts over on
  the **same** pull request, so every link to it keeps working. Restarting from an earlier phase keeps them
  too, until Implement comes round again; if Implement now runs on the portal instead, the portal removes the
  old branch and pull request right before it starts.

Every change request is recorded in the **Change requests** tab.

---

## 6. Starting QA

**Who may act on the QA phases.** The **QA** role, and managers. Anyone else — a developer, say — only for an
issue carrying the dev-testing Jira label (**Settings → QA → Dev-testing Jira label**), which is how a team says "test this one yourself" without handing out the role. That is one half of
what the label does; the other removes the QA phases from a task created for a labelled issue altogether (see
*The phases*). So the tasks this rule is left to cover are the ones that have QA phases *and* a labelled
issue — an issue labelled after its task was created, or a task whose QA phases you re-enabled by hand. The
same rule covers every action in the group: **Start QA** and each **Approve**, including the one on Test result
that closes the task — which is what tells Jira the work is done, so it is the same decision. On a task with no
QA phases the closing **Approve** is the one on Review, and that one is not QA's to gate: whoever may drive the
task may press it. When you may not, the button is disabled and says why; the label list in that setting comes
from Jira itself, so a renamed label can be re-picked.

**Start QA** offers two modes:

- **Manual deploy** — you deploy the branches yourself; the portal only records that testing has begun.
- **Auto deploy** — the portal deploys the task's branches to a free QA server for you. You pick the
  server in the popup, which also shows how many are free and how many tasks are waiting.

Under Autopilot the QA deploy is attempted for you. When it cannot be done — no free server, or the QA
service refused — the task waits for a human and says so with a **QA deploy needs you** badge and the
reason on the card, instead of stalling silently.

After that, the QA environment panel on the card tracks the deployment. Bugs found during QA arrive as
acceptance bugs in the **Bugs** tab, where the agent can fix them on their own branches and pull
requests.

Starting QA — by hand or by the portal — records the phase's start time, so Progress shows when testing
began and how long it has been going, just like every other phase. The card follows that: before the start it
offers **Start QA**, and once testing has begun it offers **Approve** instead, so only the action that applies
is on screen. While an agent is reworking the pull request neither appears — **Stop** and **Retry QA rework**
do. To deploy again after the start, use **Request Changes → Full rework**.

---

## 7. When something goes wrong

- **Failed phase** → **Retry & continue** resumes it and keeps the committed work. Only reach for
  **Request Changes → Full rework** when the attempt itself is wrong.
- **Failed with `--- start failed: … ---` in the Log** → the start failed while it was being prepared, before any
  session ran. Fix what the line names, then **Retry & continue**: it sends the same start again, with its Request
  Changes text or brief, instead of resuming a session that never ran.
- **Running but the idle badge keeps growing** → the session is stalled. A watchdog restarts it
  automatically; **Stop** and then **Retry & continue** do it immediately. When its restarts run out, the watchdog
  fails the phase and ends the hung session, so it no longer holds a session slot; **Retry & continue** starts it again.
- **Failed with `--- stopped: this session ran for 240 min, the longest a session may run … ---` in the Log** → the
  session reached the **Session time limit** (Platform settings → Watchdog) — an agent in a loop, a build that never
  ends. The limit counts from the session's last start: a watchdog restart or a restart of the portal starts it over.
  It was stopped with the processes still in its tree (a running build's Gradle client, npm) and is not restarted by
  itself; once no other session of the project runs, the project's Gradle daemons — which live outside that tree, and
  which later builds reused — are stopped too. Look at what it was doing, then **Retry & continue**. **Stop**, a restart
  and the watchdog's give-up stop a session the same way.
- **Failed with `ERROR: The session sandbox is on, but it cannot run on this server: …` in the Log** (or a Start, a
  chat message or a Summary refused with it) → the platform's **Session sandbox** is on, and the server cannot run
  it: nothing starts unsandboxed, so nothing starts. A platform administrator reads the reason on Platform settings →
  Execution & paths, fixes the server or switches the sandbox off, and **Check again**; then **Retry & continue**.
- **A phase document is missing from the Documents tab although the session wrote one** → if the file in the working copy
  is a link (a session can leave one), the portal does not read it — it never follows a link out of a working copy — and
  says `Refused to read … is a link` in the server log; the tab shows the branch's copy, if there is one. Ask the session
  to write the document as a file.
- **A sandboxed session's Log says `--- in the session sandbox ---` and then a line starting `bwrap:`** → the sandbox could
  not set this session up (a path it needs, a server change since the start): the session failed and nothing ran outside
  the sandbox. Send the line to a platform administrator; **Retry & continue** once it is fixed.
- **Failed, but the work looks complete** → if every repository has a pull request or its `implement.md`,
  the amber **Approve anyway** buttons let the task move on.
- **Handing over to QA for a long time** → the hand-over session, or the agent it was handed to, has not answered
  yet. An agent gets 15 minutes before a local session takes over; **Stop** ends it either way, and Approve starts it
  again.
- **A Gemini session's log says *Attempt 1 failed: You exceeded your current quota…*** → Google's limit for the key's
  plan, not a fault of the session: the CLI waits and tries again by itself, and the log says so once (*Gemini's quota
  is reached…*). If the session stops there, the log says that too (*The session stopped on Gemini's quota, not on its
  work*) — start it again later, or set a Gemini key whose Google plan allows more (Organization settings → Connections →
  AI Engine API). A chat's turn that got no reply for this reason says the same.
- **QA hand-over failed** → the card says why. Fix what it names (a Jira field off the issue's screen, say) and press
  **Retry hand-over** — or **Fill in by hand** to send the texts yourself. A field this Jira does not have is switched
  off under **Settings → Project → QA**.
- **Stuck in the queue** → all session slots are busy — the server's, or your organization's own (its **Concurrent
  sessions**, 1 for a new organization, which a platform administrator raises); a task bound for your own agent is not
  held by your organization's limit. A task with no repositories is failed on purpose
  with the reason in its Log, rather than waiting forever, and so is one whose start from the queue failed five
  times in a row (`AUTO-START GAVE UP`).
- **An amber banner: "Claude's usage limit was reached"** → the subscription the project's Claude sessions sign in with
  has hit its plan's usage limit (5-hour or weekly), and the project's queue is paused instead of failing task after
  task (Settings above). It resumes by itself at the time the banner gives, and the phase that found it out continues
  from the queue; a manager can press **Resume** sooner, or **Replace token** on Organization settings → Connections → AI Engine API.
- **An amber banner: "Claude's subscription token was refused as invalid"** → the token the project's Claude sessions
  sign in with is not one the API accepts (Settings above): a manager makes a new one with `claude setup-token`, copies
  it whole and presses **Replace token** on Organization settings → Connections → AI Engine API — or, for a project's own token, in its
  settings. The waiting phases continue by themselves.
- **An amber banner: "Claude's API key ran out of credit" / "was refused as invalid" / "hit its rate limit, or the API
  was overloaded"** → the
  project runs Claude by an API key, and the key is paused (Settings above): top up its credit in the Claude Console, or
  make a new key, then **Replace key** or **Resume** on Organization settings → Connections → AI Engine API — or, for a project's own key, in
  its settings.
- **PR Size Guardrail Triggered** → read the Decomposition section in `plan.md` before continuing.
- **Jira ahead** → nothing is broken: the ticket has been moved on while the portal is still on an earlier
  phase. The banner on the card says what closes the gap.
- **A phase fails on GitHub with a permission or authentication error** → check **GitHub** in Details.
  The work runs under one person's token, and it needs access to every target repository; the
  portal will not fall back to the shared bot account behind your back.
- **The Jira status did not move** → Needs attention shows the reason. It goes by itself once the issue
  moves in Jira — on a closed task too, or when its issue is closed there. Automatic transitions can also
  be switched off entirely, in which case the portal never touches the issue.

---

## 8. The command line

`cruise` drives tasks from a terminal, or from an agent session of your own. It signs in as you through the browser
and does what the card's buttons do, under the card's rules: what you may not press on the card, it may not do either.

<!-- cli-install -->

The same steps upgrade it; `cruise --version` says which one you have.

| Command | What it does |
|---|---|
| `cruise tasks` | Your tasks; `--all` for everyone's, with the list's filters |
| `cruise status <KEY>` | One task: phase, status, repositories with their PR Info, problems; in the QA phases the QA environment, and a queued task's place in the queue |
| `cruise run <KEY>` | Starts the current phase and follows it; takes the issue in from Jira when the portal has no task for it. `--retry` is **Retry & continue**; `--queue` puts a phase that has not run in the queue, to start when a session slot is free |
| `cruise watch <KEY>` | Follows the phases, the pull requests and the session log until the task needs you |
| `cruise approve <KEY>` | **Approve**; `--run-next` also starts the next phase, `--watch` follows it |
| `cruise stop <KEY>` | **Stop** |
| `cruise changes <KEY> -m "…"` | **Request Changes → Changes by review**; on the QA phases, **Apply to PR** |
| `cruise rework <KEY> --from PLAN` | **Request Changes → Full rework**, once you have typed the task key |
| `cruise start-qa <KEY>` | **Start QA**; `--auto` deploys on a free test server, `--server 3` on that one |
| `cruise merge <KEY>` | **Merge conflicts** on the repository whose pull request has them, once you have said yes |
| `cruise bugs <KEY>` | The **Bugs** tab: the acceptance bugs and their fixes |
| `cruise bugfix retry\|rework\|changes\|full-rework <KEY> <BUG>` | The Bugs tab's **Retry**, **Rework**, **Request changes** and **Full rework** of a fix |
| `cruise log <KEY>` | The **Log** tab: the current output; `--list` and `--archived 2` for the earlier phases' logs, `--bug <BUG>` for a fix's |
| `cruise whoami` | Whom you are signed in as, the project the commands work in, and the portal's version |

The commands work in the project you used last in the portal; `cruise --project <key>` — or `CRUISE_PROJECT` — works in
another (CLI 0.6.0 and later). With several organizations, name the organization too (CLI 0.9.0 and later):
`cruise --org <slug>` — or `CRUISE_ORG` — or `cruise --project <org>/<key>`; a key two of your organizations share is
refused until you do. `cruise orgs` lists your organizations, and `cruise whoami` names the one you are in.

`cruise settings <KEY>` shows what a task runs on — the engine and model of each phase and the prompt templates — how that differs
from the project's settings now, and the history of the task's settings (CLI 0.10.0 and later).

`run`, `watch` and `approve --watch` print the session log and a line for every change — phase, status, pull request,
build, approvals, conflicts — and stop when the task needs a person; the last line says what to do next. Ctrl+C stops
the watching only: the task goes on here. Times are compared with the portal's own clock, so a laptop whose clock is
off does not change what the commands allow.

Everything the CLI does goes through the portal's API. Signed in, **/swagger-ui/index.html** describes all of it and
lets you try a call as yourself; **/v3/api-docs** is the same description as JSON. `cruise --verbose` shows the calls
a command makes.
