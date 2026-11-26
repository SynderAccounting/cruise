#!/bin/sh
# Regenerates docker/seccomp-sessions.json — the seccomp profile cruise-service runs with where the session sandbox is to
# work (docker/session-sandbox.md): Docker's own default profile, taken from moby/profiles at a pinned commit, plus the one
# rule the session sandbox needs (bubblewrap makes user, PID, IPC and UTS namespaces and mounts inside them, which the
# default profile allows only with CAP_SYS_ADMIN). Nothing else of the default profile changes. See
# docker/seccomp-sessions.README.md for why, and for the spike that chose it.
#
#   scripts/make-seccomp-sessions.sh            the pinned commit, as committed
#   scripts/make-seccomp-sessions.sh <commit>   another moby/profiles commit — then update the README and the test's commit
#
# Needs curl and python3. The output is byte for byte reproducible for one commit.
set -eu

COMMIT=${1:-4b8214fc4971e06172938a1f1554ccff6647ee80}
URL="https://raw.githubusercontent.com/moby/profiles/$COMMIT/seccomp/default.json"
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT="$ROOT/docker/seccomp-sessions.json"
DEFAULT=$(mktemp)
trap 'rm -f "$DEFAULT"' EXIT INT TERM

curl -fsSL "$URL" -o "$DEFAULT"
python3 - "$DEFAULT" "$OUT" <<'PY'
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
echo "wrote $OUT from moby/profiles@$COMMIT"
