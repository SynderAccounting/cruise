# Cruise CLI

Command-line client for the Cruise portal. It talks to the same REST API the web UI uses, under your own
user session, so everything you do here is audited as you.

## Install

The package is not on npm. Each release is a tarball attached to a GitHub Release of the repository the CLI is built in,
tagged `cli-vX.Y.Z`. You need Node 22 or newer: `node -v`. The How to use guide of your portal may show its own steps.

1. Download the newest CLI release's tarball — from the repository's Releases page, or with the GitHub CLI signed in to
   an account that can read the repository:

   ```bash
   REPO=<owner>/<repository>   # where the CLI is released
   rm -rf /tmp/cruise-cli      # an older tarball left here would be installed alongside the new one
   TAG=$(gh release list --repo "$REPO" --limit 50 --json tagName \
         --jq '[.[].tagName | select(startswith("cli-v"))][0]')
   echo "$TAG"
   gh release download "$TAG" --repo "$REPO" --pattern 'cruise-cli-*.tgz' --dir /tmp/cruise-cli
   ```

2. Install it globally:

   ```bash
   npm install -g /tmp/cruise-cli/cruise-cli-*.tgz
   cruise --version
   ```

3. Sign in. The browser opens on the portal, you sign in as you do there, the tab ends with "Signed in as …", and the
   terminal prints `Logged in to <portal address> as <you> (<roles>)`:

   ```bash
   cruise --url <portal address> login
   ```

   The CLI knows no portal of its own: name it at the first sign-in, and later commands go to the one you signed in to
   last.

4. Use it:

   ```bash
   cruise whoami
   cruise tasks
   cruise status ACME-2291
   ```

5. Upgrade: repeat steps 1 and 2 with the newer release. Uninstall: `npm uninstall -g @cruise/cli` and,
   to forget the tokens, `rm -rf ~/.config/cruise`.

If something does not work:

| Symptom | What to do |
|---|---|
| `command not found: cruise` | The npm global bin directory is not on your PATH. `npm prefix -g` prints the prefix; add `<prefix>/bin` to PATH |
| `No portal address. Sign in with …` | Nothing names the portal yet: `cruise --url <portal address> login` once, or set `CRUISE_URL` |
| The browser did not open | Copy the printed `<portal address>/cli/login?...` URL into a browser on the same machine |
| The browser shows "State mismatch" | A stale tab from an earlier attempt. Run `cruise login` again and use the newly printed URL |
| `Timed out waiting for the browser sign-in.` | The sign-in took more than ten minutes. Run `cruise login` again, or `cruise login --timeout 1200` |
| `Not logged in to <portal address>. Run cruise login.` | Sessions last a week. Run `cruise login` |
| `Sign-in failed: Only @example.com accounts are allowed.` | The portal names the email domains it lets in; sign in with an account in one of them |
| `429 token refresh failed: Too many requests. Try again in N seconds.` | Your account made more than ten sign-in calls in a minute. Wait the seconds it names and run the command again |
| `gh release download` fails with 404 or 403 | `gh auth login` with an account that can read the repository |

## Install from a checkout (developers)

```bash
cd cruise-cli
npm ci && npm run build
npm link            # puts `cruise` on your PATH; or: npm pack && npm install -g ./cruise-cli-*.tgz
cruise --version
```

## Sign in

```bash
cruise login                      # opens the browser; Google sign-in through the portal
cruise whoami
cruise logout
```

`login` listens on a random loopback port, opens `<portal>/cli/login`, and receives the one-time sign-in code
after Google. Tokens are stored in `~/.config/cruise/credentials.json` (mode 0600), one entry per server.
The access token lives an hour and is refreshed on its own; the refresh token lives a week, after which you
sign in again. `logout` only forgets the local tokens.

## Commands

| Command | Description |
|---|---|
| `cruise tasks` | Your tasks. `--all` for everyone's; `--phase`, `--status`, `--group`, `--q`, `--size`, `--page`, `--sort`, `--dir` |
| `cruise status <KEY>` | One task: phase, status, pipeline, repositories with PR info, problems; in the QA phases the QA environment (the test server and its branches, or the free servers), and the place in the queue of a queued task |
| `cruise new <title>` | Make a task in Cruise with no Jira issue behind it, like the New task form: `-d` gives its text, `-r <name>` a repository, once for each (`-r core -r web`; a project with one repository gives it that one; with several and none named, the task waits for them), `-t` its type (Task, Story or Bug), `--dev-tested` drops its QA phases, `--start` starts its first phase at once |
| `cruise run <KEY>` | Start the task's current phase and watch it. Imports the task from Jira when the portal has none; `--repo` for a task without repositories, `--retry` to continue a failed or hung run, `--queue` to put a phase that has not run in the portal's queue instead (it starts when a session slot is free; only a start takes it off the queue), `--no-watch` to return at once |
| `cruise watch <KEY>` | Follow phases, pull requests and the session log until the task needs you; `--no-log` for events only, `--lines <n>` for how much of the existing log to show |
| `cruise approve <KEY>` | Approve the current phase like the card's buttons; `--run-next` starts the next phase (RESEARCH, DESIGN, PLAN and IMPLEMENT only); `--watch` follows what comes next and, like `--run-next`, starts it there, but in REVIEW and the QA phases there is nothing to start, so it only approves and reports where the task landed; `--anyway` approves a failed IMPLEMENT whose work is in place |
| `cruise stop <KEY>` | Stop the session running on a task, like the card's Stop; the phase is left FAILED, to continue with `cruise run --retry` or start over with `cruise run` |
| `cruise changes <KEY>` | Request changes like the card's Changes by review: `-m "<text>"` or `-F <file>` (`-F -` reads stdin) says what must change, `--repo` narrows it to some repositories; the phase runs again on the same branch and pull request, and is watched (`--no-watch` returns at once). On the QA phases it is Apply to PR, in any status (a QA session that is running is stopped first): the comment is optional, and without it the latest Jira comments are used |
| `cruise rework <KEY>` | Start the task over like the card's Full rework: closes the pull requests and deletes the branches in scope, keeps the documents of the phases before `--from` — the current phase or an earlier one; default IMPLEMENT, or the current phase before the task reaches it — replaces the task's log, and starts that phase again. Asks you to type the task key first; `--yes` skips that, and is required without a terminal. `-m`/`-F` give guidance, `--repo` narrows the scope |
| `cruise start-qa <KEY>` | Start QA like the card's Start QA: in PREPARATION before QA has started, for the QA and admin roles or on an issue with the dev-testing label. By default it records that you deploy by hand and moves the Jira issue; `--auto` has the QA app deploy the task on a free test server, `--server <n>` on that one |
| `cruise merge <KEY>` | Merge the base branch into a task branch whose pull request has conflicts, like the card's Merge conflicts: the base wins every conflict. `--repo` picks the repository when more than one has conflicts; asks first (`--yes` skips it); watches the session (`--no-watch` returns at once) and ends with what PR Info shows |
| `cruise bugs <KEY>` | The task's acceptance bugs and their fixes, like the card's Bugs tab |
| `cruise bugfix <action> <KEY> <BUG>` | The Bugs tab's buttons on a fix: `retry` a failed one, `rework` a merged one on a new branch (`-m` for guidance), `changes -m "<text>"` on a monitored or merged one, `full-rework` (closes its pull requests and deletes their branches, after you type the bug key; `--yes` skips that). Fixes run one at a time across the portal, so these commands do not watch |
| `cruise log <KEY>` | The session log, whole. `--list` numbers the logs the portal archived when the task's log was replaced, `--archived <n>` prints one, `--phase <P>` prints a phase's latest log, `--bug <BUG>` a fix's log |
| `cruise settings <KEY>` | What the task runs on, like the task's Settings tab: the settings version and why it was taken, the engine and model of each phase, the prompt templates, the differences from the project's settings now, and the history of versions (the last 5; `--history` lists all). Read-only; times are UTC; `--json` prints the portal's answer |
| `cruise orgs` | The organizations you belong to, one line each: slug, name, `Manager` when you manage it, the status when it is not ACTIVE, and the number of projects you can open in it; the one the commands work in is marked `*`. `--json` prints the list |
| `cruise whoami` | Signed-in user, roles, the organization and project the commands work in, server URL and version; exits 1 when `--org`, `--project` or their environment variables name an organization or project that is not yours |
| `cruise login` / `cruise logout` | Sign in through the browser / forget the stored tokens |

Global flags: `--url <portal>` (default: `CRUISE_URL`, then the last login; with neither, a command says so and stops),
`--org <slug|id>` (the organization to work in; default: `CRUISE_ORG`, else the project's organization),
`--project <key>` (the project to work in, by its key or id, or as `<org>/<key>`: the part before the last `/` is the
organization, and `--org` must not name another; default: `CRUISE_PROJECT`, else the project you opened last
in the portal), `--json` (raw API response on stdout), `--verbose` (HTTP trace on stderr). `status` links the task's card
under its project's address (`/o/<org>/p/<key>/delivery/<KEY>`; `/p/<key>/delivery/<KEY>` when the organization is unknown). When a project key exists in more than one of your
organizations the portal refuses the call; name the organization.

Examples:

```bash
cruise tasks --status waiting_approval
cruise tasks --all --q refund --size 20
cruise status ACME-2291
cruise status ACME-2291 --json | jq '.repoTargets[].prUrl'
cruise settings ACME-2291 --history      # what the task runs on, and every version of it
cruise --project qa-automation tasks --all      # another project than the one you opened last
cruise --project acme/qa-automation tasks --all # the same, in the organization acme
cruise orgs                                     # your organizations
cruise --url http://localhost:5173 login       # local stand: Vite proxies /api to the backend
```

## Task settings

`cruise settings <KEY>` prints what a task runs on, as the task's Settings tab shows it. A task keeps the engine and model
of each phase and its prompt templates at the version it took when it started; a later change to the project's settings
does not reach it. Times are UTC.

```text
$ cruise settings BE-2417
BE-2417 · settings v3 · Changed for this task · Nov 20 14:31 · olga.m

AI engine and model per phase
  Research   Claude · opus     ran   (set for this task)
  Review     Claude · opus     next  (set for this task)
  Implement  Agent Forge       ran
  Bug fix    Claude · default  next

Prompt templates
  Research prompt       Project v5
  Implement prompt      Project v5  · project now: Project v6
  Project rules prompt  Built-in

Differences from the project
  Review: Claude · opus → project now Codex · gpt-5  (set for this task)
  Implement prompt: Project v5 → project now Project v6

History
  v3  Changed for this task: AI engine and model  ·  Nov 20 14:31  ·  olga.m  ·  2 sessions  (current)
  v2  Taken mid-task  ·  Nov 19 09:02  ·  olga.m  ·  0 sessions
  v1  Taken when Research started  ·  Nov 18 16:40  ·  olga.m  ·  1 session
```

A task that has not started shows `Takes the project's settings when it starts`. `--history` lists every version, not the
last 5; `--json` prints the portal's answer unchanged.

## Driving a task

```bash
cruise new "Export invoices as CSV" -r core --start # make a task in Cruise and start its first phase
cruise run ACME-2291 --repo core                    # import from Jira if needed, start the phase, watch it
cruise approve ACME-2291 --run-next --watch         # approve, start the next phase, keep watching
cruise watch ACME-2291 --no-log                     # phase and pull request events only
cruise changes ACME-2291 -m "Handle the empty list" # run the phase again with your feedback
cruise rework ACME-2291 --from PLAN                 # start over from PLAN, after typing the key
cruise stop ACME-2291                               # stop the session that runs now
cruise run ACME-2291 --queue                        # start it when a session slot is free
cruise start-qa ACME-2291 --auto                    # Start QA, deployed on a free test server
cruise merge ACME-2291 --repo core                  # merge the base branch into core's conflicting PR
cruise bugfix retry ACME-2291 ACME-2300              # run the failed fix of ACME-2300 again
cruise log ACME-2291 --phase PLAN | less            # what PLAN's session said
```

`run`, `watch` and `approve --watch` print the session log and one timestamped line per change (phase, status,
repository, pull request, CI, approvals, conflicts), and stop when the task needs a person: a phase waits for
approval, QA takes over, the phase or the QA hand-over an approval started failed, or the task is done. The last line
says what to do next; a failed QA hand-over gives its reason and exits 1, as `approve` does when one fails at once. `approve --watch`
follows what comes next: like `--run-next`, it starts the next phase after RESEARCH, DESIGN, PLAN and IMPLEMENT; in
REVIEW and the QA phases there is no next phase for it to start, so it only approves the current one and reports where
the task landed. Ctrl+C stops watching only; the task keeps running in the portal. The commands follow the task card's
rules: QA is started with `cruise start-qa` and its phases approved with `cruise approve` by the QA and admin roles, or
by anyone when the Jira issue carries the dev-testing label; `cruise merge` and `cruise bugfix` are offered where the
card offers Merge conflicts and the Bugs tab's buttons; the CLI never replaces a task's repositories. A watch can run
for hours; the CLI renews its access token as needed.

Times the portal wrote (a session's last activity, a token's expiry) are compared with the portal's clock, which the
CLI reads from the `Date` header of its answers, so a machine whose clock is off neither approves a phase the portal is
still handing over to its next repository nor shows wrong "ago" times.

A start answers at once, and the watch shows `preparing` until the session starts. When the portal does not confirm a
start in time, `run` says the phase may still be starting and keeps watching; `approve` asks you to check
`cruise status <KEY>` before approving again.

Under `--json`, the commands print the final task as one JSON document instead of these lines; Ctrl+C then prints
nothing and still exits 130. A watch reads the task every 5 seconds and only the part of the
session log it has not seen yet; `--no-log` skips the log.

`changes` and `rework` never send their request twice. When the portal does not answer in time (a full rework of a big
task can take longer than the proxy waits), they read the task again and decide from what it shows: a request that
arrived goes on to be watched, and one that did not says so and asks you to check `cruise status <KEY>` first.

## Environment

| Variable | Effect |
|---|---|
| `CRUISE_URL` | Portal URL when `--url` is not given |
| `CRUISE_TOKEN` | Bearer token to use instead of the stored credentials; never refreshed or saved |
| `CRUISE_ORG` | The organization to work in when `--org` is not given (a project named as `<org>/<key>` wins over it); unset, the project's organization |
| `CRUISE_PROJECT` | The project to work in when `--project` is not given; unset, the portal picks the project you opened last |
| `CRUISE_CONFIG_DIR` | Directory of `credentials.json` (default `$XDG_CONFIG_HOME/cruise` or `~/.config/cruise`) |

## Exit codes

| Code | Meaning |
|---|---|
| 0 | Success |
| 1 | Error, or the watched phase or its QA hand-over failed: API refusal, not found, network failure, sign-in failure or timeout |
| 2 | Not logged in, or the token was refused and could not be refreshed |
| 130 | Ctrl+C while watching; the task keeps running |

## Cutting a release (maintainers)

1. Bump the version in `cruise-cli/package.json` and the lock file, and commit:

   ```bash
   cd cruise-cli && npm version X.Y.Z --no-git-tag-version
   git add cruise-cli/package.json cruise-cli/package-lock.json && git commit -m "chore(cli): version X.Y.Z"
   ```

2. Tag and push the tag (a tag push runs only the CLI release workflow, never the production deploy):

   ```bash
   git tag cli-vX.Y.Z
   git push origin cli-vX.Y.Z
   ```

3. The `CLI Release` workflow checks that the tag matches `package.json`, builds, type-checks, lints, tests,
   runs `npm pack` and publishes GitHub Release `cli-vX.Y.Z` with `cruise-cli-X.Y.Z.tgz` attached.

## Development

```bash
npm run dev -- tasks      # run from sources
npm test                  # vitest
npm run typecheck && npm run lint && npm run build
```
