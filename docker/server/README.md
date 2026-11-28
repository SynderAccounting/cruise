# Cruise on one server

`docker-compose.yml` here runs the portal on one Docker host, and a Cloudflare tunnel when `COMPOSE_PROFILES=tunnel`.
The database is the server's own, set up once and kept apart from the deploys. `.github/workflows/ci.yml`
deploys it: on a push to `main` it builds both images from source alongside the checks and pushes them to the
repository's GHCR; once every check has passed it runs `deploy.sh` on the server over SSH.

## The server

- Docker with the compose plugin, and a user in the `docker` group whose uid and gid match `APP_UID`/`APP_GID`
  (1000 by default): the portal runs as that user and owns `./repos`.
- The deployment directory (`~/deployment` unless `DEPLOY_DIR` says otherwise) holds `.env`, which you write once and
  keep up to date by hand; the workflow brings the rest — `docker-compose.yml`, `deploy.sh`, `seccomp-sessions.json` —
  and `deploy.sh` writes `.env.release`. `./repos` is data: back it up, never let a deploy delete it.
- Nothing has to listen publicly: the tunnel dials out, and `cruise-ui` is published on loopback only (`UI_PORT`,
  8081 by default) for checks on the server itself.
- The session sandbox shares the containers' network. Keep the containers off any private network the server is on,
  off the cloud's metadata address and off the host itself with the host's firewall (`DOCKER-USER` and `INPUT` rules
  that match the Docker bridges).

## The database

PostgreSQL 18 (or newer), running on the server before the first deploy, with a database and a user of the portal's
own. The portal reaches it as `DB_HOST:DB_PORT` over an external Docker network, `DB_NETWORK` (`cruise-db` by
default), so the database can be a container on that network, e.g. one started from its own compose file:

```yaml
name: cruise-db
services:
  postgres:
    image: postgres:18
    container_name: cruise-postgres          # DB_HOST
    env_file: .env                           # POSTGRES_DB, POSTGRES_USER, POSTGRES_PASSWORD
    volumes: ["./data:/var/lib/postgresql"]
    ports: ["127.0.0.1:5432:5432"]           # an operator's SSH tunnel only
    networks: [db]
    restart: unless-stopped
networks:
  db:
    name: cruise-db
```

The deploys never stop, recreate or delete it.

## `.env`

| Variable | |
|---|---|
| `DB_HOST`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD` | the database (required); `DB_PORT` defaults to 5432, `DB_SSLMODE` to `prefer`, `DB_NETWORK` to `cruise-db` |
| `JWT_SECRET` | at least 32 bytes; signs the sign-in tokens |
| `DATA_ENCRYPTION_KEY` | the stored secrets' key (`openssl rand -base64 32`), required; it must never change (`EncryptionService`) |
| `SPRING_PROFILES_ACTIVE` | `production` |
| `FRONTEND_URL` | the public address, e.g. `https://cruise.example.com` |
| `ALLOWED_EMAIL_DOMAINS` | who may sign in: a comma list of email domains; any account when it is not set |
| `GOOGLE_*`, `GITHUB_SIGN_IN_*`, `ATLASSIAN_SIGN_IN_*` | the sign-in clients you use |
| `COMPOSE_PROFILES`, `CLOUDFLARE_TUNNEL_TOKEN` | `tunnel` and the tunnel's connector token to serve the public address |
| `MEM_LIMIT` | the portal's memory limit, shared with every build its agents run |

Start without the tunnel profile to try a release on the server first: a second connector on the same tunnel shares its
traffic with the first.

## The GitHub side

1. An environment, e.g. `production`, with a deployment branch rule for `main` and required reviewers if you want each
   deploy approved.
2. In it, the secrets `TARGET_HOST`, `TARGET_USER`, for a server on a private network `BASTION_HOST`, `BASTION_USER`,
   `DEPLOY_SSH_KEY`: a private key that the bastion's user and the server's user both accept, and
   `DEPLOY_KNOWN_HOSTS`: the `ssh-keyscan` lines of the bastion and the server (host keys are pinned). Keep the hosts and
   users secrets, not variables: run logs show variables, and a public repository's logs are public. Optionally the
   variables `DEPLOY_DIR` and `DEPLOY_HEALTH_URL` (e.g. `https://cruise.example.com/actuator/health`).
3. The repository variable `DEPLOY_ENVIRONMENT` set to the environment's name. Without it the workflow does nothing.

The images are pushed as `ghcr.io/<owner>/<repository>-backend` and `-frontend`, tagged with the commit. The deploy
job logs the server into GHCR with the run's own token for the pull and logs it out again, so private packages work.

## Rollback

A deploy only ever ships the head of `main` (a manual run included), so roll back on the server:
`bash deploy.sh ghcr.io/<owner>/<repository>-backend:<sha> ghcr.io/<owner>/<repository>-frontend:<sha>` after a
`docker login ghcr.io` — the previous release's images stay on the server for two days. Or revert the commit on `main`.
