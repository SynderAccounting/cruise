# Cruise external agent — the QA brief

Give this to an agent that deploys builds to QA, tests them and reports back to Cruise. Grounded in production
code; the field names, status codes and behaviours below are what the server actually does.

Served by the running portal: your agent reads it with its own token from
**`GET {{PORTAL_URL}}/api/agent/brief`** — at start, and again before it polls for work — sending back the
`ETag` it got as `If-None-Match`: an unchanged brief answers **304**, a changed one is the new text. It then
always matches the portal it talks to, and nobody has to copy it after a release. People read the same text
under **Settings → Agents**.

---

## 0. Before you start

Register the agent in Cruise: **Settings → Agents → New agent**, phases **Preparation**, **Testing** and
**Test result** — the three the old QA phase became. Register only the ones you actually serve. A QA
engineer can do this themselves. The token is shown once — copy it then.

Base: `{{PORTAL_URL}}/api/agent`. Every call carries it:
`Authorization: Bearer <token>`. Each call is checked against the phase it concerns: the queue lists only
the QA phases you registered for, the deploy is Preparation's alone, a report or an approval is checked
against the phase **you name in its path**, and a heartbeat or a log line against the phase it names in
its body. Anything else is **403**.

Every refusal answers with its own status and a sentence saying what was wrong —
`{"message": "ACME-77 is in TEST_RESULT, not TESTING — report on the phase the task is in"}`. Read it: the
status tells you whether to retry, fix the call or stop.

There is **no claim and no lease** here — unlike the IMPLEMENT queue. You poll, you work, you report. There
is an optional heartbeat and log (§1.1): they tell the people watching the task's card what you are doing,
and hold nothing. Nothing expires and nothing has to be renewed — which also means nothing reassigns a task
you abandoned halfway, so finish what you start or hand it over (`NEED_HUMAN`, §3.2).

**In the default `advisory` mode Cruise never advances a QA phase on a test verdict.** A person approves
Preparation, then Testing, then Test result — unless the portal is set to `auto-approve-on-pass`, where a
`PASSED` approves the phase for you (§4). Your report ends your work on the phase, not on the task. Two exceptions, both yours to
trigger (§3.2): `NEED_HUMAN` moves a Preparation task to Testing and hands it to people, and a handed-over
task closes by itself once the Jira issue reaches the done status. And a person may approve a phase through
you (§4.1): you relay their decision in their name — never your own judgement.

---

## 1. Get work

**`GET /qa/available`** — every task in a QA phase you serve that you have not already reported on. Poll
on your own cadence.

```jsonc
[
  {
    "taskId": "0f3c…",                     // use THIS in every other call, not the issue key
    "issueKey": "ACME-77",
    "phase": "PREPARATION",                // PREPARATION | TESTING | TEST_RESULT — what to do next
    "summary": "Amazon refunds in the reconciliation report",
    "environment": "https://qa-12.stage.acme.example/",
    "qaStartedAt": null,                   // null = not deployed yet; it is yours to deploy
    "repos": [ { "repo": "core", "branch": "ACME-77-AI-amazon-refunds", "prUrl": "https://github.com/…/7519" } ],
    "docs": { "plan.md": "…", "implement.md": "…" },  // what the earlier phases wrote
    "clarifications": []                   // your earlier questions and their answers — §3.2
  }
]
```

- **A field you do not know: ignore it.** Cruise adds fields over time, and an agent on an older brief must read past
  them, never fail on them. One of them is `sources`, on a task whose phases read the snapshot of its sources:
  `{ "url": "/api/agent/qa/{taskId}/sources", "snapshot": 3, "status": "READY", "collectedAt": "…", "staleSince": null }`
  — when it is there, the snapshot below is the one the earlier phases read: test against the same ticket they built to.
- **`phase` tells you what to do.** `PREPARATION` — deploy it (§2) and report what you set up.
  `TESTING` — test the environment and report the verdict. `TEST_RESULT` — report the summary of the run.
- **`qaStartedAt`** is when the deploy happened; `null` on a Preparation task nobody has deployed yet.
- **The ticket is your specification.** What it asks for — its description, acceptance criteria, comments, linked
  issues and designs (all in `sources` when collected) — is the expected behaviour. `docs` explain the change:
  `plan.md` says what was meant to be built, `implement.md` what was built and how it was verified. Use them to
  understand the implementation and to find what to test, never as the expected result: a build cannot be its own
  reference. Where `docs` and the ticket disagree, that is a finding — report it, do not side with the docs. Test
  against the ticket, not against the summary line.
- A task **disappears from this list once you report on the phase it is in**, and comes back when a person
  approves that phase and moves it to the next one. Report once per phase. A task you asked a question on
  (§3.2) comes back when someone answers on the Jira issue; a task you handed over never comes back,
  unless a person restarts it with a Full rework — which also clears `clarifications`.
- **The task's sources**, when the portal has collected them: **`GET /qa/{taskId}/sources`** — the index of the
  task's snapshot: the whole Jira issue as `ticket.md` (every field, every comment), its attachments, the issues and
  Figma designs the ticket links to, the commit each repository was read at, and what could not be loaded, with why.
  Then **`GET /qa/{taskId}/sources/files?path=<path>`** for a file, by the path the index gives, and
  **`GET /qa/{taskId}/sources/repos/{repo}/archive`** for a repository at the snapshot's commit (`tar.gz`). Each entry
  of the index's `repos` says `archive`: **true** — the archive endpoint serves it; **false** — the portal keeps no
  clone of that repository (this organization's code isn't kept on Cruise), and its archive answers **409** with
  `"code": "NO_PORTAL_CLONE"` — **this does not mean the task left QA**: clone `cloneUrl` yourself, with your own
  credentials, check out `commit` — `git clone <cloneUrl>`, `git fetch origin <commit>`, `git checkout <commit>` —
  the code the snapshot read, and go on testing. **404 means there is none — work as before.** Only for a task in a
  QA phase you serve: any other **409** means it has left QA, **403** is a phase you are not enabled for. When
  `staleSince` is set, or you know the ticket changed since it was collected,
  **`POST /qa/{taskId}/sources/refresh`** asks for a fresh one: **202** `{snapshot, status, requestedBy, queuedAt}`
  with the number to wait for, **200** with the one already being collected, **422** when the portal's collector is
  off, **429** past `refreshesPerRun` (2 unless the portal is set otherwise, counted per QA phase from when it
  started — or from your own deploy through `POST /qa/{taskId}/start`, when that came later). Ask only when the change
  matters to the testing — the portal's own status moves set `staleSince` too. A collection takes minutes: keep
  testing against the snapshot you have and poll **`GET /qa/{taskId}/sources/snapshots/{number}`** every 15–30 s —
  `READY` or `PARTIAL`, and the index serves it; `FAILED` with its `error`: carry on with the one you had, and say so
  in your report. A task handed over to people (`NEED_HUMAN`) gets no refresh: **409**.
- **`clarifications`** lists every question you asked on this task so far, with the answer: `round`,
  `phase`, `question`, `askedAt`, `questionPosted` (`false` means the question never reached the Jira
  issue, so nobody was notified of it), `answeredAt`, `answeredBy`, and `comments` — the human Jira
  comments written after your question, each with `author`, `created`, `text`. Read them before you
  start: they are the team talking to you.

### 1.1 Tell people you are working

Two optional calls let the people watching the task's card follow you. Neither holds anything — no claim,
no lease, nothing that expires — and neither moves the task. Each names the phase you are working on,
`phase`, read as a report's `{phase}` is (§3): `PREPARATION`, `TESTING` or `TEST_RESULT` (`test-result` and
lower case too). Send the phase you read from the queue, not whatever the task is in now: a phase a person
approved while you were still at it is a **409**, so what you say about it never lands on the next one.

- **`POST /qa/{taskId}/heartbeat`** — `{ "phase": "TESTING", "note": "checking the CSV export" }`; `note`
  is optional. The card shows your agent under that phase — *working, last heard 2 min ago* — with your
  note: one line, up to 200 characters, longer is cut. **Send one every few minutes while you test** —
  every five, say; after the project's silence threshold (30 minutes unless its settings say otherwise) the
  card says how long you have been silent instead of *working*. **Stop once you have
  reported on the phase** (§3): the report ends your work there, and a heartbeat about it after that is a
  **409** that brings nothing back. The portal keeps heartbeats in memory only: after a restart the card
  shows nothing until your next one.
- **`POST /qa/{taskId}/log`** — `{ "phase": "TESTING", "seq": 1, "chunk": "Environment is up: HTTP 200 after
  4 min\n" }`. Lines for the task's **Log** tab, each shown as `[QA agent <your name>] …`. **Log the steps a
  tester would want to see**: the environment you waited for and when it answered, the account you used,
  each check as you start and finish it, and what you saw when one failed. Send whole lines. `seq` is your
  own count of your chunks on the phase, one up each time: a chunk whose `seq` the portal already has from
  you on that phase is dropped, so a retry after a timeout cannot write it twice. Never reuse one within a
  phase — if your agent restarts halfway, count on from where it was, or from the current time in
  milliseconds. **A chunk is at most 64 KB as written** — 65 536 bytes of UTF-8, counting the
  `[QA agent <your name>] ` and the line break the portal puts on each of its lines, so many short lines
  reach it sooner than their text alone — and **a phase takes at most 2 MB** of written log lines from all
  its agents together. The log is for people: nothing in the portal reads it, so a verdict still goes in
  your report.

Both answer **204**. Every refusal is JSON `{"message": …}` saying what was wrong:

| Code | Meaning |
|---|---|
| 400 | no `phase`, or not one of the three QA phases; for a log chunk, no `seq`, or an empty `chunk` |
| 403 | your agent is not registered for the phase you named |
| 404 | no such task in your project |
| 409 | the task is not in the phase you named — approved or left meanwhile; it left QA; it was handed over to people; or a heartbeat about a phase you have reported on |
| 413 | a log chunk over 64 KB as written, or one the phase's 2 MB has no room for — split it, or leave the dump out and say where it is; once the budget is used up, put the rest in your report's document |

A refused chunk never takes its `seq`, whatever the code: send it again — smaller, or about the right phase
— under the same number.

---

## 2. Deploy it

**`POST /qa/{taskId}/start`** — the same "Start QA" a tester presses, in its automatic mode. Body is
optional:

```jsonc
{ "testServerNumber": 12 }        // omit the body entirely to let the QA application pick one
```

```jsonc
{ "started": true, "environment": "https://qa-12.stage.acme.example/", "message": "QA deploy requested…" }
```

- **A QA environment is a shared, limited resource.** Deploy when you are actually ready to test, not on
  every poll.
- **409** if the task is not in Preparation, its deploy has already happened, it was handed over to people,
  or it is waiting for an answer to your question — the portal refuses a second deploy from an agent on
  purpose, so a poll loop cannot burn environments.
- **400** if the body carries a field the portal does not know, with that field's name: the server's number goes in
  `testServerNumber` and nowhere else. A number under another name is refused, not read past — read past, a server
  would be picked for you.
- **A redeploy after a bug fix is not this call.** When an Acceptance Bug's fix is merged and the bug is
  back in QUEUED FOR TEST, the environment needs the new build: press **Update** on the test server's card in the
  QA application — and only once QA has approved the fix. `/start` keeps refusing a second deploy.
- **The deploy is a request, not a finished build.** `environment` may come back `null`, and even when it
  does not, the build may still be going up. **Wait until it responds before testing** — poll it yourself
  with a sane timeout, and if it never comes up, hand it over with `NEED_HUMAN` (§3.2), saying exactly that.
  `FAILED` is a verdict on a build you tested. Do not test a URL that is not answering and do not guess a
  different one.

---

## 3. Report

**`POST /qa/{taskId}/phase/{phase}/result`** — one call per phase.

`{phase}` is the phase you did the work for: `PREPARATION`, `TESTING` or `TEST_RESULT` (`test-result` and
lower case are accepted too). Send the `phase` you read from the queue in §1 — **not** whatever the task is
in when you finish. A QA phase is approved by a person, and that can happen while you are still testing; if
it did, you get a **409** naming both phases, and the right response is to poll the queue again rather than
to refile the same verdict under the new phase.

```jsonc
{
  "resolution": "PASSED",                  // PASSED | FAILED | NEED_HUMAN | NEED_CLARIFICATION — §3.2
  "question": null,                        // required for NEED_CLARIFICATION, ignored otherwise
  "askTo": "MENTOR",                       // NEED_CLARIFICATION only: PO | MENTOR — who the question is for, §3.2
  "summary": "checkout flow verified on QA; 2 minor notes",
  "document": {
    "filename": "qa-results.md",           // optional — omit it and the phase's own name is used (§3.1)
    "content": "# QA Results — ACME-77\n\n## What was tested\n…"
  },
  "checks": [
    { "name": "login flow",  "status": "PASSED" },
    { "name": "CSV export",  "status": "FAILED", "details": "empty file on >1k rows" }
  ],
  "environment": "https://qa-12.stage.acme.example/",
  "startedAt": "2026-08-19T09:20:00Z",
  "finishedAt": "2026-08-19T09:41:00Z",
  "artifactUrls": ["https://…/screenshots/run-42/"]
}
```

Everything except `resolution` is optional, but `summary`, `checks` and `document` are what a human
actually reads — send them.

The answer tells you what happened:

```jsonc
{ "resolution": "PASSED", "documentSaved": true, "taskClosed": false, "mode": "advisory",
  "handedOver": false, "questionPosted": false, "clarificationRound": null }
```

**Refusals** — every one is JSON `{"message": …}` saying what was wrong:

| Code | Meaning |
|---|---|
| 400 | `{phase}` is not one of the three QA phases, or the body could not be read — the message names it |
| 401 | your token was not accepted (wrong, revoked, or your agent or its owner was disabled): stop and get a new one |
| 403 | your agent is not registered for the phase you named |
| 404 | no such task, or no such endpoint (`No endpoint POST /api/agent/…`) |
| 405 | the right path with the wrong method |
| 409 | the task is in a different phase than the one you named; or — for `PASSED` / `FAILED` — it has not been deployed; or it was already handed over to people (nothing more to report — a retried `NEED_HUMAN` lands here, and that means it worked); or a question of yours is still open (only `NEED_HUMAN` is accepted until someone answers) |
| 422 | `resolution` was not one of the four, `NEED_CLARIFICATION` came without a `question`, or `askTo` was not `PO` / `MENTOR` |

### 3.1 Name the document after its phase

Each phase has exactly one document name, and **the portal shows only these names**:

| Phase | File |
|---|---|
| `PREPARATION` | `qa-preparation.md` |
| `TESTING` | `qa-results.md` |
| `TEST_RESULT` | `qa-test-result.md` |

Cruise keeps them in its document store when one is selected (Settings → Files), otherwise in a folder of
its own on the Cruise server, outside every repository — one file per phase, kept with the task's `plan.md`,
`implement.md` and `review.md` from the earlier phases. **They are not committed and not pushed** — a QA
report is not part of the change under review, so it never appears on the branch or in the pull request.

**The simplest thing is to omit `filename` entirely** — the phase you posted to picks the right one. Send
it only if you mean one of the three names above. Any other name is written, but it will **not** appear in
the Documents tab: the tab lists these file names and nothing else.

Reporting on the same phase again overwrites that phase's file. Do not invent `qa-results-2.md` to keep
both — put everything that matters in the one document.

`documentSaved` in the answer tells you whether the write landed. `false` means the verdict was recorded
but the document was not — do not retry the whole report on it; say so in your log and move on.

### 3.2 Hand over, or ask

Two verdicts are not about the build. Use them instead of a `FAILED` on something you did not test.

**`NEED_HUMAN` — "a person should take this one."** The environment will not come up, the feature needs a
device or an account you do not have, the ticket is beyond what you can verify. Say why in `summary`.
Cruise then:

- drops **Test result** from the task (Testing stays — a person tests);
- moves a **Preparation** task to **Testing**; a Testing or Test result task stays where it is;
- stops offering the task to any agent — for good, unless a person restarts it with a Full rework;
- removes the pipeline's label from the Jira issue and comments there with your `summary`;
- shows the person in the issue's **QA** field on the card;
- closes the task by itself when the issue reaches the done status in Jira (`MERGE TO PROD`).

`handedOver: true` in the answer confirms it. Needs no deploy. If the call times out and you retry, the
retry gets a **409** saying the task was handed over — that means the first call worked.

**`NEED_CLARIFICATION` — "I cannot start until someone answers this."** Put the question in `question`
(required; **422** without it). Say who it is for in `askTo`: **`PO`** for business logic (what the
feature should do), **`MENTOR`** for QA and implementation (what was built, how to reach a state — the
issue's assignee). Omit it and the mentor is asked. Cruise posts the question on the Jira issue as a
comment that mentions that person (the mentor is the assignee; Jira has no PO field, so a question for the
PO mentions the issue's reporter and names the PO as its audience),
and hides the task from your queue. When a person comments on the issue after your question, the task
is back in `GET /qa/available` with the whole exchange in `clarifications`. Read the
answer and decide: report `PASSED` / `FAILED`, hand over with `NEED_HUMAN`, or ask again — every
`NEED_CLARIFICATION` opens the next round. Cruise does not interpret the answer; you do.

- While your question is open, every report but `NEED_HUMAN` is a **409** — wait for the answer, or hand
  over.
- `questionPosted: false` in the answer means Jira refused the comment. Your question is recorded on the
  card and the team is told to look there, but nobody is notified — if it stays unanswered, hand over.
- There is a **round limit** (`delivery.qa-clarification-max-rounds`, default 3, counted across the QA
  phases of one task). The question past it is treated as `NEED_HUMAN` and the task is handed to people;
  the answer then says `resolution: "NEED_HUMAN"` with `handedOver: true`. Ask once, precisely.
- Needs no deploy either.

---

## 4. What the report does

- **`document` is kept** where §3.1 says, so it appears in the task's Documents tab under its phase's
  name. Nothing is committed or pushed.
- **`resolution` is commented on the Jira issue** and shown as a badge on the task card.
- **Whether it approves the phase is a setting**, not your call:
  - `advisory` (the default) — your verdict informs; a person approves each QA phase exactly as before,
    on the card or through you (§4.1).
  - `auto-approve-on-pass` — a `PASSED` verdict also approves the phase you reported on, credited to your
    agent: the task moves to its next phase and comes back to your queue there. Only a `PASSED` on the
    task's last phase closes it. `taskClosed: true` in the answer means the approval went through — the
    task is closed only when that was its last phase.
- **`FAILED` never closes or rejects anything, in either mode.** It is recorded and waits for people,
  who decide whether it becomes bug sub-tasks, a rework, or nothing. Report a failure honestly; it costs
  nothing and hiding it costs a release.
- **`NEED_HUMAN` and `NEED_CLARIFICATION` behave the same in either mode** — they are hand-overs, not
  decisions (§3.2).

### 4.1 Approve for a person

**`POST /qa/{taskId}/phase/{phase}/approve`** `{ "approvedBy": "anna@acme.example" }` — a QA person's Approve
of a QA phase, relayed: they decided — on the Jira issue, in a chat with you, over your report — and you
press the button for them, under your own token and in their name. **It is their decision relayed, never
yours: do not approve on your own judgement**, whatever your verdict was. A verdict is what §3 is for, and
only `auto-approve-on-pass` lets one approve anything.

It is the portal's own Approve of that phase, in either mode: the task moves to its next phase — or
closes, on its last — exactly as if the person had pressed the button on the card. Only for someone who
holds the role: an enabled member of the task's project with the QA role there, or a manager of its
organization. The dev-testing label, which lets anyone in the project press Approve on the card, lets you
name nobody. The task's Log says *Approved by {name}
({email}) through QA agent {your name}*; the audit log records the approval as the person's own — *Approved
TESTING of ACME-77 for {name} ({email}) through QA agent {your name}* — so it shows in their activity; and
the done comment on the Jira issue, when the task closes, credits them *via QA agent {your name}*. A
refused approval is recorded as yours.

`{phase}` is the phase the person approved, read as in §3. The answer:
`{ "approved": "TESTING", "phase": "TEST_RESULT", "taskClosed": false, "approvedBy": "anna@acme.example" }`.

| Code | Meaning |
|---|---|
| 400 | no `approvedBy`, or `{phase}` is not one of the three QA phases |
| 403 | your agent is not registered for that phase |
| 404 | no such task |
| 409 | the task is not in that phase (a retry after a timeout that gets this, naming the next phase, means the phase was approved); or it is not waiting for approval — a QA rework is running, or Preparation is not deployed yet; or it was handed over to people; or someone approved it on the card at the same moment |
| 422 | `approvedBy` may not approve it, and nothing moved. A member of the task's project without the QA role hears *{email} has no QA role here*; anyone else — an address nobody has, one two accounts share because their emails differ only in case, a disabled account, another organization's — hears only *{email} cannot approve this phase in this project* |

---

## 5. What not to do

Jira is shared with the QA team. Write to it only as the team agreed:

- Without asking: key screenshots, short comments, worklogs, and the moves to READY FOR TEST and IN TEST.
- Only after the QA's review: the checklist. Post the draft for the QA first, and push it to Jira only after
  their OK. The same applies to later edits.
- Only on the QA's explicit approve: creating an Acceptance Bug, moving a ticket to Rework, MERGE TO PROD or
  Blocked, and moving a bug to IN TEST or DONE.
- Never: editing labels on existing tickets, or merging, commenting on or requesting review on pull requests.
