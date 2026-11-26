#!/bin/sh
# The start of the quickstart image (QuickstartDockerfile), before the portal itself. It runs as root, and the portal as
# the cruise user (uid 1000) - the user its agent sessions run as too:
#
# 1. The installation's keys, readable by root alone, in the data volume - an agent session, which runs as the portal's
#    user, cannot read them:
#    - JWT_SECRET signs every sign-in token. When it is not given, the key kept in the volume is used, made at the very
#      first start;
#    - DATA_ENCRYPTION_KEY keys the stored secrets. The same: given, kept, or made;
#    - the database password, made by the cruise-secrets service before the database's first start
#      (scripts/quickstart-secrets.sh), read from its volume when DB_PASSWORD is not given.
#    A value given in the environment always wins. Keep the volumes: tokens and secrets saved under one key do not open
#    under another.
# 2. The agent CLIs. Claude Code, Codex and Gemini CLI are not in the image: each container installs them from npm the
#    first time it starts, as root, under /usr/local/agent-clis - a directory the portal's user cannot write, inside /usr,
#    so a session sandbox shows them read-only. A new container - after `docker compose pull`, say - installs them again,
#    at the versions CLAUDE_CODE_VERSION, CODEX_VERSION and GEMINI_CLI_VERSION name; AGENT_CLIS_UPDATE=true reinstalls them
#    at a plain restart too. Then the flags the portal passes are checked against what was installed. A failed install or
#    check is said here, and the portal starts all the same: its agent sessions say why they cannot run.
# 3. The portal, as cruise.
set -eu

data_dir=${CRUISE_DATA_DIR:-/var/lib/cruise}
secrets_dir=${CRUISE_SECRETS_DIR:-/run/cruise-secrets}
cli_prefix=${AGENT_CLI_PREFIX:-/usr/local/agent-clis}
repos=${DELIVERY_REPOS_BASE_PATH:-/opt/repos}
# The releases this image was tried with - installed unless another is named: a release published tomorrow is not taken
# unseen. Each one's flags are checked after the install all the same.
CLAUDE_CODE_VERSION=${CLAUDE_CODE_VERSION:-2.1.330}
CODEX_VERSION=${CODEX_VERSION:-0.171.0}
GEMINI_CLI_VERSION=${GEMINI_CLI_VERSION:-0.70.0}

# The data volume is root's alone - one made by an image before this one was the portal user's - and so is every key in it.
mkdir -p "$data_dir"
chown -R root:root "$data_dir"
chmod 700 "$data_dir"
find "$data_dir" -type f -exec chmod 600 {} +

# A key kept in the data volume, made there on the first start: [name] [bytes]. Prints it.
kept_key() {
    key="$data_dir/$1"
    if [ ! -s "$key" ]; then
        (umask 077 && head -c "$2" /dev/urandom | base64 | tr -d '\n' >"$key.tmp" && mv "$key.tmp" "$key")
        echo "Made the installation's $1 and kept it in $key - keep that volume: what it locks does not open under another key" >&2
    fi
    cat "$key"
}

if [ -z "${JWT_SECRET:-}" ]; then
    JWT_SECRET=$(kept_key jwt-secret 48)
    export JWT_SECRET
fi

if [ -z "${DATA_ENCRYPTION_KEY:-}" ]; then
    DATA_ENCRYPTION_KEY=$(kept_key data-encryption-key 32)
    export DATA_ENCRYPTION_KEY
fi

if [ -z "${DB_PASSWORD:-}" ] && [ -s "$secrets_dir/db-password" ]; then
    DB_PASSWORD=$(cat "$secrets_dir/db-password")
    export DB_PASSWORD
fi

# The repositories and the agents' home are the portal's user's.
mkdir -p "$repos"
chown cruise:cruise "$repos"

missing=""
for cli in claude codex gemini; do
    [ -x "$cli_prefix/bin/$cli" ] || missing="$missing $cli"
done
if [ -n "$missing" ] || [ "${AGENT_CLIS_UPDATE:-false}" = "true" ]; then
    echo "Installing the agent CLIs (Claude Code ${CLAUDE_CODE_VERSION}, Codex ${CODEX_VERSION}, Gemini CLI ${GEMINI_CLI_VERSION}) from npm - the first start of a container takes a minute or two"
    # root's own home and cache: nothing of this install lands in the portal user's home.
    if HOME=/root npm install --global --prefix "$cli_prefix" --cache /tmp/agent-cli-npm-cache --no-fund --no-audit --loglevel=error \
        "@anthropic-ai/claude-code@${CLAUDE_CODE_VERSION}" \
        "@openai/codex@${CODEX_VERSION}" \
        "@google/gemini-cli@${GEMINI_CLI_VERSION}"; then
        rm -rf /tmp/agent-cli-npm-cache
        chown -R root:root "$cli_prefix"
        chmod -R go-w "$cli_prefix"
        # As the user the sessions run as: whatever a CLI writes on its first run is that user's.
        su-exec cruise sh /app/check-agent-cli-flags.sh ||
            echo "WARNING: an agent CLI no longer takes a flag the portal passes (above): its sessions may fail. Name another version (CLAUDE_CODE_VERSION, CODEX_VERSION, GEMINI_CLI_VERSION) and recreate the container."
    else
        rm -rf /tmp/agent-cli-npm-cache
        echo "WARNING: the agent CLIs could not be installed (is npm's registry reachable?). The portal starts; its agent sessions fail until a restart installs them."
    fi
fi

# JAVA_OPTS is split into its words on purpose.
# shellcheck disable=SC2086
exec su-exec cruise java $JAVA_OPTS -jar /app/app.jar
