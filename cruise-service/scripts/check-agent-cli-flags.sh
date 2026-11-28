#!/bin/sh
# The flags the portal passes to the agent CLIs — Claude's (ClaudeEngine's sessions, ChatSessionRunner,
# PhaseDocumentSummarizer), Gemini's (GeminiEngine: a session's, which a chat's turn runs with too) and Codex's
# (CodexEngine: a session's and a chat's turn's) — checked as the image is built. The three
# are installed at their newest release, so between two builds a flag can go, or a new one become necessary: Gemini's
# release 0.39.1 began to refuse a folder it was not told to trust, and every Gemini session ended with exit code 55
# until the portal passed --skip-trust. A build stops here instead — the running image stays — of every session failing
# once the image is deployed.
#
# There are no credentials at build time, so nothing gets as far as a model:
# - Claude: each set of flags is one run. Past the option parser it ends on "Not logged in"; "unknown option" means the
#   installed version no longer takes a flag.
# - Gemini: one run with a session's flags, in an empty directory. Past the option parser it ends on "set an Auth method";
#   "Unknown argument" means a flag is gone, and a word about the folder not being trusted means --skip-trust no longer
#   does what the portal passes it for.
# - Codex: a run would go on to the network, so its flags are looked up in what `codex exec --help` lists.
set -u

home=$(mktemp -d)
fail=0

check() {
    out=$(HOME="$home" DISABLE_AUTOUPDATER=1 DISABLE_TELEMETRY=1 CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1 \
        timeout 60 claude "$@" </dev/null 2>&1)
    if printf '%s\n' "$out" | grep -Eqi "unknown option|error: option"; then
        printf 'claude %s does not take: %s\n' "$(claude --version 2>/dev/null)" "$*"
        printf '%s\n' "$out" | head -3
        fail=1
    fi
}

check_gemini() {
    out=$(cd "$home" && HOME="$home" timeout 60 gemini "$@" </dev/null 2>&1)
    if printf '%s\n' "$out" | grep -Eqi "unknown argument|invalid values|not enough arguments"; then
        printf 'gemini %s does not take: %s\n' "$(gemini --version 2>/dev/null)" "$*"
        printf '%s\n' "$out" | grep -Ei "unknown argument|invalid values|not enough arguments" | head -3
        fail=1
    elif printf '%s\n' "$out" | grep -Eqi "not trusted|trusted directory"; then
        printf 'gemini %s does not trust its folder with: %s\n' "$(gemini --version 2>/dev/null)" "$*"
        printf '%s\n' "$out" | grep -Ei "trust" | head -3
        fail=1
    fi
}

check_codex() {
    help=$(HOME="$home" timeout 60 codex exec --help </dev/null 2>&1) || {
        printf 'codex %s: "codex exec --help" failed\n' "$(codex --version 2>/dev/null)"
        printf '%s\n' "$help" | head -3
        fail=1
        return
    }
    for flag in "$@"; do
        if ! printf '%s\n' "$help" | grep -Eq -e "(^|[^-[:alnum:]])${flag}([^-[:alnum:]]|\$)"; then
            printf '%s: "codex exec" no longer lists %s\n' "$(codex --version 2>/dev/null)" "$flag"
            fail=1
        fi
    done
}

if command -v claude >/dev/null 2>&1; then
    check -p ping --output-format stream-json --verbose --max-turns 1 --model sonnet --add-dir /tmp --dangerously-skip-permissions
    check -p ping --output-format stream-json --verbose --allowedTools "Read Grep Glob" --max-turns 1 \
        --session-id 00000000-0000-4000-8000-000000000000
    check -p ping --output-format stream-json --verbose --max-turns 1 --resume 00000000-0000-4000-8000-000000000000
    check -p ping --output-format json --max-turns 1 --tools "" --strict-mcp-config --no-session-persistence
else
    echo "claude is not installed"
    fail=1
fi

if command -v gemini >/dev/null 2>&1; then
    check_gemini --model some-model --include-directories /tmp --skip-trust --yolo --output-format stream-json -p ping
else
    echo "gemini is not installed"
    fail=1
fi

if command -v codex >/dev/null 2>&1; then
    # A session's flags, and the two a chat's turn adds (CodexEngine.chatTurn).
    check_codex --model --json --dangerously-bypass-approvals-and-sandbox --ephemeral --output-last-message
else
    echo "codex is not installed"
    fail=1
fi

rm -rf "$home"
if [ "$fail" -eq 0 ]; then
    echo "claude $(claude --version 2>/dev/null), gemini $(gemini --version 2>/dev/null), $(codex --version 2>/dev/null): every flag the portal passes is taken"
fi
exit "$fail"
