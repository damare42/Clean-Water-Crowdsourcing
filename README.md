# Clean Water Crowdsourcing

A JavaFX desktop client where people register an account and file reports about
water sources (location, source type, and water condition). It started as 2016
coursework and is being modernized step by step; see
[docs/MODERNIZATION_PLAN.md](docs/MODERNIZATION_PLAN.md) for the plan and current status.

Accounts and reports are stored in a local SQLite database (see
[Data storage](#data-storage)), so they survive restarts. To share reports between
computers, the app can instead use a Clean Water Crowdsourcing server (see
[Using a server](#using-a-server); the server is new and not hosted anywhere yet). The
project is open source under the MIT License (see [License](#license)).

**To install the app**, download the installer for Windows, macOS or Linux from the
[Releases](../../releases) page; see [Download and install](#download-and-install). To
build it from source, see [Build, run and test](#build-run-and-test).

## Using the app

The app opens on the welcome page: sign in with your username and password, or choose
**Create an account** (pick User, Worker or Manager; administrators are created as
described in [Creating the first administrator](#creating-the-first-administrator)).
After signing in, a sidebar on the left shows the pages your account type allows (see
[Roles and permissions](#roles-and-permissions)), and the menu at the bottom of the
sidebar (your name and role) has **Profile** and **Log out**. The window can be resized
freely (down to 960x640) and keeps its size when you move between pages. Below the sign-in
form, **Reports are kept** chooses between **This computer only** (the default) and a
server (see [Using a server](#using-a-server)).

- **Map**: when you sign in, the map starts at the approximate location of this computer
  (see [Privacy](#privacy)), shown as a dot with a circle for how rough it is, and a note
  at the bottom right says where it came from. **Locate me** looks it up again and
  centres the map on it; **All reports** zooms out to show every report. Every water
  source report is a pin on an OpenStreetMap map. Workers and
  managers also see water purity reports, drawn as round dots. Pins and dots are coloured
  by the report's condition: green for Potable or Safe, teal for Clear, amber for Muddy or
  Treatable, red for Waste or Unsafe (the legend at the bottom left explains the shapes
  and colours). Click a marker to see its fields; **Details** in the popup opens the
  full report. The **Reports** panel on the right lists the same reports as cards: nearest
  first once the approximate location is known, each card saying how far away the report
  is (for example "3.2 km away", measured from that rough location); newest first while
  no location is known or it is switched off. Click a card to centre the map on it,
  double-click it (or press ENTER) for the details. The panel starts hidden in narrow
  windows; **Reports** on the map shows it. **Report water source** and **Report purity**
  on the map open the forms.
- **Report water source**: type the latitude and longitude, or press **Pick on map** and
  click the spot; the chosen point fills both fields (up to 6 decimal places). Choose the
  type and condition and press **Submit report** (or ENTER); **Cancel** (or ESC) goes back
  to the map. A problem is shown above the form and the field concerned is highlighted.
- **Water source reports**: a table of all water source reports with number, date, time,
  reporter, type, condition, latitude and longitude. It starts sorted by report number;
  click a column header to sort by that column. Double-click a row (or select it and
  press **Details**, or press ENTER) to open the report. **Show on map** in the report
  window centres the map on it.
- **Report purity** (workers and managers): location (typed or picked on the map),
  overall condition (Safe, Treatable or Unsafe), virus PPM and contaminant PPM. PPM
  values are plain decimal numbers from 0 to 1,000,000 (no exponents). Purity reports are
  numbered separately from source reports, starting at 1.
- **Purity reports** (workers and managers): a sortable table of all purity reports,
  with the same details window and **Show on map**.
- **Purity history** (managers): enter a location (or pick it on the map), a radius in
  kilometres (default 1 km, measured as great-circle distance) and a year, choose
  **Virus PPM** or **Contaminant PPM**, and press **Show**. The line chart shows the
  monthly average of the reports within the radius; months are calendar months in your
  computer's time zone, and months without reports have no point.
- **Accounts** (administrators): every account with its role, name, e-mail and status.
  **Ban** stops an account from logging in, **Unban** lifts the ban, **Delete** (after a
  confirmation) removes the account. Administrators cannot ban or delete their own
  account. Deleting an account keeps the reports it filed, still showing its id as the
  reporter, and its security log entries; the id becomes free again, so a new account
  could later register the same id.
- **Security log** (administrators): the newest 1000 security events, newest first
  (long details wrap onto more lines; the full text is also in the cell's tooltip); see
  [Security log](#security-log).
- **Profile** (user menu): change your name, e-mail, phone and address; the account type
  and username cannot be changed. Its **Privacy** section sets how this computer's
  approximate location is found (see [Privacy](#privacy)).

### Map and network

The map uses [Leaflet](https://leafletjs.com) 1.9.4, bundled with the app under
`cwc-desktop/src/main/resources/web/leaflet/` (BSD-2-Clause, see the `LICENSE` file there; taken
unmodified from the npm package `leaflet@1.9.4`). Only the map tiles come from the
network, from `tile.openstreetmap.org`. Without a connection the map background stays
blank (a "Map tiles unavailable" notice says so), but pins, popups, the report list and
everything else keep working.

The map page carries a Content-Security-Policy that blocks network requests from
scripts, frames, workers, plug-ins, forms and `<base>`. It cannot limit where scripts,
styles and images come from: the JavaFX WebKit refuses `jar:` subresources under every
source expression, so such a policy would leave the map blank in the packaged jar (see
the comment in `map.html`). The Java side compensates: the page only gets data as JSON
shown with `textContent`, pop-ups are blocked, any navigation away from the bundled page
is reverted, and the bridge into Java is only given to that exact page.

The approximate location at sign-in is looked up with one HTTPS request to
`ipapi.co` (see [Privacy](#privacy)); everything else works without it.

Map data is &copy; [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors;
the attribution is always shown on the map, and its links open in the system browser.
The OpenStreetMap tile servers are run by volunteers for light use under their
[tile usage policy](https://operations.osmfoundation.org/policies/tiles/); the app
identifies itself with a `CleanWaterCrowdsourcing` user-agent suffix. A deployment with
many users should switch to a commercial or self-hosted tile service (the tile URL is at
the top of `cwc-desktop/src/main/resources/web/map.js`).

## Privacy

When someone signs in, the map starts at the **approximate** location of this computer.
The app never asks the operating system or a browser for a precise position. How the
location is found is set in **Profile → Privacy**; the setting applies to everyone who
uses the app on this computer:

- **Look up using my internet address** (the default): the app sends one HTTPS `GET` of
  `https://ipapi.co/json/` with only a `User-Agent: CleanWaterCrowdsourcing/1.0 (JavaFX
  desktop app)` and an `Accept: application/json` header. No account name or other data,
  no cookies, no referrer and no query parameters are sent, and redirects are not
  followed. ipapi.co receives your **IP address** (as with any request) and answers with
  an approximate city and coordinates. This happens at most once a day: the answer
  (coordinates, place name and time) is kept in the app's database for 24 hours; **Locate
  me** asks again (but reuses an answer less than a minute old). If the lookup fails, the
  time zone is used instead.
- **Use my time zone only**: the position of the computer's time zone (for example New
  York for `America/New_York`) from a table bundled with the app (generated from the
  public-domain IANA tzdata by `tools/gen-zone-coordinates.py`). Nothing leaves the
  computer.
- **Off**: no location; the map shows all reports as before.

Switching to time zone or Off deletes the kept answer. The lookup can also be switched
off for an installation, whatever the setting says, with `-Dcwc.geo.url=off` (with
`./mvnw -pl cwc-desktop -am compile javafx:run -Dcwc.geo.url=off`); the Privacy section then shows the option as
disabled. `-Dcwc.geo.url=<https URL>` uses another service; the app understands the
answers of ipapi.co, [ipwho.is](https://ipwho.is/) and [ipinfo.io](https://ipinfo.io/)
(`javafx:run` passes `default` when nothing is given, which means ipapi.co).

ipapi.co's free service, used without an API key, is meant for light use (about 1,000
requests a day) under its [terms](https://ipapi.co/terms/); the default suits a
non-commercial, light deployment. A larger deployment should use a paid plan or another
provider.

**Open item:** the response formats were taken from the providers' documentation and
tested against local copies only (the providers could not be reached from the build
environment). Before a release, run `./mvnw -pl cwc-desktop -am compile javafx:run` once on a networked computer and
check that the map centres near the real location with "(from your IP address)"; if the
default provider has changed its answer, switch the default to ipwho.is or ipinfo.io.

## Download and install

Installers are on the [Releases](../../releases) page. Each one contains its own Java
runtime, so nothing else needs to be installed. The app stores reports **on this computer
only** unless you connect it to a server (from version 1.1.0; see
[Using a server](#using-a-server)). The installers contain the desktop app only: the server
comes as source code with a container setup, see [Run your own server](#run-your-own-server).

The installers are **not code-signed** yet, so the first start shows a warning from the
operating system. Check the download against `SHA256SUMS` on the release page if you like:
`sha256sum -c SHA256SUMS --ignore-missing` (Linux), `shasum -a 256 <file>` (macOS),
`Get-FileHash <file>` (Windows PowerShell).

| System | File |
|---|---|
| Windows 10/11 (64-bit) | `CleanWater-<version>-windows-x64.msi` (or the `.zip` to run without installing) |
| macOS 13+ on Apple silicon | `CleanWater-<version>-macos-arm64.dmg` |
| macOS 13+ on Intel (best effort: built when GitHub's Intel Mac runners are available) | `CleanWater-<version>-macos-x64.dmg` |
| Ubuntu 22.04+ (64-bit) | `clean-water_<version>_amd64.deb` |
| Other Linux, e.g. Debian 12 or Fedora (64-bit) | `CleanWater-<version>-linux-x64.tar.gz` (the `.deb` is built on Ubuntu and depends on Ubuntu package names) |

### Windows
1. Open the `.msi`. If SmartScreen says "Windows protected your PC", choose **More info → Run anyway**.
2. The app installs for your user only (no administrator rights needed) and adds
   **Clean Water** to the Start menu, plus a desktop shortcut if you ask for one.
3. To uninstall: **Settings → Apps → Installed apps → Clean Water → Uninstall**.

### macOS
1. Open the `.dmg` and drag **Clean Water** to **Applications**.
2. The first time, macOS says it cannot check the app for malicious software. Open
   **System Settings → Privacy & Security**, scroll to the message about "Clean Water" and
   choose **Open Anyway**, then confirm. On macOS 14 and older, right-clicking the app and
   choosing **Open** also works.
   If you prefer the Terminal: `xattr -dr com.apple.quarantine "/Applications/Clean Water.app"`.
3. To uninstall: drag **Clean Water** from Applications to the Bin.

### Linux
1. Install the package: `sudo apt install ./clean-water_<version>_amd64.deb`. It is
   installed to `/opt/clean-water` and adds **CleanWater** to the applications menu.
   Without apt: `tar -xzf CleanWater-<version>-linux-x64.tar.gz`, then run
   `CleanWater/bin/CleanWater`.
2. To uninstall: `sudo apt remove clean-water`.

### Your data
Accounts and reports are kept in a database file in your home folder:
`~/.cwc/cwc.db`. That is `/home/<you>/.cwc` on Linux, `/Users/<you>/.cwc` on macOS and
`C:\Users\<you>\.cwc` on Windows. Uninstalling the app **does not delete it**; delete that
folder yourself to remove all data. The map needs an internet connection for its tiles.
On sign-in the app looks up your approximate location from your internet address by default;
see [Privacy](#privacy) to change that.

## Prerequisites

- JDK 17 or newer (JDK 21 LTS recommended)
- Maven is optional: the bundled Maven Wrapper (`./mvnw`, or `mvnw.cmd` on Windows)
  downloads Maven 3.9.11 on first use. An installed Maven 3.6.3 or newer also works;
  replace `./mvnw` with `mvn` in the commands below.

The OpenJFX libraries are downloaded by Maven for your platform; no separate JavaFX
install is needed.

### Look and feel

The UI uses the [AtlantaFX](https://github.com/mkpaz/atlantafx) PrimerLight theme with the
app's own stylesheet on top (`cwc-desktop/src/main/resources/css/app.css`), and
[Ikonli](https://kordamp.org/ikonli/) Material Design icons. Both come from Maven and
bundle their fonts and stylesheets; nothing is downloaded at run time. AtlantaFX is pinned
to **2.0.1** on purpose: it is the last release built for Java 17 and JavaFX 20, so it runs
on this project's Java 17 / JavaFX 21 (2.1.0 needs Java 21 and JavaFX 23, 3.0.0 needs
Java 25 and JavaFX 27).

## Build, run and test

The build has three modules (see [Project layout](#project-layout)): `cwc-core` (plain
Java: accounts, permissions, validation, reports, services and repository interfaces),
`cwc-desktop` (the JavaFX app with its SQLite storage) and `cwc-server` (the shared server,
work in progress; see [Server](#server)). Run Maven from the repository root:

```sh
# Run the application (compiles cwc-core and cwc-desktop first)
./mvnw -pl cwc-desktop -am compile javafx:run

# Compile and run all tests of all modules (no database needed)
./mvnw verify

# Only the core tests
./mvnw -pl cwc-core test
```

The app options described below (`-Dcwc.db.path`, `-Dcwc.geo.url`, `-Dcwc.bootstrapAdmin`)
are added to the end of the run command (see [Data storage](#data-storage) for an example).
A plain `./mvnw javafx:run` from the root does not work: Maven needs `-pl cwc-desktop -am`
to build the core module first. Nothing is installed into your local Maven repository.

Tests cover the model, persistence and service layers and do not need a display.
The JavaFX screens and the map page are not covered by `./mvnw verify`.
SQLite tests use temporary files, never your real database. `cwc-core` must stay free of
JavaFX, AtlantaFX, Ikonli and SQLite: the build fails if one of them becomes a
dependency of the core module. Its code may also only use the `java.base` and
`java.logging` JDK modules (no `java.sql`, `java.desktop` or `java.net.http`); the compiler
enforces this, so neither the desktop app nor the server can pick up such code through
the core.

The jar built by `./mvnw verify` (`cwc-desktop/target/cwc-desktop-<version>.jar`) is
not runnable on its own with `java -jar`: JavaFX must be on the module path, which the
JavaFX Maven plugin sets up for you.

### Releasing

The version is set once, as `revision` in the root `pom.xml` (`1.1.1-SNAPSHOT` between
releases); a release build passes the release number with `-Drevision=X.Y.Z`. Changes are
recorded in [CHANGELOG.md](CHANGELOG.md). To release version X.Y.Z:

1. In `CHANGELOG.md`, move the entries under `[Unreleased]` into a new
   `## [X.Y.Z] - YYYY-MM-DD` section with the release date, and add its link at the bottom.
2. Tag the commit and push the tag: `git tag vX.Y.Z && git push origin vX.Y.Z`. The
   **Release** workflow (`.github/workflows/release.yml`) then builds and smoke-tests the
   installers on Linux, macOS and Windows and publishes them as a GitHub Release, with
   `SHA256SUMS` and the changelog section as release notes. (It also builds the installers,
   without releasing, for pull requests that change the packaging, and on demand from the
   Actions tab.)
3. Raise `revision` in the root `pom.xml` to the next `-SNAPSHOT` (for example
   `1.1.1-SNAPSHOT`) in one commit.

To build the installers for your own operating system locally (JDK 21 with `jlink` and
`jpackage`; on Linux also `fakeroot`, on Windows Git Bash and the WiX Toolset 3), run
`tools/package.sh X.Y.Z` from the repository root; the installers and the portable archive
are written to `cwc-desktop/target/dist/`. `tools/smoke-test.sh` then starts the packaged
app once with a throwaway home folder and database (on Linux under `xvfb-run`) and checks
that it opens its database. `tools/make-icons.py` regenerates the app icons in
`cwc-desktop/src/packaging/icons/` (needs Pillow; the generated icons are committed).

## Server

`cwc-server` is the shared server of Phase 4 (see [docs/PHASE4_PLAN.md](docs/PHASE4_PLAN.md)):
a JSON API on Spring Boot 4.2 with PostgreSQL 16. It has accounts, registration, login,
sessions and the security log, water source and purity reports, the purity history,
administration (accounts and the security log), an import of desktop databases
([`import-sqlite`](#importing-a-desktop-database-server)), and the files to run it for
others ([Run your own server](#run-your-own-server)). The desktop app can use it (see
[Using a server](#using-a-server), from version 1.1.0), and so can a browser: the
[web client](#web-client) (the map, the report lists and forms, the purity history, the
profile and password, and the administrators' pages). The server is released as source
code only (no program or container image is published). **Nothing is deployed**: you can
run it on your own computer or your own server, and hosting is decided later.

### Using a server

On the sign-in page, open **Reports are kept** and choose **Connect to a server…**. Then enter
the server's address, e.g. `https://cwc.example.org`; `http://` is only accepted for a server
on this computer (`http://127.0.0.1:8080`, `http://localhost:8080`). A path is allowed
(`https://example.org/cwc`), but not a user name, query, `#`, `//`, `.` or `..` in it. The address can also be
given at start-up:

```sh
./mvnw -pl cwc-desktop -am compile javafx:run -Dcwc.server.url=https://cwc.example.org
```

The app remembers the last mode and address on this computer (in its `app_settings`
table). Switch back with **This computer only**. In server mode:

- **Sign-in, registration, profile, reports, map and history** work as in local mode, but on
  the server's shared data: everyone signed in to the same server sees the same reports. The
  report form shows the number as **New**, because the server assigns it.
- **Password:** the profile page has a **Password** section (not in local mode). Changing the
  password signs out your other sessions.
- **Administration:** an administrator (create the first one with the server's `create-admin`
  command) gets the **Accounts** and **Security log** pages for the server's accounts. The
  accounts page also has **Sign out everywhere**, which ends all sessions of the selected
  account; the lists come in pages (**Load more**, **Load older**), and the security log shows
  each event's client address. Administrators cannot ban, delete or sign out their own account.
- **Ended sessions:** if the server ends your session (expired, password changed elsewhere,
  account banned or deleted, signed out everywhere by an administrator), your next action takes you back to the sign-in page with the
  reason, e.g. the ban message.
- **Offline:** if the server cannot be reached, a banner says so, with a **Retry** button.
  Nothing is lost and you stay signed in.
- **The session token is kept in memory only.** It is never written to disk, the database or
  the logs, and it is forgotten when you log out or quit. Passwords are sent to the server over
  the connection (use `https://`) and never stored on this computer.
- **Network:** the app uses the system's proxy settings (Java's `https.proxyHost` /
  `http.proxyHost` properties, or `-Djava.net.useSystemProxies=true`). It waits at most
  5 seconds for a connection and 15 seconds for a whole answer, and never follows redirects.
  Requests to the server run in the background, so the window never waits for the network.
  An answer that arrives after you signed out (or signed in again) is ignored.

### Web client

The server is also a website: open its address (e.g. `http://localhost:8080` when you
[run it locally](#run-it-locally)) in a browser, then sign in or register. What you see
follows your account type, as in the desktop app:

- **Map** (everyone): water source reports as pins and, for workers and managers, purity
  reports as dots, coloured by condition as in the desktop app. The panel beside the map lists
  the reports in view (newest 50) with **Show on map**; it is also the keyboard way to the
  markers. **Use my location** asks the browser for your position (only after you click it);
  without it the map shows all reports, or, while there are none, the area of your time zone. The server never
  looks up where you are from your address.
- **Water sources**, **Purity reports** (workers, managers): the reports, oldest first, with
  **Load more**, and each report's page.
- **File a water source report** (users, workers, managers) and **File a water purity report**
  (workers, managers), from the lists, the map or a report's page ("File a purity report
  here"): the place from the latitude and longitude fields (the keyboard way), a click on the
  small map, or **Use my location**; then the type and condition, or the condition and the
  virus and contaminant PPM. The page checks the fields with the same rules and messages as the
  API and the desktop app and shows each message at its field; after filing, the new report's
  page says it was filed. Reports cannot be edited (the API has no way to).
- **Purity history** (managers): the monthly averages of virus or contaminant PPM within a
  radius of a place, as a chart and a table.
- **Your profile** (everyone; the username in the header): your name, email, phone and
  address, and **Change your password**, which signs you out everywhere else (the desktop
  app, other browsers). A wrong current password counts towards the lockout, like a failed
  sign-in.
- **Accounts** and **Security log** (administrators): every account with **Ban** / **Unban**,
  **Sign out everywhere** and **Delete** (ban, sign out and delete ask first; your own account
  cannot be changed), and the security log, newest first, with **Load older**. Usernames,
  names and details show invisible characters spelled out (e.g. `<U+202E>`), as in the
  desktop app. Account types cannot be changed and locked accounts cannot be unlocked here:
  the API has no way to (a lockout ends by itself after 15 minutes).
- **Sign out**, and the same messages as the API and the desktop app: wrong id or password,
  locked, banned, too many attempts. When the server ends your session (30 minutes unused,
  12 hours at most, banned, deleted, password changed, signed out everywhere), the next page
  or action takes you to the sign-in page with the reason.

**Browsers:** current Chrome, Edge, Firefox and Safari (the pages use JavaScript modules;
without JavaScript they only say that it is needed). The browser tests run in Chromium.
The pages are laid out for phones, tablets and desktops, and made for the keyboard alone and
screen readers (labels, landmarks, a skip link, visible focus, the report list as the
alternative to the map); the browser tests check them with axe-core.

**Security:** the pages load scripts and styles only from the server itself (no inline code,
`default-src 'none'`), images and data only from the server and the one configured tile
host, and send the CSRF token in the `X-CSRF-TOKEN` header with every change, sign-in and
sign-out included. Report data reaches the page as text only.

**Caching:** the pages' scripts, styles and images are served under a versioned address,
`/assets/<version>/…`, where the version is a hash of all of them, computed when the server
starts. Browsers and proxies may keep them for a year (`Cache-Control: max-age=31536000,
public, immutable`); a new server version with any changed file has a new address, so nobody
gets an old script with a new page. Another version's address answers 404 (one version is
served at a time: a page loaded before an upgrade needs a reload). Pages and API answers are
never stored (`no-store`).

#### Map tiles

The map needs a tile provider. Without settings it uses OpenStreetMap's own tile servers,
whose [tile usage policy](https://operations.osmfoundation.org/policies/tiles/) does not
allow that for a public site, so the server logs a warning at start-up. Before you open the
site to others, choose a provider and set:

```sh
export CWC_TILE_URL='https://api.maptiler.com/maps/streets-v2/256/{z}/{x}/{y}.png?key={key}'
export CWC_TILE_ATTRIBUTION='<a href="https://www.maptiler.com/copyright/">&copy; MapTiler</a> <a href="https://www.openstreetmap.org/copyright">&copy; OpenStreetMap contributors</a>'
export CWC_TILE_KEY=...        # MapTiler: Account, API keys
export CWC_TILE_MAX_ZOOM=19    # optional
```

- **MapTiler** ([maptiler.com](https://www.maptiler.com/)): as above.
- **Stadia Maps** ([stadiamaps.com](https://stadiamaps.com/)):
  `https://tiles.stadiamaps.com/tiles/alidade_smooth/{z}/{x}/{y}{r}.png?api_key={key}` with
  `&copy; <a href="https://stadiamaps.com/">Stadia Maps</a> &copy; <a href="https://openmaptiles.org/">OpenMapTiles</a> &copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>`
  (Stadia can also authorise by domain, without `{key}` and `CWC_TILE_KEY`).
- **Your own tile server** (e.g. raster tiles from OpenMapTiles data with tileserver-gl):
  `https://tiles.example.org/{z}/{x}/{y}.png` and the credit its data needs, e.g.
  `&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap contributors</a>`.

Rules: `https://` only (`http://` only for `localhost` and `127.0.0.1`), the placeholders
`{z}`, `{x}`, `{y}`, `{r}` (high-resolution suffix) and `{key}`, no `{s}` sub-domains (the
Content-Security-Policy names exactly one tile host, never a wildcard). The server refuses
to start with a URL or credit line it does not accept, and says why.

**The key is public.** A browser key is sent to every visitor's browser and can be read by
anyone; it is not a secret and cannot be hidden. Restrict it in the provider's account to
your site's domain (MapTiler: "Allowed HTTP origins"; Stadia: domain authentication), and
set a usage limit if the provider offers one.

### Run it locally

You need a JDK 17 or newer and PostgreSQL 16. On Debian or Ubuntu, start the cluster and
create a role and a database (choose your own password; it is only read from the
environment, never from a file in the repository):

```sh
sudo pg_ctlcluster 16 main start
sudo -u postgres psql -c "create role cwc login password 'choose-a-password'" -c "create database cwc owner cwc"
```

Build the server and start it. The schema is created (and later upgraded) by Flyway when it
starts:

```sh
./mvnw -pl cwc-server -am package -DskipTests
export CWC_DB_URL=jdbc:postgresql://localhost:5432/cwc CWC_DB_USER=cwc CWC_DB_PASSWORD='choose-a-password'
java -jar cwc-server/target/cwc-server-1.1.1-SNAPSHOT.jar
curl http://localhost:8080/actuator/health/readiness      # {"status":"UP"}
```

Stop it with Ctrl+C, and stop PostgreSQL with `sudo pg_ctlcluster 16 main stop`.

With one role, as here, the server logs a warning at start-up that its role could change the
security log: fine on your own computer. A server that others use should run with two roles
([Database roles](#database-roles)).

### Database roles

In production the database has two roles:

- a **migration role** that owns the database and every table and runs the Flyway migrations
  (`CWC_DB_MIGRATION_USER`, `CWC_DB_MIGRATION_PASSWORD`);
- a **runtime role** that the server connects as (`CWC_DB_USER`, `CWC_DB_PASSWORD`). It gets
  exactly the privileges the server's SQL needs, from the repeatable migration
  `R__runtime_grants.sql`: `SELECT` and `INSERT` on the reports, imports and **security log**
  (no `UPDATE`, `DELETE` or `TRUNCATE` there, and on the log `INSERT` on every column but the
  `id`, so the ids always show the real order in which events were written), `UPDATE` on
  accounts (deletes are soft), `DELETE` only on sessions, revocations, login failures and
  settings, `SELECT` on Flyway's schema history, and no right to create anything. It cannot
  change or delete log events, drop or disable the log's triggers, or alter any table.

Old security log events are deleted by the nightly job through the function
`security_log_retain(cutoff)`, which runs with the migration role's rights
(`SECURITY DEFINER`, `search_path` pinned, callable only by the runtime role). It never
deletes events younger than 30 days, whatever cutoff it is given, so even someone holding the
runtime role's password cannot empty the log. (It can still write new, false events, with any
time stamp; their ids give such back-dated events away.)

Roles belong to the whole PostgreSQL cluster, so the migrations do not create them; create
them once (the Docker Compose setup does it for you, see [Run your own server](#run-your-own-server)):

```sh
sudo -u postgres psql \
  -c "create role cwc_owner login password 'choose-an-owner-password'" \
  -c "create role cwc_app login password 'choose-an-app-password'" \
  -c "create database cwc owner cwc_owner"
```

**Migrations as a separate step (recommended).** Whoever runs the migrations holds the owner's
password, and the owner could drop the log's triggers. So run them with the `migrate` command,
which migrates and exits, and start the server with `CWC_DB_MIGRATIONS=external` and without
the owner's credentials: it then only checks at start-up that the schema is up to date, and
refuses to start (naming the missing versions) if it is not, or if it is given
`CWC_DB_MIGRATION_USER` or `CWC_DB_MIGRATION_PASSWORD`:

```sh
export CWC_DB_URL=jdbc:postgresql://localhost:5432/cwc CWC_DB_USER=cwc_app
CWC_DB_MIGRATION_USER=cwc_owner CWC_DB_MIGRATION_PASSWORD='choose-an-owner-password' \
  java -jar cwc-server/target/cwc-server-1.1.1-SNAPSHOT.jar migrate
CWC_DB_PASSWORD='choose-an-app-password' CWC_DB_MIGRATIONS=external \
  java -jar cwc-server/target/cwc-server-1.1.1-SNAPSHOT.jar
```

Run `migrate` again after every server upgrade, before starting the new server (the Compose
setup does both), and when you roll back: run `migrate` with the version you roll back to, which
rewrites the runtime grants as that version expects (newer schema versions stay and are fine).
The server also refuses a history that does not match it: a missing or changed migration, or
runtime grants from another version or for another `CWC_DB_USER`. `migrate` needs `CWC_DB_USER` (the name only, to grant to it) but not its
password. With the default `CWC_DB_MIGRATIONS=on-start`, the server migrates itself when it
starts, as the migration role: simpler, but then the server process holds the owner's password,
and code running in it could reach the owner's rights.

The grants are applied (again) whenever the runtime role's name or the grants file changes. With
two roles `CWC_DB_URL` must not contain `user=` or `password=`. The `create-admin` and
`import-sqlite` commands take the server's variables and also run as the runtime role. Without
`CWC_DB_MIGRATION_USER` one role does everything (local development), and the server warns at
start-up whenever its role could change the security log (it owns the table, is a superuser,
or has `UPDATE`, `DELETE` or `TRUNCATE` on it).

**Changing the runtime role.** When `CWC_DB_USER` names a new role, the next migration run
grants to it and takes every privilege on the application's tables and functions away from the
former runtime role (any role, other than the owner and superusers, that may execute
`security_log_retain`); grants you gave other roles yourself are kept. Going back to a single
role grants and revokes nothing, so then revoke the former runtime role's rights yourself, as
the owner (`psql -U cwc_owner -d cwc`), and drop it if it is no longer needed:

```sql
revoke all on all tables in schema public from cwc_app;
revoke all on all sequences in schema public from cwc_app;
revoke all on all functions in schema public from cwc_app;
revoke all on schema public from cwc_app;
-- then, as a superuser: drop role cwc_app;
```

### Creating the first administrator (server)

Administrators cannot be registered through the API. Create the first one with the
`create-admin` command (same environment variables as above); it works only while no
administrator exists, and refuses afterwards (exit code 1):

```sh
java -jar cwc-server/target/cwc-server-1.1.1-SNAPSHOT.jar create-admin --id admin --email admin@example.org
```

The password is asked twice on a terminal (not shown while typing), or read from the first
line of standard input when piped, or from the file named by `CWC_ADMIN_PASSWORD_FILE`
(e.g. a container secret). `--first-name` and `--last-name` are optional. The password is
never echoed or logged. Exit codes: 0 created, 1 refused, 2 wrong arguments.

A further administrator comes from an administrator account of a desktop database, imported
with `import-sqlite --include-admins` (below), or by SQL.

### Importing a desktop database (server)

`import-sqlite` copies the accounts and reports of a desktop app database (`~/.cwc/cwc.db`,
schema versions 1 to 3) into the server. It is run by whoever runs the server, once per
desktop database; there is no synchronisation afterwards. Close the desktop app first (a
database with an unfinished transaction is refused), and try it with `--dry-run`:

```sh
export CWC_DB_URL=jdbc:postgresql://localhost:5432/cwc CWC_DB_USER=cwc CWC_DB_PASSWORD='choose-a-password'
java -jar cwc-server/target/cwc-server-1.1.1-SNAPSHOT.jar import-sqlite ~/cwc.db --dry-run --on-conflict=rename
```

The report (log prefixes left out: each real line starts with a timestamp, the level and the
logger name):

```
DRY RUN, no rows were written. Import of cwc.db (desktop schema version 3, SHA-256 2c9e…c5af) with --on-conflict=rename --dry-run
Accounts: 3 imported, 1 renamed, 0 merged, 1 skipped, 0 rejected
  renamed: alice -> alice-2
  skipped: root: administrator; --include-admins imports administrators
Water source reports: 5 imported (1 of them without an account), 0 held back (with their account, or because their reporter's name is taken), 0 already on the server, 0 rejected
  new numbers: 1-5 -> 42-46
Water purity reports: 3 imported (0 of them without an account), 0 held back (with their account, or because their reporter's name is taken), 0 already on the server, 0 rejected
  new numbers: 1-3 -> 7-9
```

Then run it again without `--dry-run`. The options:

| Option | Meaning |
|---|---|
| `--dry-run` | Do all the work, print the report (marked "DRY RUN"), then roll everything back: no rows are written, not even to the security log (sequence numbers may be used up) |
| `--on-conflict=skip` | (default) A desktop account whose username is taken on the server (ignoring case) is left out, **with its reports** (so they are never attributed to someone else) |
| `--on-conflict=rename` | It is imported under the first free `name-2`, `name-3`, … (free on the server and not the name of another account or reporter in the file); the report lists old → new |
| `--on-conflict=merge-by-email` | If the server account has the same e-mail address (ignoring case and surrounding spaces), the desktop account's reports go to it and the server account stays as it is (password, role, profile, ban); otherwise as `rename`. E-mail addresses are not verified on either side, so this trusts the file: only merge a file you trust |
| `--include-admins` | Import administrator accounts as administrators; without it they are skipped (with a line in the report) |
| `--force` | Import a file that was imported before (same SHA-256); see below |

What is imported:

- **Accounts** keep their username, role, profile and ban. **Passwords:** the desktop's PBKDF2
  hash is copied as it is (the server uses the same format), so everyone signs in with their old
  password; a hash with fewer iterations than the server's is upgraded at the next sign-in.
  Lockout state, sessions, the desktop's settings and its security log are not imported (the
  desktop file stays the record of its own history).
- **Reports** get new server numbers (printed as old → new ranges) and keep their time, place,
  condition and PPM values. They go to the server account their reporter became. Reports whose
  reporter was deleted on the desktop are imported without an account, under the reporter's
  name, unless that name (ignoring case) belongs to a server account: then, so that they never
  appear under someone else's name, `skip` holds them back and the other modes give the reporter
  a free `name-N` (listed in the report). A report identical to one already on the server (same reporter name, time to the
  millisecond, place and values) is skipped.
- **Nothing half-done:** the whole import is one transaction. If anything fails, nothing is
  written. While an import runs, report filing waits at most 2.5 seconds for it and then
  answers 503 with `Retry-After` ("The server is busy", which the desktop app shows), so
  **run imports in a quiet period** (a large file can take a while; a dry run shows how long).
- **Records:** the `imports` table keeps the file's SHA-256, time, options and the counts, and
  the security log gets one `IMPORTED` event (actor `import-sqlite`, the file's hash, the counts).
  The report shows usernames, never e-mail addresses or password hashes.
- **Again?** The same file is refused unless `--force` is given. With `--force` it is imported
  as if new and recorded again: with `skip` (the default) the accounts imported last time clash
  with themselves and are skipped with their reports, and reports without an account are already
  there, so nothing is duplicated; `merge-by-email` merges the accounts into themselves (no new
  reports either); `rename` imports everything a second time under new names.

The command first copies the file once into a new private folder in the system's temporary
directory (owner-only, deleted afterwards) and hashes it while copying, so the recorded SHA-256
is exactly that of what was imported, even if the original changes meanwhile. It must be a
regular file (not a link, folder, device or pipe) of at most 1 GB. The copy is also deleted
when the command is stopped with Ctrl+C or a TERM/HUP signal. An import killed outright
(`kill -9`, a power cut) can leave its copy behind: a folder named `cwc-import-*` in the
temporary directory (e.g. `/tmp`), readable only by the user who ran it, holding the whole
desktop database (password hashes and e-mail addresses). It can be deleted; the next import
deletes such folders of the same user once they are a day old. The copy is checked before
anything is read: it must be an SQLite database written by the desktop
app (known schema version, exactly its tables and columns, SQLite's integrity check), and it is
opened read-only with extensions and attached databases switched off. Every row is checked with
the app's own rules (usernames, including invisible characters, e-mail addresses, names,
coordinates, PPM ranges, dates, password hash format, sizes); a row that fails is listed as
rejected with the reason and left out, with the reports of a rejected account. Exit codes: 0
imported, 1 nothing written (not a desktop database, damaged, already imported, or the import
failed and was rolled back), 2 wrong arguments, 3 imported but some rows were rejected. If the
database refuses a write, the command prints only the SQLState and the constraint or table
name, never the row's values (its database connection does not ask the server for them).

### Privacy (server)

The web client has a privacy notice at `/privacy`, linked from the sign-in and registration
pages and from every page's footer; the desktop app opens it in the browser from its sign-in
and registration pages when it uses a server. It can be read without an account. It tells
visitors what the server keeps, why and for how long, and takes the facts from the code and the
running server's settings:

- **Accounts:** username, account type, first and last name, e-mail address, and the phone
  number and address if added on the profile page; the password only as a PBKDF2 hash.
- **Reports:** their place, values, time and the reporter's username; kept for as long as the
  site runs, also after the account is deleted.
- **Sessions:** a hash of the token, the start and last use, the client address and the
  User-Agent, with the lifetimes of `cwc.sessions.*`; ended sessions are deleted every night,
  and the reasons for revoked sessions are kept for `cwc.sessions.desktop-absolute`.
- **Cookies:** only the session cookie and the CSRF token's (`__Host-cwc_session`,
  `__Host-cwc_csrf`), both needed to sign in; no tracking or analytics cookies, and the pages
  keep nothing in the browser's storage (`BrowserStorageTest` checks every served script,
  Leaflet included).
- **The security log:** the events of [Security log](#security-log), each with the client
  address, kept for `CWC_SECURITY_LOG_RETENTION_DAYS`.
- **Failed sign-ins** (for the lockout) are kept for a day; the request limits are counted in
  memory only. These, revoked sessions and old security log events are deleted by the nightly
  housekeeping, so each can stay up to a day longer than its period.
- **The server's own log** and the database's: sign-ins, registrations and failed sign-ins
  with the username (as typed), refused actions and filed reports with the username, the client
  address of requests that reached a rate limit (for filing reports, the account id), internal
  account ids of administrative actions and password changes, the report of an `import-sqlite`
  run with the usernames it names, and errors, which can contain values that were sent (PostgreSQL, for
  example, logs `DETAIL: Key (username_key)=(alice) already exists.`). How long it is kept is
  `CWC_PRIVACY_SERVER_LOG`.
- **The access log** of the web server in front (`CWC_PRIVACY_ACCESS_LOG`) and **backups**
  (`CWC_PRIVACY_BACKUP_RETENTION`): the server cannot know them, so you state them; unset,
  the notice says that they may exist without saying for how long. The same holds for the
  server's own log (`CWC_PRIVACY_SERVER_LOG`). `deploy/compose.yaml` sets the two log sentences
  to match its log limits (5 files of 10 MB per container).
- **Map tiles:** the browser loads them from the host of `CWC_TILE_URL` (OpenStreetMap's
  without it), which sees the visitor's address and, after "Use my location" (or when the map
  starts at the time zone's region), the approximate position.
- **Deleting an account** (by an administrator): the password hash, names, e-mail address,
  phone and address are removed and its sessions end; the username, account type, the creation
  and deletion times, the reports, the security log events (until they age out) and older
  backups are kept.

Name yourself with `CWC_OPERATOR_NAME` and `CWC_OPERATOR_CONTACT` before you open the site to
others: until both are set, the server logs a warning at start-up and the notice says that the
operator has not named themselves. All the settings are plain text, shown escaped (never as
HTML). If you have your own notice, set `CWC_PRIVACY_URL` to it and `/privacy` redirects there;
the desktop app's link follows the redirect.

This notice is not legal advice. You, as the operator, are responsible for the privacy notice
where you run the site, and for what the law there requires of it; check that the text is
right for your site and add to it (with `CWC_PRIVACY_URL`) where it is not.

### Configuration

Everything is set with environment variables; secrets only ever come from the environment
(or a file named by one), never from the repository.

| Variable | Default | Meaning |
|---|---|---|
| `CWC_DB_URL` | (required) | JDBC URL of the PostgreSQL 16 database, e.g. `jdbc:postgresql://localhost:5432/cwc` |
| `CWC_DB_USER`, `CWC_DB_PASSWORD` | (none) | The role the server connects as (the runtime role) and its password |
| `CWC_DB_MIGRATION_USER`, `CWC_DB_MIGRATION_PASSWORD` | (none) | The schema owner that runs the migrations; set them to run with two roles ([Database roles](#database-roles)). Without them `CWC_DB_USER` does both. |
| `CWC_DB_MIGRATIONS` | `on-start` | `on-start`: the server (and each command) migrates when it starts. `external`: it does not; run `java -jar cwc-server.jar migrate` first, and do not give the server `CWC_DB_MIGRATION_*`: it refuses them, and refuses to start while the schema is not up to date ([Database roles](#database-roles)). |
| `CWC_SECURITY_LOG_RETENTION_DAYS` | `365` | Days the security log keeps events (at least 30) |
| `CWC_PORT` | `8080` | HTTP port |
| `CWC_TRUSTED_PROXIES` | (none) | Comma-separated IP addresses or CIDR ranges of reverse proxies whose `X-Forwarded-For` is trusted for the client address (rate limits, security log). Without it the connection's address is used. |
| `CWC_SECURE_COOKIES` | `true` | `__Host-` cookies with the `Secure` flag, and HSTS. Set to `false` only to try the cookie (browser) flow over plain `http://localhost`; the desktop flow (Bearer token) does not need it. |
| `CWC_TILE_URL` | (none: OpenStreetMap) | The web client's map tiles, a URL template such as `https://tiles.example.org/{z}/{x}/{y}.png` ([Map tiles](#map-tiles)). Its origin is the only tile host the Content-Security-Policy allows. Unset, the map uses OpenStreetMap's tile servers, for development only (the server warns at start-up). |
| `CWC_TILE_ATTRIBUTION` | (none) | The provider's required credit line, shown on the map; required with `CWC_TILE_URL`. Text, entities such as `&copy;`, and `<a href="https://...">` links only. |
| `CWC_TILE_MAX_ZOOM` | `19` | The provider's highest zoom level (1–24) |
| `CWC_TILE_KEY` | (none) | The provider's **public** browser key, put into `{key}` in `CWC_TILE_URL`. Every visitor can see it: restrict it to your domain in the provider's account. |
| `CWC_OPERATOR_NAME`, `CWC_OPERATOR_CONTACT` | (none) | Who runs the site and how to reach them, shown on the privacy notice ([Privacy (server)](#privacy-server)); an e-mail address or an `https://` URL as the contact becomes a link. The server warns at start-up while either is empty. |
| `CWC_PRIVACY_BACKUP_RETENTION` | (none) | A sentence on the privacy notice: how long backups and their copies are kept. Unset, the notice says that backups may exist and that you have not said for how long. |
| `CWC_PRIVACY_ACCESS_LOG` | (none; `deploy/compose.yaml` sets one) | A sentence on the privacy notice: what the web server in front of the server logs and for how long. Unset, the notice says that the web server may keep access logs. |
| `CWC_PRIVACY_SERVER_LOG` | (none; `deploy/compose.yaml` sets one) | A sentence on the privacy notice: how long the server's and the database's own logs are kept (wherever you collect them). Unset, the notice says that you have not said for how long. |
| `CWC_PRIVACY_URL` | (none) | Your own privacy notice: `/privacy` redirects there. Only an absolute `https://` URL; anything else stops the server at start-up with a message. |
| `CWC_OPENAPI_ENABLED` | `false` | Serve the OpenAPI document at `/v3/api-docs` |
| `CWC_ADMIN_PASSWORD_FILE` | (none) | `create-admin` only: read the password from this file |
| `CWC_SECRETS_DIR` | `/run/secrets` | Directory of settings as files (Docker secrets): a file named like a variable, e.g. `CWC_DB_PASSWORD`, holds its value (a trailing newline is ignored). A variable that is also set in the environment wins. Ignored if the directory does not exist. |

Session lifetimes and request limits are Spring properties (pass them as `--name=value`
or as environment variables with the dots made underscores and the dashes dropped, such as
`CWC_SESSIONS_WEBIDLE=45m`): `cwc.sessions.web-idle`
(30m), `cwc.sessions.web-absolute` (12h), `cwc.sessions.desktop-idle` (14d),
`cwc.sessions.desktop-absolute` (30d), `cwc.rate-limits.login-per-minute` (10),
`cwc.rate-limits.register-per-hour` (5) and `cwc.rate-limits.reports-per-minute` (30, per
account).

**Housekeeping.** Every night at 03:17 server time (`cwc.maintenance.cron`) the server deletes
sessions that can no longer be used, old login-failure and revocation rows, and security log
events older than `cwc.security-log.retention-days` (environment variable
`CWC_SECURITY_LOG_RETENTION_DAYS`, default 365, at least 30). That job is the only code that
deletes from the security log, through the database function `security_log_retain`, which never
deletes events younger than 30 days (see [Database roles](#database-roles)).

### Run your own server

`deploy/` has what you need to run the server for others: a container image, a Docker Compose
stack with PostgreSQL 16 and [Caddy](https://caddyserver.com) for automatic HTTPS, a backup
script and a restore guide, and examples for two hosting providers. To go from an empty VPS to
a running site, follow the runbook [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md): the host, DNS,
the first start and its checks, nightly and off-site backups, the restore drill, monitoring,
and updates with the way back. This section is the reference it builds on.

> **Deploying is an owner action that needs your hosting account.** You need a machine or a
> hosting provider account, a domain and its DNS, and you decide where the data lives. Nothing
> in this repository deploys anything or pushes an image to a registry: CI only builds the
> image and tries the stack inside its own job, then throws it away.

**What you need:** a Linux machine with Docker Engine and a recent Docker Compose v2, a domain
name whose DNS `A`/`AAAA` records point to it, and ports 80 and 443 reachable from the
internet (Caddy gets the certificate from Let's Encrypt or ZeroSSL by itself).

**Quick start.** Run every `docker compose` command in `deploy/`, where it finds `compose.yaml`
and your `.env`:

```sh
git clone https://github.com/damare42/Clean-Water-Crowdsourcing.git
cd Clean-Water-Crowdsourcing
git checkout vX.Y.Z      # the newest release, from the Releases page; never run master
cd deploy
cp .env.example .env && chmod 600 .env     # then fill in CWC_DOMAIN and CWC_ACME_EMAIL
# Three different random passwords, one file each (see "Passwords" below for the modes).
install -d -m 0700 secrets
for name in postgres_password db_migration_password db_password; do
  (umask 022 && openssl rand -hex 32 > "secrets/$name")
done
docker compose up -d --build
docker compose ps --all     # db and server "healthy", migrate "Exited (0)", caddy "running"
docker compose run --rm server create-admin --id admin --email you@example.org
```

Then, in the desktop app, choose **Connect to a server…** and enter `https://` and your domain.
Compose refuses to start while the domain or the e-mail address is missing; there are no
default passwords, and the database refuses to initialise without the password files.

| Service | What it does |
|---|---|
| `db` | PostgreSQL 16 on Debian trixie (`postgres:16.x-trixie`, pinned by digest), data in the volume `db-data`. On the first start (empty volume) `postgres-init/10-roles.sh` creates the migration role, the runtime role and the database ([Database roles](#database-roles)). Reachable only from the server. |
| `migrate` | The server image with the command `migrate`: applies the migrations as the migration role, then exits. Runs on every `docker compose up`; the server starts only after it succeeded. |
| `server` | The image from `deploy/Dockerfile` (Temurin 21 JRE, non-root user, read-only file system), as the runtime role with `CWC_DB_MIGRATIONS=external`: it never gets the migration role's password, and refuses to start while the schema is not up to date. No internet access. |
| `caddy` | Caddy 2 (`caddy:2.x`, pinned by digest) with `deploy/Caddyfile`: the only service with published ports (80, 443). HTTPS for `CWC_DOMAIN`, HTTP redirected to HTTPS, `/actuator` not served to the internet. The server trusts `X-Forwarded-For` only from Caddy's fixed address. |
| `backup` | Not started by `up`: `docker compose run --rm backup` makes a backup (below). |

The settings in `deploy/.env` (the template is `deploy/.env.example`; git ignores `.env`):

| Variable | Default | Meaning |
|---|---|---|
| `CWC_DOMAIN` | (required) | The public host name, e.g. `cwc.example.org` |
| `CWC_ACME_EMAIL` | (required) | Your e-mail address for the certificate authority's notices |
| `CWC_DB_NAME` | `cwc` | Database name |
| `CWC_DB_MIGRATION_USER` | `cwc_owner` | The migration role (owns the schema) |
| `CWC_DB_USER` | `cwc_app` | The runtime role (the server connects as it) |
| `CWC_SECURITY_LOG_RETENTION_DAYS` | `365` | As in [Configuration](#configuration) |
| `CWC_TILE_URL`, `CWC_TILE_ATTRIBUTION`, `CWC_TILE_KEY`, `CWC_TILE_MAX_ZOOM` | (none: OpenStreetMap), `19` | The web client's map tiles, passed to the server as they are ([Map tiles](#map-tiles)); choose a provider before you open the site to others |
| `CWC_BACKUP_KEEP` | `14` | Backups kept by `docker compose run --rm backup` |
| `CWC_OPERATOR_NAME`, `CWC_OPERATOR_CONTACT` | (none) | Who runs the site and how to reach them, for the privacy notice ([Privacy (server)](#privacy-server)); fill them in before you open the site to others |
| `CWC_PRIVACY_BACKUP_RETENTION` | (none) | How long backups and their copies are kept, one sentence for the privacy notice |
| `CWC_PRIVACY_ACCESS_LOG` | a sentence on Caddy's log as limited in `compose.yaml` | What the web server logs and for how long; set it only if you change the log limits or put another web server in front |
| `CWC_PRIVACY_SERVER_LOG` | a sentence on the server's and database's logs as limited in `compose.yaml` | How long the server's and the database's own logs are kept; set it only if you change the log limits or collect the logs elsewhere |
| `CWC_PRIVACY_URL` | (none) | Your own privacy notice (`https://` only): `/privacy` redirects there |
| `TZ` | `UTC` | The server's time zone (the nightly housekeeping runs at 03:17) |
| `CWC_PROXY_SUBNET`, `CWC_PROXY_ADDRESS` | `172.30.80.0/24`, `172.30.80.10` | The internal network between Caddy and the server, and Caddy's address on it; change both only if the subnet clashes with yours |

Compose sets the server's own variables ([Configuration](#configuration)) from these:
`CWC_DB_URL`, `CWC_DB_USER`, `CWC_DB_MIGRATIONS=external`, `CWC_TRUSTED_PROXIES` (Caddy's
address) and `CWC_SECURE_COOKIES=true`; the migrate service gets `CWC_DB_MIGRATION_USER`.

**Passwords.** They are files in `deploy/secrets` (git ignores the folder), never variables:

| File | Password of | Mounted into |
|---|---|---|
| `postgres_password` | the PostgreSQL superuser (first start and maintenance only) | `db` |
| `db_migration_password` | the migration role (`CWC_DB_MIGRATION_USER`) | `db` (first start), `migrate`, `backup` |
| `db_password` | the runtime role (`CWC_DB_USER`) | `db` (first start), `server` |

Docker mounts each file under `/run/secrets` in the containers listed, with the owner and mode
it has on this machine; the server reads its file as a setting ([`CWC_SECRETS_DIR`](#configuration)).
The containers run as different users (`postgres` in `db`, uid 10001 in `migrate` and
`server`), so the files must be readable for all (mode 0644), and the folder keeps them private
on this machine (mode 0700: only you, and root, can reach them). The trade-off: inside a
container, every process can read the secrets mounted into it, which is why each container gets
only the ones it needs. If your setup gives the containers' users their own group, mode 0640
with that group works too. Mode 0600 does not: the containers could not read the files.

**Roles and passwords.** The init script runs only on the first start. Changing a password file
later does not change it in the database: change it there too
(`docker compose exec db psql -U postgres -c '\password cwc_app'`), then
`docker compose up -d`. On a database you set up yourself, create the roles as in
[Database roles](#database-roles).

**Updates.** Run a release, never `master`. Back up first ([Backups](#backups)), then:

```sh
git fetch --tags
git checkout vX.Y.Z                  # the release, e.g. the newest on the Releases page
docker compose up -d --build         # in deploy/
```

The migrate service applies the new migrations before the new server starts. The full steps,
with the checks afterwards and the way back to the older release, are in the runbook
([docs/DEPLOYMENT.md](docs/DEPLOYMENT.md#7-updates-and-going-back), "Updates and going back").

**Base images and their updates.** The images the stack is built from and runs (Temurin 17
JDK and 21 JRE in `deploy/Dockerfile`, PostgreSQL 16 and Caddy 2 in `compose.yaml`) are
pinned by tag and digest, so a rebuild uses exactly the same images; CI refuses a base image
without a digest (`cwc-server:local`, built from the Dockerfile, is the only exception).
Dependabot (`.github/dependabot.yml`) proposes new minor and patch versions every week, tag and
digest together, as pull requests that CI builds and starts, and also a new digest of the same
tag when the image was rebuilt (e.g. for operating-system security fixes); major versions (a new
PostgreSQL major needs a dump and restore) are not proposed. The Dockerfile's `# syntax=` line
(BuildKit's Dockerfile frontend) is pinned by digest too, but Dependabot does not update it: its
digest is refreshed by hand, at the same cadence. Dependabot also proposes updates of the Maven
dependencies and the workflows' actions (there, a major version comes on its own). The host's
automatic updates cover its operating system, not the containers: a fixed PostgreSQL, Caddy or
Java reaches a running server **only through a release** and the update above. So there is a
patch release soon after a merged base-image update that fixes a security issue, and otherwise
at least one release a month while base-image updates are waiting.

**PostgreSQL's Debian release.** The database image's tag names its Debian release
(`16.x-trixie`), and Dependabot keeps it, because the database sorts text with the C library's
(glibc's) collation: a newer Debian brings a newer glibc, whose changed sort order can leave the
text indexes (e.g. the unique username index) out of order, without an error. Moving to another
Debian release (e.g. when `trixie` is no longer updated) is therefore a step of its own, in a
quiet hour: take a backup first ([Backups](#backups)), stop the server
(`docker compose stop caddy server`), change the tag and digest of `db` and `backup` in
`compose.yaml` (CI checks that they are the same), start the database with
`docker compose up -d db`, then rebuild the indexes and record the new collation version,
which also clears PostgreSQL's collation-version warning in its log:

```sh
docker compose exec db psql -U postgres -d cwc -c 'REINDEX DATABASE cwc'
docker compose exec db psql -U postgres -d cwc -c 'ALTER DATABASE cwc REFRESH COLLATION VERSION'
docker compose exec db psql -U postgres -d postgres \
  -c 'ALTER DATABASE postgres REFRESH COLLATION VERSION' \
  -c 'ALTER DATABASE template1 REFRESH COLLATION VERSION'
docker compose up -d
```

(With another `CWC_DB_NAME`, use that name in the first two commands. The statements need the
database's owner or the superuser; `REINDEX DATABASE` must run while connected to that
database. The third command records the new version for the two built-in databases, which
would otherwise warn on every connection; `template1` is what new databases are copied from.)
If `REINDEX` reports a duplicate key (e.g. "could not create unique index"), do not start the
server: go back to the old tag and digest, or restore the backup, and resolve the duplicate
first.

**Logs.** Every container logs with Docker's `json-file` driver, limited to 5 files of 10 MB
(about 50 MB per container; the oldest file is deleted first), set once in `compose.yaml`
(`x-logging`). Read them with `docker compose logs <service>`, e.g. `docker compose logs -f
server` to follow the server, or `docker compose logs --since 1h caddy`. Caddy's access log is
one JSON line per request (time, client address, method, URI, status, duration, and the
request headers such as User-Agent and Referer; Caddy logs the values of Cookie, Set-Cookie,
Authorization and Proxy-Authorization only as "REDACTED", its default). A container's
logs go when the container is removed, e.g. when `docker compose up -d --build` recreates it
after an update. Docker applies logging options when it creates a container, so after changing
the limits run `docker compose up -d`, which creates the containers again.

**Importing a desktop database.** Mount the file read-only and run the command as your own
user, so that the container can read it (the container's file system is read-only, `/tmp` is
writable):

```sh
docker compose run --rm --user "$(id -u):$(id -g)" -v "$HOME/cwc.db:/import/cwc.db:ro" \
  server import-sqlite /import/cwc.db --dry-run --on-conflict=rename
```

#### Backups

`deploy/backup.sh` writes a `pg_dump` backup in custom format as the migration role, checks
that `pg_restore` can read it, and then deletes all but the newest `CWC_BACKUP_KEEP`. It never
takes a password on its command line. With Compose:

```sh
docker compose run --rm backup        # deploy/backups/cwc-cwc-<UTC time>.dump
```

Run it every night with cron, e.g. `17 2 * * * cd /srv/Clean-Water-Crowdsourcing/deploy && docker compose run --rm -T backup`,
and copy `deploy/backups` to another machine: a backup on the same disk does not survive the
disk. Without Docker, run the script with the PostgreSQL 16 client tools:

| Variable | Default | Meaning |
|---|---|---|
| `PGHOST`, `PGPORT`, `PGDATABASE`, `PGUSER` | libpq's | The database (`PGDATABASE` required) and the migration role |
| `CWC_BACKUP_PASSWORD_FILE` | (none) | A file holding only the password (e.g. a Docker secret); otherwise `~/.pgpass` or `PGPASSFILE` |
| `CWC_BACKUP_DIR` | `./backups` | Where the backups go (created with mode 0700) |
| `CWC_BACKUP_KEEP` | `14` | How many backups to keep |

Restoring, into an empty database with the same two roles, and the checks afterwards:
[deploy/RESTORE.md](deploy/RESTORE.md).

#### Hosting examples

`deploy/render.yaml` ([Render](https://render.com): a Docker web service and a managed
PostgreSQL 16) and `deploy/fly.toml` ([Fly.io](https://fly.io)) are starting points, not
tested deployments. Their comments say which variables and secrets you set in the provider's
dashboard or CLI (never in the file), how to create the runtime role on a managed database
(or run with one role, with the start-up warning, if the plan does not allow a second role),
how to run `migrate` from your own machine before a deploy so that the provider never holds
the owner's password (and the simpler, weaker alternative), and what `CWC_TRUSTED_PROXIES` must
be behind the provider's proxy. Review every value first.

### API

All endpoints are under `/api/v1` and speak JSON; the full description is the generated
[OpenAPI document](docs/api/openapi.json). Errors are RFC 9457 problem details
(`application/problem+json`) with a status and a message, never a stack trace.

| Method | Path | |
|---|---|---|
| POST | `/auth/register` | Register (User, Worker or Manager; never Admin) and sign in; 201 |
| POST | `/auth/login` | Sign in; 401 with the desktop app's messages (wrong id or password, banned, locked), 429 when over the limit |
| POST | `/auth/logout` | End this session; 204 |
| GET | `/auth/me` | The signed-in account: id, username, type, permissions, profile |
| POST | `/auth/password` | Change the password (`currentPassword`, `newPassword`); signs out the account's other sessions |
| GET | `/auth/csrf` | CSRF token for browser clients |
| PATCH | `/me` | Change profile fields (missing fields keep their value) |
| GET | `/admin/accounts` | Admin: list accounts by username, `?after=<nextAfter>&limit=<1-200>` (default 50) |
| POST | `/admin/accounts/{id}/ban`, `/unban` | Admin: ban an account (its sessions end at once) or lift the ban |
| DELETE | `/admin/accounts/{id}` | Admin: delete an account (soft delete; its sessions end, its reports are kept); 204 |
| POST | `/admin/accounts/{id}/sessions/revoke` | Admin: sign an account out everywhere; `{revoked}` |
| GET | `/admin/security-log` | Admin: events newest first, `?before=<nextBefore>&limit=<1-200>` (default 50) |
| POST | `/source-reports` | File a water source report (`latitude`, `longitude`, `waterType`, `waterCondition`); 201 |
| GET | `/source-reports` | List them: `?bbox=minLat,minLon,maxLat,maxLon&after=<number>&limit=<1-500>` |
| GET | `/source-reports/{number}` | One report |
| POST | `/purity-reports` | File a water purity report (`latitude`, `longitude`, `overallCondition`, `virusPpm`, `contaminantPpm`); 201 |
| GET | `/purity-reports` | List them, like source reports |
| GET | `/purity-reports/{number}` | One report |
| GET | `/purity-history` | `?lat&lon&radiusKm&year&metric=Virus\|Contaminant&zone=<time zone id>`: monthly averages, `{count, months: [{month, average, reports}]}` |

**Reports.** Who may do what is the desktop app's permission table (see
[Roles and permissions](#roles-and-permissions)): every signed-in account may list and read
source reports; Users, Workers and Managers may file them; Workers and Managers may file and
read purity reports; only Managers may see the purity history. Other requests get 403 and are
recorded in the security log. The server sets the reporter (the signed-in account) and the time
(its own clock). Report numbers start at 1 for each kind and have no gaps. Each report keeps the
reporter's username as it was when filed, and the reporter's account id (`reporterId`). Deleting
an account keeps its reports.

**Lists.** Lists are ordered by report number. They come in pages (`limit`, default 100, at
most 500); pass the page's `nextAfter` as `after` to get the next one, and `nextAfter` is null on
the last page. `bbox` limits a list to a rectangle; a `minLon` greater than `maxLon` means it
crosses the 180th meridian (e.g. `-20,170,0,-170` around Fiji).

**Administration.** The `/admin` endpoints need an Admin account: every other account gets
403, recorded in the security log, whatever its parameters (the permission is checked first). Accounts are named by their id (from the list). An unknown, deleted or
malformed id is 404; acting on your own account, banning a banned account or unbanning one that
is not banned is 409. A revoked session's next request gets 401 with `reason` `banned`,
`deleted` or `signed_out`. Admin actions run one at a time and check the administrator again,
so two administrators cannot ban each other at the same moment. Every action is recorded with
the administrator's and the account's ids and the client address. The security log pages are
keyset pages on the event id; events become visible in id order, so paging never shows an
event twice or skips one, even while new ones are written.

**Purity history.** The history gives the same numbers as the desktop app's chart: reports
within `radiusKm` (great-circle distance) of the location, filed in `year`, averaged per
calendar month of `zone` (default UTC). The database first narrows the candidates to a
bounding box around the circle, which is open in longitude when a pole is inside it and wraps
at the 180th meridian.

Health checks: `/actuator/health/liveness` and `/actuator/health/readiness`; readiness is
`DOWN` (503) while the database does not answer.

**Clients.** The desktop app sends `X-CWC-Client: desktop` when registering or logging in,
gets `{"token": ...}` in the response, and then sends `Authorization: Bearer <token>`; it
needs no cookie and no CSRF token. A browser gets the session as an HttpOnly cookie
(`__Host-cwc_session`, `SameSite=Lax`), fetches a CSRF token from `/auth/csrf` and sends it
in `X-CSRF-TOKEN` with every POST, PATCH, PUT and DELETE (including login and registration);
it fetches a new one after logging in or out.

After changing an endpoint, regenerate the committed OpenAPI document (the build fails
while it is out of date):

```sh
./mvnw -pl cwc-server -am test -Dtest=OpenApiDocumentTest -Dsurefire.failIfNoSpecifiedTests=false -Dcwc.openapi.write=true
```

### How the server protects accounts

- The same rules as the desktop app, from `cwc-core`: input validation, PBKDF2 password
  hashes in the same format, the generic "Invalid log in" message, and the lockout (5 failed
  logins for an id within 15 minutes lock it for 15 minutes). A wrong current password on
  `/auth/password` counts as a failed login too. Usernames that no account can have (over 200
  characters, or with control characters such as line breaks) get the same generic answer
  without being looked up or logged, and ids written to the application log are cleaned, so
  a username cannot forge log lines.
- Sessions are opaque 256-bit random tokens. The database only stores their SHA-256 hash.
  Browser sessions end after 30 minutes unused or 12 hours at most, desktop sessions after
  14 days unused or 30 days at most. The account is read again on every request.
- Logout, password change (the other sessions), ban and delete remove the sessions at once,
  so the next request with them gets 401. Deleting an account keeps its id (for reports)
  and clears its personal fields and password hash; the username becomes free again.
- Per client address: at most 10 login or password-change attempts per minute and 5
  registrations per hour, and per account 30 new reports per minute; more get 429 with
  `Retry-After`. IPv6 addresses count by their /64
  network. The client address is the connection's address unless it is one of
  `CWC_TRUSTED_PROXIES`; `X-Forwarded-For` is never trusted otherwise, also on cloud
  platforms where Spring Boot would trust it by default (`server.forward-headers-strategy=none`).
- Every response carries a strict Content-Security-Policy, HSTS, `X-Content-Type-Options:
  nosniff`, `Referrer-Policy: same-origin`, `X-Frame-Options: DENY` and a Permissions-Policy,
  including errors and requests refused by the URL firewall or the body limit.
- Request bodies are limited to 16 KB by the very first filter, which reads at most that much
  of any body (also chunked ones); form bodies are never parsed. JSON is strict: unknown or
  duplicate fields, numbers or booleans where text is expected, and enum values in another
  case (`"worker"` instead of `"Worker"`) are all rejected. The CSRF token is only accepted in
  the `X-CSRF-TOKEN` header, never as a URL or form parameter.
- The security log (`security_log`) records the client address of each event. Database
  triggers refuse every update and delete. Only the nightly retention job deletes, and only
  events older than the retention period (never younger than 30 days), through the
  `SECURITY DEFINER` function `security_log_retain`, which turns the triggers' exception on
  (`cwc.retention_job`) for its own delete only. With two database roles
  ([Database roles](#database-roles)) the server's runtime role may only insert into and read
  the log, so not even someone holding its password can change or delete events; only the
  migration role, which owns the tables, could. With one role (local development) the
  triggers only stop accidents and application bugs, and the server warns at start-up.
- Logs never contain passwords, tokens or request bodies.

### Server tests

`./mvnw verify` runs the server's tests without a database: the acceptance scenarios
(registration, login, lockout, rate limits, revocation, CSRF, headers, errors, the role ×
endpoint matrix for reports, history parity with the core on random data, the admin API) run over
real HTTP against the whole server with in-memory storage; the `import-sqlite` tests check
desktop databases written by the desktop app's own persistence code and malformed or hostile
files. The integration tests run the same scenarios, the repository contract tests and schema
checks against a real PostgreSQL 16, plus the security log's retention job, paging under
concurrent writers, and `import-sqlite` end to end (imported users sign in through the API,
dry runs and failures write no rows):

```sh
sudo pg_ctlcluster 16 main start
sudo -u postgres psql -c "create role cwc_test login password 'test'" -c "create database cwc_test owner cwc_test"
export CWC_TEST_DB_URL='jdbc:postgresql://localhost:5432/cwc_test?user=cwc_test&password=test'
./mvnw -Pit verify
```

The tests empty that database, so never point `CWC_TEST_DB_URL` at data you want to keep.
Without `CWC_TEST_DB_URL` they use Testcontainers (`postgres:16`) if a Docker daemon is
running, and otherwise fail with a message saying what to set. CI runs them against a
`postgres:16` service container, once with two roles and once with one.

To test with two roles as in production ([Database roles](#database-roles)), let the URL's
user own the database and name a second role; the server under test, the commands and the
repositories then run as that runtime role, and `DatabaseRolesIT` checks that it cannot
change or delete security log rows by any route (Testcontainers always does this):

```sh
sudo -u postgres psql -c "create role cwc_test_owner login password 'test'" \
  -c "create role cwc_test_app login password 'test'" -c "create database cwc_split owner cwc_test_owner"
export CWC_TEST_DB_URL='jdbc:postgresql://localhost:5432/cwc_split?user=cwc_test_owner&password=test'
export CWC_TEST_DB_RUNTIME_USER=cwc_test_app CWC_TEST_DB_RUNTIME_PASSWORD=test
./mvnw -Pit verify
```

**Browser tests** (`web-e2e/`, Playwright and axe-core, Node.js 20 or newer) drive the
[web client](#web-client) in Chromium against the server jar, a scratch PostgreSQL database
and a local mock tile server: each account type's pages, the role matrix, filing reports
(also with the keyboard alone, with the validation messages at their fields), the profile and
password change, the administrators' actions and security log, banned accounts and expired
sessions, CSRF on every write, the caching headers, no Content-Security-Policy violations or
console errors, axe-core (no serious or critical findings), and screenshots at 375, 768 and
1440 px without sideways scrolling. The tests that change data run after the others
(Playwright projects `reading`, then `writing`). The database must be empty; the tests register
their own accounts:

```sh
sudo -u postgres psql -c "create role cwc_e2e_owner login password 'test'" \
  -c "create role cwc_e2e_app login password 'test'" -c "create database cwc_e2e owner cwc_e2e_owner"
./mvnw -pl cwc-server -am package -DskipTests
cd web-e2e
npm ci
npx playwright install chromium     # once; add --with-deps on a fresh Linux machine
export CWC_E2E_DB_URL=jdbc:postgresql://localhost:5432/cwc_e2e
export CWC_E2E_DB_USER=cwc_e2e_app CWC_E2E_DB_PASSWORD=test
export CWC_E2E_DB_MIGRATION_USER=cwc_e2e_owner CWC_E2E_DB_MIGRATION_PASSWORD=test
npx playwright test                 # report: npx playwright show-report
```

To use a Chromium that is already installed instead of Playwright's own, set
`CWC_E2E_CHROMIUM` to its executable. Screenshots go to `web-e2e/test-results/screenshots` (or
`CWC_E2E_SCREENSHOTS`). CI runs the
browser tests in the "Web client" workflow when the server or the web client changes.

## Data storage

The app keeps everything in one SQLite file (via the bundled
[xerial sqlite-jdbc](https://github.com/xerial/sqlite-jdbc) driver; nothing to install):

| Platform        | Default location                    |
|-----------------|-------------------------------------|
| Linux / macOS   | `~/.cwc/cwc.db`                     |
| Windows         | `%USERPROFILE%\.cwc\cwc.db`         |

The directory, file and tables are created on first start. To use another file, set
the `cwc.db.path` system property; `:memory:` gives a throw-away database that is
discarded when the app exits:

```sh
./mvnw -pl cwc-desktop -am compile javafx:run -Dcwc.db.path=/tmp/cwc-demo.db
./mvnw -pl cwc-desktop -am compile javafx:run -Dcwc.db.path=:memory:
```

(The pom passes the Maven property on to the app's JVM; when running `fxapp.Main`
directly, use `java -Dcwc.db.path=... ...` instead.)

To start over, quit the app and delete the file. The schema version is kept in
SQLite's `PRAGMA user_version`; the app upgrades older files on start and refuses
to open a file written by a newer version.

Tables (schema version 3):

- `accounts`: `username_key` (lower-case id, primary key), `username` (as entered),
  `account_type`, `password_hash`, `first_name`, `last_name`, `email`, `phone`, `address`,
  `banned` (0 or 1; added in version 2, existing accounts start unbanned)
- `water_source_reports`: `report_number` (primary key, highest + 1), `reporter`,
  `reported_at_ms` (milliseconds since the epoch, UTC), `latitude`, `longitude`,
  `water_type`, `water_condition`
- `water_purity_reports` (version 2): `report_number`, `reporter`, `reported_at_ms`,
  `latitude`, `longitude`, `overall_condition` (`Safe`, `Treatable`, `Unsafe`),
  `virus_ppm`, `contaminant_ppm` (0 to 1,000,000)
- `security_log` (version 2): `event_id` (increasing), `occurred_at_ms`, `event_type`,
  `actor`, `subject`, `detail`. Triggers reject every UPDATE and DELETE, so the log is
  append-only.

- `app_settings` (version 3): `key` (primary key, not empty), `value`. Settings of this
  installation: `location.mode` (`IP_LOOKUP`, `TIME_ZONE` or `OFF`) and
  `location.cache` (the last IP lookup result, `lat|lon|accuracyKm|epochMillis|place`,
  used for 24 hours and checked again when read).

Version 1 and 2 files are upgraded in place on start; their accounts and reports are kept.

CHECK constraints keep rows consistent with the Java code: `account_type`,
`water_type`, `water_condition`, `overall_condition` and `event_type` only accept the
names of the Java enum constants, coordinates and PPM values must be in range (NaN and
infinity are rejected), and `username_key` must be lower case. The app lower-cases
ids with Java's full Unicode rules, but SQLite's `lower()` only knows ASCII, so the
database checks `username_key = lower(username)` only for ids made of plain ASCII; for
other ids (e.g. `Ärger`) that rule is enforced by the Java code alone.

## Creating the first administrator

Administrator accounts cannot be chosen at registration. To create the first one, start
the app with the `cwc.bootstrapAdmin` system property set to the administrator's id
while no administrator exists:

```sh
./mvnw -pl cwc-desktop -am compile javafx:run -Dcwc.bootstrapAdmin=admin
# or, running fxapp.Main directly: java -Dcwc.bootstrapAdmin=admin ...
```

A **Create administrator** dialog then asks for the name, e-mail and password (the id
comes from the property and cannot be changed in the dialog). Cancel it to start without
creating one. Once an administrator exists the property is ignored (a warning is
logged), so leaving it set does nothing harmful; checking for an administrator and
creating it is atomic. Only someone who can start the app with its database can do
this, which is the same person who could read or replace the database file anyway.

## Security notes

- Passwords are never stored. Each password is hashed with PBKDF2-HMAC-SHA256
  (JDK built-in), a random 16-byte salt per account and 210,000 iterations, and stored as
  `pbkdf2-sha256$<iterations>$<salt>$<hash>`. Because the iteration count is stored with
  the hash, it can be raised later; older hashes are upgraded on the next successful login.
  Hashes are compared in constant time, and failed logins for unknown ids take about as
  long as for known ids.
- Passwords are passed to the model as `char[]` and cleared after use; they are never
  logged. (The JavaFX `PasswordField` itself holds the text as a `String`, which cannot
  be cleared.)
- Hashing a password takes a noticeable fraction of a second, so logging in and
  registering run on a background thread; the buttons are disabled meanwhile.
  Stored hashes with more than 2,000,000 iterations are rejected, so a corrupted or
  tampered hash cannot freeze a login. If upgrading a weak hash fails to save, the login
  still succeeds and the upgrade is retried next time.
- Usernames are unique ignoring case and surrounding whitespace (`Alice` and `alice` are
  the same account) and may not contain spaces. New usernames also may not contain
  invisible characters, which could make one name look like another: Unicode format
  characters (text-direction controls, zero-width spaces and joiners ...), control
  characters, line and paragraph separators, the other "default ignorable" characters
  (Hangul fillers such as U+3164, the combining grapheme joiner, variation selectors ...) and
  the blank braille pattern U+2800 (the exact list is in `model.Validation.isInvisible`).
  Accounts that already have such a name can still sign in. The administrators' tables, on
  the desktop and on the web, show such characters spelled out, e.g. `<U+202E>`.
- On Linux and macOS the `.cwc` directory and the database file are created readable by
  the owner only. If they already exist with wider permissions and belong to you, they
  are tightened on start (`700` for `~/.cwc`, `600` for the file); a directory you chose
  with `cwc.db.path` is left alone, and so is anything that is a symbolic link (changing
  it would change the link's target). Anyone who can read the file can see account
  details and attempt to crack the hashes offline, so keep it private.
- `cwc.db.path` may not contain `?`, which the SQLite driver would treat as the start of
  connection options.
- There are no database credentials: SQLite is a local file.
- Each account type has a fixed set of permissions; see
  [Roles and permissions](#roles-and-permissions).
- Permissions are checked against the account as it was loaded at login. If another
  copy of the app using the same database file bans or deletes the account, that takes
  effect at its next login. Running two copies on one database is not supported.
- Logins of banned accounts are refused. Whether an account is banned is only told to
  someone who gave its correct password; a wrong password gives the same "Invalid log
  in" message as an unknown id, so the login form does not reveal which ids exist or are
  banned.
- Repeated failed logins lock the attempted id: 5 failures for the same id (ignoring
  case and surrounding spaces) within 15 minutes lock it for 15 minutes, during which
  even the correct password is refused with "Too many failed log-ins". Unknown ids are
  locked the same way, so locks reveal nothing either. Only failures since the last
  successful login and since the end of the last lock count. The numbers are constants
  in `model.security.LockoutPolicy`. Locks are worked out from the security log, so they
  survive a restart. Anyone can lock someone else's id for 15 minutes by guessing wrong
  five times; that is the usual trade-off of lockouts.
- The map page never inserts report data as HTML: reports are sent to it as JSON (all
  non-ASCII and `< > & '` characters escaped), passed as a function argument rather than
  pasted into script code, and shown with `textContent`.

## Roles and permissions

Each account type has a fixed set of permissions (`model.AccountType`). The links on the
main page follow them, but the service layer checks them again on every call and throws
`PermissionDeniedException` (and writes a security log entry) on denial, whatever the
screens show.

| Permission                                | User | Worker | Manager | Admin |
|-------------------------------------------|:----:|:------:|:-------:|:-----:|
| Submit source reports                     | yes  | yes    | yes     |       |
| View source reports (map, report list)    | yes  | yes    | yes     | yes   |
| Submit purity reports                     |      | yes    | yes     |       |
| View purity reports (map, purity list)    |      | yes    | yes     |       |
| View purity history (chart)               |      |        | yes     |       |
| Manage users (accounts, security log)     |      |        |         | yes   |

Admin accounts cannot be chosen at registration; see
[Creating the first administrator](#creating-the-first-administrator). Anyone may edit
their own profile; editing someone else's needs "Manage users".

## Security log

The app records security events in the `security_log` table, which only administrators
can read (**Security Log** page, newest first):

| Event                 | Recorded when                                                       |
|-----------------------|---------------------------------------------------------------------|
| Login succeeded       | someone logs in                                                     |
| Login failed          | unknown id, wrong password, banned account, or attempt on a locked id (the reason is in the detail) |
| Login locked          | too many failures lock an id                                        |
| Registration          | an account is registered                                            |
| Administrator created | the first administrator is created at start-up                     |
| Account banned / unbanned / deleted | an administrator does so (who did it is in "By")      |
| Permission denied     | an account, or nobody, tries something its type does not allow      |

A server also records **Password changed**, **Signed out everywhere** (an administrator ended
an account's sessions), **Rate limited** and **Imported** (see
[Importing a desktop database](#importing-a-desktop-database-server)), and each event's client
address (the **Address** column in server mode). The server keeps events for
`cwc.security-log.retention-days` (default 365); see [Configuration](#configuration).

Login attempts are recorded under the attempted id in normalized form (trimmed, lower
case). Passwords are never recorded. The id field is recorded as typed (normalized),
including ids that do not exist, so a password typed into the id field by mistake ends
up in the log, where administrators can read it. Text is cut to 200 characters and
control characters are replaced, so the login form cannot be used to flood or garble
the log.

If a login event cannot be written, the login is refused. Registration, administrator
creation, ban, unban and delete save the change first and then record it. If the
record cannot be written, the change stands and the event goes to the application log
(java.util.logging, SEVERE) instead. Permission denials are refused whether or not they
can be recorded.

## Project layout

```
pom.xml                         Parent build: versions, plugins, enforcer rules; modules below
cwc-core/                       Plain Java (java.base and java.logging only), shared by the
                                desktop app and the server
  src/main/java/model/          Accounts, roles/permissions, validation, water source and
                                purity reports, coordinates and distances (GeoPoint)
  src/main/java/model/persistence  Repository interfaces and in-memory implementations
  src/main/java/model/security  PBKDF2 password hashing, security events, lockout policy
  src/main/java/model/service   AuthService, AccountService, ReportService, PurityReportService,
                                SecurityLog, permission checks (AccessControl)
  src/test/java/                JUnit 5 tests; the repository contract tests and test
                                utilities are also published as a test-jar for cwc-desktop
cwc-server/                     The shared server (Spring Boot; depends on cwc-core, never on cwc-desktop;
                                only its tests use cwc-desktop's persistence code, to write
                                desktop databases for the import tests)
  src/main/java/server/         ServerApplication (also runs create-admin, import-sqlite, migrate);
                                auth (sessions, tokens, password change), web (API controllers,
                                security filters and headers, errors, rate limits), persistence
                                (PostgreSQL repositories), importer (desktop database import),
                                cli, config
  src/main/java/server/web/pages  The web client's pages (Thymeleaf), navigation, error pages
  src/main/resources/templates/   Page templates (no inline scripts or styles)
  src/main/resources/static/      The web client's scripts (ES modules), styles and icon; the
                                build adds Leaflet and the time-zone table from cwc-desktop
  src/main/resources/db/migration  Flyway migrations (PostgreSQL schema)
  src/test/java/                Hermetic tests (in-memory storage) and *IT integration tests
                                against PostgreSQL (-Pit)
web-e2e/                        Browser tests of the web client (Playwright, axe-core), with a
                                mock tile server; package-lock.json pins the versions
cwc-desktop/                    The JavaFX desktop app (depends on cwc-core)
  src/main/java/fxapp/          Application entry point (fxapp.Main), navigation and theme
                                (Theme); AppContext builds the services and opens the
                                database (composition root)
  src/main/java/controller/     JavaFX controllers, one per screen; ShellController is the
                                sidebar frame of the signed-in pages, LeafletMap drives the map
  src/main/java/model/map       Map markers and the user's location as JSON for the map page,
                                report order and distances for the report list
  src/main/java/model/geo       Approximate location: IP lookup, strict JSON reader, time-zone
                                table, LocationService (mode, cache, fallback chain)
  src/main/java/model/persistence  SQLite database and repositories, database location
  src/main/java/model/client    Where reports are kept: Backend with AuthClient, ProfileClient,
                                SourceReportClient, PurityReportClient; LocalBackend (the core
                                services on SQLite, "This computer only")
  src/main/java/model/remote    Server mode: RemoteBackend over java.net.http (ServerConnection,
                                ServerConfig for the address, token in memory only)
  src/main/resources/view/      FXML layouts, loaded as /view/<Name>.fxml
  src/main/resources/css/app.css  App stylesheet (brand colours and components) on top of
                                AtlantaFX
  src/main/resources/geo/       Time-zone positions (generated by tools/gen-zone-coordinates.py)
  src/main/resources/web/       Map page (map.html, map.js, map.css) and bundled Leaflet
  src/test/java/                JUnit 5 tests (the core's repository contract tests run
                                against the SQLite implementation here); the remote client's
                                contract tests replay server responses recorded in
                                src/test/resources/server-api on a local stub server
deploy/                         Run your own server: Dockerfile, compose.yaml (server, PostgreSQL,
                                Caddy), Caddyfile, postgres-init/, .env.example, backup.sh,
                                RESTORE.md, render.yaml and fly.toml examples
tools/                          gen-zone-coordinates.py (regenerates the time-zone table),
                                package.sh / smoke-test.sh (installers), make-icons.py
docs/MODERNIZATION_PLAN.md      Modernization phases and status
docs/PHASE4_PLAN.md             Phase 4 (shared server): decisions, architecture, milestones
docs/DEPLOYMENT_PLAN.md         The deployment's milestones (D1 to D6)
docs/DEPLOYMENT.md              Runbook: from an empty VPS to a running site, backups, updates
docs/api/openapi.json           Generated OpenAPI document of the server API
.github/workflows/ci.yml        GitHub Actions: ./mvnw -B verify, the server's integration
                                tests against PostgreSQL 16 (two roles and one), and a gitleaks
                                secret scan, on push and pull request
.github/workflows/deploy-config.yml  GitHub Actions: builds the server image and tries the
                                Compose stack (no push, no deploy), on changes to what goes in
.github/workflows/web-e2e.yml   GitHub Actions: the browser tests against PostgreSQL 16, on
                                changes to the server or the web client
.github/workflows/release.yml   GitHub Actions: installers for all three systems; GitHub Release on v* tags
LICENSE, THIRD-PARTY-NOTICES.md The project's MIT licence and the licences of bundled software
cwc-desktop/src/packaging/      Installer icons and the OpenJFX licence and component notices
```

## License

Clean Water Crowdsourcing is released under the [MIT License](LICENSE).
It bundles third-party software (OpenJFX, AtlantaFX, Ikonli, the SQLite JDBC driver,
Leaflet and IANA time-zone data, plus a Java runtime in the installers; the server jar also
contains Leaflet and the time-zone table, for the web client), each under its own licence; see [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md). Map data is
&copy; OpenStreetMap contributors (ODbL).
