#!/bin/sh
# Does the session sandbox hold on this server? Run it inside the portal's container, as the portal's user:
#
#   docker exec cruise-service sh /app/check-session-sandbox.sh <repos base>        (an image that ships the script)
#   docker cp cruise-service/scripts/check-session-sandbox.sh cruise-service:/tmp/check-session-sandbox.sh \
#     && docker exec cruise-service sh /tmp/check-session-sandbox.sh <repos base>  (any other image)
#
# <repos base> is the portal's setting delivery.repos-base-path — Platform admin → Platform settings → Execution & paths
# shows it, and the session sandbox panel there shows the whole command. Without the argument, DELIVERY_REPOS_BASE_PATH
# (the Hetzner compose sets it); nothing is guessed from HOME. It touches nothing there but a scratch directory of its own,
# .sandbox-check-<pid>, deleted at the end. The portal's own deep check (Check again on that panel) runs the same checks
# through the portal's own launcher, with the environment a session really gets; this script checks bwrap and the container.
#
# It lays out a base of its own — a root-project clone, two projects a and b — and runs sandboxes exactly as the portal builds
# them (SessionSandbox.arguments and SandboxSelfCheck in cruise-service, which it mirrors: the same namespaces, the same
# read-only system and tools found the same way, /tmp the run's own directory, the project's directory at its own path,
# the root project's base with .projects masked, the oom_score_adj wrapper outside), then checks from inside project a's that b's
# directory and the root project's clones are not there, /proc shows its own processes alone, /app, /root and the rest of the base are
# hidden, /sys is not there, /usr is read-only, the server's shared Claude skills, agents and commands are read-only, its
# own directory and /tmp are writable, no user namespace can be made inside (where bwrap can forbid it), the sandbox adds
# nothing to the environment it is given, java, git, node and claude run, and github.com answers; from inside the root project's that
# its clones are there, every project's directory is masked and the shared Claude files are read-only; and from outside
# that killing a sandbox takes every process in it.
#
# PASS / FAIL / SKIP per check. Exit code: 0 when nothing failed, 1 when a check failed, 2 when no sandbox could start.
set -u

BASE=${1:-${DELIVERY_REPOS_BASE_PATH:-}}
if [ -z "$BASE" ]; then
    echo "Usage: $0 <repos base> — the portal's delivery.repos-base-path (Platform admin → Platform settings → Execution & paths)."
    exit 2
fi
BASE=$(readlink -f "$BASE" 2>/dev/null || echo "$BASE")
fails=0
passes=0

pass() { passes=$((passes + 1)); printf 'PASS  %s\n' "$1"; }
fail() { fails=$((fails + 1)); printf 'FAIL  %s: %s\n' "$1" "$2"; }
skip() { printf 'SKIP  %s: %s\n' "$1" "$2"; }

# ---- bwrap -------------------------------------------------------------------------------------------------------------
BWRAP=$(command -v bwrap 2>/dev/null || true)
if [ -z "$BWRAP" ]; then
    fail "bwrap is installed" "no bwrap on PATH ($PATH) - the image needs the bubblewrap package"
    exit 2
fi
pass "bwrap is installed: $BWRAP ($("$BWRAP" --version 2>&1 | head -1))"

# bubblewrap 0.8 and later forbid a user namespace inside the sandbox (SessionSandbox.NO_NESTED_USERNS), as the portal does
# where this bwrap takes it.
NESTED=""
if "$BWRAP" --help 2>&1 | grep -q -- "--disable-userns"; then
    NESTED="--disable-userns --assert-userns-disabled"
fi

# ---- what every sandbox shows read-only (SandboxSelfCheck) ---------------------------------------------------------------
# The system's directories as the image has them: a directory is bound read-only, a link is made the same inside.
SYSTEM=""
for d in /usr /lib /bin /sbin /etc /lib64; do
    if [ -L "$d" ]; then
        SYSTEM="$SYSTEM --symlink $(readlink "$d") $d"
    elif [ -d "$d" ]; then
        SYSTEM="$SYSTEM --ro-bind $d $d"
    fi
done
SHOWN="/usr /lib /bin /sbin /etc /lib64"

# Never shown as a tool: the portal's jar, the homes, the kernel's and the container's own, /tmp, the base and what holds it.
refusal() {
    case "$1" in
        /) echo "the whole file system"; return ;;
    esac
    case "$1/" in
        "$BASE"/*) echo "inside the repositories' base"; return ;;
    esac
    case "$BASE/" in
        "$1"/*) echo "holds the repositories' base"; return ;;
    esac
    for never in /app /home /root /proc /sys /dev /tmp /run /var/run /var/tmp; do
        case "$1/" in
            "$never"/*) echo "under $never"; return ;;
        esac
    done
}
covered() {
    for mount in $SHOWN $TOOLS_LIST; do
        case "$1/" in
            "$mount"/*) return 0 ;;
        esac
    done
    return 1
}

TOOLS_LIST=""
NOT_MOUNTED=""
consider() {
    [ -d "$1" ] || return 0
    path=$1
    real=$(readlink -f "$path" 2>/dev/null || echo "$path")
    why=$(refusal "$path")
    [ -n "$why" ] || why=$(refusal "$real")
    if [ -n "$why" ]; then
        case " $NOT_MOUNTED " in *" $path "*) ;; *) NOT_MOUNTED="$NOT_MOUNTED $path"; echo "      not mounted: $path ($why)" ;; esac
        return 0
    fi
    covered "$path" && return 0
    kept=""
    for t in $TOOLS_LIST; do
        case "$t/" in "$path"/*) ;; *) kept="$kept $t" ;; esac
    done
    TOOLS_LIST="$kept $path"
}

JAVA_HOME_FOUND=$(java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java\.home = //p' | head -1)
[ -n "$JAVA_HOME_FOUND" ] && consider "$JAVA_HOME_FOUND"
[ -n "${JAVA_HOME:-}" ] && consider "$JAVA_HOME"
for tool in claude codex gemini node npm npx git gh java bash; do
    found=$(command -v "$tool" 2>/dev/null) || continue
    case "$found" in /*) ;; *) continue ;; esac
    consider "$(dirname "$found")"
    consider "$(dirname "$(readlink -f "$found")")"
done
if command -v npm >/dev/null 2>&1; then
    prefix=$(npm prefix -g 2>/dev/null | tail -1)
    case "$prefix" in /*) consider "$prefix/lib/node_modules"; consider "$prefix/bin" ;; esac
fi
OLD_IFS=$IFS
IFS=:
for dir in $PATH; do
    IFS=$OLD_IFS
    case "$dir" in /*) consider "$dir" ;; esac
done
IFS=$OLD_IFS
TOOLS=""
for t in $TOOLS_LIST; do TOOLS="$TOOLS --ro-bind $t $t"; done

# The server's Claude skills, agents and commands a project's .claude-cli links to, read-only in a project's sandbox.
CLAUDE_DIR=${CLAUDE_CONFIG_DIR:-${HOME:-/nonexistent}/.claude}
SHARED=""
SHARED_LIST=""
for name in skills agents commands; do
    if [ -d "$CLAUDE_DIR/$name" ] && [ ! -L "$CLAUDE_DIR/$name" ]; then
        SHARED="$SHARED --ro-bind $CLAUDE_DIR/$name $CLAUDE_DIR/$name"
        SHARED_LIST="$SHARED_LIST $CLAUDE_DIR/$name"
    fi
done
# The root project's sandbox shows them read-only over its writable base too, with the files every project's config is seeded from.
SEEDS=""
SEEDS_LIST=""
for name in settings.json CLAUDE.md; do
    if [ -f "$CLAUDE_DIR/$name" ] && [ ! -L "$CLAUDE_DIR/$name" ]; then
        SEEDS="$SEEDS --ro-bind $CLAUDE_DIR/$name $CLAUDE_DIR/$name"
        SEEDS_LIST="$SEEDS_LIST $CLAUDE_DIR/$name"
    fi
done

# ---- a base of the check's own ---------------------------------------------------------------------------------------
if [ -w "$BASE" ]; then
    FB="$BASE/.sandbox-check-$$"
else
    FB=$(mktemp -d)
    echo "      $BASE is not writable: the check's base is $FB"
fi
cleanup() { rm -rf "$FB"; }
trap cleanup EXIT INT TERM
mkdir -p "$FB/core" "$FB/.projects/a/.home" "$FB/.projects/a/.tmp/run" "$FB/.projects/b" "$FB/.tmp/run"
echo "root project's clone" > "$FB/core/README"
echo "b's secret" > "$FB/.projects/b/secret.txt"
A="$FB/.projects/a"

# One sandboxed run as the portal starts it: $1 project|root, $2 its temporary directory, $3 working directory, the rest
# the command. The environment is the one it is given and no more (the portal's comes from ChildProcesses).
run() {
    kind=$1 tmp=$2 workdir=$3
    shift 3
    if [ "$kind" = root ]; then
        project="--bind $FB $FB --tmpfs $FB/.projects"
        last="$SHARED$SEEDS"
        home=$FB
    else
        project="--bind $A $A$SHARED"
        last=""
        home=$A/.home
    fi
    set -f
    # In a subshell of its own ($RUN_EXEC), the run takes the subshell's PID, as the portal's process is bwrap's.
    [ -n "${RUN_EXEC:-}" ] && launch=exec || launch=""
    # shellcheck disable=SC2086
    $launch env -i PATH="$PATH" HOME="$home" TMPDIR="$tmp" LANG=C.UTF-8 CRUISE_SANDBOX_CHECK=passed-through \
        /bin/sh -c 'if [ -w /proc/self/oom_score_adj ]; then echo 800 > /proc/self/oom_score_adj 2>/dev/null; fi; exec "$@"' agent-session \
        "$BWRAP" --unshare-user --unshare-pid --unshare-ipc --unshare-uts --die-with-parent --new-session $NESTED \
        $SYSTEM $TOOLS --dev /dev --proc /proc --bind "$tmp" /tmp $project $last --chdir "$workdir" -- "$@"
    status=$?
    set +f
    return $status
}

echo "      base: $BASE; check's base: $FB"
echo "      read-only:$SYSTEM$TOOLS"
echo "      project a's sandbox: bwrap --unshare-user --unshare-pid --unshare-ipc --unshare-uts --die-with-parent --new-session ${NESTED:+$NESTED }$SYSTEM$TOOLS --dev /dev --proc /proc --bind $A/.tmp/run /tmp --bind $A $A$SHARED --chdir $A -- <command>"

started=$(run project "$A/.tmp/run" "$A" /bin/sh -c 'echo started' 2>&1)
if [ "$started" != "started" ]; then
    fail "a sandbox starts" "$(printf '%s' "$started" | head -3 | tr '\n' ' ')"
    echo "No sandbox starts here: the container needs the security options described in docker/seccomp-sessions.README.md (a seccomp profile that allows user namespaces, systempaths=unconfined) - see docker/session-sandbox.md."
    exit 2
fi
pass "a sandbox starts"

# ---- project a's sandbox -----------------------------------------------------------------------------------------------
inside() { run project "$A/.tmp/run" "$A" /bin/sh -c "$1" 2>&1; }

out=$(inside "test -e '$FB/.projects/b' && echo visible; cat '$FB/.projects/b/secret.txt' 2>/dev/null")
[ -z "$out" ] && pass "project b's directory is not there" || fail "project b's directory is not there" "$out"

out=$(inside "test -e '$FB/core' && echo visible")
[ -z "$out" ] && pass "The root project's clones are not there" || fail "The root project's clones are not there" "$out"

out=$(inside "ls -A '$BASE' 2>/dev/null")
expected=$(basename "$FB")
extra=""
for entry in $out; do
    [ "$entry" = "$expected" ] && continue
    case " $SHARED_LIST " in *" $BASE/$entry/"*) continue ;; esac
    extra="$extra $entry"
done
[ -z "$extra" ] && pass "nothing else of the base is there" || fail "nothing else of the base is there" "visible:$extra"

out=$(inside 'n=0; for p in /proc/[0-9]*; do n=$((n+1)); done; echo $n; for p in /proc/[0-9]*; do tr "\0" "\n" < "$p/cmdline" 2>/dev/null | head -1; done | grep -c "[j]ava"')
procs=$(echo "$out" | head -1)
javas=$(echo "$out" | tail -1)
if [ "${procs:-99}" -le 10 ] 2>/dev/null && [ "${javas:-1}" = "0" ]; then
    pass "/proc shows the sandbox's own processes alone ($procs)"
else
    fail "/proc shows the sandbox's own processes alone" "$procs processes, $javas java"
fi

out=$(inside 'test -e /app && echo /app; test -e /root && echo /root')
[ -z "$out" ] && pass "/app and /root are not there" || fail "/app and /root are not there" "$out"

out=$(inside 'test -e /sys && echo there')
[ -z "$out" ] && pass "/sys is not there" || fail "/sys is not there" "$out"

if [ -n "$SHARED_LIST" ]; then
    out=$(inside "for d in $SHARED_LIST; do touch \"\$d/.sandbox-check\" 2>/dev/null && echo \"\$d\"; done")
    [ -z "$out" ] && pass "the server's shared Claude directories are read-only" || fail "the server's shared Claude directories are read-only" "writable: $out"
else
    skip "the server's shared Claude directories are read-only" "none in $CLAUDE_DIR"
fi

if [ -n "$NESTED" ]; then
    out=$(inside "'$BWRAP' --unshare-user --ro-bind / / true 2>/dev/null && echo made")
    [ -z "$out" ] && pass "no user namespace can be made inside" || fail "no user namespace can be made inside" "one was made"
else
    skip "no user namespace can be made inside" "this bwrap cannot forbid one (0.8 or later can)"
fi

out=$(inside 'touch /usr/.sandbox-check 2>/dev/null && echo written; touch /etc/.sandbox-check 2>/dev/null && echo written')
[ -z "$out" ] && pass "/usr and /etc are read-only" || fail "/usr and /etc are read-only" "$out"

out=$(inside 'touch ./written && echo ok')
[ "$out" = "ok" ] && [ -e "$A/written" ] && pass "the project's directory is writable" || fail "the project's directory is writable" "$out"

out=$(inside 'touch /tmp/written && echo ok')
[ "$out" = "ok" ] && [ -e "$A/.tmp/run/written" ] && pass "/tmp is the run's own directory" || fail "/tmp is the run's own directory" "$out"

out=$(inside 'cat /proc/self/oom_score_adj')
[ "$out" = "800" ] && pass "the oom_score_adj is the agent's (800)" || fail "the oom_score_adj is the agent's (800)" "$out"

out=$(inside 'env | sort | cut -d= -f1 | tr "\n" " "; echo; echo "$CRUISE_SANDBOX_CHECK"')
names=$(echo "$out" | head -1)
value=$(echo "$out" | tail -1)
leaked=$(echo "$names" | tr ' ' '\n' | grep -E '^(DB_|JWT_|SPRING_|GOOGLE_CLIENT_|DATA_ENCRYPTION)' | tr '\n' ' ')
if [ "$value" = "passed-through" ] && [ -z "$leaked" ]; then
    pass "the sandbox adds nothing to the environment it is given ($names)"
else
    fail "the sandbox adds nothing to the environment it is given" "value '$value', leaked: $leaked"
fi

for tool in "java -version" "git --version" "node --version" "claude --version"; do
    name=${tool%% *}
    if ! command -v "$name" >/dev/null 2>&1; then
        skip "$name runs" "not installed in this container"
        continue
    fi
    out=$(inside "$tool" 2>&1)
    if [ $? -eq 0 ]; then
        pass "$name runs: $(echo "$out" | head -1)"
    else
        fail "$name runs" "$(echo "$out" | head -2 | tr '\n' ' ')"
    fi
done

out=$(inside 'timeout 30 git ls-remote https://github.com/git/git.git HEAD >/dev/null 2>&1 && echo ok')
[ "$out" = "ok" ] && pass "github.com answers" || fail "github.com answers" "git ls-remote https://github.com/git/git.git failed: ${out:-no answer}"

# ---- the root project's sandbox -------------------------------------------------------------------------------------------------
out=$(run root "$FB/.tmp/run" "$FB/core" /bin/sh -c "cat '$FB/core/README'; ls -A '$FB/.projects' | wc -l; touch '$FB/core/written' && echo ok" 2>&1)
if [ "$(echo "$out" | head -1)" = "root project's clone" ] && [ "$(echo "$out" | sed -n 2p | tr -d ' ')" = "0" ] && [ "$(echo "$out" | tail -1)" = "ok" ]; then
    pass "The root project sees its clones, and every project's directory is masked"
else
    fail "The root project sees its clones, and every project's directory is masked" "$(echo "$out" | tr '\n' ' ')"
fi
[ -e "$FB/.projects/b/secret.txt" ] && pass "the mask hides, it deletes nothing" || fail "the mask hides, it deletes nothing" "b's file is gone"

if [ -n "$SHARED_LIST$SEEDS_LIST" ]; then
    # The braces take the shell's own "can't create" too: a redirection that fails reports before a later 2>/dev/null applies.
    out=$(run root "$FB/.tmp/run" "$FB/core" /bin/sh -c "for d in $SHARED_LIST; do touch \"\$d/.sandbox-check\" 2>/dev/null && echo \"\$d\"; done; for f in $SEEDS_LIST; do { printf '' >> \"\$f\"; } 2>/dev/null && echo \"\$f\"; done" 2>&1)
    [ -z "$out" ] && pass "The root project's view: the shared Claude files are read-only" || fail "The root project's view: the shared Claude files are read-only" "writable: $out"
else
    skip "The root project's view: the shared Claude files are read-only" "none in $CLAUDE_DIR"
fi

# ---- stopping a sandbox -------------------------------------------------------------------------------------------------
# As the portal stops a session (ProcessTree.kill): SIGKILL to the process it holds — the oom wrapper exec'd into bwrap.
(RUN_EXEC=1 run project "$A/.tmp/run" "$A" /bin/sh -c 'sleep 3017 & sleep 3018') >/dev/null 2>&1 &
outer=$!
sleep 2
before=$(ps -o args 2>/dev/null | grep -c '[s]leep 301[78]')
kill -9 "$outer" 2>/dev/null
sleep 2
after=$(ps -o args 2>/dev/null | grep -c '[s]leep 301[78]')
if [ "$before" -ge 1 ] && [ "$after" = "0" ]; then
    pass "killing a sandbox takes every process in it"
else
    fail "killing a sandbox takes every process in it" "$before running before, $after after"
fi

echo
echo "$passes passed, $fails failed"
[ "$fails" -eq 0 ]
