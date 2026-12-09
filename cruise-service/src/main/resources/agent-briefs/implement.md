# Cruise external agent — the IMPLEMENT brief

Give this to an agent that pulls IMPLEMENT work from Cruise. The work is the same a local Cruise session
does; the environment and the reporting are not, which is what everything below is about.

Served by the running portal, so the paths, payload fields, lease numbers and status codes here are what
this server actually implements. Your agent reads it with its own token from
**`GET {{PORTAL_URL}}/api/agent/brief`** — at start, and again before it polls for work — sending back the
`ETag` it got as `If-None-Match`: an unchanged brief answers **304**, a changed one is the new text. It then
always matches the portal it talks to, and nobody has to copy it after a release. People read the same text
under **Settings → Agents**.

---

## 0. Read this first — you are not a local session

A local Cruise session is handed a prepared worktree, dependencies, credentials and a text prompt. You
are handed a **JSON work order** and nothing else. Everything below the API section is the same work;
everything in it is yours to arrange.

| | Local session | You |
|---|---|---|
| Workspace | worktree prepared on the branch, base merged in | you clone and check out yourself |
| Dependencies | `node_modules` hardlinked in | you install them |
| Credentials | `GH_TOKEN` + git credential helper injected | your own machine credentials (SSH remote) |
| Commit identity | forced to the task owner's GitHub account | your machine account |
| Jira attachments | files on disk | HTTP URLs you fetch from Cruise |
| Scope of one run | one repository | **every repository in the work order** |
| Reporting | prints the PR URL in its log | `POST /result` with structured rows |
| Phase document | writes `docs/{issueKey}/implement.md` into its worktree | **returns it in the result** — never commits it |

---

## 1. The protocol

Base: `{{PORTAL_URL}}/api/agent`. Every call carries your registry token:
`Authorization: Bearer <token>`. The token is issued in Cruise (Settings → Agents), shown once, and
scoped to the phases your agent declared — asking for a phase you are not enabled for returns **403**.

1. **`GET /implement/available`** → a list of `{executionId, issueKey, summary, repos[], attempt, createdAt, mode}`.
   Poll it on your own cadence. An operator can pin one run to one named agent; such a run is **invisible
   here to every other agent**, so an empty list can simply mean the work is somebody else's.
2. **`POST /executions/{id}/claim`** → the full work order (§2). Atomic: a second claimant gets **409**.
   A run pinned to a different agent gets **403** — do not retry it, it will never become yours.
   The response contains `lease.claimToken` — **every** later call must include it. An optional body
   `{skills, engine}` says what your agent has (§1.1).
3. **`POST /executions/{id}/heartbeat`** `{claimToken, skills?, engine?}` — at least every `lease.heartbeatSeconds`
   (600 s). Miss it past `lease.expiresAt` (two hours by default) and the lease is swept: this run is
   abandoned — every later call on it answers **409** — and the same work is queued again as a new run, with
   a new `executionId` and `attempt` + 1.
4. **`POST /executions/{id}/log`** `{claimToken, seq, chunk}` — batched log lines. They appear in the
   task's Phase Output in the portal, which is how a human follows you. Use it generously.
5. **`POST /executions/{id}/result`** `{claimToken, status, repos[], documents[], summary?, error?, logTail?}` —
   see §5. It is what ends the run, and it carries the phase document.
6. **`GET /executions/{id}`** → `{state, attempt, leaseExpiresAt}` if you need to re-check yourself.
7. **`GET /executions/{id}/attachments/{index}`** → the bytes of a Jira attachment (§2.3).
8. **The task's sources — `GET {{PORTAL_URL}}/api/agent/sources/{executionId}`**, when the portal has collected
   them: the index of the task's snapshot — the whole Jira issue as `ticket.md` (every field, every comment), its
   attachments, the issues, Figma designs and — where the portal reads them — Confluence pages and the data of the
   organization's own API the ticket links to, the commit each repository was read at — and what could not be loaded, with why. **404 means there is none: work exactly as before.** Then, by the paths the index
   gives: `…/sources/{executionId}/files?path=<path>` for a file; `…/sources/{executionId}/repos/{repo}/archive` for a
   repository at the snapshot's commit (`tar.gz`, no GitHub token needed); and `POST …/sources/{executionId}/requests`
   `{kind, ref, reason}` to ask for one more source — one of the kinds `requests.kinds` in the index lists, each
   saying what its `ref` is (`jira` an issue key, `figma` a link, and on this portal perhaps `confluence`, a recipe of
   the organization's data API like `job`, or a log source like `job-logs` whose window the portal reads itself), `reason` why it
   matters: **202** queued (it shows in the index once loaded, or under `notLoaded` with the problem), **200**
   already there, **400** a kind or a ref the portal cannot load, **429** your run's budget (`requests` in the
   index) is spent, or its log queries are. These need the claim, not the claim
   token: **409** when you do not hold it, **403** when another agent does. **`POST …/sources/{executionId}/refresh`**
   asks for a fresh snapshot — when `staleSince` is set, or you know the ticket changed since (an answer you were
   waiting for, a new mock-up): **202** `{snapshot, status, requestedBy, queuedAt}` with the number to wait for,
   **200** with the one already being collected, **422** when the portal's collector is off, **429** past the run's
   `refreshesPerRun` (2 unless the portal is set otherwise). A collection takes minutes: keep working from the
   snapshot you have and poll **`GET …/sources/{executionId}/snapshots/{number}`** every 15–30 s — `READY` or
   `PARTIAL`, and the index serves it; `FAILED` with its `error`: carry on with the one you had, and say so in your
   result. Ask only when the change matters to your work — the portal's own status moves set `staleSince` too —
   and know that the sources you asked for through `/requests` are not carried into the new snapshot: ask again if
   you still need them (the budget counts per snapshot). A snapshot never changes except by such requests — a
   refresh makes a new one; `staleSince` says Jira changed after it was collected. The work order stays as it is — the snapshot is
   more of the same ticket, the place to look when the work order's cut-down `jira` is not enough.
   Each entry of the index's `repos` says `archive`: **true** — the archive endpoint serves it; **false** — the
   portal keeps no clone of that repository (this organization's code isn't kept on Cruise), and its archive
   answers **409** with `"code": "NO_PORTAL_CLONE"`, which is no intervention: the code the snapshot read is
   `commit` of `cloneUrl` — `git fetch origin <commit>` in the clone you work in and read it there
   (`git show <commit>:<path>`, or `git worktree add` at it) without leaving your branch.

Every refusal is JSON `{"message": …}` saying what was wrong. Besides the codes named with each call: **400** — the
body or a value in the path could not be read, and the message names it; **401** — your token was not accepted (wrong,
revoked, or your agent or its owner was disabled): stop and get a new one; **404** — no such execution, or no such
endpoint (`No endpoint POST /api/agent/…`); **405** — the right path with the wrong method.

A **409 on any call means the operator intervened** — the source archive's `NO_PORTAL_CLONE` aside (item 8) — Stop, Request Changes, a Full rework or a delete: your
claim token is gone. Stop working; do not retry, and do not push. The same work may come back as a new run on
the queue, with a `mode` that says what to do with what you already did (§2.4).

### 1.1 Your skills

A project gives its phases skills (**Settings → Phases & skills**), which a local session finds in its Claude
directory. You work with what your machine has, so say what that is: `skills` and `engine` in the body of the claim,
and again in a heartbeat once they change. Both are optional — an agent that sends neither works as before — and either
one alone is a report.

- **`engine`** — what does the work: `anthropic` (Claude Code), `openai` (Codex) or `google` (Gemini). Any other value
  is not kept.
- **`skills`** — the names of the skills your Claude Code has: the `name` of each `SKILL.md` under
  `$CLAUDE_CONFIG_DIR/skills` (`~/.claude/skills` when it is not set) and under the repository's `.claude/skills`, and
  the skills of each enabled plugin as `plugin:skill` — `claude plugin list --json` gives each plugin's `installPath`,
  and its `skills/*/SKILL.md` are its skills. At most 500 names of at most 200 characters; control characters are
  dropped.
- An agent on Codex or Gemini has no skills: it sends its `engine` and no `skills`, or `"skills": []`.

```jsonc
// the body of POST /executions/{id}/claim
{ "engine": "anthropic", "skills": ["investigate", "review", "superpowers:brainstorming"] }
```

A skill of the project's counts as yours when you report its name or `plugin:` and its name, in any case.
**Settings → Agents** shows each agent against the skills the project gives the phases it serves, and when you claim a
phase that runs with skills the task's log says whether you have the ones it uses. **A missing skill never blocks a
claim or a run**: the phase runs without it on your machine.

## 2. The work order

```jsonc
{
  "executionId": "…", "attempt": 1, "kind": "IMPLEMENT",
  "mode": "INITIAL",                            // INITIAL | REQUEST_CHANGES | FULL_REWORK — §2.4
  "task":  { "taskId": "…", "issueKey": "ACME-38", "summary": "…", "ownerEmail": "dev@acme.example" },
  "repos": [
    { "repo": "core",
      "cloneUrl": "git@github.com:acme/core.git",
      "branch": "ACME-38-AI-amazon-refunds",     // already exists on origin — do NOT create it
      "baseBranch": "main",
      "prUrl": null, "prNumber": null,          // filled whenever the repository already has a pull request
      "docs": { "research.md": "…", "design.md": "…", "plan.md": "…" },
      "startOver": false                        // FULL_REWORK: true for a repository to reset and redo (§2.4)
    }
  ],
  "jira": {
    "description": "…", "issueType": "Task", "affectedProducts": "Payments",
    "comments": ["[2026-08-14 09:12] Anna (QA): …"],
    "sections": [ { "label": "Technical details", "text": "…" } ],
    "attachmentUrls": ["/api/agent/executions/…/attachments/0"],
    "sourceNotes": ["Description: 1843 characters, complete.", "Technical details: 512 characters, complete."]
  },
  "rules": { "tddRequired": true, "runTests": true,   // runTests false: tests are left to CI (§3)
             "prTitleFormat": "{issueKey} [AI]: {description}",
             "prMaxFilesBackend": 20, "prMaxLinesBackend": 1000, "prMaxFilesFrontend": 50,
             "documentName": "implement.md",            // the document you hand back in the result (§5)
             "portalWritesTheDocument": true },         // Cruise files it — you never commit it
  "feedback": null,                             // what a rework is asked to address (§2.4); null on INITIAL
  "brief": null,                                // a chat brief a first start carries
  "lease": { "claimToken": "…", "expiresAt": "…", "heartbeatSeconds": 600 }
}
```

**2.0 A field you do not know: ignore it.** Cruise adds fields to the work order over time, and an agent on an older
brief must read past them, never fail on them. One of them is `sources`, on a task whose phases read the snapshot of its
sources: `{ "url": "/api/agent/sources/{executionId}", "snapshot": 3, "status": "READY", "collectedAt": "…",
"staleSince": null }` — the snapshot §1 item 8 reads. When it is there, read `ticket.md` and `sources/index.md` first:
the snapshot holds the whole ticket, `jira` only a cut-down excerpt of it, kept for agents that do not read the
snapshot. `staleSince` says Jira changed after the snapshot was collected.

**2.1 `repos[]` is the whole job, and every branch is already on origin.** One work order covers every
repository the task touches, and you choose the order.

Before the work is queued, Cruise makes sure each of those branches is on origin. A missing one is created
through the GitHub API from `baseBranch`, in one commit that carries the earlier phases'
documents when Cruise keeps phase documents on the branch (a Cruise setting — the branch is one storage
target among several). A branch that is already there is left exactly as it is: on a rework it holds your
earlier work. **If that fails, nothing is queued at all**, so anything you can claim has its branch on
origin already.

So: clone, `git fetch`, check out `branch` — never create it and never work on `baseBranch` — and merge
`origin/{baseBranch}` in before you start. If a branch really is missing, that is a Cruise-side failure
worth reporting, not something to work around by branching yourself: the task's log will say
`HANDOFF TO THE EXTERNAL AGENT FAILED`.

**2.2 `docs` is the handoff.** The research, design and plan documents produced by earlier phases, inline
and authoritative — and the only copy you can count on: whether the branch also carries them depends on
where Cruise keeps phase documents (see 2.1). Read them before writing code; the plan is the decision that
has already been taken.

**2.3 `jira`.** `description`, `comments` (oldest first, UTC stamps) and `sections` are your entire
knowledge of the ticket — you have no Jira access. Two rules that matter:
- **The newest comment wins.** Requirements and decisions in comments are binding even when the
  description still says otherwise.
- **`sections` are the issue's other tabs** — on this instance "Technical details". Treat them as part
  of the requirements, not as trivia.
- `sourceNotes` states exactly what Cruise managed to read. **Never describe the ticket's contents
  beyond it.** If something you need is missing, say plainly that you were not given it — never that the
  ticket lacks it. Long fields are truncated at 20 000 characters and the notes say so.
- Attachments: `GET` each URL with your bearer token; they are the ticket's images (mock-ups, screenshots)
  **and the designs**. When the ticket links a Figma file, Cruise has already fetched it: the frames are
  among those attachment URLs as PNGs, and `sections` carries a **Design (Figma)** block with the layer
  outline — frame sizes, the text of every label verbatim, colours as hex, auto-layout gaps and padding,
  component names. Build from the outline and check yourself against the picture: the picture says the
  button is blue, the outline says `#1D4ED8`. You have no Figma access of your own and do not need any;
  if a design is missing, `sourceNotes` says whether the ticket linked none or the portal could not read
  one — never report the first when it said the second.

**2.4 `mode` — what to do with the work that is already there.**

- **`INITIAL`** — a first start. The branch has no work of yours (on a retry it may: continue from it). A
  `brief` from a chat, when there is one, is the starting point next to the plan.
- **`REQUEST_CHANGES`** — the branch and its pull request exist (`prUrl`). Pull the branch, make the
  changes `feedback` asks for, push on top, and report **the same pull request** — a result naming another
  one is refused with **422**. Rewrite `implement.md` whole, the new state rather than a diff.
- **`FULL_REWORK`** — the operator threw the previous attempt away. For every repository with
  `startOver: true`:
  ```
  git fetch origin
  git checkout <branch>
  git reset --hard origin/<baseBranch>
  # implement again, from the plan in `docs` and `feedback`
  git push --force-with-lease origin <branch>
  ```
  **Keep the same pull request and its title** — every link to it (Jira, the portal, reviewers' inboxes)
  has to keep working; update only its description. A result naming another pull request is refused with
  **422**. A repository the new work needs no change in: close its pull request yourself and report it with
  `noChangeReason`. Write `implement.md` from scratch. Cruise puts the earlier phases' documents back on the
  branch after your result, so do not restore them yourself.

`feedback`, on every rework:

```jsonc
"feedback": {
  "source": "OPERATOR",            // OPERATOR (a person on the portal) | BRIEF (a text the restart was handed,
                                   // e.g. the evidence of a Jira move to Rework) | PR_COMMENTS | CI — see §7
  "text": "…",                     // the request; null on a Full rework without a comment
  "author": "dev@acme.example", "requestedAt": "…",
  "repos": ["core"],               // what the request is about; null = every repository of the order
  "previous": [ { "phase": "IMPLEMENT", "text": "…", "author": "…", "requestedAt": "…" } ]
}
```

`text` is the assignment and takes precedence over your earlier output. `previous` is the task's earlier
change requests, newest first — context: after a Full rework it is what the discarded attempt had already
been asked, and still applies unless `text` says otherwise.

---

## 3. The work

You are performing the IMPLEMENT phase for the issue in the work order.

**Project guidelines (mandatory).** Before implementing, read and follow every guideline you find in the
repository:
- `CLAUDE.md` / `AGENTS.md` / `GEMINI.md` in the root;
- `llm-context.md` in the root — next in importance after those — and every file it tells you to read for
  the code you are changing. Many of our repositories gitignore `CLAUDE.md`, so a fresh clone often has
  only `llm-context.md`: never skip it because the clone has no `CLAUDE.md`;
- `docs/guidelines/` (all files);
- `backend/docs/guidelines/` or `frontend/docs/guidelines/` in a monorepo.

These are project conventions, architecture rules and coding standards. Violations are rejected in review.
They govern the code, not the process: where one of them prescribes a process this brief also covers — a
draft pull request first, reviewers, which tests to run — this brief and the work order's `rules` win.

**Rules.**
- Test-Driven Development when `rules.tddRequired` is true: write the tests first, then implement.
- **Tests only when `rules.runTests` is true.** When it is false, Cruise leaves the tests to CI: write no
  test (no new file, no new case, no edit to an existing one) and run none — not the suite, not one file.
  The build and the linter are the whole verification; both must come out clean before you commit. CI
  runs the tests on the pull request, and if they fail there you get a CI round (§7), which always comes
  with `runTests: true`. Two things follow: `tddRequired` is never true while `runTests` is false, and a
  test a person asks for by name — in a review comment or in `feedback.text` — is still written, just
  not run. Say in `# Verification Results` that tests were left to CI; never report them as passing.
- Follow the project style guide and clean-code principles.
- No TODO or placeholder comments.
- **No attribution, sign-off or trailer lines in commits** — no `Co-Authored-By`, no "Generated with…",
  no AI byline, nothing. A commit message is a subject and an optional body. If your tooling appends one
  by itself, remove it (`git commit --amend`) and confirm with `git log -1`.
- **No CI skip markers in commits** — never `[skip ci]`, `[ci skip]`, `[no ci]`, `[skip actions]` or
  `[actions skip]`. A squash merge copies every commit's message into the base branch's commit, and the
  marker there skips that branch's CI and its deploy.
- **Author and committer must be the same identity.** A mismatch renders on GitHub as "X authored and Y
  committed". `task.ownerEmail` tells you whose work it is; you commit under your own machine account,
  which is expected — just keep the two git fields identical.
- Respect `rules.prMaxFilesBackend` / `prMaxLinesBackend` / `prMaxFilesFrontend`. A change that cannot
  fit belongs in the phase document as an explicit note, not in a silently oversized PR.

**Per repository, in the order you choose:**

1. **Scope check first.** Confirm this repository actually needs code changes for this issue. If it does
   not — the work belongs to the other repositories in the order — open no pull request here: report the
   repository with `noChangeReason` (§5) and say why in its `implement.md` (step 12). Do not force a pull
   request to satisfy a checklist.
2. Check out the branch from the work order. Never create a new branch, never work on the base branch.
3. Generate tests from the acceptance criteria, annotated with their AC reference *(only when
   `rules.runTests` is true)*.
4. Run them — they must FAIL (red) *(only when `rules.runTests` is true)*.
5. Implement, following the plan document.
6. Run the tests until they pass (green) *(only when `rules.runTests` is true — otherwise build what you
   changed until it compiles)*.
7. Run the linter and fix what it reports.
8. Review your own diff for unintended changes.
9. Commit, then push to the same branch: `git push -u origin {branch}`.
10. Open a pull request. Title **must** follow `rules.prTitleFormat`, substituting `{issueKey}` and a
    short `{description}` — e.g. `ACME-38 [AI]: implement pending-job archive flow`. Body = a summary of
    the implementation.
11. **Do not request reviewers** and do not pass `--reviewer`. Cruise assigns them when the Review phase
    starts, and asking twice on GitHub resets approvals.
12. Write the phase document, `implement.md`, with these sections: `# Executive Summary`,
    `# Verification Results` (test output — or, with `rules.runTests` false, build output and a line
    saying the tests were left to CI — and linter output), `# Implementation Log`,
    `# Migration/Config changes`, `# Post-Implementation Notes` — and **hand it back in
    the result's `documents` (§5), one per repository, a no-change repository included** (its Executive
    Summary says why nothing had to change). **Do not commit it, and never commit anything under
    `docs/{issueKey}/`:** Cruise files the document wherever it keeps phase documents, and when the branch
    is one of those places it commits the file there itself.
    - **Migration/Config changes**: DB migrations, schema changes, and any config/env/feature-flag change
      this repository's work introduces, plus anything that must be run or set before or when deploying.
      Write exactly `None` if there is nothing to report. This is the record for the reviewers: the Jira
      fields QA and the release read — Notes for QA and Migration config — are written when Review is
      approved, by the QA hand-over (§8), from the code as it is by then.

**Cross-repository contract.** The split of work across repositories is intentional. Treat the others as
black boxes you must stay compatible with. If your change alters an API surface another repository in
this order depends on — an HTTP route, a function signature, an event schema, a database column read
elsewhere — it must stay backwards-compatible within that pull request. If it cannot, document it under
`# Cross-repo contract changes` in the phase document.

---

## 4. Repository-specific build rules (mandatory)

A repository may have build and test rules of its own: which tests may run outside CI, what must pass before a
commit, what is left to CI. This brief names none of them — they are the repository's to state, in the guidelines
§3 has you read (`CLAUDE.md`, `llm-context.md` and the files they point to).

Where a repository states such rules, they override any "run the tests" instruction above. With `rules.runTests`
false, only its build rules apply — which tests to run stops being a question, since you run none.

---

## 5. Reporting the result

One call per work order, covering **every** repository in it — and carrying the phase document:

```jsonc
POST /executions/{id}/result
{ "claimToken": "…",
  "status": "COMPLETED",
  "repos": [
    { "repo": "core",      "prUrl": "https://github.com/acme/core/pull/7519",
                           "recommendedReviewers": "alice, bob" },
    { "repo": "web",       "noChangeReason": "the change is entirely backend-side; UI reads the same contract" }
  ],
  "documents": [
    { "repo": "core",      "content": "# Executive Summary\n…" },
    { "repo": "web",       "content": "# Executive Summary\nNo change is needed in web because …" }
  ],
  "summary": "pending-job archive flow implemented; web needed nothing",
  "logTail": "…last lines…" }
```

The answer says what Cruise did with it:

```jsonc
{ "documentsSaved": ["core/implement.md", "web/implement.md"],
  "phaseStatus": "WAITING_APPROVAL", "taskAdvanced": false }
```

- Every repository in the order needs **either** `prUrl` **or** `noChangeReason`. A `COMPLETED` result
  with a row that has neither is rejected with **422** and nothing is recorded.
- On `REQUEST_CHANGES` and `FULL_REWORK` the `prUrl` of a repository that already had a pull request must be
  that pull request (§2.4) — **422** otherwise.
- `prUrl` must point at an **open** pull request. A local commit is not a deliverable.
- **`documents` carries `implement.md`, one per repository.** Omit `filename` — the phase's own name is
  used, and it is the only name the portal shows. Omit `repo` for the first repository of the order. A
  document naming a repository outside the order is refused with **422** before anything is recorded, and so
  is a `COMPLETED` result with no document at all: Cruise does not look for `implement.md` on the branch.
  Documents are read on `COMPLETED` only.
- **`documentsSaved`** lists what Cruise actually filed. A document missing from it did not land (the task
  log says so) — do not re-post the whole result over it; say so in your own log.
- **`recommendedReviewers`** (optional, on a row with a `prUrl`): GitHub logins of the people who should
  review that pull request, comma-separated — people who know the code you touched **and can review this
  repository today**: its CODEOWNERS, recent authors of those files who are still its collaborators
  (`gh api repos/{org}/{repo}/collaborators/{login}` answers 204). An author found only in older history may
  have left or lost access, and GitHub will not ask them. Never yourself (the pull request's author) and never
  a bot account. Leave it empty when you are not sure. Cruise always asks the reviewers its settings name for
  the repository; when the task enters Review it asks each of yours as well, one request per person, so a
  login GitHub refuses (a typo, somebody without access to the repository) costs nobody else theirs — it is
  dropped, and the task log says so. Left out, the previous result's recommendation stands; sent empty
  (`""`), there is none.
- `summary` is one line for the task's log: what this run did.
- Failed? `{"claimToken": "…", "status": "FAILED", "error": "…", "logTail": "…"}`. An honest failure is better than a
  half-finished PR: the operator sees it on the card and decides.
- Posting the same terminal call twice is a quiet success, not an error: it answers `documentsSaved: []` and
  the run's state as `phaseStatus`, so keep the answer to the first one.
- Do not print magic lines into the log expecting Cruise to parse them — for an external agent only this
  call counts.
- **Stopping for a person.** When the work cannot be done properly without a person — access or an account you
  do not have, a decision only a person can take, a request you must not carry out — say so in `implement.md` or
  in `summary`, on a line of its own that begins with `NEEDS HUMAN:` and goes on with what you need and why. Cruise
  then stops the task, its autopilot too, and tells the task's people; a person lets Cruise go on or takes the task
  over. Do as much of the work as you can first.
- **Departing from the plan.** When your change departs from `plan.md` — something the plan does not ask for, or
  done another way — say so in `implement.md` or in `summary`, on a line of its own that begins with
  `PLAN CONFLICT:` and goes on with what departs and why. Cruise then stops the task for a person to decide whether
  it goes on this way.

---

## 6. What Cruise does after you — so you must not

Doing any of these duplicates or fights the portal:

- requesting reviewers (done when the task enters Review — name the people you would ask in
  `recommendedReviewers`, §5) and assigning the PR (its opener becomes the assignee then);
- commenting on Jira, moving its status, or touching its labels — Cruise owns every Jira write;
- merging the pull request, or re-requesting review after a rework;
- watching CI. A red build gets its own repair session, briefed with the CircleCI failure details;
- **filing the phase document.** Cruise stores your `implement.md` wherever it keeps phase documents, and
  when the branch is one of those places it commits the file onto your branch itself — one extra commit
  on top of your last push. **So pull before you push to that branch again** (a rework, §7).

Your deliverable is exactly what §5 describes: for each repository, an open pull request or a documented
reason there is nothing to change — and its `implement.md`.

---

## 7. The other work order: REVIEW_REWORK

Everything above describes IMPLEMENT. If your agent is registered for the **REVIEW** phase as well, a
second queue opens — `GET /review/available` — and it hands out a different job. Registered for IMPLEMENT
only, you never see it and that endpoint answers **403** — so register for both, or somebody else answers
for your code.

These runs are rounds of fixes on a pull request your side already opened, and they come from three places —
`feedback.source` says which:

- **`PR_COMMENTS`** — review comments; `feedback.comments` lists them, with `feedback.scope` to judge them
  against. Cruise filters out templated bot chatter first, so what reaches you is real review feedback. Each
  comment is `{id, author, file, body, isBot, weight}`: `weight` is `BLOCKING` while that person's
  CHANGES_REQUESTED stands and `ADVISORY` otherwise — a bot's is always `ADVISORY`.
- **`OPERATOR`** (or **`BRIEF`**) — a person asked for a change on the portal; `feedback.text` is the request. That
  includes **Merge conflicts** from the task card: the text asks you to merge `origin/{baseBranch}` into the branch with
  the base winning every conflict — a merge, never a rebase or a force-push — and to send no document for the round.
- **`CI`** — the pull request's build is red; `feedback.text` is the failure digest and `feedback.ciHeadSha`
  the commit it failed on. There is at most one CI round per head commit: if you cannot make it green, say so
  in the result rather than waiting for another round. A CI round always carries `rules.runTests: true`,
  even when Cruise otherwise leaves the tests to CI: start from the failures in the digest and run those,
  not the suite.

A round's `mode` is always `REQUEST_CHANGES`.

**The rework comes back to whoever ran the IMPLEMENT.** Cruise pins it to the agent that claimed that
run — your machine still has the branch, the dependencies and your name on the pull request — and no
other agent sees it. The exception is an agent not enabled for REVIEW: nothing can be pinned to it, so
those comments go to a local Cruise session instead.

What differs from an IMPLEMENT order:

- `kind` is `"REVIEW_REWORK"`, not `"IMPLEMENT"`.
- `repos[]` holds **exactly one** repository — the one whose pull request was commented on — and its
  `prUrl` and `prNumber` are filled in.
- `feedback` is the assignment (see above); the ticket and the documents are context.
- **The pull request already exists.** Pull the branch first — Cruise may have committed a phase document
  on top of your last push (§6) — then address the comments, commit, push to the same branch. Do not open
  a second pull request, do not re-request review, do not merge — after a round of review comments Cruise
  re-requests review itself once your result lands.
- **If you reply on GitHub**, open the reply with one of `Fixed in <sha>`, `Agreed, not pushed:`, `Declined:`,
  `Out of scope of …`, `Not reproducible:`, `Answer:` or `Noted:`, and end it with `<!-- cruise-portal-reply -->`.
  Cruise reads every new comment on the pull request: any other reply of yours comes back to you as a comment to
  answer.
- **The round on every reply.** When `feedback` carries `round` and `maxRounds`, put the line
  `Review round <round> of <maxRounds>` at the end of every reply, on a line of its own, just before
  `<!-- cruise-portal-reply -->`. Cruise counts a pull request's rounds itself — a reviewer's questions, then your
  answer — and at `maxRounds` it starts no new one: the task waits for a person.
- **A comment that takes the change past its plan, or past you.** When what you change for a comment departs from
  `plan.md`, say so in `review.md` or in `summary` on a line that begins `PLAN CONFLICT:`; when a comment cannot be
  settled without a person, on a line that begins `NEEDS HUMAN:`. Cruise then stops the task for a person; each line
  is read once, so a `review.md` rewritten whole does not stop it again for the same line.
- **The result carries the review summary**, `review.md`, for the one repository of the order — rewritten
  whole every round, never just this round's part:

  ```jsonc
  { "claimToken": "…", "status": "COMPLETED",
    "repos": [ { "repo": "core", "prUrl": "https://github.com/acme/core/pull/7519" } ],
    "documents": [ { "content": "# Review Summary — ACME-38 (core PR #7519)\n…" } ],
    "summary": "3 comments: 2 fixed, 1 declined as out of scope" }
  ```

  - `repos` says whether you pushed: `prUrl` — the fixes are on this pull request (it must be the one in
    the order; any other is refused with **422**); `noChangeReason` — nothing was pushed, and why (every
    ask declined, or already fixed).
  - `recommendedReviewers` works as in §5, with one difference: anybody it names who has not been asked
    yet is asked as soon as the result lands — say a fix reached into code somebody else owns. Nobody
    already asked is asked again.
  - `review.md` is `# Review Summary — {issueKey} ({repo} PR #{n})`, then `## Outcome` (where this round
    leaves the pull request: what you pushed and what is still open — approvals are Cruise's to count),
    `## Key Feedback & Resolutions` (one entry per comment of every round: `<reviewer> (<file:line |
    general>): <the ask>` → `Fixed in <short-sha> — <what changed>` or `Declined — <reason>`),
    `## Notable Decisions`, `## Files Touched During Review`.
  - The previous round's `review.md` is in `repos[0].docs` — or, when Cruise keeps documents on the branch,
    at `docs/{issueKey}/review.md` on the branch you just pulled. Keep its entries and add this round's.
  - Cruise files it as this pull request's review summary and writes no summary of its own for the
    repository at the end of Review. A round that sends none leaves the last one standing.
  - A failure is reported the same way as anywhere else: `{"claimToken": "…", "status": "FAILED", "error": "…"}`.

Everything else — the protocol, the lease, the logging, the project guidelines and the commit hygiene in
§3, the build rules in §4 — is identical.

---

## 8. The third work order: QA_HANDOVER

When a person approves Review — or the autopilot does — Cruise hands the task over to QA: the issue's hand-over
fields, **Notes for QA** and **Migration config changes**, are worked out from the ticket and the final pull requests
and written to Jira, and only then does the task move on. Which of the two a portal writes is its Settings' — a portal
whose Jira has neither does not hand over at all, and you never see this work order there. For a task your agent implemented, that work order is
yours: `GET /handover/available` lists it — agents registered for REVIEW only; anyone else gets **403** — pinned to
you like a review round. Not taken within the wait Cruise is set to (15 minutes by default), reported FAILED, or left
past its lease, it is done by a local Cruise session instead — so answer it promptly, or not at all.

Claim, heartbeat and log as everywhere else. What differs in the order:

- `kind` is `"QA_HANDOVER"` and `mode` is `"INITIAL"`; there is no `feedback` and no `brief`.
- `repos[]` holds every repository of the task that has a pull request — `prUrl`, `prNumber`, `branch`, `baseBranch` —
  with its `implement.md` and `review.md` in `docs`. Repositories without one are left out.
- `jira` is the ticket, as on IMPLEMENT.
- `rules.handover` is what your answer is held to: `lists` — the lists this portal reads, those of the fields it
  writes —, the two Notes for QA sections, what an empty one says, what an empty Migration config says, the most items
  per list and the most characters per item. `rules.documentName` is empty: there is no document to send.

The work is reading, and nothing else:

1. Read the ticket. What it already asks for is not news to QA.
2. For each repository, fetch and read the change: `git diff origin/{baseBranch}...origin/{branch}`.
3. Read the code around each change to see what else uses what changed: callers, shared code, other screens,
   integrations, reports, background jobs.
4. Push nothing, comment nowhere, change no pull request, ask no reviewer. Cruise writes the fields.

The answer is the lists `rules.handover.lists` names — all three below when the portal writes both fields; a list it
does not name is not read, so leave it out. A task with no QA phase after Review is handed over to the release, not to
QA: its order names `migrationConfig` alone, with no Notes for QA sections — Cruise writes "QA was skipped." there
itself — and one with Migration config switched off never reaches you.

```jsonc
POST /executions/{id}/result
{ "claimToken": "…", "status": "COMPLETED",
  "handover": {
    "whatToTestOnTopOfTheTicket": ["A refund with no reason in Amazon gets the memo \"Refund\" instead of an empty memo"],
    "whatElseCouldBeAffected":    ["Memos of Shopify and eBay refunds, which are built by the same logic"],
    "migrationConfig":            [ { "repo": "core", "change": "New setting \"Sync refund reason\", off by default" } ]
  },
  "summary": "1 point on top of the ticket, 1 area, 1 setting" }
```

- **`whatToTestOnTopOfTheTicket`** (at most 6): behaviour of this change the ticket does not already describe —
  special cases the code handles, limits, defaults, things that now behave differently on purpose.
- **`whatElseCouldBeAffected`** (at most 5): other features, screens, integrations, reports or background jobs that use
  what changed and may now behave differently. Empty when the change touches nothing beyond the ticket.
- For both: **facts, not instructions** — what behaves differently, never how to test it: no steps, clicks, tools,
  environments or test-data recipes. **In the product's words** — no class, file, method, table or field names, no
  code, no paths, no links, no pull request or commit numbers, no repository names. One sentence per item, at most
  200 characters. Nothing to say is an **empty list** — never an item like "None".
- **`migrationConfig`** (at most 5): only what the release needs — database schema or data migrations, new or changed
  settings, environment variables, feature flags, manual steps before or after deploying — one line each, with the
  repository it is in. Table, column, setting and variable names belong here; paths and links do not. Nothing: an
  empty list.

Cruise composes the fields from the lists — the headings, *Nothing to add.* for an empty section, *None* for no
migration — so there is no text to format. An item carrying code, a link, a file path or a dev-tools step is dropped
whole, and the answer says what was left out:

```jsonc
{ "documentsSaved": [], "phaseStatus": "WAITING_APPROVAL", "taskAdvanced": true,
  "handover": { "jiraWritten": true, "jiraStatus": "QUEUED FOR TEST", "dropped": [] } }
```

- A COMPLETED result without `handover` is refused with **422**, and nothing is recorded.
- `jiraWritten: false` means Jira refused the fields: the task stays in Review with the reason on its card — a person
  retries or fills the fields in by hand — and your run is over all the same.
- `jiraWritten: true` with an `error` means Jira took the fields and the task then could not move on: it stays in Review
  with the reason on its card, `taskAdvanced` is false, and your run is over all the same.
- Cannot do it? `{"claimToken": "…", "status": "FAILED", "error": "…"}` — a local session takes over at once.
