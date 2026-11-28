# seccomp-sessions.json

The seccomp profile the session sandbox needs `cruise-service` to run with: **Docker's own
default profile, unchanged, plus one rule.**

- **Source:** `seccomp/default.json` of [moby/profiles](https://github.com/moby/profiles) at commit
  `4b8214fc4971e06172938a1f1554ccff6647ee80` —
  <https://raw.githubusercontent.com/moby/profiles/4b8214fc4971e06172938a1f1554ccff6647ee80/seccomp/default.json>.
- **The one rule added** (last in `syscalls`):
  `{"names": ["unshare", "clone", "clone3", "mount", "umount2", "pivot_root", "setns"], "action": "SCMP_ACT_ALLOW"}`.
  The default profile allows these only to a container holding `CAP_SYS_ADMIN`; bubblewrap needs them to make the user,
  PID, IPC and UTS namespaces each agent run gets and to mount inside them. The container still has no capability of its
  own: what bwrap does, it does inside a user namespace.
- **License:** Docker's profile is under the Apache License 2.0, and so is this file: the license's text is
  `seccomp-sessions.LICENSE` next to it, and the rule above is the one change made to the original. The rest of the
  repository is under the MIT license (`LICENSE` at its root).
- **Regenerate:** `scripts/make-seccomp-sessions.sh` (curl and python3) writes this file from the pinned commit, byte for
  byte; `scripts/make-seccomp-sessions.sh <commit>` takes another commit — to move to it, pin it in the script and name
  it here.
- **Check:** `scripts/make-seccomp-sessions.sh --check`, which CI runs, writes nothing and fails unless this file is byte
  for byte what the pinned commit makes and this README names that commit: no hand edit widens the profile unseen.

## Why this and not `seccomp=unconfined`

A spike on a Debian 13 host (trixie, kernel 6.12.115, Docker 29.9.2, AppArmor enabled with the docker-default profile,
cgroup v2), as uid 1000 in the portal's image with bubblewrap 0.12.0:

| Option | Security options | bwrap |
|---|---|---|
| A | Docker's defaults | `No permissions to create a new namespace` |
| B | `seccomp=unconfined`, `systempaths=unconfined` | runs |
| C | B and `apparmor=unconfined` | runs |
| **D** | **this profile, `systempaths=unconfined`** | **runs** — AppArmor's default does not block it |
| E | (further variant of the spike) | runs |

D keeps every other rule of Docker's default profile. Inside a D sandbox: another project's directory hidden, 5
processes, `/usr` read-only, `/app` hidden, java, git, node and claude run, github.com answers 200; ten starts in 34 ms.

The same spike on an EC2 host (Amazon Linux 2023, kernel 6.18 aarch64, Docker 25.0.18, no AppArmor, cgroup v2, the
portal's Alpine image) gave the same answers: A refused, B to E run.

`systempaths=unconfined` unmasks the container's `/proc` paths: without it bwrap cannot mount a `/proc` of the sandbox's own.

## Using it

`cruise-service` gets, in the compose file that runs it, with this profile copied next to that file:

```yaml
    security_opt:
      - seccomp=./seccomp-sessions.json
      - systempaths=unconfined
```

Compose resolves the relative path against the compose file's directory (checked with Docker 29.9 and compose v2: the
profile is applied whatever the working directory). That lets the sandbox run; whether sessions use it is the platform
setting `delivery.session-sandbox` (Platform admin → Platform settings → Execution & paths → Session sandbox), off as it
ships. See `docker/session-sandbox.md`.
