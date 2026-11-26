# Session sandbox

The portal can run every agent CLI it starts — a session, a chat reply or summary, AGENTS.md generation, a
document summary, and the npm installs of a repository's init and refresh — in a bubblewrap sandbox of its own: new user,
PID, IPC and UTS namespaces (and no user namespace inside, with bubblewrap 0.8 or later), the system read-only, its
project's directory alone, a `/tmp` and a `/proc` of its own, nothing of `/app`, `/home`, `/root` or `/sys`. A project
that has no directory of its own — it keeps the repositories' base itself — sees the base with every other project's
directory masked and the server's shared Claude skills, agents, commands and seed files read-only.

It is seeded **off** (`delivery.session-sandbox` = `off`). A new installation — one with no account yet — switches it on at
its first start where it can run and every deep check passes, and says so in the log (`Session sandbox: switched on for
this new installation`); where it cannot, the log says why it stays off. An installation in use is never switched: there
it changes only when a platform admin switches it. On is fail-closed: where bwrap cannot run, every agent run is refused
with the reason on the card and in the log — none starts unsandboxed.

## What it needs

1. **bwrap in the image.** `cruise-service/Dockerfile` installs `bubblewrap`. An image built another
   way has to add it: `apk add bubblewrap` on Alpine, the `bubblewrap` package on Debian or Ubuntu.
2. **The container's security options.** Docker's default seccomp profile refuses the namespaces bwrap makes unless the
   container holds `CAP_SYS_ADMIN`, and its masked `/proc` paths keep bwrap from mounting a `/proc` of its own. Docker's
   own default profile plus one rule, with `/proc` unmasked, is enough: `docker/seccomp-sessions.json`, made by
   `scripts/make-seccomp-sessions.sh` from moby/profiles at a pinned commit — `docker/seccomp-sessions.README.md` says
   why this and nothing wider, and on which hosts it was tried. `cruise-service` gets, in the compose file that runs it:
   ```yaml
       security_opt:
         - seccomp=./seccomp-sessions.json   # compose resolves it against the compose file's directory
         - systempaths=unconfined
   ```
   with the profile copied next to that compose file. The quickstart's `docker/quickstart/docker-compose.yml` sets them
   (its profile is `docker/seccomp-sessions.json` itself); `docker/docker-compose.yml`, the local stack, does not.

## Switching it on

1. Start the portal and look for `Session sandbox: available — …` among its first log lines, followed by `Session
   sandbox checks: 16 passed` — the deep check below. Where it cannot run, the same line says why not.
2. Run the server's check, with the repositories' base the portal uses (Platform admin → Platform settings → Execution &
   paths → Repos base path; the Session sandbox panel there shows the whole command):
   ```bash
   docker exec cruise-service sh /app/check-session-sandbox.sh /opt/repos
   # an image without the script:
   docker cp cruise-service/scripts/check-session-sandbox.sh cruise-service:/tmp/ \
     && docker exec cruise-service sh /tmp/check-session-sandbox.sh /opt/repos
   ```
   Every line should say PASS (a SKIP names what this container lacks); exit code 0, 1 when a check failed, 2 when no
   sandbox could start at all.
3. Platform admin → Platform settings → Execution & paths → **Session sandbox** → On. Each run started from then on is
   sandboxed — a session's log says `--- in the session sandbox ---`. Off works the same way, at once, no restart.

## How to tell whether it can run

- The portal logs one line at each start: `Session sandbox: available — bubblewrap 0.12.0 at /usr/bin/bwrap; read-only:
  /usr /lib /bin /sbin /etc; tools: none; not mounted: none; nested user namespaces: refused; delivery.session-sandbox is
  off`, or `Session sandbox: not available: <bwrap's own words> (exit code 1); delivery.session-sandbox is off` — for
  instance `bwrap: No permissions to create a new namespace, likely because the kernel does not allow non-privileged user
  namespaces.` without the security options, or `bwrap is not installed: no bwrap on PATH` without the package. The
  read-only paths are found at the start (the JDK, npm's global prefix, each agent CLI's directory, PATH), never assumed;
  a tool under `/home`, `/root`, `/app`, `/tmp` or inside the repositories' base is left out and named under "not
  mounted". Where the sandbox can run, the **deep check** follows (`Session sandbox checks: N passed`, or which failed):
  a run as a project of its own under `{base}/.sandbox-check/` and one as the project that keeps the base, started
  through the portal's own launcher with the environment a session really gets, each checking from the inside what it
  must not see or write.
- Platform admin → Platform settings → Execution & paths shows the same, every check of the deep one, and **Check again**
  (`GET /api/admin/sandbox`, `POST /api/admin/sandbox/check`).
- `cruise-service/scripts/check-session-sandbox.sh` (above) checks bwrap and the container the same way from a shell:
  another project's directory and the base's own clones not there, nothing else of the base, `/proc` its own, `/app`,
  `/root` and `/sys` hidden, `/usr` and `/etc` read-only, the shared Claude directories read-only in both views, no
  nested user namespace, its own directory and `/tmp` writable, `oom_score_adj` 800, java, git, node and claude run,
  github.com answers, the base's view masks the projects, killing a sandbox takes every process in it. It works in a
  scratch directory of its own under the base and deletes it.

## What the sandbox does not close yet

The network: a sandboxed run shares the container's network, which git, gh, npm and the model's API need. From inside it
can reach whatever the container reaches: the portal's own port (`localhost:8080`; its API still wants a sign-in), the
database's host (the password stays out of every run's environment) and, on a cloud host, the instance metadata address
— on EC2 keep IMDSv2 with a hop limit of 1, so a container cannot read the instance's credentials. A network step of its
own closes this later.

## What holds with the sandbox on or off

- The portal never follows a symbolic link a session left in a tree it writes in — a worktree, a clone (its `.git` too), a
  project's directory: its documents, home, temporary directories, scratch, Gradle home and snapshots are read, written,
  listed and deleted with no link followed; one it refuses is named in a `Refused to …` warning, and never touched.
- The portal's own git reads no system configuration, and of the global one — `{base}/.gitconfig`, which the sessions of
  a project that keeps the base can write — only the identity: its `user.name` and `user.email`, read once at the first
  git command into a file of the portal's own (logged as `portal git: default identity …`), stand in as before for a
  commit no owner's identity is given for; a repository's own identity and the owner's on the command line still win.
  Nothing else of `{base}/.gitconfig` applies to the portal's git. Before each command it removes from the repository's
  own configuration every key that makes git run a program or read another file (`core.fsmonitor`, `filter.*.smudge`,
  `include.path`, `credential.*` …), naming the repository and the key in a warning, and runs with
  `core.fsmonitor=false`. A clone as git makes it has none.
