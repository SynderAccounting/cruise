#!/bin/sh
# Regenerates docker/seccomp-sessions.json — the seccomp profile cruise-service runs with where the session sandbox is to
# work (docker/session-sandbox.md): Docker's own default profile, taken from moby/profiles at a pinned commit, plus the one
# rule the session sandbox needs (bubblewrap makes user, PID, IPC and UTS namespaces and mounts inside them, which the
# default profile allows only with CAP_SYS_ADMIN). Nothing else of the default profile changes. See
# docker/seccomp-sessions.README.md for why, and for the spike that chose it.
#
#   scripts/make-seccomp-sessions.sh            the pinned commit, as committed
#   scripts/make-seccomp-sessions.sh <commit>   another moby/profiles commit — to move to it, pin it below and in the README
#   scripts/make-seccomp-sessions.sh --check    writes nothing, and fails unless the committed profile is byte for byte what
#                                               the pinned commit makes and the README names that commit: CI runs it, so
#                                               no hand edit widens the profile unseen
#
# Needs curl and python3. The output is byte for byte reproducible for one commit.
set -eu

CHECK=
if [ "${1:-}" = --check ]; then
    CHECK=yes
    shift
fi
COMMIT=${1:-4b8214fc4971e06172938a1f1554ccff6647ee80}
URL="https://raw.githubusercontent.com/moby/profiles/$COMMIT/seccomp/default.json"
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT="$ROOT/docker/seccomp-sessions.json"
README="$ROOT/docker/seccomp-sessions.README.md"
DEFAULT=$(mktemp)
MADE=$(mktemp)
trap 'rm -f "$DEFAULT" "$MADE"' EXIT INT TERM

curl -fsSL --retry 3 "$URL" -o "$DEFAULT"
python3 - "$DEFAULT" "$MADE" <<'PY'
import json
import sys

profile = json.load(open(sys.argv[1]))
# The session sandbox's rule, exactly as the spike ran it (option D): these calls allowed outright, not only with
# CAP_SYS_ADMIN. The container still has no capability of its own; bwrap gets what it needs inside a user namespace.
rule = {
    "names": ["unshare", "clone", "clone3", "mount", "umount2", "pivot_root", "setns"],
    "action": "SCMP_ACT_ALLOW",
}
if rule in profile["syscalls"]:
    sys.exit("the default profile has the rule already: nothing to add")
profile["syscalls"].append(rule)
with open(sys.argv[2], "w") as out:
    json.dump(profile, out, indent="\t")
    out.write("\n")
PY

if [ -n "$CHECK" ]; then
    if ! cmp -s "$MADE" "$OUT"; then
        echo "docker/seccomp-sessions.json is not Docker's default profile at moby/profiles@$COMMIT plus the sandbox's rule:" >&2
        diff -u "$OUT" "$MADE" >&2 || true
        echo "Run scripts/make-seccomp-sessions.sh and commit what it writes." >&2
        exit 1
    fi
    if ! grep -qF "$COMMIT" "$README"; then
        echo "docker/seccomp-sessions.README.md does not name moby/profiles@$COMMIT, the commit the profile is made from" >&2
        exit 1
    fi
    echo "docker/seccomp-sessions.json is Docker's default profile at moby/profiles@$COMMIT plus the sandbox's rule"
    exit 0
fi
cat "$MADE" >"$OUT"
echo "wrote $OUT from moby/profiles@$COMMIT"
