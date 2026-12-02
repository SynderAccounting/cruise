# Install Cruise

This guide runs Cruise on one machine with Docker: PostgreSQL, the backend and the web UI, each in its own container.
It takes about ten minutes, most of it the first build. When you are done, continue with
[Getting started](getting-started.md).

- [Before you begin](#before-you-begin)
- [1. Start Cruise](#1-start-cruise)
- [2. Make the first administrator](#2-make-the-first-administrator)
- [Configuration](#configuration)
- [Day-to-day operations](#day-to-day-operations)
- [Troubleshooting](#troubleshooting)

## Before you begin

You need:

- **Docker** with **Compose v2** (`docker compose version` prints `v2.x` or newer). Docker Desktop on macOS or Windows,
  or Docker Engine on Linux.
- **About 4 GB of free memory** for the containers. Agent sessions that build large projects need more.
- **Internet access** on the first start: the images are built from source, and the agent CLIs (Claude Code, Codex and
  Gemini CLI) are installed from npm.
- **A copy of this repository**: `git clone` it and open a terminal in its root folder.

Later, to run tasks, you also need a GitHub account with access to the repositories Cruise will work on, and an
account with an AI engine: an Anthropic API key for Claude, or an OpenAI or Gemini API key. You do not need them to
install.

## 1. Start Cruise

From the repository's root folder:

```bash
docker compose -f docker/quickstart/docker-compose.yml up -d --build
```

The first run builds two images from this repository (five to ten minutes). Then the backend installs the agent
CLIs, which takes another minute or two. Wait until the `cruise-service` line says **(healthy)**:

```bash
docker compose -f docker/quickstart/docker-compose.yml ps
```

Nothing has to be configured first. On its first start Cruise makes its own keys: the database password, the key that
signs sign-ins and the key that encrypts the secrets you save in the portal. They are kept in Docker volumes, readable
by root only. **Keep those volumes**: data saved under one key does not open under another.

## 2. Make the first administrator

A new installation has no accounts. The backend writes a one-time **setup code** to its log:

```bash
docker compose -f docker/quickstart/docker-compose.yml logs cruise-service | grep "Setup code"
```

Open <http://localhost:3000/setup>, enter the code, your email and a password of 12 to 64 characters.

<img src="images/setup.png" width="380" alt="The setup page: the setup code, the administrator's email and password">

You are signed in as the **platform administrator**. The code works once, and only until the first account exists. A
restart before that makes a new code, so if it is refused, run the `grep` again and take the last one.

Next: [Getting started](getting-started.md) — your organization, GitHub, an AI engine, a project and the first task.
It begins where you are now, at **Create your organization**.

> Prefer SQL? `scripts/first-admin.sql` makes the administrator directly in the database instead of the setup page.

## Configuration

Every setting of the compose file can go in an `.env` file next to it, `docker/quickstart/.env`. The ones you are most
likely to need:

| Variable | Default | What it does |
|---|---|---|
| `UI_PORT` | `3000` | The port of this machine the portal listens on. |
| `FRONTEND_URL` | `http://localhost:3000` | The address people open the portal at. Links in emails and sign-in callbacks use it. |
| `ALLOWED_EMAIL_DOMAINS` | empty | Who may sign in: empty for anybody, or a comma-separated list of email domains (`example.com,example.org`). |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | empty | Offer **Continue with Google** on the sign-in page. |
| `GITHUB_SIGN_IN_CLIENT_ID`, `GITHUB_SIGN_IN_CLIENT_SECRET` | empty | Offer **Continue with GitHub**. |
| `ATLASSIAN_SIGN_IN_CLIENT_ID`, `ATLASSIAN_SIGN_IN_CLIENT_SECRET` | empty | Offer **Continue with Atlassian**. |
| `DB_PASSWORD`, `JWT_SECRET`, `DATA_ENCRYPTION_KEY` | generated | Your own database password, signing key and encryption key, instead of the generated ones. Once set, they must stay the same. |
| `CLAUDE_CODE_VERSION`, `CODEX_VERSION`, `GEMINI_CLI_VERSION` | tested releases | Other releases of the agent CLIs. |

After changing `.env`, apply it with `up -d` (the same command as in step 1).

Everything else — GitHub, Jira, the AI engines, email, who may sign up — is set in the portal itself, by a platform
administrator (**Platform admin**) or an organization's manager (**Organization settings**).

### Opening Cruise to your team

The portal listens on this machine only (`127.0.0.1`). To let other people in, put a reverse proxy with HTTPS on the
same machine in front of `127.0.0.1:3000` (nginx, Caddy, Traefik — anything that passes WebSocket connections on
`/ws`), and set `FRONTEND_URL` to the public address.

Then, in the portal:

- **Email.** Sending is off until a platform administrator sets an SMTP server under **Platform admin → Platform
  settings → Email**. Without it, invitations still work: their link can be copied and sent by hand.
- **Sign-up.** Cruise starts with sign-up **Open**: anybody `ALLOWED_EMAIL_DOMAINS` lets in may create an account
  and an organization of their own. To have people join only by invitation, set **Platform admin → Platform settings →
  Sign-up → Sign-up mode** to **Closed**, or narrow `ALLOWED_EMAIL_DOMAINS` to your own domain.

### The session sandbox

Agent sessions run commands in your repositories. The quickstart gives the backend the Docker options a
[bubblewrap](https://github.com/containers/bubblewrap) sandbox needs, so on its first start Cruise switches the
sandbox on: each session sees its own project only. The log says whether it did:

```bash
docker compose -f docker/quickstart/docker-compose.yml logs cruise-service | grep "Session sandbox"
```

Where the sandbox cannot run, the log says why, and sessions run without it. See
[docker/session-sandbox.md](../docker/session-sandbox.md) for what it needs and how to check it.

### Skills

An organization's managers install skills under **Organization settings → Skills**, and each project gives them to its
phases: the [user guide](../cruise-ui/src/features/delivery/delivery-guide.md#skills) says how. For the server:

- **Claude Code only.** Skills reach the Claude Code sessions Cruise runs here. Phases on Codex or Gemini CLI, and
  external agents, run without them.
- **Files.** An organization's skills are in `.projects/.org-{organization id}/.cruise-skills` under the repositories'
  base (`/opt/repos` in the quickstart), never inside a repository, and sessions read them read-only. Cruise never runs
  a collection's setup script, nor a plugin's hooks or MCP servers.
- **Limits.** A collection holds at most 200 skills in 200 MB, 20,000 files and 10,000 folders, 32 deep, and is cloned
  within 80 seconds; an organization holds at most 50 collections in 1 GB.
- **Sandbox.** Keep the [session sandbox](#the-session-sandbox) on: without it a session can read every organization's
  skills, and a collection's chosen projects limit only which projects pick its skills.
- **Skills installed by hand** under the backend's `CLAUDE_CONFIG_DIR/skills` still reach every project; an
  organization's skill of the same name wins.
- **Proxies.** The bundled nginx takes bodies of 51 MB on the addresses that receive a .zip and waits 120 seconds on the
  skills addresses. A proxy of your own must let 50 MB through there and wait at least 100 seconds.

## Day-to-day operations

All commands run from the repository's root folder.

| To… | Run |
|---|---|
| Stop Cruise and keep the data | `docker compose -f docker/quickstart/docker-compose.yml down` |
| Start it again | `docker compose -f docker/quickstart/docker-compose.yml up -d` |
| Update to the latest code | `git pull`, then `docker compose -f docker/quickstart/docker-compose.yml up -d --build` |
| Follow the backend's log | `docker compose -f docker/quickstart/docker-compose.yml logs -f cruise-service` |
| Delete everything: database, cloned repositories, keys | `docker compose -f docker/quickstart/docker-compose.yml down -v` |

### Back up

A backup is the database plus the key that encrypts the secrets in it. Without the key, the tokens and API keys saved
in the portal cannot be read back.

```bash
docker compose -f docker/quickstart/docker-compose.yml exec -T postgres pg_dump -U cruise cruise > cruise-backup.sql
docker compose -f docker/quickstart/docker-compose.yml exec -T cruise-service cat /var/lib/cruise/data-encryption-key > data-encryption-key
```

Keep both files somewhere safe: the key file is a secret.

To restore on a new machine, before Cruise's first start there:

1. Put the key in `docker/quickstart/.env`: `DATA_ENCRYPTION_KEY=` followed by the key file's content.
2. Start the database alone and load the backup into it:

   ```bash
   docker compose -f docker/quickstart/docker-compose.yml up -d postgres
   docker compose -f docker/quickstart/docker-compose.yml exec -T postgres psql -q -U cruise cruise < cruise-backup.sql
   ```

3. Start the rest: `docker compose -f docker/quickstart/docker-compose.yml up -d`. Everybody signs in again.

## Troubleshooting

**No "Setup code" line in the log.** The backend may still be installing the agent CLIs: follow its log with
`logs -f cruise-service` and wait for the setup banner. If an account already exists, there is no code: sign in at
<http://localhost:3000>.

**The setup code is refused.** A restart makes a new code. Run the `grep` again and use the last line.

**Port 3000 is taken.** Set `UI_PORT=3100` (or any free port) and `FRONTEND_URL=http://localhost:3100` in `.env`, then
run `up -d`.

**"The agent CLIs could not be installed".** The backend could not reach the npm registry. The portal starts anyway,
but agent sessions fail until a restart installs the CLIs: fix the network, then
`docker compose -f docker/quickstart/docker-compose.yml restart cruise-service`.

**The backend restarts or is killed.** Usually memory: give Docker more (Docker Desktop → Settings → Resources), or
close other containers.

**Something else.** The backend's log says what went wrong in plain words; most problems are explained there. The
[user guide](../cruise-ui/src/features/delivery/delivery-guide.md#7-when-something-goes-wrong) has a chapter on failed
tasks.
