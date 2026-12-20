# Phase 4: shared server — decisions and implementation plan

Phase 4 turns the app from a single-computer desktop program into a shared service:
reports filed by one person are seen by everyone. This document records the decisions
taken, the target architecture and the milestones, each with its acceptance checklist.
The status of each milestone is tracked in [MODERNIZATION_PLAN.md](MODERNIZATION_PLAN.md).

The decisions below were confirmed on 2026-11-20.

## 1. Decisions

1. **Clients: one API, two clients, desktop first.**
   - Build the server API first.
   - The JavaFX desktop app then gets a **"Server" mode** (P4.3). It keeps **"This computer only"** (today's local SQLite mode).
   - The **web client** comes later, as P4.7.
2. **Backend: Spring Boot 4.2** (Java 21 runtime; code at Java 17 level so `cwc-core` is shared).
   - Spring MVC and **Spring Security**.
   - **Spring JDBC `JdbcClient`**: explicit SQL, no JPA. The server implements the core repository interfaces.
   - **Flyway** migrations, HikariCP, Actuator health.
   - **PostgreSQL 16.** Locations are plain latitude/longitude columns with B-tree indexes. History uses a bounding-box pre-filter, then the core's exact great-circle filter.
   - PostGIS is not used.
3. **Authentication: opaque server-side sessions** (no JWT); details in §3.4.
   - Web: cookie plus CSRF token. Desktop: Bearer token kept in memory.
   - Ban, delete, password change and logout delete sessions, so the next request is 401.
   - Throttling: per-account lockout (the existing `LockoutPolicy`) plus per-IP token buckets.
4. **Hosting: decide later.** P4.6 prepares:
   - a portable **Dockerfile**;
   - **Docker Compose** (server, postgres:16, **Caddy** for automatic HTTPS);
   - **example** `render.yaml` and `fly.toml`;
   - a backup script.

   **Nothing is deployed by the project itself.** Deploying needs the owner's hosting
   account and credentials.
5. **Existing local data:** local mode stays separate, with no sync. An admin `import-sqlite` command (P4.5) loads a desktop database into the server.

Rejected alternatives are summarised in Appendix A.

## 2. Versions and environment notes

- **Spring Boot 4.2.0** (baseline Java 17). Its BOM pins Flyway 12.11.0, pgJDBC 42.7.14,
  Jackson 3.1.8, Testcontainers 2.0.5, Caffeine 3.3.1 and JUnit 6.1.3. Further libraries:
  bucket4j_jdk17-core 8.22.0 and springdoc-openapi 3.2.1.
  - **Confirmed at P4.1** against the 4.2.0 BOM. One change from planning: springdoc-openapi
    **3.2.1** instead of 3.2.0, because 3.2.1 is the release built against Spring Boot 4.2.0
    (3.2.0 targets 4.1).
  - `cwc-server` uses JUnit 6.1.3 and surefire/failsafe 3.6.1, as pinned by Spring Boot;
    `cwc-core` and `cwc-desktop` keep the root pom's JUnit 5 and surefire versions.
- **PostgreSQL 16.** The extensions `cube`, `earthdistance` and `pgcrypto` are enough;
  **PostGIS is not required.**
- **Docker is optional for development.** Integration tests take a database URL
  (`CWC_TEST_DB_URL`) and only fall back to Testcontainers when a Docker daemon is
  available (§3.6).
- **Embedded PostgreSQL (zonky) is not used:** its `initdb` refuses to run as root, which
  is how many CI and container builds run.
- **Web client tests (P4.7)** use Playwright with an installed Chrome and Node 22.
- **Offline builds:** the multi-module build of P4.0 needs no plugins beyond the ones the
  single-module build already used, so `./mvnw -o` keeps working once the cache is warm.

## 3. Architecture (target)

### 3.1 Modules

```
pom.xml            parent (packaging pom): versions, pluginManagement, enforcer, modules
cwc-core/          plain Java: domain, validation, permissions, services, repository interfaces,
                   in-memory repositories, security (hashing, lockout), BoundingBox. No JavaFX,
                   no JDBC driver; the compiler allows only the java.base and java.logging modules.
cwc-desktop/       JavaFX app, SQLite repositories (local mode), approximate location (model.geo),
                   map JSON (model.map), resources (FXML, CSS, web/map, geo table)
cwc-server/        (P4.1+) Spring Boot, package server.*: auth (sessions, password change), web
                   (controllers, filters, headers, errors, rate limits), reports (ReportsService,
                   DenialThrottle), persistence (Postgres repositories over JdbcClient), cli
                   (create-admin), config; Flyway migrations in db/migration (V1 accounts and
                   sessions, V2 reports); later (P4.7) the web client pages and static assets
deploy/            (P4.6) Dockerfile, compose.yaml, Caddyfile, render.yaml, fly.toml examples, backup.sh
```

**Dependency rules**
- `cwc-desktop` → `cwc-core`
- `cwc-server` → `cwc-core`
- `cwc-server` never depends on `cwc-desktop` at runtime; only its tests use cwc-desktop's persistence code (test scope, every transitive dependency excluded) to write desktop databases for the `import-sqlite` tests. Nothing from cwc-desktop is in the server jar.

### 3.2 Service seams (P4.3)

- Client interfaces in `cwc-desktop`, package `model.client` (not in the core, which may only
  use `java.base` and `java.logging`):
  - `Backend` (local or remote), with `AuthClient`, `ProfileClient`, `SourceReportClient` and
    `PurityReportClient` (reports and history);
  - `AdminClient` and `SecurityLogClient` (P4.4).
  - The **local** implementation (`LocalBackend`) wraps today's services on the `AppContext`.
  - The **remote** implementation (`model.remote.RemoteBackend`) uses `java.net.http` with the
    session token.
- `fxapp.Main` picks one by mode: the sign-in page's choice, remembered in `app_settings`, or
  `-Dcwc.server.url`. The local `AppContext` stays open in both modes for this computer's own
  settings.
- The server is authoritative for permissions. The desktop uses the shared `Permission` matrix only to hide navigation.

### 3.3 Data model (PostgreSQL, Flyway)

**`accounts`** (stable ids; usernames can be reused after a delete, but reports keep their link)
- `id uuid PK default gen_random_uuid()`
- `username`
- `username_key`, unique `WHERE deleted_at IS NULL`
- `account_type` CHECK
- `password_hash` (the same PBKDF2 format as the desktop, so imports keep passwords)
- `first_name`, `last_name`, `email`, `phone`, `address`
- `banned`
- `created_at timestamptz default now()`
- `deleted_at` (soft delete; personal fields cleared)

**`sessions`**
- `id`
- `token_hash bytea UNIQUE` (SHA-256 of a 256-bit random token)
- `account_id` FK `ON DELETE CASCADE`
- `client` web|desktop
- `created_at`, `last_seen_at`, `expires_at`
- `ip inet`
- `user_agent`

**`login_failures`** `(username_key, occurred_at)`
- Failed logins of the last day, written in the same transaction as their `security_log`
  row. The lockout counts failures from here.
- Pruned daily, together with expired sessions.

**`source_reports`** (V2)
- `number integer PK CHECK (number > 0)`. This is the stable id.
  - It is **not** an identity column: a new report gets the highest number + 1 under a
    transaction-scoped `pg_advisory_xact_lock`, one lock per kind.
  - So numbers start at 1 per kind, as on the desktop and in the core repository contract,
    and have no gaps.
  - They also become visible in number order, so keyset paging by `after` never skips a
    report whose transaction commits late. An identity column would leave gaps on rollback,
    and could commit out of order.
- `reporter_id uuid NULL` FK to `accounts`. Deletes are soft, so a deleted account's id
  stays on its old reports.
- `reporter_name`: the username when the report was filed.
- `reported_at timestamptz`: the server clock.
- `latitude`, `longitude` double precision, with the same CHECK ranges as SQLite.
- `water_type`, `water_condition`: CHECKs with the exact enum names.
- Indexes `(latitude, longitude)`, `(reported_at)` and `(reporter_id)`.

**`purity_reports`** (V2)
- The same pattern, numbered separately, plus `overall_condition` and the PPM CHECKs
  (0 to 1,000,000).
- Indexes `(latitude, longitude)`, `(reported_at, latitude, longitude)` and `(reporter_id)`.

**`security_log`**
- `id bigint identity`
- `occurred_at timestamptz` (the server clock)
- `event_type` CHECK: the core types plus `PASSWORD_CHANGED`, `SESSION_REVOKED`,
  `RATE_LIMITED` and `IMPORTED`.
- `actor_id`, `actor_name`, `subject_id`, `subject_name`
- `ip inet`
- `detail`
- **Append-only triggers** on UPDATE, DELETE and TRUNCATE. DELETE and TRUNCATE are allowed
  only when `current_setting('cwc.retention_job', true) = 'on'`, which only
  `security_log_retain` (V5, `SECURITY DEFINER`, called by the nightly job) sets for its own
  delete, never for events younger than 30 days. Default retention is 365 days (at least 30).
  Since P4.6 the server runs as a runtime role with only INSERT (no `id`) and SELECT on the
  log; only the migration role, which owns the table, could drop the triggers (§P4.6).

**`revoked_sessions`** (V3)
- `token_hash` PK, `account_id`, `reason` (banned, deleted, password_changed, signed_out),
  `revoked_at`.
- Ban, delete, a password change (the other sessions) and admin sign-out keep the hashes of
  the tokens they end, so that a request with such a token gets a 401 that says why.
- Lifting a ban forgets its reasons. Rows are pruned after 30 days.

Also **`app_settings`** (key/value, V1). **`imports`** (V4, P4.5): one row per committed
`import-sqlite` run with the file's SHA-256 (not unique: `--force` records a file again), the
file name, time, options, whether it was forced, and the report's counts as JSON.

### 3.4 Security model

**Sessions**

| Client | Transport | Idle expiry | Absolute expiry |
|---|---|---|---|
| Web | cookie `__Host-cwc_session` (HttpOnly, Secure, SameSite=Lax) plus a CSRF token in the `X-CSRF-TOKEN` header (never a URL or form parameter) | 30 min | 12 h |
| Desktop | `Authorization: Bearer` (no cookie, no CSRF); token in memory only | 14 days | 30 days |

- A request is a desktop request if it has an `Authorization` header or `X-CWC-Client: desktop`.
  Cookies never authenticate desktop requests, and a web token is not accepted as Bearer (nor
  the reverse).
- **Revocation:** logout, ban, delete, password change (the other sessions) and admin "sign out
  everywhere" (P4.4) delete the account's sessions. Ban and delete do it in the same SQL
  statement; a password change in the same transaction. Except for logout, the ended tokens'
  hashes are kept with the reason (`revoked_sessions`). A later request with one gets 401 with
  the reason's message and `"reason": banned | deleted | password_changed | signed_out`. A
  logged-out, expired or unknown token gets the plain "You need to log in".
- The role and account are re-read from the database on every request.

**Throttling**
- **Per-account lockout:** 5 failures in 15 minutes lock for 15 minutes (the existing
  `LockoutPolicy`, worked out from the security log). A wrong current password on
  `/auth/password` counts as a failure.
- **Limits in memory** (bucket4j):
  - login and password change: 10/min per client address;
  - register: 5/h per client address;
  - report creation: 30/min per account;
  - IPv6 addresses count by their /64.
- Over a limit: 429 with `Retry-After`. The first refusal of an episode is a `RATE_LIMITED`
  event.
- The client IP is taken from `X-Forwarded-For` only when the request comes from a configured
  trusted proxy (`CWC_TRUSTED_PROXIES`). Spring Boot's own forwarded-header handling is off
  (`server.forward-headers-strategy=none`), also on detected cloud platforms.

**Authorization:** reuse `Permission`/`AccountType` and `AccessControl`.
- Anonymous and banned requests get 401 (a banned account has no sessions).
- A denial gets 403 and writes a `PERMISSION_DENIED` event with the IP.
- On the report endpoints, a denial is recorded once per account, permission and minute; the
  first suppressed one adds one `RATE_LIMITED` row (`server.reports.DenialThrottle`).

**Validation**
- Reuse core `Validation`, `GeoPoint` and `BoundingBox`.
- Request bodies are limited to 16 KB by the first servlet filter, which reads at most that
  much of any body. Form bodies are never parsed.
- JSON is strict:
  - unknown and duplicate fields are rejected;
  - numbers or booleans where text is expected are rejected, and so is text where a number is
    expected;
  - enums must be exactly the constant's name: same case, no surrounding whitespace, no
    numbers. Enums are also written by name.
- Text fields: at most 200 characters, with no control characters and no U+2028/U+2029.
- Errors use RFC 9457 `application/problem+json`. A 404 does not echo the path.

**Web headers** (P4.1 sets them for every response, including errors, firewall rejections and
the 413 of the body limit; P4.7 relies on them)
- **Strict CSP:** `default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: <tile origin>; connect-src 'self' <tile origin>; frame-ancestors 'none'; base-uri 'none'; form-action 'self'; object-src 'none'`
  (since P4.7a: `default-src 'none'`, and the tile origin comes from `CWC_TILE_URL`, exactly
  one scheme, host and port, never a wildcard; `data:` is for Leaflet's empty tile image)
- **HSTS** on every response while secure cookies are on (production runs behind a TLS proxy).
- `nosniff`; `Referrer-Policy: same-origin`; `X-Frame-Options: DENY`; `Permissions-Policy: geolocation=(self), camera=(), microphone=()`; `Cache-Control: no-store`

**Admin bootstrap** (server-side): `java -jar cwc-server.jar create-admin --id <id> --email <address> [--first-name <name>] [--last-name <name>]`.
- The password comes from `CWC_ADMIN_PASSWORD_FILE`, or from stdin: asked twice without echo
  on a terminal, otherwise the first line.
- It works only while no admin exists; exit codes are 0 created, 1 refused, 2 usage.
- It never echoes or logs the password.

**Secrets:** only in environment variables or files; never committed; never logged (no passwords, tokens or request bodies).

**Location:** no server endpoint and no server-side IP lookup.
- The desktop keeps its client-side feature.
- The web client (P4.7) uses browser geolocation with consent, falling back to the browser time zone.

### 3.5 API (`/api/v1`, JSON)

**The authoritative contract is the generated [`docs/api/openapi.json`](api/openapi.json).**
The tables below summarise it, and the build fails if the document is out of date. Field names
are exact, and enum values are the core constant names (`User`, `Well`, `Potable`, `Safe`,
`Virus`, ...).

**Auth**

| Method | Path | Body → response |
|---|---|---|
| POST | `/auth/register` | `{username, accountType: User\|Worker\|Manager, firstName, lastName, email, password}` → 201 `{account, expiresAt}`. Desktop clients (`X-CWC-Client: desktop`) also get `token`; web clients get the cookie instead. Admin is never accepted (400); a taken username is 409. |
| POST | `/auth/login` | `{username, password}` → 200 `{account, expiresAt[, token]}`. Otherwise 401 with the core's message (generic "Invalid log in. Please try again", banned, or the lockout message), or 429. |
| POST | `/auth/logout` | → 204 |
| (any) | — | A 401 on a request with a token whose session the server ended carries `reason` (see §3.4); the desktop app shows its `detail` on the sign-in page. |
| GET | `/auth/me` | → `account`: `{id, username, accountType, permissions[], firstName, lastName, email, phone, address}` |
| POST | `/auth/password` | `{currentPassword, newPassword}` → 204; signs out the account's other sessions. A wrong current password is 400 and counts towards the lockout. |
| GET | `/auth/csrf` | → `{headerName, token}`; web clients fetch a new one after logging in or out. |

**Profile**

| Method | Path | Body → response |
|---|---|---|
| PATCH | `/me` | `{firstName?, lastName?, email?, phone?, address?}` (a missing field keeps its value) → `account` |

**Reports and history** (permissions as in the core matrix: see the README's "Roles and permissions")

| Method | Path | Body or query → response |
|---|---|---|
| POST | `/source-reports` | `{latitude, longitude, waterType, waterCondition}` → 201 + `Location`, report |
| GET | `/source-reports` | `?bbox=minLat,minLon,maxLat,maxLon&after=<number>&limit=<1..500, default 100>` → `{items: [report], nextAfter}` |
| GET | `/source-reports/{number}` | → report, or 404 |
| POST | `/purity-reports` | `{latitude, longitude, overallCondition, virusPpm, contaminantPpm}` → 201 + `Location`, report |
| GET | `/purity-reports` | same query parameters as source reports → `{items, nextAfter}` |
| GET | `/purity-reports/{number}` | → report, or 404 |
| GET | `/purity-history` | `?lat&lon&radiusKm&year&metric=Virus\|Contaminant&zone=<time zone id, default UTC>` → `{latitude, longitude, radiusKm, year, metric, zone, count, months: [{month: 1..12, average, reports}]}` |

- **Reports** carry `number`, `reporter` (the username when filed), `reporterId` (the account
  id, kept after the account is deleted; null if unknown) and `reportedAt` (the server clock),
  plus the coordinates and the kind's own fields: `waterType`, `waterCondition` for source
  reports; `overallCondition`, `virusPpm`, `contaminantPpm` for purity reports.
- **Lists** are ascending by number. `nextAfter` is the `after` for the next page and null on
  the last page. A `bbox` with minLon > maxLon crosses the 180th meridian. `after` and
  `{number}` take the whole int range; larger values are 400.
- **History:** the same numbers as the desktop chart: reports within `radiusKm` (great-circle
  distance) of the location, filed in `year`, averaged per calendar month of `zone`. Months
  without reports are left out, and `count` is the total of `reports`. The database first
  narrows the year's reports to `BoundingBox.around(center, radiusKm)`.

**Admin** (`MANAGE_USERS`; built in P4.4; 403 for other accounts, 404 for an unknown,
deleted or malformed id, 409 for the administrator's own account or a ban state that does not
apply)

| Method | Path | Notes |
|---|---|---|
| GET | `/admin/accounts` | `?after&limit` (keyset on the username key, limit 1–200, default 50) |
| POST | `/admin/accounts/{id}/ban` | revokes sessions |
| POST | `/admin/accounts/{id}/unban` | |
| DELETE | `/admin/accounts/{id}` | soft delete + revoke |
| POST | `/admin/accounts/{id}/sessions/revoke` | reason `signed_out`; returns `{revoked}` |
| GET | `/admin/security-log` | `?before=<id>&limit≤200` (newest first, keyset) |

**Ops**
- `/actuator/health/liveness`, and `/actuator/health/readiness`, which is DOWN while the
  database does not answer.
- `/v3/api-docs` is off unless `CWC_OPENAPI_ENABLED=true`. The document is generated by a
  test into `docs/api/openapi.json`, and CI fails if it changes without being committed.

### 3.6 Testing strategy

- **Existing tests** (656 before P4.0): they keep their names and move with their classes. P4.0 proves this by comparing the set of surefire test-case names (`class#method`) before and after the split.
- **Default `./mvnw verify` stays hermetic:**
  - core and desktop unit tests;
  - the whole server over real HTTP on a random port, with in-memory repositories (test sources,
    `server.support`) instead of PostgreSQL;
  - the same scenario classes (`AuthApiScenarios`, `ReportsApiScenarios`) also run against
    PostgreSQL as `*IT`;
  - security tests (CSRF, headers, 401/403, body limit, forwarded headers);
  - rate limits and lockout with a fake clock.
- **Integration tests** (Maven failsafe, profile `-Pit`) run against real PostgreSQL 16. The test helper `server.support.TestDatabase` picks the database in this order:
  1. `CWC_TEST_DB_URL`;
  2. Testcontainers, if a Docker daemon exists;
  3. otherwise a clear failure.
- **Where the database comes from:**
  - **CI:** GitHub Actions `services: postgres:16`.
  - **Local development without Docker:** start a local PostgreSQL 16 cluster (Debian/Ubuntu
    shown), then create the test role and database.

    ```
    pg_ctlcluster 16 main start
    runuser -u postgres -- psql -c "create role cwc_test login password 'test'" -c "create database cwc_test owner cwc_test"
    export CWC_TEST_DB_URL=jdbc:postgresql://localhost:5432/cwc_test?user=cwc_test&password=test
    ```

    Stop the cluster afterwards.
- **No H2, no zonky:** H2 behaves differently from PostgreSQL (triggers, partial indexes, `inet`, identity columns), and zonky's `initdb` refuses to run as root.
- **Repository contract tests:** the core's abstract `*RepositoryContract` tests (shipped in the core test-jar since P4.0) run against in-memory, SQLite and Postgres.
- **API tests:**
  - every endpoint × every role (User, Worker, Manager, Admin, anonymous, banned);
  - validation;
  - paging;
  - **history parity** with core `PurityReportService.monthlyAverages` on random data, including the antimeridian and the poles;
  - `EXPLAIN` shows index use.
- **Contract and end-to-end tests:**
  - the desktop remote client is tested against a stub JDK `HttpServer` replaying recorded responses;
  - one end-to-end test runs the real server (random port, real Postgres) with the headless desktop remote client: two users, a shared report, ban revokes the session.
- **Desktop UI checks** (screenshot, flow, map, navigation-guard, CSP, error, keyboard and location checks, run against the real app under Xvfb) keep passing in local mode. A remote-mode flow check is added in P4.3.
- **P4.7:** Playwright with the installed Chrome, plus axe accessibility checks.

## 4. Milestones

Each milestone is shippable and reviewable on its own. Every one ends with `./mvnw -B verify` green.

### P4.0 — Multi-module split, no behaviour change

Start from a clean tree.

#### P4.0.1 Classification rules

Packages are unchanged: no class is renamed and no import changes. The same package (`model.persistence`) may now live in both jars. That is legal on the classpath, and the app is not a JPMS module.

**To `cwc-core`**

| Main sources | Tests |
|---|---|
| `src/main/java/model/*.java` (every file directly in `model/`: Account, AccountSummary, AccountType, Admin, GeoPoint, Manager, MonthlyAverage, Permission, PurityHistory, PurityMetric, Report, ReportField, User, Validation, WaterPurity*, WaterSource*, Worker) | `src/test/java/model/*Test.java` (Account, GeoPoint, PermissionMatrix, Validation, WaterPurityReport, WaterSourceReport) |
| `model/security/**` | `model/security/**` |
| `model/service/**` | `model/service/**` |
| `model/persistence/`: AccountRepository, DataAccessException, DuplicateKeyException, PurityReportRepository, ReportRepository, SecurityLogRepository, SettingsRepository, InMemoryAccountRepository, InMemoryPurityReportRepository, InMemoryReportRepository, InMemorySecurityLogRepository, InMemorySettingsRepository | `model/persistence/InMemory*Test.java` and all `*RepositoryContract.java` |
| | `testutil/**` (MutableClock, FailingSecurityLogRepository) |

**To `cwc-desktop`** (everything else)

| Main | Tests |
|---|---|
| `fxapp/**`, `controller/**` | `fxapp/AppContextTest` |
| `model/geo/**`, `model/map/**` (client-side features) | `model/geo/**`, `model/map/**` |
| `model/persistence/DatabaseLocation.java`, `model/persistence/Sqlite*.java` | `model/persistence/Sqlite*Test.java`, `model/persistence/DatabaseLocationTest.java` |
| **all of `src/main/resources/`**: view, css, web (incl. Leaflet), geo | |

**Rule for files added later**
- **New top-level `model/*.java` files go to core.** If one needs JavaFX, SQLite, `model.geo` or `model.map`, that is a design error: move the dependency, do not move the file.
- **New `model/persistence` files:** interfaces and in-memory implementations go to core; SQLite goes to desktop.
- **Anything under `fxapp/`, `controller/`, `model/geo/`, `model/map/` or `resources/`** goes to desktop.
- **Dependency check** (run it on the tree being split, before moving):

  ```
  grep -l "Sqlite\|DatabaseLocation\|model\.geo\|model\.map\|javafx\|java\.sql\|org\.sqlite" <core files>
  ```

  It must list only `model/Account.java` (fixed in P4.0.2), and the same check on core tests must list nothing.

**How to move:** `git mv` only (run from the repository root on a clean tree), so history follows every file. Afterwards `src/` must be empty and is removed. The result is pure renames (R100), with `Account.java` as the one edited rename.

**Path references to update** (text only)
- README: the "Map and network", "Look and feel" and "Project layout" sections reference `src/main/...`; these become `cwc-desktop/src/main/...` or `cwc-core/src/main/...`.
- `tools/gen-zone-coordinates.py`: docstring and usage now write to `cwc-desktop/src/main/resources/geo/zone-coordinates.tsv`.
- `docs/MODERNIZATION_PLAN.md`: the Phase 0 note can stay as history; add the P4.0 status line.
- `.gitignore`: `target/` already matches nested `cwc-*/target/`; make that explicit with a comment.

#### P4.0.2 Remove JavaFX from `model.Account` (the only code change)

Exact edit:
- Delete the imports `javafx.beans.property.SimpleStringProperty` and `javafx.beans.property.StringProperty`.
- Replace `private final StringProperty fname = new SimpleStringProperty();`, and the same for `lname`, `email`, `phone` and `address`, with `private String fname;` and so on.
- In the constructor and `updateProfile`, replace `this.x.set(v)` with `this.x = v`, keeping the existing `phone == null ? "" : phone` defaulting.
- In the getters, replace `return x.get();` with `return x;`.

**Why controllers don't break:** the properties were private and no `xxxProperty()` accessor existed. A grep of `controller/`, `fxapp/` and `model/` found no use. The public API (`getFname()`…`getAddress()`, `updateProfile`, `create`, `getId`, `getIdKey`, permissions) is unchanged.

**Thread-safety:** unchanged. `StringProperty` gave no synchronisation either. `Account` objects stay confined to the thread that uses them; the server builds its own instances per request.

#### P4.0.3 POM structure

**Root `pom.xml`**
- `edu.cwc:clean-water-crowdsourcing-parent:${revision}` (the version is set once in the parent; see the README "Releasing" note), packaging `pom`, `<modules>cwc-core, cwc-desktop</modules>`.
- **Properties:** encoding, `maven.compiler.release=17`, every library and plugin version (javafx, junit, sqlite-jdbc, atlantafx with its pin comment, ikonli, all plugin versions).
- **`dependencyManagement`:**
  - `cwc-core` (`${project.version}`);
  - the `cwc-core` test-jar (`<type>test-jar</type>`, scope test);
  - `junit-jupiter`.
- **`pluginManagement`:** clean, install, deploy, compiler, resources, surefire and jar with their versions, plus `javafx-maven-plugin` configured with `<skip>true</skip><mainClass>none</mainClass>`.
  - **Why:** `javafx:run` invoked from the root then no-ops in the parent and in core, instead of failing with "parameters 'mainClass' … missing".
- **`build/plugins`:** `maven-enforcer-plugin` (`requireMavenVersion [3.6.3,)`, `requireJavaVersion [17,)`, plus `<dependencyConvergence/>`), inherited by both modules.

**`cwc-core/pom.xml`**
- Parent as above; artifactId `cwc-core`.
- Only dependency: `junit-jupiter`, scope test.
- An enforcer execution `core-stays-plain-java` with `bannedDependencies` excluding `org.openjfx`, `io.github.mkpaz`, `org.kordamp.ikonli` and `org.xerial`. Adding `javafx-base` to core must fail `validate` with `BannedDependencies failed`.
- `maven-jar-plugin` goal `test-jar`, which publishes the contract tests and testutil to the desktop tests.

**`cwc-desktop/pom.xml`**
- Parent as above; artifactId `cwc-desktop`.
- **App properties moved here** from the old root: `main.class=fxapp.Main`, `cwc.db.path`, `cwc.bootstrapAdmin`, `cwc.geo.url=default`, with their comments.
- **Dependencies:**
  - `cwc-core`;
  - javafx-controls, javafx-fxml, javafx-web;
  - atlantafx-base, with the existing javafx-controls exclusion and its comment;
  - ikonli-javafx and ikonli-material2-pack;
  - sqlite-jdbc;
  - junit-jupiter (test);
  - the `cwc-core` test-jar (test).
- **`javafx-maven-plugin` (only here):** `<skip>false</skip>`, `<mainClass>${main.class}</mainClass>`, and the three `-D` options as today.

**Maven Wrapper:** `.mvn/`, `mvnw` and `mvnw.cmd` stay at the root, unchanged. `./mvnw` builds all modules.

**Commands**

| Task | Command |
|---|---|
| Build and test everything | `./mvnw verify` |
| Run the app | `./mvnw -pl cwc-desktop -am compile javafx:run` (accepts `-Dcwc.db.path=…`, `-Dcwc.geo.url=…`, `-Dcwc.bootstrapAdmin=…`) |
| Core tests only | `./mvnw -pl cwc-core test` |

- **Run the app:** from a clean tree it compiles core and desktop and runs the app. Nothing is installed into `~/.m2`.
- Plain `./mvnw javafx:run` from the root no longer works: the reactor would need `-am`. The README documents the command above.

#### P4.0.4 CI workflow (`.github/workflows/ci.yml`)

- The root `mvn -B verify` already builds both modules. Change it to `./mvnw -B verify` so the wrapper-pinned Maven is used.
- Add a step that uploads `**/target/surefire-reports/` on failure (`actions/upload-artifact@v4`, `if: failure()`).
- JDK 17 setup and the Maven cache stay.
- No other jobs until P4.1.

#### P4.0.5 Tools outside the build

Tools that run the desktop app from compiled classes (UI checks, screenshot scripts) need
two path changes:

- App classes move from `target/classes` to `cwc-desktop/target/classes`; the packaged app
  jar is `cwc-desktop/target/cwc-desktop-<version>.jar`.
- The core classes come from `cwc-core/target/cwc-core-<version>.jar`, which is on the
  desktop's dependency classpath. Generate that classpath with

  ```
  ./mvnw -B -q -pl cwc-desktop -am package -DskipTests dependency:build-classpath -Dmdep.outputFile=<file>
  ```

  It must be `package`, not `compile`: the desktop's test-scope dependency on the core
  test-jar must exist, or `build-classpath` fails with "Could not find artifact
  edu.cwc:cwc-core:jar:tests".

#### P4.0.6 Acceptance checklist for P4.0

1. `./mvnw -B clean verify` is green, and the test total is unchanged: core + desktop = the single-module total before the split.
2. **Test identity:** after `./mvnw test` on the trees before and after the split, the sorted lists of surefire test cases (`class#method`, from `**/surefire-reports/TEST-*.xml`) are **identical**.
3. **History:** `git show -M --name-status` lists only `R100` renames, plus `R0xx` for `Account.java`, plus added `cwc-core/pom.xml` and `cwc-desktop/pom.xml`, plus modified `pom.xml`, README, the tool, CI and docs. `git log --follow` on a moved file shows its old history.
4. **Core purity:**
   - `grep -rn "import javafx\|java\.awt\|javax\.swing\|java\.sql\|org\.sqlite" cwc-core/src` finds nothing;
   - the enforcer `bannedDependencies` rule is active (a reviewer can prove it by temporarily adding `javafx-base` to core: `validate` fails);
   - `dependencyConvergence` passes.
5. `./mvnw -pl cwc-desktop -am compile javafx:run` starts the app from a clean tree. `-Dcwc.db.path`, `-Dcwc.geo.url` and `-Dcwc.bootstrapAdmin` still work. Nothing is written to `~/.m2/repository/edu`.
6. **No behaviour change:** all desktop UI checks pass with the new classpath (P4.0.5); screenshots match the pre-split screenshots (spot-check the map, a form and the admin pages).
7. **Docs:** the README build and run commands and the project-layout section are updated; the tool path is updated; CI uses `./mvnw` and uploads reports on failure.
8. The only Java source edit is `Account.java` (P4.0.2): `git diff -M --stat` shows no other `.java` content change.

### P4.1 — Server skeleton and authentication

**Status: done** (commits P4.1a–P4.1d). Notes on how it was built:
- **Lockout** reuses the core `AuthService` unchanged, so it is worked out from the security log
  as on the desktop. `login_failures` holds the failed logins of the last day (written in the
  same transaction as the log entry, pruned daily) and answers the failure counts.
- **Ban and delete** revoke the account's sessions in the same SQL statement
  (`ServerAccountRepository`); the admin endpoints (P4.4) call them by account id.
- **Extra event type** `PASSWORD_CHANGED`, next to `SESSION_REVOKED`, `RATE_LIMITED` and
  `IMPORTED`. These server-only types are not added to the core's `SecurityEventType`, so the
  desktop's SQLite schema is unchanged.
- **Other additions:** `PATCH /me` (profile) is already in P4.1. The `imports` table comes with
  P4.5.
- **CSRF:** login and registration from a browser need the CSRF token as well.
- **HSTS** is sent on every response while secure cookies are on, because the server runs behind
  a TLS proxy.
- **The release workflow** builds only `cwc-desktop` and `cwc-core`.
- **Review follow-ups (P4.1e):**
  - The 16 KB body limit is the first servlet filter. It reads at most 16 KB + 1 of any body,
    form bodies are never parsed, and the form-content filter is off.
  - `server.forward-headers-strategy=none`, so only `CWC_TRUSTED_PROXIES` decides about
    `X-Forwarded-For`, also on detected cloud platforms.
  - Impossible login usernames get the generic 401 without reaching the log, and the core
    `AuthService` cleans the ids it logs.
  - JSON: duplicate fields and number or boolean coercion to text are rejected.
  - The CSRF token is accepted from the header only.
  - Firewall rejections and 404s are problem responses with the security headers (the 404
    without echoing the path).
  - Readiness includes the database.
  - Password and profile changes go by account id.
  - A wrong current password counts towards the lockout.
  - IPv6 rate limits apply per /64.

**Work**
- `cwc-server`: Spring Boot 4.2 parent BOM imported in the module via `dependencyManagement`; the root stays a plain parent.
- Flyway V1: `accounts`, `sessions`, `login_failures`, `security_log`, `app_settings`.
- Auth endpoints and `/me`; sessions and throttling per §3.4.
- `create-admin` command; security headers; problem+json; health; generated OpenAPI.
- `-Pit` integration tests per §3.6.

**Acceptance**
1. Register/login/logout.
2. A wrong password gives the generic message.
3. The 6th failure locks for 15 minutes.
4. The 11th login per minute from one IP gives 429 with `Retry-After`.
5. A logged-out token gets 401.
6. `/auth/password` revokes the other sessions.
7. A banned or deleted account's existing session gets 401 on its next request.
8. The DB holds only the token hash (search the DB for the raw token: nothing found).
9. `create-admin` works once, then refuses. Captured logs contain no password and no token.
10. Security headers are on every response, and CSRF is enforced for cookie sessions.
11. `./mvnw verify` (hermetic) and `./mvnw -Pit verify` (against PG) are both green. The CI job uses `services: postgres:16`.
12. `cwc-core` can only use the `java.base` and `java.logging` JDK modules (compiler `--limit-modules` or a test that scans its imports), so the server never depends on desktop or JDBC code through core.

### P4.2 — Reports and history API

**Status: done** (commits P4.2a–P4.2c). Notes on how it was built:
- **Report numbers** are `integer` primary keys, not identity columns. As on the desktop and in
  the core repository contract, a new report gets the highest number + 1, under a transaction
  advisory lock per kind. Numbers therefore have no gaps and become visible in number order,
  so keyset paging (`after`) never skips a report that commits late.
- **Pre-filter:** the bounding box comes from the new core `model.BoundingBox`. `around()` is
  open in longitude when a pole is inside the circle and wraps at the 180th meridian. The exact
  filter is the core's `PurityReportService.monthlyAverages`.
- **API details:**
  - `metric` takes the core enum names, `Virus` or `Contaminant`.
  - The history response is `{latitude, longitude, radiusKm, year, metric, zone, count,
    months: [{month 1–12, average, reports}]}`, with `zone` defaulting to UTC.
  - Lists answer `{items, nextAfter}`.
  - Reports include `reporterId` next to the `reporter` name snapshot.
- **Limit:** new reports are limited to 30 per minute per account, as §3.4 says.
- **EXPLAIN on 50,000 rows:** both the bounding-box lists and the history pre-filter use the
  `(latitude, longitude)` index; the planner prefers it to `(reported_at, latitude, longitude)`
  for small boxes.
- **Review follow-ups (P4.2d):**
  - Enums are written by constant name (`metric: "Virus"`), so a response value can be sent back
    as it is.
  - Permission denials are still refused every time. They are recorded once per account,
    permission and minute, plus one `RATE_LIMITED` row for the rest, so a loop of forbidden
    requests cannot fill the security log.
  - `after` and `{number}` take the whole int range; a larger value is 400.
- **Later optimisation:** the history loads the year's candidates inside the bounding box into
  memory before the exact check. That is fine at this scale; stream the rows (or aggregate per
  month in SQL after a distance pre-check) if a year's candidates grow large.

**Work**
- Flyway V2: report tables and indexes.
- Create, list (bounding box plus keyset paging) and get endpoints.
- History with the bounding-box pre-filter.
- Permission enforcement and auditing.

**Acceptance**
1. The role × endpoint matrix is all green, including anonymous and banned.
2. History parity holds on at least 200 random cases (antimeridian, poles).
3. Report numbers are monotonic.
4. Reporter id plus name snapshot: deleting an account keeps its reports.
5. `EXPLAIN` uses the indexes.
6. Body-limit, unknown-field and enum tests.

### P4.3 — Desktop "Server" mode

**Status: done** (commits P4.3a–P4.3e). Notes on how it was built:
- **Interfaces in `cwc-desktop`, not in core.** They live in `model.client` (`Backend` with
  `AuthClient`, `ProfileClient`, `SourceReportClient`, `PurityReportClient`). `LocalBackend`
  wraps the core services exactly as before; `model.remote.RemoteBackend` talks to the API over
  `java.net.http`.
  - The remote client cannot live in the core, which is limited to `java.base` and
    `java.logging`.
  - `AdminClient` and `SecurityLogClient` came with P4.4; until then the admin pages were
    refused in server mode.
- **No new dependency.** JSON is parsed with the app's own strict `model.geo.JsonReader` and
  written by a small builder that never turns a password into a `String`.
- **Connection:**
  - the system proxy (`ProxySelector.getDefault()`);
  - a 5 s connect timeout and one 15 s deadline for the whole request (answer body included),
    and no redirects;
  - the `X-CWC-Client: desktop` marker and the Bearer token, held in memory only.
- **Mode choice:** a "Reports are kept" choice on the sign-in page. The URL is checked like the
  geo URL (https, or http on loopback). Mode and URL are remembered in `app_settings`, and
  `-Dcwc.server.url` overrides them.
- **401:** back to sign-in with the server's reason. For the ban message the server keeps the
  hashes of revoked tokens with the reason (V3 `revoked_sessions`, commit P4.3a) and puts the
  reason in the 401 (`reason`: banned/deleted/password_changed/signed_out).
- **Offline:** a banner above the page with **Retry**. Pages that already catch storage errors
  show the reason, and the user stays signed in.
- **Password change** is a server-mode section on the profile page. Local mode has no password
  change, as before.
- **Report numbers:** the report forms show "New", because the server assigns the number.
- **Requests off the UI thread:** in server mode, lists, report details, the history, filing a
  report, profile saves, sign-in, registration, password change and logout all run in the
  background; the pages show "Loading…" or keep their form until the answer arrives. Local mode
  stays synchronous, as before.
- **Review follow-ups (P4.3d):**
  - **One deadline per request, body included:** 15 s. `HttpRequest.timeout` only covered the
    headers, so a server or proxy that stalled the body could hang the app. A timeout is shown
    as the offline banner.
  - **Stricter server address:** no empty, `.` or `..` path segments (a leading `//` would name
    another host), no %-escapes in the path, port 1–65535. The base URL is built without
    `resolve`, and every request URL is checked to stay on the configured scheme, host and port.
  - **Lists:** `nextAfter` must move forward, and a list may have at most 200,000 reports.
- **Re-review follow-ups (P4.3e):**
  - **Late answers after a session ended are dropped:** `Main.load` notes the session when a
    request starts. Signing out, the server ending the session, choosing another server,
    closing the app and signing in again all start a new one, and an answer from an earlier
    session calls neither callback. A shell is never built without a signed-in account
    (`showPage` shows the sign-in page instead). A report's details open only over the map
    page they were asked from, and only while signed in.
  - **Moving on while a report is being filed:** the confirmation still shows, but the app only
    returns to the map if the form is still the page shown.
  - **Local mode errors:** only the errors the pages explain (wrong input, no permission, the
    database failed) are shown on the page. Any other exception is a bug and is thrown on, as
    before.
  - **Busy buttons:** while a report is being filed, its Submit button is disabled and says
    "Sending…". The profile's Save and the history's Show buttons are disabled while their
    request runs, and the server choice is locked while signing in.
- **Follow-ups (the first two were done in P4.4):**
  - **Events from an old connection:** `Main.serverEvents` is shared by every connection, so after a
    mode switch an old connection's late "unavailable" or 401 (e.g. a sign-out still running after
    `closeBackend`'s 2 s wait) can show the offline banner over, or end, a new local session.
    Unlikely and harmless to data. Fix: give each connection its own events object that drops
    events unless its backend is still the current one; at the same time, have
    `ServerConnection` clear the token on a 401 only if it is still the token that request
    used (today this is safe only because all requests share one background thread).
  - **One background thread:** a stalled request (up to 15 s) delays the next one, e.g. a local
    sign-in right after switching away from a stalled server. Consider an executor per backend.
  - **No confirmation for a report filed just before signing out:** the report is filed but the
    toast is dropped with the old session. Acceptable; revisit with the web client. (P4.7b: the
    web client confirms on the new report's page, `?filed=1`; the desktop is unchanged.)

**Work**
- The client interfaces from §3.2: local and remote implementations.
- A mode choice on the sign-in page: "This computer only" / "Server: <url>". The URL comes from `-Dcwc.server.url` or is remembered in `app_settings`; only `https://` URLs, or `http://` on loopback.
- On 401: back to sign-in with a message. Offline: a clear banner.

**Acceptance**
1. All local-mode harnesses are unchanged and passing.
2. A new remote-mode flow check against a local server:
   - two desktop instances (alice, max): alice's report appears for max after a refresh;
   - the admin bans alice, and her next action returns her to sign-in with the ban message;
   - the token never touches disk (scan the local database and the home directory).
3. Contract tests against recorded responses pass.

> Since P4.4 the flow check bans and unbans alice through the admin API (administrator
> instance `ada`); before that it used the same SQL statement as `JdbcAccountRepository.setBanned`.
> Like the local-mode harnesses, the flow check runs outside the repo (Xvfb, a local server).

### P4.4 — Admin and security log over the API

**Work**
- Accounts list, ban, unban, delete, revoke sessions.
- Security log keyset paging.
- Nightly retention job.
- Desktop admin screens work in server mode ("Load older" paging).
- The P4.3 follow-ups: events per connection, token cleared on a 401 only if unchanged, executor per backend.

**Acceptance**
1. An admin cannot ban or delete themselves.
2. Retention deletes only events older than N days, and only from the job; a manual `DELETE` fails.
3. Paging has no duplicates or gaps under concurrent inserts.
4. Every admin action is logged with actor id and IP.

**Status: done** (commits P4.4a–P4.4f). Notes on how it was built:
- **Persistence (P4.4a):** `ServerAccountRepository` gained a keyset page by username key
  (byte-wise, `collate "C"`), ban/unban and soft delete by account id, and an advisory
  administration lock. Ban and delete reuse the P4.1 statements, which now also report how many
  sessions ended. Admin events record actor id, subject id and client address
  (`ServerEventLog.Party`).
- **No gaps when paging the log:** every insert into `security_log` first takes a
  transaction-scoped advisory lock, so rows commit in id order and a reader paging with
  `before` never misses a row that commits late. An IT with six concurrent writers (holding
  their rows uncommitted for a while) checks every walk from the newest page down against the
  table; without the lock it finds gaps.
- **Retention:** folded into the nightly `MaintenanceJob` (03:17, `cwc.maintenance.cron`) with
  the existing prunes; each step runs on its own. `cwc.security-log.retention-days` (default
  365, at least 1; `CWC_SECURITY_LOG_RETENTION_DAYS`). The delete runs in a transaction of its
  own (`REQUIRES_NEW`) that sets `cwc.retention_job` with `set_config(..., true)`, so the
  setting ends with it; an IT on one shared connection shows a manual `DELETE`, `TRUNCATE` and
  `UPDATE` still fail before and after the job. Since P4.6: at least 30, and the job deletes
  through `security_log_retain` (see P4.6).
- **API (P4.4b):** `AdminService` checks `MANAGE_USERS` (denials are logged and throttled as
  elsewhere), refuses self-actions with the core's messages (409), then takes the
  administration lock, checks the administrator again (still active, unbanned, Admin) and acts.
  So two administrators cannot ban or delete each other at the same moment (an IT races them).
  **One usable administrator always remains** because administrators cannot ban, delete or sign
  out their own account (409), and the acting administrator is checked again under the lock.
  There is no separate "last admin" rule (neither in the core nor on the server): one
  administrator can still delete or ban every other administrator, by design.
  `already banned` / `not banned` are 409; an unknown, deleted or malformed id is 404.
  Events: `ACCOUNT_BANNED`, `ACCOUNT_UNBANNED`, `ACCOUNT_DELETED` (core types) and
  `SESSION_REVOKED` (server type), with "N session(s) signed out" in the detail.
- **Review follow-ups (P4.4f):**
  - **Permission first:** every admin handler checks `MANAGE_USERS` before it looks at its
    path or query parameters, so other accounts get 403 (recorded and throttled like the other
    denials) even for a malformed id or a bad `limit`, `after` or `before`; only
    administrators get 400 or 404.
  - **No invisible characters in new usernames:** the core's `Validation.isValidNewId` refuses
    Unicode format characters (category Cf: bidi controls such as U+202E, zero-width space and
    joiners, the byte order mark) and control characters at registration and administrator
    creation, on the desktop and on the server (400 with
    `Validation.MSG_INVISIBLE_ID`). Login and loading use the old rule, so existing accounts
    with such names still sign in. The desktop's admin tables, confirmations and security log
    view show such characters spelled out (`<U+202E>`).
- **Password change no longer logs a login (P4.4c):** it used the core's `authenticate`,
  which records `LOGIN_SUCCESS`. The core now has `AuthService.verifyPassword`, with the same
  lockout, failure counting and ban rules but no success event. (The other P4.1 question, the
  profile update, already goes by the session's account id on the server.)
- **Desktop (P4.4d):** `model.client.AdminClient` and `SecurityLogClient` with local and
  remote implementations. Locally each is one page of the core services, so the pages look as
  before. On a server the accounts page loads 100 at a time ("Load more") and offers "Sign out
  everywhere"; the security log loads 100 at a time ("Load older") and shows the client address.
  Rows of the log are `model.client.LogEntry` (type kept as text, so server-only types show
  with readable labels). The remote client remembers the server's account ids from the lists;
  404 and 409 become messages on the page, 403 a permission denial. All requests go through
  `Main.load` (session-generation guard). Contract tests use responses recorded from the real
  admin API.
- **P4.3 follow-ups:**
  - **Events per connection:** each server connection gets its own events object, which drops
    an event on the UI thread unless that connection's backend is still the current one.
  - **Token cleared only if unchanged:** on a 401, `ServerConnection` forgets the token (and
    tells the app) only if it is still the token that request carried, by compare-and-set; a
    late refusal of an earlier session leaves a newer one alone (contract test).
  - **Executor per backend:** each backend gets its own single background thread, so its
    requests stay in order (a sign-out always runs before the next sign-in). Choosing another
    backend queues the old one's sign-out after its pending work and shuts its thread down, so
    a stalled server no longer delays the new backend. Work queued for an old backend is
    skipped (neither callback runs) instead of running against the new one.
  - Still open: no confirmation for a report filed just before signing out (unchanged).
- **Open follow-up:** a way to make another account an administrator on a server (an admin
  endpoint or a `create-admin --additional` command, logged). Until then a second administrator
  can only be made by SQL or through the P4.5 import (`import-sqlite --include-admins`).
- **Open follow-up:** show invisible characters spelled out (`Tables.revealInvisible`) in the
  report lists' reporter column and the other places outside the admin pages that show a
  username. Only accounts created before the P4.4f rule can have such a name.
- **Remote flow check:** alice is now banned and unbanned through the API by an administrator
  instance (`ada`), which also signs bob out everywhere (he returns to sign-in with the
  signed-out message) and pages a security log of 160 events with "Load older" while the others
  write events: strictly newest first, no duplicates, no gaps.

### P4.5 — SQLite import

**Work:** `import-sqlite <file> [--dry-run] [--on-conflict=skip|rename|merge-by-email] [--force]`.

**Acceptance**
1. Importing a seeded desktop database gives the expected counts.
2. Imported users log in with their old passwords.
3. A clash produces a rename report.
4. Re-import is refused without `--force`.
5. The dry run writes no rows (sequence numbers may be used up).

**Status: done** (commits P4.5a–P4.5d; review fixes P4.5e–P4.5k). Notes on how it was built:

- **The file is copied first** (`PrivateCopy`, review fix P4.5f): the original must be a
  regular file (`NOFOLLOW_LINKS`; links, folders, devices and pipes are refused at once instead
  of stalling the command) of at most 1 GiB without a pending `-journal`/`-wal`; it is copied
  once into a new owner-only temporary directory, hashed while copying, and the copy is what is
  opened, imported and recorded, so a file changing during the import can no longer be recorded
  under the hash of other bytes (which would let a later re-import through). The copy is deleted
  afterwards, also after a failure.
- **Copy clean-up and the open** (review fix P4.5j): a shutdown hook, registered as soon as the
  private directory exists and removed by `close()`, deletes the copy when the JVM stops on
  TERM, INT or HUP (both run the same synchronized, run-once deletion, so `close()` and the hook
  can race). KILL cannot be caught; the README says what such a leftover is, and each run first
  deletes this user's `cwc-import-*` directories older than a day (not links, owner-only, owned
  by the current user; their entries deleted without following links). After opening the
  original with `NOFOLLOW_LINKS`, its attributes are read again by path and must still be a
  regular file with the file key (device, inode) of the first check, else it is refused as
  replaced. Remaining window: a pipe swapped in between the first check and the open makes the
  open itself wait for a writer, since Java cannot open with `O_NONBLOCK`; that needs write
  access to the file's folder at that instant, and the command can still be stopped.
  Checked live: TERM, INT and HUP during an import left nothing; KILL left one owner-only copy,
  which the next run removed once it was older than a day.
- **Database errors print no row data** (review fix P4.5g): a failed import prints only the
  SQLState, its class and the constraint/table name (parsed from the first line of the message
  only), never PostgreSQL's `Detail: Failing row contains (...)`, which would show password
  hashes and e-mail addresses; the command's datasource also sets
  `logServerErrorDetail=false`, so the driver does not carry the detail at all.
- **Reading the file (untrusted input).** `server.importer.DesktopDatabase`, with sqlite-jdbc
  in `cwc-server` only (the `cwc-core` enforcer ban stays). Before any row is read: the SQLite
  header and the rollback-journal mode (the desktop never uses WAL), no non-empty `-journal` or
  `-wal` next to the file (the desktop app is still open or crashed), opened read-only through a
  `file:` URI (`mode=ro`) with extension loading off, `ATTACH` limited to 0 databases,
  `trusted_schema` off, `query_only` on and a 64 KiB cap on any value SQLite hands over;
  `PRAGMA quick_check`; `user_version` 1 to 3 (0 and newer versions are refused with their own
  message); exactly the tables of that version as plain tables (no views or virtual tables;
  indexes, triggers and SQLite's own tables allowed; triggers cannot fire because nothing is
  written); exactly the expected columns and declared types (`table_xinfo`, so hidden and
  generated columns are refused too).
- **Rows** are streamed, never all loaded. Each text value is selected as `typeof`,
  `octet_length` and the value only when it is small enough, so a 2 MB string is refused
  without being read. Checks: types (a NaN is stored by SQLite as NULL and is refused as
  missing), sizes (200 characters as in the server's tables, 1,000 for the hash), the core's
  username rules including `isValidNewId` (invisible characters), the key matching the
  username, exact enum names, `validateProfile`, phone and address without control characters
  (a NUL would fail PostgreSQL), `banned` 0/1, report numbers in range and not repeated, finite
  coordinates and PPM values through the core's model constructors, report times from 1970 to
  one day after the server clock, and a password hash that `PasswordHasher` can parse (the
  desktop always wrote `pbkdf2-sha256` with 210,000 iterations; Phase 2 briefly allowed up to
  10,000,000, which the server refuses since 2,000,000 is its limit, so such a row is rejected
  with that reason). A bad row becomes a report line, never an exception.
- **All or nothing.** `ImportService` runs everything in one transaction: it first takes an
  import advisory lock and both report number locks (always in that order), checks `imports` for the file's SHA-256, imports, writes the `IMPORTED` event and
  the `imports` row, and for `--dry-run` marks the transaction rollback-only. A refusal, a file
  that fails half-way and any database error roll everything back (exit code 1).
- **Report filing during an import** (review fix P4.5h): filing used to wait for the number
  lock for the whole import while holding a pool connection, so a long import could use up the
  pool and stall the server. It now sets a transaction-local `lock_timeout` of 2.5 s around
  `pg_advisory_xact_lock` (and restores the previous value, in case it runs inside a longer
  transaction); on `55P03` it throws `ServerBusyException`, answered as 503 problem+json with
  `Retry-After: 5` (documented in openapi.json for both POST endpoints). The desktop app shows
  "The server is busy and could not file the report right now. Please try again shortly." (a
  recorded `source-create-503` fixture). The README advises running imports in a quiet period.
- **Decisions.**
  - `skip` (the default) holds back the clashing account's reports too, so a server user is
    never shown as the author of someone else's reports.
  - `rename` takes the first `name-N` (N from 2) that is free on the server and is not the
    username of another account or reporter in the file (the file's account keys and reporter
    names are read in first passes).
  - `merge-by-email` compares addresses stripped and lower-cased and keeps the existing account
    as it is; with another address it falls back to `rename` and says why. Addresses are not
    verified, so it trusts the file.
  - Administrators are skipped (not demoted) without `--include-admins`: importing them as
    ordinary users would hand an account to someone the operator did not choose to import, and
    a skipped account can be imported later with `--force --include-admins`.
  - Reports of accounts deleted on the desktop (a hard delete there) are imported without an
    account, under the reporter's name, as the server keeps reports of deleted accounts; such a
    name with invisible characters is rejected. If the name (ignoring case) belongs to a server
    account, the reports would appear under that account's name (anyone writing the file could
    pick e.g. "admin"): `skip` holds them back, the other modes give the reporter a free
    `name-N`, still without an account (review fix, P4.5e).
  - A report identical to one on the server (reporter name, time to the millisecond, place,
    values) is skipped as a duplicate, which makes `--force` safe with `skip` and
    `merge-by-email`.
  - The desktop's security log is not imported: its events name desktop usernames that may be
    renamed or merged and have no client address, and old events in the middle of the server's
    append-only, id-ordered log would confuse its paging. The desktop file remains the record.
    One `IMPORTED` event (actor `import-sqlite`, never linked to an account even if one has that
    name, new `ServerEventLog.recordByTool`) carries the hash and the counts.
  - Lockout state and sessions are not imported; accounts get the import time as `created_at`.
- **Report.** Usernames (invisible characters spelled out, cut at 60 characters) and reasons,
  never e-mail addresses or hashes; at most 1,000 lines per list plus a count; old to new report
  numbers as ranges. Exit codes 0 / 1 / 2 / 3 (3: imported, but rows were rejected).
- **Tests.** The desktop databases are written by the desktop app's own code (`AppContext`,
  the SQLite repositories and the core services, two hashers for 210,000 and 1,000 iterations):
  `cwc-desktop` is a test dependency of `cwc-server` with every transitive dependency excluded,
  so no JavaFX, no reactor cycle, and nothing from it in the server jar. Hermetic: 24 tests
  (reader: seeded file, versions 1 to 3, not SQLite, other SQLite schemas, damaged and truncated
  files, a pending journal, WAL, hostile account and report values; the rules with an in-memory
  store; the command's arguments, exit codes and output). `ImportSqliteIT` (8 tests, PostgreSQL):
  the five acceptance criteria, sign-in through the API with the desktop passwords, skip,
  rename, merge-by-email, `--include-admins`, `--force`, and a trigger failing the last purity
  report, after which every table count is unchanged.
- **End to end:** a database seeded with the desktop code, imported with the server jar
  (`--dry-run` wrote no rows, the import wrote 5 accounts, 8 reports, 1 `imports` row and 1 event,
  the repeat was refused), then the desktop app in server mode signed in as alice and as root
  with their desktop passwords and saw the imported reports and accounts (dave still banned).
- **Open follow-up:** the stale-copy sweep checks each `cwc-import-*` folder by path and then
  lists it by path again. In a temp folder that is world-writable without the sticky bit (a
  misconfiguration), another user could swap in a symlink in between. Harden it with a
  `SecureDirectoryStream` (check and delete relative to the opened folder), or skip the sweep
  when the temp folder lacks the sticky bit.

### P4.6 — Deployment configuration (nothing deployed)

**Work**
- `deploy/Dockerfile`: multi-stage, `eclipse-temurin:21-jre`, non-root user, `HEALTHCHECK`.
- `deploy/compose.yaml`: server, `postgres:16` with a named volume, `caddy:2` with a Caddyfile for automatic HTTPS for `${CWC_DOMAIN}`.
- `deploy/render.yaml` and `deploy/fly.toml` examples, with comments on which variables and secrets the operator must set.
- `deploy/backup.sh` (`pg_dump` with rotation) and a restore guide.
- README "Run your own server" with an environment-variable table.
- CI: the image build and `docker compose config` validation. A push to a registry happens only if the owner later adds credentials.

- **Database roles (required, from the P4.1 review).** Today the server runs as the role
  that owns the schema, so the security log's append-only triggers only stop accidents:
  that role could drop them. Split it in two:
  - a migration role that owns the tables and runs Flyway (`spring.flyway.user`);
  - a runtime role with only the privileges it needs: `INSERT` and `SELECT` on
    `security_log` (no `UPDATE`, `DELETE` or `TRUNCATE`), and retention through a
    `SECURITY DEFINER` function owned by the migration role.

  Add a test that the runtime role cannot change or delete log rows.

**Acceptance**
1. The image builds in CI.
2. `docker compose config` passes.
3. The restore drill is documented and run against a local PostgreSQL cluster.
4. A secret scan of the repo is clean.
5. "Deploy" is explicitly listed as an **owner action** that needs their hosting account.

**Status: done** (commits P4.6a–P4.6f; review fixes P4.6g–P4.6n). Nothing is deployed; deploying
stays an owner action (decision 4). Notes on how it was built:

- **Two roles.** The migration role owns the database and the tables and runs Flyway; the
  runtime role is what the server, `create-admin` and `import-sqlite` connect as.
  `DatabaseRoles` (a `FlywayConfigurationCustomizer`) gives Flyway the migration credentials
  (`CWC_DB_MIGRATION_USER`, `CWC_DB_MIGRATION_PASSWORD`) while the connection pool uses
  `CWC_DB_USER`. Migrations never create roles (they belong to the cluster): the operator, the
  Compose init script or the CI job does. In two-role mode a `CWC_DB_URL` with `user=` or
  `password=` is refused, because pgjdbc would let the URL override both roles' credentials.
- **Migrations as a separate step** (review fix P4.6g). Whoever migrates holds the owner's
  password, and the owner can drop the log's triggers, so a server that migrates itself would
  carry that password. `java -jar cwc-server.jar migrate` migrates (as the migration role, or
  the single role) and exits; it never connects as the runtime role and does not need its
  password. `CWC_DB_MIGRATIONS=external` (default `on-start`) makes the server run no
  migrations: it refuses `CWC_DB_MIGRATION_USER`/`_PASSWORD`, and its Flyway step
  (`DatabaseRoles` is also the `FlywayMigrationStrategy`) only reads `flyway info` as the
  runtime role, which has `SELECT` on the schema history, and refuses to start, naming the
  versions, while any known migration is pending, outdated or failed (newer ones from a newer
  server are fine). Final review fix (P4.6m): it also refuses a history row deleted from the
  middle (Flyway: ignored), a versioned migration applied from a different file (checksum), a
  version below its own latest that it does not know, and a failed newer one; runtime grants
  from another version are reported once ("the runtime grants differ from this version's").
  Rolling back means running `migrate` of the older version, which rewrites the grants. For the repeatable grants migration to have the same checksum in the
  migrate step and in the server's check, the `runtimeRole` placeholder is now always
  `CWC_DB_USER`, also with one role (the migration then sees the owner and grants nothing).
  Compose runs a `migrate` service (`service_completed_successfully` before the server); the
  Render and Fly examples run `migrate` from the operator's machine before a deploy, because
  both providers give every secret to the whole service, and describe the simpler on-start
  alternative and its risk. `MigrateCommandIT` (4): an unmigrated schema is refused, `migrate`
  without the runtime password brings it to the latest version, the server then starts, and
  refuses again when a version is missing from the history; a tampered history (deleted middle
  row, changed checksum, unknown version, other grants, failed newer version) is refused and a
  successful newer version accepted; migration credentials are refused; `migrate` takes no
  arguments.
- **Grants: a repeatable migration with a placeholder, not default privileges.**
  `R__runtime_grants.sql` revokes everything from the runtime role (`${runtimeRole}`) and grants
  the exact list below. Default privileges were not chosen: they apply per object type to
  future objects only, so they cannot say "INSERT and SELECT on `security_log`, but UPDATE on
  `accounts`", and they would hide the grants from review. Flyway includes placeholder values in
  a repeatable migration's checksum (checked with Flyway 12.11), so the grants are applied again
  whenever the file or the runtime role's name changes. An empty placeholder (one role) makes the
  block a no-op. The grants are what the SQL in `server.persistence.jdbc` uses:
  `accounts` S/I/U; `sessions`, `revoked_sessions`, `app_settings` S/I/U/D; `login_failures`
  S/I/D; `source_reports`, `purity_reports`, `imports` S/I; `security_log` S and I on every
  column except `id` (review fix: no `overriding system value`, so ids keep the true order of
  insertion; the server sets `occurred_at` from its clock, so the runtime role can still write
  a back-dated event, which its id gives away); `USAGE` on the schema (no `CREATE`); `EXECUTE`
  on `security_log_retain`; `SELECT` on `flyway_schema_history` (for the external-migrations
  check). Identity columns need no sequence grant.
- **A former runtime role** (review fix): when `CWC_DB_USER` changes, the grants migration
  revokes everything in the schema from every role that may execute `security_log_retain`
  other than the function's owner, the new runtime role and superusers. Only this migration
  grants that function (`PUBLIC` has no `EXECUTE`), so this finds exactly the former runtime
  roles and leaves the operator's own grants to other roles alone. With one role the migration
  grants and revokes nothing; the README gives the SQL to revoke by hand.
- **Retention through a definer function** (`V5__security_log_retention.sql`):
  `security_log_retain(cutoff timestamptz) returns bigint`, `SECURITY DEFINER`, owned by the
  migration role, `SET search_path = pg_catalog, pg_temp`, the table schema-qualified,
  `EXECUTE` revoked from `PUBLIC` and granted to the runtime role only. It refuses a null cutoff
  and deletes only before `least(cutoff, now() - 30 days)`, so a future or too-recent cutoff
  cannot empty the log; it returns the count. It turns the append-only trigger's switch
  (`cwc.retention_job`) on for its own delete and off again: `ALTER FUNCTION ... SET` with a
  custom setting needs a superuser. The runtime role can set that switch itself, but has no
  `DELETE`, so it gains nothing (tested). `cwc.security-log.retention-days` now has a minimum
  of 30 (was 1), matching the database's floor.
- **Start-up check:** the server warns (never fails) when its role is a superuser, owns
  `security_log` or holds `UPDATE`, `DELETE` or `TRUNCATE` on it.
- **Tests.** `TestDatabase` keeps `CWC_TEST_DB_URL` (the owner) and adds two-role mode with
  `CWC_TEST_DB_RUNTIME_USER`/`_PASSWORD` (Testcontainers always uses two roles); servers under
  test, the commands and the repository ITs run as the runtime role. `DatabaseRolesIT` (5):
  the runtime role cannot `UPDATE`, `DELETE`, `TRUNCATE`, delete after `set_config` of the
  switch, disable or drop the triggers, alter, rename or drop the table, replace the trigger or
  retention function, create tables or set `session_replication_role`, but can insert and read;
  retention through the function works and leaves the switch off; only the owner and the
  runtime role may execute the function (definer, pinned `search_path`); the runtime role's
  table grants are exactly the list above; the start-up check warns only for a privileged role.
  `SecurityLogRetentionIT` adds the 30-day floor (future cutoff, null cutoff).
  `DatabaseRolesTest` (4, hermetic). CI runs the ITs twice (matrix: two roles, one role).
  Review fixes added to `DatabaseRolesIT` (now 6): choosing the id is refused, the column
  grants, read-only schema history, and a former runtime role losing everything while a role
  with the operator's own grant keeps it (predefined roles stand in for both, as the owner may
  not create roles).
- **Image** (`deploy/Dockerfile`): build stage `eclipse-temurin:17.0.16_8-jdk-noble` (the
  project's release) with the wrapper and a BuildKit cache for `~/.m2`; run stage
  `eclipse-temurin:21.0.8_9-jre-noble`, user `cwc` (uid 10001), only the jar (root-owned,
  0444). `HEALTHCHECK` uses bash's `/dev/tcp` against `/actuator/health/liveness` (no curl);
  run by hand against the jar: exit 0 when `UP`, 1 on a 404 or a closed port. `.dockerignore`
  allows only the build files and the three modules (a copy of the context built offline: 3.2 MB,
  one `cwc-server-*.jar`).
- **Compose:** only Caddy publishes 80/443; the server and the database sit on internal
  networks. Caddy has a fixed address on the proxy network, which is the server's
  `CWC_TRUSTED_PROXIES`; Caddy itself trusts no forwarded headers, so a client cannot forge the
  address. Passwords are files in `deploy/secrets` (git-ignored), mounted as Docker secrets
  (`file:` sources; review fix: Compose refuses `environment:`-sourced secrets for a
  `read_only` service). Compose bind-mounts them with the host's owner and mode, and three
  container users read them (`postgres`, uid 10001, root in `backup`), so the folder is 0700 and
  the files 0644; each container mounts only the secrets it needs (the server: the runtime
  role's only). The server reads its file through `spring.config.import=optional:configtree:`
  (new `CWC_SECRETS_DIR`); the init script and `backup.sh` read theirs. The database health
  check uses TCP, so nothing starts before the init script is done. The server's `/tmp` tmpfs allows exec because the SQLite driver of `import-sqlite`
  loads its native library from there.
- **Restore drill (acceptance 3), local PostgreSQL 16 cluster, scratch roles and database:**
  the init script created the two roles and the database; the server jar (two roles, passwords
  from secret files with trailing newlines) migrated V1–V5 and the grants; `create-admin` as
  the runtime role; three users registered and 3 source and 2 purity reports filed (accounts,
  source, purity, security log rows: 4, 3, 2, 6). `backup.sh` three times with
  `CWC_BACKUP_KEEP=2` kept the newest two; wrong settings exit 2; run as the runtime role it
  failed (no access to `flyway_schema_history`) and kept the old backups. Then the server was
  stopped, the database dropped and created empty with the same grants, and the newest backup
  restored as the migration role (`pg_restore --single-transaction`, password from a
  `PGPASSFILE`): exit 0, counts 4, 3, 2, 6 again. After a restart (no migration, no role
  warning) a restored user signed in and listed reports 1–3, the administrator's security log
  showed the events, a new report was accepted (201), and `delete from security_log` as the
  runtime role failed with "permission denied".
  **Re-run after the review fixes** (migrate as a separate step, secret files 0644 in a 0700
  folder): the init script read the files; a server with `CWC_DB_MIGRATIONS=external` refused
  the empty database ("version 1 … is not applied"); `migrate`, without the runtime role's
  password, applied V1–V5 and the grants; the server then started ("Database schema at
  version 5"), `create-admin` ran as the runtime role, two users registered and 3 source and 2
  purity reports were filed (counts 3, 3, 2, 4). The backup as the migration role worked, as
  the runtime role it failed ("permission denied for sequence"). After drop, empty database
  and `pg_restore --single-transaction`: the same counts; `migrate` found nothing to do, the
  server started, a restored user listed reports 1–3, the administrator saw 6 events, a new
  report got 201, and as the runtime role both `delete from security_log` and an insert with
  `overriding system value` failed with "permission denied".
- **Checks run here:** YAML (compose, Render, workflows) and TOML (Fly) parse; shellcheck 0.10.0
  clean on `backup.sh` and the init script (also with `-o all`); gitleaks 8.28.0 (release
  binary, SHA-256 checked) over the history and the working tree: no leaks.
- **Only CI can prove** (no Docker in the development sandbox): the image build and the base
  image tags, `docker compose config`, `caddy validate`, and the stack started from
  `compose.yaml`. The first image job (on 6fafbd2) failed: Compose refuses secrets from
  `environment:` for a `read_only` service. After the review fixes, workflow run 49104414380
  (job `image`, on 5df850d) passed every step: the image built (Temurin tags exist) and runs as
  uid 10001; `docker compose config` refused the empty example settings and passed with
  throwaway secret files, the server getting only `db_password` and no migration settings;
  `caddy validate` passed; db came up healthy (the init script read the secret files),
  `migrate` exited 0 ("Database roles: migrations as cwc_owner, the server as cwc_app",
  "Migrations done … version 5"), the server became healthy ("Database schema at version 5;
  migrations run separately", no role warning, `/run/secrets` holding only `CWC_DB_PASSWORD`);
  `cwc_app` had INSERT (columns) but no DELETE or TRUNCATE on `security_log`; `create-admin`
  and `docker compose run --rm backup` worked in containers. On the same commit the CI workflow
  (run 49104414385: build, secret-scan, ITs with two roles: 136, and one role: 136, 5 skipped)
  passed.
- **Deviations:** the run image is a pinned patch tag of `eclipse-temurin:21-jre`, not the
  floating tag (digest pinning is described in the Dockerfile); `render.yaml` lives in
  `deploy/` (Render takes a Blueprint path); the CI job also starts the database and the server,
  beyond `docker compose config`; the image workflow is path-filtered, so if it is ever made a
  required check, pull requests that do not touch its paths would wait for it.

### P4.7 — Web client

**Status: done** (P4.7a: commits P4.7a1–P4.7a7; P4.7b: commits P4.7b1–P4.7b7). Acceptance
1–4 hold (in Playwright's Chromium, see the deviations). Notes on how P4.7a was built:

- **Pages** (`server.web.pages`): Spring MVC with Thymeleaf. Each page is a shell; its ES
  module (`static/js`) reads `/api/v1`, so the API's permissions, paging, messages and errors
  apply unchanged, and data only reaches the DOM as text (`textContent`, no `innerHTML`). Pages:
  `/signin`, `/register`, `/map`, `/reports/source[/{n}]`, `/reports/purity[/{n}]`,
  `/history` (P4.7b adds `/reports/source/new`, `/reports/purity/new`, `/profile`,
  `/admin/accounts` and `/admin/security-log`). The navigation and the 403 follow the account's permissions; a page denial is
  recorded like an API denial (`DenialThrottle`). Errors on pages are pages (403, 404, 500),
  the API keeps its problem details.
- **Sessions:** a signed-out browser asking for a page is redirected to `/signin`; with a
  session the server ended it adds the revocation reason (`?reason=banned`), with an unknown or
  expired cookie `?reason=expired`. The sign-in page shows only known reasons. A 401 from the
  API in a script does the same. Desktop requests are never redirected.
- **CSRF:** the token is in a `<meta>` element of every page and sent in `X-CSRF-TOKEN` on
  every write, sign-in and sign-out included; a script refreshes it once on a CSRF 403. Found
  and fixed on the way: Spring Security's `CsrfAuthenticationStrategy` cleared the token on
  every authenticated request (so a write right after another request failed); the CSRF
  configuration now uses `NullAuthenticatedSessionStrategy`, and the token is replaced at
  sign-in and sign-out as before (regression test in `AuthApiScenarios`).
- **Map:** the desktop's Leaflet 1.9.4 and time-zone table are copied from cwc-desktop at
  build time (`maven-resources-plugin`), so there is one copy in the repository. Markers and
  legend use the desktop's colours; the attribution is built with DOM calls from the parsed
  `CWC_TILE_ATTRIBUTION`. Markers are not focusable; the panel of reports in view is the
  keyboard (and non-map) way, with **Show on map** opening the popup and focusing its link.
- **Tile provider** (`TileProvider`): `CWC_TILE_URL` (placeholders `{z}`, `{x}`, `{y}`, `{r}`,
  `{key}`; no `{s}`), `CWC_TILE_ATTRIBUTION` (text, entities, `<a href="http(s)://…">` only),
  `CWC_TILE_MAX_ZOOM`, `CWC_TILE_KEY` (a public key, restricted by domain at the provider).
  Unset: OpenStreetMap's tiles with a start-up WARN. Anything else is refused at start-up
  with the variable's name. Replaces `CWC_TILE_HOST`.
- **Location:** browser geolocation only after **Use my location**; fallback (and the start
  view when there are no reports) is the time zone's area from the shared table. No IP lookup.
- **Tests:** hermetic `WebPagesTest` (redirects and reasons, role matrix with denials, 404
  pages, CSP and markup without inline code, assets without a session, CSRF) and
  `TileProviderTest`; `web-e2e/` (Playwright 1.63.0 with its Chromium, axe-core 4.14.1,
  pinned in `package-lock.json`): 27 tests covering each role's flow and the role matrix, a
  banned account, an expired session, lockout and registration errors, the CSP (header,
  markup, the violation listener itself, tiles only from the configured origin), CSRF, a
  keyboard-only flow, axe (wcag2a/aa, wcag21a/aa, best practices; no serious or critical
  findings) and screenshots at 375, 768 and 1440 px without sideways scrolling (and, from
  768 px, no page scrolling on the map). Every test fails on a CSP violation, a console error
  or an uncaught page error. CI: `.github/workflows/web-e2e.yml` (path-filtered).
- **Deviations:** Playwright's own Chromium instead of an installed Chrome (CI installs it
  with `npx playwright install --with-deps chromium` at the lockfile's version); the purity
  history is in P4.7a, not P4.7b; `default-src 'none'` instead of `'self'`; `connect-src`
  also allows the tile origin (Leaflet does not need it, but a provider's vector or JSON
  styles would); static files were served without long-lived caching (`no-store`, as every
  response) until P4.7b1 added versioned asset URLs.
- **Fixed after review (P4.7a7, a P4.1 bug):** a CSRF token of the right length that could
  not be un-masked (bytes that are not UTF-8 afterwards, e.g. a random value or a real token
  with its first character changed) made `POST /api/v1/auth/login`, or any other write, answer
  500 with an ERROR stack trace, without signing in. `HeaderOnlyCsrfTokenRequestHandler` now
  treats it as a missing token: the ordinary 403 problem, a DEBUG line at most (regression
  test in `AuthApiScenarios`, hermetic and -Pit).

Notes on how P4.7b was built:

- **Versioned assets (P4.7b1):** `WebAssets` hashes every file under `static/` when the
  server starts (SHA-256 of the sorted paths and contents, 16 hex digits); pages link
  `/assets/<version>/…`, served with `Cache-Control: max-age=31536000, public, immutable`
  (Spring Security leaves a `Cache-Control` already set alone). Relative module imports and
  `import.meta.url` stay inside the version. Any other version answers 404: one version is
  served at a time, so a page loaded before an upgrade needs a reload; one hash covers all
  files, so any change renews every address. Pages and the API stay `no-store`.
- **Report forms (P4.7b3):** `/reports/source/new` (`SUBMIT_SOURCE_REPORT`) and
  `/reports/purity/new` (`SUBMIT_PURITY_REPORT`), linked from the lists, the map's panel and a
  report's page ("File a purity report here", with its coordinates). The place: latitude and
  longitude fields (the keyboard way), a click on a picker map (the map pages share
  `basemap.js`; longitudes are wrapped into ±180), or **Use my location** (browser position
  only: a time zone's area is far too rough for a report). The API's problems carry only a
  `detail`, so the server puts the core's messages (`model.Validation`) into each field's
  `data-invalid`; the page checks with the same rules (plain decimals only, the ranges,
  required choices) and shows each message at its field (`aria-describedby`, `aria-invalid`,
  focus on the first), and an API message equal to a field's message is shown at that field,
  any other in the form's alert. After filing, the browser goes to the new report's page with
  `?filed=1`, which shows and focuses "Thank you. … has been filed." (the web answer to the
  P4.3 follow-up about a dropped confirmation: the page itself confirms, whatever happens to
  the session afterwards). Reports cannot be edited: the API has no endpoint for it.
- **Profile (P4.7b4):** `/profile` for every account type, linked from the username in the
  header. Details: `GET /api/v1/auth/me`, `PATCH /api/v1/me` (names checked on the page, the
  e-mail address by the API, its message at the field). Password: `POST
  /api/v1/auth/password`; the page checks the new password's rule and the confirmation, the
  API the current password (its message at the field, which is emptied), the lockout and the
  rate limit (in the alert). Success says that the other sessions were signed out.
- **Administration (P4.7b5):** `/admin/accounts` and `/admin/security-log`
  (`MANAGE_USERS`; navigation entries Accounts and Security log). Accounts as cards with
  **Load more**: **Ban** / **Unban**, **Sign out everywhere**, **Delete**. Ban, sign out and
  delete first ask in the account's row (a group with the question, focus on **Cancel**, so
  Enter alone changes nothing; Escape cancels), like the desktop's delete confirmation; unban
  acts at once. The API's 409 and 404 messages appear in the row (role `alert`); one's own
  account has no actions. The security log is a table (horizontally scrollable on phones,
  focusable region) with **Load older** and **Show the newest**, the desktop's event labels
  (passed by the server) and badge colours. Usernames, names and details are text inside
  `<bdi>`, with format and control characters spelled out (`<U+202E>`, as
  `controller.Tables.revealInvisible`). No role change or unlock: the API has neither.
- **Tests:** `WebPagesTest` now also covers the forms (the core's messages in the markup,
  labels, the links per role, `?filed=1`), the profile (messages, the header link, the other
  session ended by a password change), the admin pages (the administrator's id, the event
  labels) and the CSRF token on every new write; the role matrix includes the new pages, with
  denials recorded. `web-e2e/` has 41 tests in two Playwright projects: `reading` (as before,
  plus the new pages in the role matrix, CSP, axe and screenshots, the caching headers, every
  new write refused without the CSRF token, chart labels 12 px on screen at every width) and
  `writing`, which runs after it because it changes data (`tests/writes/`: each role filing,
  the validation messages, API refusals at their field, a refused CSRF token fetched again
  once, keyboard-only filing, the device position, the profile and password change with the
  other session signed out, the lockout through the password form, the administrators'
  actions with their confirmations, refusals and the log, invisible characters spelled out).
  `CWC_E2E_CHROMIUM` lets the tests use an installed Chromium.
- **Deviations:** still Playwright's Chromium, not an installed Chrome (acceptance 1); no
  report editing, role change or unlock (not in the API); the confirmation is an inline panel,
  not a modal dialog; an old asset version answers 404 rather than being kept.

**P4.7b work list** (done in P4.7b1 and P4.7b2, besides the report forms, the profile and
password change, and the administration pages):
- Show usernames inside `<bdi>` (report lists, popups, the header), as the desktop admin
  tables spell out invisible characters, so a name with text-direction characters cannot
  reorder the text around it.
- History chart: axis labels legible at 375 px, and sensible tick values.
- Widen the path filter of `.github/workflows/web-e2e.yml` to all of `cwc-desktop/src/main`
  (the jar is built with `-am`, so any desktop source change can break the build).
- A page for a report number that does not exist answers a real 404 (today: 200, and the
  script says "There is no such report.").
- Versioned asset URLs with long-lived caching (today every response is `no-store`).


**Proposed approach (confirm when P4.7 starts):**
- Server-rendered pages (Spring MVC + Thymeleaf) with small vanilla ES modules.
- The bundled Leaflet and an adapted map.js reading `/api/v1` JSON.
- Cookie sessions with CSRF; the strict CSP from §3.4.
- Browser geolocation with consent, and the time-zone fallback.
- A configurable tile provider: the OSM volunteer tiles are not suitable for a public site; a free-tier key from MapTiler or Stadia, or self-hosting.

**Can be split** into P4.7a (map, lists, details: read-only) and P4.7b (forms, profile, admin).

**Acceptance**
1. Playwright (installed Chrome): the main flows for each role pass, with zero CSP violations and zero console errors.
2. Keyboard and focus checks; axe has no serious issues.
3. Responsive at 375, 768 and 1440 px.
4. The role matrix holds through the UI.

**Follow-ups after Phase 4**
- Email verification and password reset (needs a mail provider).
- Desktop "remember me" through the OS keychain.
- PostGIS and clustering at scale.
- jpackage installers.
- Moderation tools.
- Keep the Temurin base images of `deploy/Dockerfile` patched: pin them by digest and let
  Dependabot (ecosystem `docker`) propose updates, as the Dockerfile's comments describe.
- A parity test for the invisible-character lists: compare the web client's `revealInvisible`
  (`dom.js`, which follows the browser's Unicode data) with `Validation.isInvisible` (the
  JDK's) over every code point, e.g. from a JSON list written by a core test, so a JDK or
  Chromium upgrade cannot make them drift. Only the admin pages' display depends on it; the
  server alone decides which usernames are accepted.

**Review follow-ups, done**
- Invisible letters and symbols in usernames (F2): `Validation.isInvisible(int)` is now the
  one list, used by `isValidNewId` (new usernames) and by `revealInvisible` (desktop
  `controller.Tables`; the web client's `dom.js` has the same list as a regular expression;
  the import report's `ImportText.show` includes it). It holds Unicode categories Cf, Cc, Zl
  and Zp; the rest of Unicode's Default_Ignorable_Code_Point (U+034F combining grapheme
  joiner; the Hangul fillers U+115F, U+1160, U+3164, U+FFA0, which are letters; the Khmer
  inherent vowels U+17B4–U+17B5; the Mongolian variation selectors U+180B–U+180D and U+180F;
  the variation selectors U+FE00–U+FE0F and U+E0100–U+E01EF; the reserved U+2065,
  U+FFF0–U+FFF8 and U+E0000–U+E0FFF); and U+2800 braille pattern blank, a symbol drawn as an
  empty cell. Spaces are refused in every id already. Where the rule applies: registration
  (desktop and API: 400 `MSG_INVISIBLE_ID`), `create-admin`, and `import-sqlite`, which
  refuses such accounts and lists them in its report, as it did for format characters (a
  reporter name without an account is rejected the same way). Existing accounts keep working:
  login and loading still use `isValidId`, so a stored name with U+3164 signs in and edits its
  profile (tests in the core, the API, hermetic and -Pit, and the importer). Checked by
  comparing every code point: the Java and the JavaScript lists match exactly. Consequence: an
  emoji written with the presentation selector U+FE0F (e.g. U+263A U+FE0F) can no longer be
  part of a new username; the emoji alone still can. Other characters that some fonts draw
  blank (e.g. U+1D159, U+16FE4) are not in the list: the rule follows Unicode's
  Default_Ignorable_Code_Point plus U+2800, so it stays testable.
- Self-unban wording (F1): refusing an administrator's unban of their own account said "You
  cannot ban your own account". The core (`AccountService.MSG_CANNOT_UNBAN_SELF`, used by
  `setBanned(…, false)`) and the API (`POST /api/v1/admin/accounts/{id}/unban`, 409) now say
  "You cannot unban your own account". The other self-actions already had their own wording:
  ban "You cannot ban your own account", delete "You cannot delete your own account", sign out
  everywhere "You cannot sign out your own account everywhere; use Log out instead". The
  OpenAPI document names no message texts, so it is unchanged.
- Maven Central rate limits in CI (C1): downloads sometimes failed with HTTP 429 (a Spring
  Boot POM, `maven-failsafe-plugin`). setup-java's `cache: maven` keeps only
  `~/.m2/repository`, under a key the first finishing job saves, with no fallback, so the
  integration-test jobs started without failsafe and any pom change meant a cold start.
  `ci.yml`, `web-e2e.yml` and `release.yml` now use `actions/cache` per job (`~/.m2/repository`
  and `~/.m2/wrapper`), keyed on the poms and the wrapper properties, with restore keys; the
  two integration-test legs share one key, as they download the same things. The project's
  own artifacts (`edu/cwc`) are not cached because no workflow runs `install` (a `!` path
  would not exclude them: actions/cache lists only the top directories and tar recurses).
  A tag run can read only its own and the default branch's caches, so the release key
  (`maven-<os>-release-<arch>-…`, as the two Mac runners need different JavaFX jars) falls
  back to the CI build's cache on Linux; macOS and Windows start cold the first time.
  Caches keep old versions after pom changes; changing the `maven-` prefix (e.g. to
  `maven-v2-`) in every workflow starts them empty. Every workflow sets `MAVEN_ARGS` so the
  resolver retries 429/503 6 times, after 10, 20 … 60 s (default 3 times, after 5, 10, 15 s;
  a `Retry-After` header wins). The Docker image build (`deploy-config.yml`) still downloads
  inside `docker build` without these settings.

## Appendix A — Alternatives considered (not chosen)

- **Clients:** desktop-only REST client (no phone reach, no strict CSP), or web-first with desktop as legacy (rebuild all screens before any sharing). Both were rejected in favour of an API-first approach with desktop first and web later.
- **Backend:** Javalin 7 + Jdbi (smaller, but sessions, CSRF, headers and validation would be hand-rolled); Helidon/Quarkus (fewer examples, native builds add complexity); JPA (it would replace the explicit-SQL repository pattern).
- **Auth:** JWT access and refresh tokens. Revocation needs state anyway, and they add a larger attack surface.
- **Test database:** H2 PostgreSQL mode (behaves differently) and zonky embedded-postgres (its `initdb` refuses to run as root).
- **Hosting**, to be decided later. Rough monthly costs from public pricing at the time of the decision (check current prices):

  | Option | Approx. cost per month |
  |---|---|
  | Render web service + Postgres | about $13–15 |
  | Small VPS (Hetzner / DigitalOcean) with the Compose and Caddy setup | about €4–6 (self-managed) |
  | Fly.io | about $2–6 compute; managed Postgres from about $38 |
  | Railway | about $5–10 |
