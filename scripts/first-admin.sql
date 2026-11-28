-- The first platform administrator of a new installation, in SQL.
--
-- A fresh database holds no account and sign-up is closed. The portal's own way in is its setup page, /setup: while no
-- account exists, its start writes a one-time setup code to its log, and the page takes that code with the administrator's
-- address and password. This file is the other way, for an installation that prefers SQL: whoever set the database up
-- makes the first administrator with the statement below. Start the portal once first — its start builds the tables —
-- then run this file with the administrator's address and a password of 12 to 64 characters:
--
--   read -rs PASSWORD
--   psql "$DATABASE_URL" -v email=admin@example.com -v password="$PASSWORD" -f scripts/first-admin.sql
--
-- With the portal's own compose file the database is a container:
--
--   docker compose exec -T postgres psql -U cruise -d cruise \
--       -v email=admin@example.com -v password="$PASSWORD" < scripts/first-admin.sql
--
-- In any other client, put the two values in place of :'email' and :'password', each in single quotes.
--
-- The address must be one the server lets in (ALLOWED_EMAIL_DOMAINS). The portal keeps a bcrypt hash of a password, never
-- the password itself: crypt() makes that hash, and it comes with pgcrypto, an extension every PostgreSQL ships. An address
-- that has an account already is refused, and nothing changes. Then sign in with the address and the password: Platform
-- admin opens sign-up, makes organizations and makes other administrators.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

WITH account AS (
    INSERT INTO users (email, password, enabled, auth_provider, email_verified_at)
    VALUES (lower(:'email'), crypt(:'password', gen_salt('bf', 10)), true, 'LOCAL', now())
    RETURNING id
)
INSERT INTO user_roles (user_id, role_id)
SELECT account.id, roles.id FROM account, roles WHERE roles.name IN ('ADMIN', 'USER');
