# Deployment plan

The last open item of Phase 4 ([MODERNIZATION_PLAN.md](MODERNIZATION_PLAN.md), "Deployment"):
run the shared server for others. Everything needed to run it exists since P4.6
([PHASE4_PLAN.md](PHASE4_PLAN.md)): the image, the Compose stack with PostgreSQL 16 and Caddy,
the backup script and the restore guide ([README, "Run your own server"](../README.md#run-your-own-server)).
This plan covers what is left: hardening in the repository, a release that contains it, and the
owner's steps on the host.

**Deploying stays an owner action.** Nothing in this repository creates a server, changes DNS,
pushes an image or holds a credential. Milestones marked *owner* are done by the owner with
their own accounts; the others are pull requests, reviewed and merged as before.

## Decisions

1. **Hosting: one Linux VPS running `deploy/compose.yaml`.** CI builds the image and starts this
   stack's database, migrations and server whenever `deploy/`, the modules, the POMs or the
   wrapper change (`.github/workflows/deploy-config.yml`), and it keeps the two database roles
   with the migrations as a separate step. CI does **not** start Caddy (it needs a real domain):
   Caddy, the certificate (ACME) and the redirect to HTTPS are first exercised on the host (D4,
   D6). The Render and Fly.io examples stay examples.
2. **Size:** 2 vCPU and 4 GB RAM recommended, 2 GB at least (the host builds the image with
   Maven). Disk: 40 GB or more.
3. **Region:** close to the users; it is also where the personal data is kept (owner's choice).
4. **Version:** a release tag, never `master`. The first deployment uses the release that
   contains D1–D3 (planned as 1.1.1, see D5).
5. **Map tiles:** a provider with a browser key restricted to the site's domain (MapTiler is the
   example in `deploy/.env.example`; Stadia Maps or Thunderforest work as well). OpenStreetMap's
   own tile servers are not allowed for a public site.

Still open, for the owner: the provider, the region, the domain and the tile provider.

## Milestones

### D1 — Log limits for the Compose stack

**Why:** `deploy/compose.yaml` sets no logging options, so Docker's default `json-file` logs
grow without limit; Caddy writes one JSON line per request.

**Work**
- Every service gets the `json-file` driver with `max-size` and `max-file` (one YAML anchor),
  e.g. 10 MB × 5 files per container.
- README ("Run your own server"): the limits, and how to read the logs
  (`docker compose logs`).
- CI (`deploy-config.yml`): the rendered `docker compose --profile backup config` has the
  limits on every service (`backup` is in a profile, so a plain `config` lists only four).

**Acceptance:** `docker compose --profile backup config` shows the options on all five
services; the CI check fails if one is missing.

### D2 — Pinned base images and Dependabot

**Why:** the images are pinned by tag only (`eclipse-temurin:…`, `postgres:16`, `caddy:2`), so
a rebuild can pick up a different image, and nothing proposes security updates.

**Work**
- Pin every base image by tag **and** digest: both stages of `deploy/Dockerfile`, and
  `postgres:16` and `caddy:2` in `compose.yaml` (the services `db`, `backup` and `caddy`).
- `.github/dependabot.yml`, weekly, with grouped minor and patch updates, so that updates
  arrive as pull requests that CI checks:
  - `docker`, directory `/deploy`: the Dockerfile's two stages;
  - `docker-compose`, directory `/deploy`: the `image:` lines of `compose.yaml` (`postgres:16`
    for `db` and `backup`, `caddy:2`);
  - `github-actions` and `maven`.
- README: how updates arrive, and how they reach the host (below and D4).

**How security fixes reach the host.** With digests, and with the host running only release
tags, fixes to PostgreSQL, Caddy and Temurin reach the site only through a new release; the
host's automatic updates (D4) cover the operating system, not the containers. So: a patch
release soon after a merged Dependabot base-image update that fixes a security issue, and
otherwise at least one release a month while base-image updates are waiting. The owner then
follows the update steps (D4 step 7). Without this cadence the pins would leave the site less
patched than the unpinned tags did.

**Acceptance:** no base image without a digest (a CI check); the image builds and the stack
starts in CI; Dependabot's configuration is valid for both `docker` and `docker-compose` (and
the other two ecosystems); the cadence is in the README.

### D3 — Privacy notice

**Why:** the site keeps personal data, and the README's Privacy section is about the desktop
app only:
- the server's database: usernames, e-mail addresses and the other profile fields, report
  locations, and the client address of security log events (365 days by default);
- Caddy's access log: one line per request with the client address, path and user agent, kept
  until log rotation drops it (after D1 a size bound, e.g. 5 × 10 MB per container, not a
  number of days);
- backups: `CWC_BACKUP_KEEP` dumps on the host (default 14) and the off-site copies, kept as
  long as D4 step 4 says. Data of a deleted account stays in them until they age out.

**Work**
- A **Privacy** page in the web client (`/privacy`), reachable without signing in, linked from
  the sign-in and registration pages and from the page footer. It lists everything above, why
  and for how long, from the server's real settings where it has them (the security log's
  retention, the session lifetimes, the session cookie), and names the operator. It says what
  deleting an account removes and what it keeps (an account is soft-deleted and its reports are
  kept).
- Settings: `CWC_OPERATOR_NAME` and `CWC_OPERATOR_CONTACT` (shown on the page; the server warns
  at start-up while they are empty), `CWC_PRIVACY_BACKUP_RETENTION` (a sentence on how long
  backups and their copies are kept, shown on the page), and `CWC_PRIVACY_URL`: when it is set,
  `/privacy` redirects to the operator's own notice (https only).
- Desktop app, server mode: the registration page links to `<server>/privacy` (no API change,
  so `openapi.json` stays as it is).
- `deploy/.env.example` and the README's settings tables.
- Tests: the page renders without signing in, under the strict Content-Security-Policy, with
  the configured values; the links; `CWC_PRIVACY_URL` (https only).

**Acceptance:** the page is reachable signed out and states the configured retention; the
browser tests cover it. The page describes what the software does; it is not legal advice, and
the operator decides whether it is enough for where they run it.

### D4 — Deployment runbook

**Work:** `docs/DEPLOYMENT.md`, step by step for one VPS:
1. The host: SSH keys only (no password login), a firewall that only lets in 22, 80 and 443
   (and 443/udp for HTTP/3), automatic security updates, Docker Engine and Compose v2 from
   Docker's repository, Docker started at boot. Ports published by Docker bypass UFW's rules
   (harmless here: only Caddy publishes 80 and 443, but worth knowing). Swap on a 2 GB host,
   because the image build runs next to PostgreSQL and the server.
2. DNS `A`/`AAAA` records, then the README's quick start from a release tag
   (`git checkout vX.Y.Z`), the tile settings and the operator settings (D3; required:
   `CWC_OPERATOR_NAME`, `CWC_OPERATOR_CONTACT` and `CWC_PRIVACY_BACKUP_RETENTION`, the last
   the same period as the off-site copies in step 4). The server sends
   HSTS from its first HTTPS answer, so the domain is committed to HTTPS from then on.
3. Checks after the first start: the services' states, the migrate and server logs, the first
   administrator, sign-in from a browser and from the desktop app. CI never starts Caddy, so
   check it here: Caddy's log shows the certificate obtained, `http://` redirects to
   `https://`, and `/actuator/health` answers 404 from outside.
4. Backups: the nightly cron line, a copy to another machine or object storage (the copy is
   encrypted, and the host's credentials cannot delete or replace copies: object lock in
   compliance mode, see [DEPLOYMENT.md](DEPLOYMENT.md) 4.2), and how long the
   copies are kept (the same period as `CWC_PRIVACY_BACKUP_RETENTION`, D3). The copy's
   credentials and encryption key live only on the host and in the owner's password manager,
   never in `deploy/.env.example` or the repository.
5. The restore drill on the host, into `cwc_restore_test` ([deploy/RESTORE.md](../deploy/RESTORE.md)).
6. Monitoring: an outside uptime check on `https://<domain>/api/v1/auth/csrf` (the
   `/actuator` endpoints are not served to the internet), disk space, and the certificate
   authority's e-mails.
7. Updates: back up, `git fetch --tags`, `git checkout vX.Y.Z`, `docker compose up -d --build`,
   the checks again; and how to go back (the older tag; restore if a migration ran). When:
   every release, which brings the base-image security fixes too (D2's cadence: soon after a
   security fix, otherwise at least monthly while updates are waiting). The README's
   "Updates" paragraph (today `git pull`) changes to the same tag-based steps.

**Acceptance:** a reviewer can follow it from an empty VPS to a running site without the chat.

### D5 — Release 1.1.1

The release process from the README ("Releasing"): CHANGELOG section with D1–D4 (and the
image-build cache, if the optional item below lands first), the owner pushes the tag, then the
next snapshot version.

### D6 — First deployment (*owner*)

The owner follows `docs/DEPLOYMENT.md` with the 1.1.1 tag: creates the VPS and the DNS records,
starts the stack, creates the first administrator, turns on the nightly backups and the copy,
runs the restore drill on the host, and sets up the uptime check. Caddy, the certificate and
the redirect are checked here for the first time (D4 step 3). If existing desktop databases are
to move to the site, `import-sqlite` runs now, `--dry-run` first, before the site is announced.
Help with each step (reading logs, checking settings) can come from a session, but it never
gets access to the host or the accounts.

**Acceptance:** the site answers over HTTPS with a valid certificate, `http://` redirects, and
`/actuator` is 404 from outside; a browser and the desktop app (Connect to a server…) can
register, sign in and file a report; `/privacy` names the operator and states the backup
retention; a backup exists on another machine; the restore drill passed on the host.

### D7 — Launch

- `MODERNIZATION_PLAN.md`: tick "Deployment", then the Phase 4 box.
- README: the site's address for people who want to use it (if the owner wants it published).
- Optional, a later release: the desktop app suggests the site's address under
  **Connect to a server…**.

### Optional

- The image build in `deploy-config.yml` has no cache or retries; the v1.1.0 tag run failed
  once on a Docker Hub pull. A BuildKit cache and a retried pull would make it steadier; best
  before D5, so that the 1.1.1 tag run is steadier too.
