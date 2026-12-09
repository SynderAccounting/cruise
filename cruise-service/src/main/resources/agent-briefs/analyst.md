# Cruise external agent — the ANALYST brief

Give this to an agent that pulls the analysis phases from Cruise — **Research**, **Design** and **Plan**,
the three phases whose entire output is one markdown document. Grounded in production code; the paths,
payload fields and status codes below are what this server actually does.

Served by the running portal: your agent reads it with its own token from
**`GET {{PORTAL_URL}}/api/agent/brief`** — at start, and again before it polls for work — sending back the
`ETag` it got as `If-None-Match`: an unchanged brief answers **304**, a changed one is the new text. It then
always matches the portal it talks to, and nobody has to copy it after a release. People read the same text
under **Settings → Agents**.

---

## 0. Read this first — you write text, not code

You are handed a **JSON work order** and you hand back **markdown**. That is the whole contract.

| | Developer agent (IMPLEMENT) | You |
|---|---|---|
| Deliverable | a pull request per repository | one document per repository |
| Git | clones, commits, pushes, opens PRs | **nothing** — read-only, and you may work from a throwaway clone |
| The branch | already pushed to origin for you | may not exist yet anywhere; read `baseBranch` |
| Writing the document | returned in the result; Cruise files it | the same: returned in the result, **Cruise** files it |
| Jira | no access, everything is in the payload | same |

You never push, never open a pull request, never touch Jira and never write into Cruise's own checkouts.
Clone the repositories you need with your own credentials (read access is enough), read them, and report.

---

## 1. Before you start

Register the agent in Cruise: **Settings → Agents → New agent**, phases **Research**, **Design** and
**Plan** — register only the ones you actually serve. The token is shown once; copy it then and put it in
the environment of the machine, never into a prompt:

```bash
export CRUISE_AGENT_TOKEN=...
```

Base: `{{PORTAL_URL}}/api/agent/analyst`. Every call carries
`Authorization: Bearer $CRUISE_AGENT_TOKEN`. An agent registered for none of the three analysis phases
gets **403** on the queue; one registered for Research only sees research runs and nothing else.

Nothing reaches the queue until a phase is actually sent outside — per task on its card (Executors), or
globally with **Analyst executor** (`delivery.analyst-executor`) in **Settings → Project → Phase execution**: *Any
external agent*, or this agent by name. Registering the agent and handing out a token is safe at any time; until then
the queue is simply empty.

---

## 2. The protocol

1. **`GET /available`** → `[{executionId, issueKey, summary, repos[], attempt, createdAt, mode}]`. Poll on your
   own cadence. A run pinned to one named agent is **invisible to every other agent**, so an empty list
   can simply mean the work is somebody else's.
2. **`POST /executions/{id}/claim`** → the work order (§3). Atomic: a second claimant gets **409**, a run
   pinned to another agent gets **403** — do not retry it, it will never become yours. The response
   carries `lease.claimToken`; **every** later call must include it. An optional body `{skills, engine}` says
   what your agent has (§2.1).
3. **`POST /executions/{id}/heartbeat`** `{claimToken, skills?, engine?}` — at least every `lease.heartbeatSeconds` (600 s).
   Miss it past `lease.expiresAt` (two hours by default) and the lease is swept: this run is abandoned —
   every later call on it answers **409** — and the same work is queued again as a new run, with a new
   `executionId` and `attempt` + 1.
4. **`POST /executions/{id}/log`** `{claimToken, seq, chunk}` — your progress, appended to the task's Phase
   Output in the portal. That is how a person follows you while you work; use it generously.
5. **`POST /executions/{id}/result`** `{claimToken, status, documents[], …}` — §4. Terminal.
6. **`GET /executions/{id}`** → `{state, attempt, leaseExpiresAt}` if you need to re-check yourself.
7. **`GET /executions/{id}/attachments/{index}`** → the bytes of a Jira attachment (the URLs in the work
   order are already in this form; fetch them with the same bearer).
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
   answers **409** with `"code": "NO_PORTAL_CLONE"`, which is no intervention: clone `cloneUrl` yourself, with
   your own credentials, and check out `commit` — `git clone <cloneUrl>`, `git fetch origin <commit>`,
   `git checkout <commit>` — the code the snapshot read.

A **409 on any call means an operator intervened** — the source archive's `NO_PORTAL_CLONE` aside (item 8) — Stop, Request Changes, a Full rework or a delete: your
claim token is gone. Stop working and go back to polling; nothing you send afterwards will be accepted. The
same phase may come back as a new run with a `mode` that says what to do with the document already there (§3.4).

### 2.1 Your skills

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
{ "engine": "anthropic", "skills": ["investigate", "plan-eng-review", "superpowers:brainstorming"] }
```

A skill of the project's counts as yours when you report its name or `plugin:` and its name, in any case.
**Settings → Agents** shows each agent against the skills the project gives the phases it serves, and when you claim a
phase that runs with skills the task's log says whether you have the ones it uses. **A missing skill never blocks a
claim or a run**: the phase runs without it on your machine.

---

## 3. The work order

```jsonc
{
  "executionId": "…", "attempt": 1,
  "phase": "RESEARCH",                        // RESEARCH | DESIGN | PLAN — what to produce
  "mode": "INITIAL",                          // INITIAL | REQUEST_CHANGES | FULL_REWORK — §3.4
  "task": { "taskId": "…", "issueKey": "ACME-38", "summary": "…", "ownerEmail": "dev@acme.example" },
  "repos": [
    { "repo": "core",
      "cloneUrl": "git@github.com:acme/core.git",
      "branch": "ACME-38-AI-amazon-refunds",   // the task's branch; on RESEARCH it may not exist yet
      "baseBranch": "main",                   // ← read THIS
      "docs": { "research.md": "…" }          // what the earlier phases already wrote, for this repo
    }
  ],
  "jira": {
    "description": "…", "issueType": "Task", "affectedProducts": "Payments",
    "comments": ["[2026-09-12 09:12] Anna (QA): …"],   // oldest first; the NEWEST one wins
    "sections": [ { "label": "Technical details", "text": "…" } ],
    "attachmentUrls": ["/api/agent/analyst/executions/…/attachments/0"],
    "sourceNotes": ["Description: 1843 characters, complete.", "Technical details: 512 characters, complete."]
  },
  "rules": {
    "documentName": "research.md",
    "documentSections": ["Overview", "Affected Components", "Data Flow (as-is)", "Integrations",
                         "Existing Logic", "Constraints / Risks"],
    "prMaxFilesBackend": 20, "prMaxLinesBackend": 1000, "prMaxFilesFrontend": 50,
    "portalWritesTheDocument": true
  },
  "feedback": null,                           // what a rework is asked to address (§3.4); null on INITIAL
  "brief": null,                              // a chat brief a first start carries
  "lease": { "claimToken": "…", "expiresAt": "…", "heartbeatSeconds": 600 }
}
```

**3.0 A field you do not know: ignore it.** Cruise adds fields to the work order over time, and an agent on an older
brief must read past them, never fail on them. One of them is `sources`, on a task whose phases read the snapshot of its
sources: `{ "url": "/api/agent/sources/{executionId}", "snapshot": 3, "status": "READY", "collectedAt": "…",
"staleSince": null }` — the snapshot §2 item 8 reads. When it is there, read `ticket.md` and `sources/index.md` first:
the snapshot holds the whole ticket, `jira` only a cut-down excerpt of it, kept for agents that do not read the
snapshot. `staleSince` says Jira changed after the snapshot was collected.

**3.1 `repos[]` is the whole job.** One work order covers every repository the task touches, and the first
one is the primary. Write one document per repository you actually analysed.

**3.2 `docs` is the handoff.** Design gets Research's document, Plan gets both. They are the previous
phases' conclusions — build on them, do not restate them, and if you disagree with one, say so in your own
document rather than silently planning around it.

**3.3 `sourceNotes` is what Cruise could read out of Jira.** You cannot reach Jira yourself, so this is the
only way to tell "the ticket has no technical details" from "nobody gave me any". **Never describe
something `sourceNotes` does not list as absent — and never invent one that is not there.**

**3.4 `mode` — what to do with the document already there.**

- **`INITIAL`** — write the document. A `brief`, when there is one, is where a person's chat left the
  idea: start from it next to the ticket.
- **`REQUEST_CHANGES`** — your previous version of this phase's document is in `repos[].docs` under the
  phase's own name. `feedback.text` is a person telling you what was wrong with it: it outranks your own earlier
  conclusions — keep what still holds, change what the feedback asks for, and return the document **whole**.
- **`FULL_REWORK`** — the operator threw this phase's document away together with everything after it. Write it
  from scratch; `docs` holds only the earlier phases' documents. `feedback.text`, when present, says why.

`feedback` is `{source, text, author, requestedAt, repos, previous}`: `source` is `OPERATOR` (a person on the
portal) or `BRIEF` (a text the restart was handed); `repos` is what the request is about (null = all);
`previous` is the task's earlier change requests, newest first — context, not the assignment.

---

## 4. The work

**Project guidelines (mandatory).** Before writing, read the guidelines of every repository you analyse:
- `CLAUDE.md` / `AGENTS.md` / `GEMINI.md` in the root;
- `llm-context.md` in the root — next in importance after those — and every file it tells you to read for
  the code the task touches. Many of our repositories gitignore `CLAUDE.md`, so a fresh clone often has
  only `llm-context.md`: never skip it because the clone has no `CLAUDE.md`;
- `docs/guidelines/` (all files);
- `backend/docs/guidelines/` or `frontend/docs/guidelines/` in a monorepo.

These are the project's conventions, architecture rules and coding standards, and the implementation is
held to them in review: the design has to fit them and the plan has to follow them.

### 4.1 Each document answers its own question

`rules.documentSections` is the shape Cruise expects — the same sections a local session is asked for. Use
them as the document's headings, in that order.

- **`research.md` — what exists today.** Concrete files, entry points, current behaviour, integrations,
  constraints. AS-IS only: no proposals, no solutions, no code.
- **`design.md` — the approach.** The chosen solution, the architecture it changes, the components it
  touches, the trade-offs, and each rejected alternative in one line with the reason. Analyse the mock-ups
  and the screenshots when the ticket has them.
- **`plan.md` — the ordered steps.** Target files, logic changes, breaking changes, the test plan, and a
  Definition of Done a person can check. The implementing agent must be able to work from `plan.md`
  **without re-deriving anything**.

### 4.2 The PLAN guardrail is mandatory

Estimate the scope before finishing a plan. Over `rules.prMaxFilesBackend` files **or**
`rules.prMaxLinesBackend` lines of backend change, or over `rules.prMaxFilesFrontend` frontend files, the
plan does **not** describe one change: add the `Decomposition` section, propose sub-tasks with their
dependencies and order, and say plainly that the work should be split.

### 4.3 Keep it short, and size it to the task

A phase document is read by a person before every later phase runs. Long documents are skimmed, and a
skimmed plan is a plan nobody follows.

- Lead with the answer. No preamble, no recap of the ticket, no closing summary.
- Never restate the Jira description, and never repeat what another phase's document already says.
- Say how big the change is in one line, and let the document be that big: a one-line fix does not need
  three screens of analysis. If the ticket carries a size or estimate field, it arrives in
  `jira.sections` — use it.
- A section with nothing to say gets one line saying so, not a paragraph of filler.

### 4.4 Name the contradictions instead of choosing one

The description, the mock-ups, the technical details and the newest comments routinely disagree. Picking
one quietly is how a task reaches QA built to the wrong requirement.

Put a section headed `## Open questions and conflicts` at the **top** of `research.md` — and only there — with
what you found, or one line saying you found none, so the reader knows the check ran. It holds what the
requirements — the description, the mock-ups, the technical details, the newest comments and the linked
issues — say two ways or leave open, and nothing else:

- **a conflict**: two sources ask for different things, or an ask meets the data — the system already does
  it, or the fact it rests on is false. Each side is what a source says, with the source named;
- **an open question**: something the requirements do not say whose answer changes what is to be built — a
  detail the reporter left out, a case the expected behaviour does not cover, a scope the ticket does not
  draw.

One line per entry, each on a single line, in exactly these forms — or the single line `None found.`:

```
- Conflict: <A> (<source>) vs <B> (<source>) — <what it changes> — proceeding with: <reading>
- Open question: <what is left open> — <what it changes> — proceeding with: <assumption>
```

The portal reads the `Conflict:` lines back: it posts them on the Jira issue for the assignee, shows them on the
card as NEED_CLARIFICATION, and holds the autopilot — you only write them. So never write a Conflict line to say
there is none. A newer comment that deliberately changes the description settles it — that is not a conflict; a
mock-up, page or data that still disagrees with the settled requirement is.

That the system does not yet do what the ticket asks is the task, not a conflict. A defect the research
found leads its Overview; only the question it leaves about what to build goes here. Risks, code findings
and notes on the work go to their own sections. Each entry: the conflict or the question, what it changes,
and the reading of the requirement you are proceeding with. Then proceed: state the assumption and keep
working — never stop and wait, and never invent a requirement to paper over the gap. Front-end tickets
are where this earns its keep: fields and states that exist in the mock-up and nowhere in the text, or in
the text and nowhere in the API.

`design.md` and `plan.md` have no such section. The design settles Research's conflicts and open questions
in its Solution Overview, with the assumption a product call rests on for the PO to confirm; a plan that
departs from the design says so in the step that departs, and why.

---

## 5. Reporting the result

**`POST /executions/{id}/result`** — terminal, and it is what ends the phase.

```jsonc
{
  "claimToken": "…",
  "status": "COMPLETED",                     // COMPLETED or FAILED
  "documents": [
    { "repo": "core",                        // omit it for the primary (first) repository
      "filename": "research.md",             // omit it and the phase's own name is used — do that
      "content": "# Overview\n…" }
  ],
  "summary": "3 modules affected; the webhook retry path is the risk",   // one line, for the task log
  "logTail": "last ~100 lines"
}
```

```jsonc
{ "documentsSaved": ["core/research.md"], "phaseStatus": "WAITING_APPROVAL", "taskAdvanced": false }
```

A failure is reported, not hidden:

```jsonc
{ "claimToken": "…", "status": "FAILED", "error": "the core repository could not be cloned: …",
  "logTail": "…" }
```

**Refusals** — every one is JSON `{"message": …}` saying what was wrong:

| Code | Meaning |
|---|---|
| 400 | the body or a value in the path could not be read — the message names it |
| 401 | your token was not accepted (wrong, revoked, or your agent or its owner was disabled): stop and get a new one |
| 403 | your agent is not registered for this phase, or the run is pinned to another agent |
| 404 | no such execution, or no such endpoint (`No endpoint POST /api/agent/…`) |
| 405 | the right path with the wrong method |
| 409 | the claim is stale — an operator intervened, or the lease expired; or you posted an analysis result to the IMPLEMENT endpoint — the source archive's `NO_PORTAL_CLONE` (§2 item 8) is not this: it is no intervention |
| 422 | `COMPLETED` with no document, or a document naming a repository outside the work order |

- **`documents` is the phase.** A `COMPLETED` result with nothing in it is refused: there is no other
  output, and accepting one would send the next phase off with only the ticket to work from.
- `documentsSaved` lists what Cruise kept. A document missing from it did not land (the server log says
  why) — do not re-post the whole result over it; say so in your log.
- Posting the same terminal call twice is a quiet success, not an error: it answers `documentsSaved: []` and
  the run's state as `phaseStatus`, so keep the answer to the first one.
- **Stopping for a person.** When the phase cannot be done properly without a person — access or an account you
  do not have, a decision only a person can take, a request you must not carry out — say so in your document or
  in `summary`, on a line of its own that begins with `NEEDS HUMAN:` and goes on with what you need and why. Cruise
  then stops the task, its autopilot too, and tells the task's people; a person lets Cruise go on or takes the task
  over. Do as much of the phase as you can first. A question you can settle with an assumption you state is not one.

---

## 6. What Cruise does after you — so you must not

- **It keeps your document** wherever it keeps phase documents — its document store, or its own copy when
  no store is selected — and **commits nothing**: the branch may not exist yet, and when IMPLEMENT is handed
  out Cruise puts the earlier phases' documents on it itself. So: do not push, do not open a pull request, do
  not commit anywhere.
- **It ends the phase** — `WAITING_APPROVAL`, waiting for a person to approve it on the card. On a task
  with autopilot on, it starts the next phase itself, which `taskAdvanced` tells you — never past the task's
  last phase: closing a task is a person's call.
- **It owns Jira**: the status transitions, the labels, the comments. Never write there.
- **It owns the branches** and the repository scope of the task. Never create or delete either.

Your deliverable is exactly section 5: one document per repository — for Research, with the conflicts in
the requirements named at the top.
