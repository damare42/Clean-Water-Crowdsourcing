# Deployment runbook

This takes you from an empty Linux VPS to a running Clean Water Crowdsourcing site: the
server, its PostgreSQL database and Caddy for HTTPS, all from `deploy/compose.yaml`, with
nightly backups, an encrypted off-site copy, a restore drill, monitoring and updates.

It is written for someone who knows basic Linux (SSH, a text editor, `sudo`) but not this
project. Every command is meant to be copied as it is; replace the example values:

| Example | Replace with |
|---|---|
| `cwc.example.org` | your site's host name |
| `203.0.113.10`, `2001:db8::10` | your VPS's public IPv4 and IPv6 addresses |
| `you` | your user name on the VPS |
| `ops@example.org` | your e-mail address |
| `v1.1.1` | the release you deploy |

The background for each setting is in the README ([Run your own server](../README.md#run-your-own-server));
this runbook is the order to do things in and what to check. The plan behind it is
[DEPLOYMENT_PLAN.md](DEPLOYMENT_PLAN.md) (D4).

**Contents**

0. [Before you start](#0-before-you-start)
1. [The host](#1-the-host)
2. [DNS and the first start](#2-dns-and-the-first-start)
3. [Checks after the first start](#3-checks-after-the-first-start)
4. [Backups](#4-backups)
5. [The restore drill](#5-the-restore-drill)
6. [Monitoring](#6-monitoring)
7. [Updates and going back](#7-updates-and-going-back)
8. [Importing desktop databases (optional)](#8-importing-desktop-databases-optional)

## 0. Before you start

**You need:**

- **A VPS** with 2 vCPU and 4 GB of RAM (2 GB at least, with swap, see step 1), 40 GB of disk
  or more, and a public IPv4 address (IPv6 is welcome, not required). The image is built on
  the VPS itself with Maven, next to the running database, so the build is the busiest moment.
- **A domain**, or a host name under one, whose DNS you can change. Use a host name of its own,
  such as `cwc.example.org`, not your main domain: the server tells browsers to use HTTPS for
  it **and all its subdomains** for a year (step 2.5).
- **A map tile provider** account with a browser key that you can restrict to your host name
  (README, [Map tiles](../README.md#map-tiles); MapTiler is the example in `deploy/.env.example`).
  OpenStreetMap's own tile servers are not allowed for a public site.
- **An e-mail address** for the certificate authority's notices (`CWC_ACME_EMAIL`).
- **Storage for the off-site copies** of the backups, at a different provider than the VPS:
  S3-compatible object storage with versioning and, preferably, object lock in compliance mode
  (step 4.2 lists what it must support).
- **A password manager**, for the passwords and keys you create on the way.

**Choices to make first:**

- **The region** of the VPS (and of the off-site storage): it is where the personal data of
  your users is kept.
- **The release** to run: the newest release tag on the project's Releases page, and at least
  `v1.1.1`, the first release with everything this runbook uses (the privacy notice settings,
  the log limits and the pinned images). Never run `master`.
- **Who runs the site**, as it will appear on the privacy notice (`/privacy`): a name and a
  contact (an e-mail address or an `https://` page).
- **How long the off-site copies are kept**, e.g. about 32 days: a 30-day deletion rule plus
  the storage's delays, with object lock (setup A in step 4.2), or about 45 days without it
  (setup B). It goes into the privacy notice (step 2.4) and into the storage's deletion rules
  (step 4.2), and both must say the same.

**Time:** about two to three hours the first time, plus the time your DNS change takes to be
seen (minutes to hours). The first image build alone takes 5 to 15 minutes.

## 1. The host

The commands are for **Ubuntu 24.04 LTS**. Other distributions need the equivalent commands
(package manager, firewall, service names); the later steps are the same everywhere.

### 1.1 A user with sudo, SSH keys only

Log in once with the key the provider set up: as the provider's first user if there is one
(on Ubuntu images often `ubuntu`), otherwise as root. Then create your own user. The commands
use `sudo`, which the first user needs and which also works as root:

```sh
sudo adduser you
sudo usermod -aG sudo you
sudo install -d -m 0700 -o you -g you /home/you/.ssh
sudo install -m 0600 -o you -g you ~/.ssh/authorized_keys /home/you/.ssh/authorized_keys
sudo grep -c 'command=' /home/you/.ssh/authorized_keys
```

You should see `0`. The `~` is the home of the user you are logged in as, so the key comes from
**that user's own** `authorized_keys`, the one your login just used. Do not copy root's file
when the provider has a first user: on Ubuntu cloud images it can start each key with options
such as `no-port-forwarding,…,command="echo 'Please login as the user …';…;exit 142"`, and a
key copied with them logs you straight out again. If you see a number other than `0`, open the
file with `sudo nano /home/you/.ssh/authorized_keys` and delete everything before
`ssh-ed25519` (or `ssh-rsa`, `ecdsa-sha2-…`) on each line.

(No key on the server for any user? From your own computer, after `adduser`:
`ssh-copy-id you@203.0.113.10`; password logins still work at this point.)

**Then, in a second terminal on your own computer, log in with the key and nothing else**
before you go on:

```sh
ssh -o PreferredAuthentications=publickey -o PasswordAuthentication=no you@203.0.113.10
sudo -v
```

You should get a shell as `you` without ssh asking for a password, and `sudo -v` should accept
your password. The two `-o` options make ssh fail instead of falling back to a password, so this
proves the key works on its own.

**If it fails:** `Permission denied (publickey)` means the key is not in
`/home/you/.ssh/authorized_keys`, or the owner or mode is wrong (`sudo ls -la /home/you/.ssh`
must show `drwx------ you you` for `.` and `-rw------- you you` for the file). A "Please login as
the user …" message and a closed connection mean the options above are still in the file. Keep
the first session open until 1.2 is done.

### 1.2 No password logins, no root login

```sh
sudo tee /etc/ssh/sshd_config.d/00-cwc.conf >/dev/null <<'EOF'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
EOF
sudo sshd -t && sudo systemctl restart ssh      # open sessions stay connected
sudo sshd -T | grep -E '^(passwordauthentication|kbdinteractiveauthentication|permitrootlogin) '
```

You should see:

```
passwordauthentication no
kbdinteractiveauthentication no
permitrootlogin no
```

The file name starts with `00-` on purpose: sshd keeps the **first** value it reads, and some
cloud images ship a file such as `50-cloud-init.conf` that turns password logins back on.

**Now, before you close any session,** open a **new** login from your own computer with the
same command as in 1.1:

```sh
ssh -o PreferredAuthentications=publickey -o PasswordAuthentication=no you@203.0.113.10
```

You should get a shell as `you`. Only then close the old sessions. (`ssh root@203.0.113.10`
is refused from now on.)

**If it fails:** if `sshd -t` prints an error, fix the file before restarting. If the new login
fails, undo the change from the session that is still open
(`sudo rm /etc/ssh/sshd_config.d/00-cwc.conf && sudo systemctl restart ssh`), then find the
cause with 1.1's checks. If you have no session left, use the provider's web console.

### 1.3 Firewall

```sh
sudo ufw allow 22/tcp
sudo ufw allow 80/tcp
sudo ufw allow 443/tcp
sudo ufw allow 443/udp      # HTTP/3
sudo ufw enable
sudo ufw status verbose
```

`ufw enable` warns `Command may disrupt existing ssh connections. Proceed with operation
(y|n)?`: answer `y` (port 22 is allowed above, so your session stays). You should see
`Status: active`, `Default: deny (incoming)`, and the four rules (each also with `(v6)`).

**Docker and UFW:** ports that Docker publishes bypass UFW's rules (Docker writes its own
firewall rules). That is harmless here: only Caddy publishes ports, and only 80 and 443. Do not
add `ports:` to the `db` or `server` services: UFW would not stop the traffic.

### 1.4 Automatic security updates

```sh
sudo apt-get update && sudo apt-get install -y unattended-upgrades
sudo dpkg-reconfigure -plow unattended-upgrades       # answer "Yes"
cat /etc/apt/apt.conf.d/20auto-upgrades
```

You should see `APT::Periodic::Unattended-Upgrade "1";`. This covers the operating system,
not the containers: those are updated by releases (step 7). Some updates need a reboot
(`/var/run/reboot-required` exists then): reboot in a quiet hour with `sudo reboot`; the stack
starts again by itself.

By default unattended-upgrades installs only **Ubuntu's security updates**. Docker Engine
(1.5) comes from Docker's own repository, so `docker-ce`, `containerd.io` and the plugins are
**not** updated by it. Update everything once a month, and when Docker announces a security
fix, in a quiet hour:

```sh
sudo apt-get update && sudo apt-get upgrade
docker compose -f /srv/Clean-Water-Crowdsourcing/deploy/compose.yaml ps
```

An update of `docker-ce` or `containerd.io` restarts Docker and with it the containers (the site
is away for a minute); `ps` should show them up again (step 3.1). (Adding Docker's repository to
unattended-upgrades' `Allowed-Origins` would do this every night, unattended; this runbook keeps
it a step you watch.)

### 1.5 Docker Engine and the Compose plugin

Install Docker from **Docker's own apt repository**: it has current releases of Docker Engine
and the Compose plugin, while Ubuntu's own packages (`docker.io`, and `docker-compose-v2` for
Compose) work but are often older. Follow
<https://docs.docker.com/engine/install/ubuntu/>, section "Install using the apt repository":
it adds Docker's signing key and repository, then installs the packages `docker-ce`,
`docker-ce-cli`, `containerd.io`, `docker-buildx-plugin` and `docker-compose-plugin`. Take the
key and the repository line from that page, not from elsewhere. Then:

```sh
sudo systemctl enable --now docker
sudo docker run --rm hello-world
docker compose version
```

You should see "Hello from Docker!" and `Docker Compose version v2.x` or later (e.g. v5.x):
the plugin, with `docker compose` as two words; the old `docker-compose` (v1) is not supported.

To run `docker` without `sudo`, add yourself to the `docker` group and log in again:

```sh
sudo usermod -aG docker you
```

Membership in the `docker` group is as good as root on this machine: give it only to the
people who may administer the server. The rest of this runbook assumes it.

### 1.6 Swap (hosts with 2 GB of RAM)

The image build runs Maven next to PostgreSQL and the server; on a 2 GB host it needs swap:

```sh
sudo fallocate -l 2G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
swapon --show && free -h
```

You should see `/swapfile` with `2G`. (A 4 GB host can skip this.)

### 1.7 Time

Certificates, sessions and the nightly jobs need a correct clock:

```sh
sudo timedatectl set-ntp true
timedatectl
```

You should see `System clock synchronized: yes` and `NTP service: active`. The examples below
assume the host's time zone is UTC (the default on most VPS images); the server's own time zone
is `TZ` in `.env` (default `UTC`).

## 2. DNS and the first start

### 2.1 DNS records

At your DNS provider, create for `cwc.example.org`:

- an `A` record with the VPS's IPv4 address (`203.0.113.10`);
- an `AAAA` record with its IPv6 address (`2001:db8::10`), **only** if the VPS has a working
  public IPv6 address. A wrong `AAAA` record makes certificate requests fail.

Check from your own computer (and from the VPS) until both answer with your addresses:

```sh
dig +short A cwc.example.org
dig +short AAAA cwc.example.org
```

You should see `203.0.113.10` and (if you made one) `2001:db8::10`. Do not go on before the
`A` record answers: Caddy asks for the certificate as soon as it starts.

### 2.2 Get the release

```sh
sudo install -d -o you -g you /srv/Clean-Water-Crowdsourcing
git clone https://github.com/damare42/Clean-Water-Crowdsourcing.git /srv/Clean-Water-Crowdsourcing
cd /srv/Clean-Water-Crowdsourcing
git tag --sort=-v:refname | head -n 3        # the newest releases
git checkout v1.1.1                          # the release you chose (step 0)
git describe --tags
```

You should see `v1.1.1` (git also says you are in "detached HEAD" state: that is expected for a
release). The rest of the runbook works in `/srv/Clean-Water-Crowdsourcing/deploy`; every
`docker compose` command must run there, where it finds `compose.yaml` and `.env`.

### 2.3 The passwords

Three different random passwords, one file each. They are never typed anywhere; the folder is
private (0700) and the files readable for the containers' users (0644), as the README explains
([Run your own server](../README.md#run-your-own-server), "Passwords"):

```sh
cd /srv/Clean-Water-Crowdsourcing/deploy
install -d -m 0700 secrets
for name in postgres_password db_migration_password db_password; do
  (umask 022 && openssl rand -hex 32 > "secrets/$name")
done
ls -la secrets
```

You should see `drwx------` for `secrets/` and three files with `-rw-r--r--`. They are only
needed on this machine (backups do not contain them; a restore on a new machine creates new
ones), but keeping a copy in your password manager makes a rebuild easier.

### 2.4 The settings

```sh
cp .env.example .env && chmod 600 .env
nano .env
```

Fill in at least these (the comments in the file explain each one):

```sh
CWC_DOMAIN=cwc.example.org
CWC_ACME_EMAIL=ops@example.org

# The map tiles, from your provider (README, "Map tiles"), e.g. MapTiler:
CWC_TILE_URL=https://api.maptiler.com/maps/streets-v2/256/{z}/{x}/{y}.png?key={key}
CWC_TILE_ATTRIBUTION='<a href="https://www.maptiler.com/copyright/">&copy; MapTiler</a> <a href="https://www.openstreetmap.org/copyright">&copy; OpenStreetMap contributors</a>'
CWC_TILE_KEY=your-public-browser-key

# Required for this runbook: who runs the site, and how long backups are kept.
CWC_OPERATOR_NAME="Example Water Trust"
CWC_OPERATOR_CONTACT=privacy@example.org
# With object lock (step 4.2, setup A); without it (setup B) the copies are kept about 45 days.
CWC_PRIVACY_BACKUP_RETENTION="Backups are made every night. The 14 newest are kept on this server; encrypted copies are kept by our storage provider for about 32 days and then deleted."
```

- `CWC_OPERATOR_NAME`, `CWC_OPERATOR_CONTACT` and `CWC_PRIVACY_BACKUP_RETENTION` are optional
  for the software (it only warns), but **required here**: the privacy notice at `/privacy`
  shows them to your visitors (README, [Privacy (server)](../README.md#privacy-server)).
- The backup sentence must match what step 4 sets up: the number of backups kept on the server
  (`CWC_BACKUP_KEEP`, default 14, one per night) and the off-site period, about N + M + 1
  days: about 32 days with object lock, about 45 without (step 4.2, the table at its end). If
  you change either later, change the sentence too.
- Leave `CWC_PRIVACY_ACCESS_LOG` and `CWC_PRIVACY_SERVER_LOG` unset: `compose.yaml` fills in
  sentences that match its log limits.
- Restrict the tile key to `cwc.example.org` in the provider's account: every visitor can see it.

Check the file:

```sh
grep -cE '^CWC_(DOMAIN|ACME_EMAIL|OPERATOR_NAME|OPERATOR_CONTACT|PRIVACY_BACKUP_RETENTION|TILE_URL|TILE_ATTRIBUTION)=.+' .env
docker compose config --quiet && echo "compose.yaml and .env are fine"
```

You should see `7` and `compose.yaml and .env are fine`.

**If it fails:** `required variable CWC_DOMAIN is missing a value` (or `CWC_ACME_EMAIL`) means
the line is empty or misspelled. A value with spaces needs the double quotes shown above.

### 2.5 Before the first start: HTTPS for good (HSTS)

Read this before the first start. From its first HTTPS answer, the server sends `Strict-Transport-Security: max-age=31536000 ;
includeSubDomains`: browsers that visited the site will refuse plain `http://` for
`cwc.example.org` **and every subdomain of it** for a year after their last visit. This is
why the site gets a host name of its own (step 0). You cannot take it back for those browsers;
keep the site on HTTPS.

### 2.6 Build and start

```sh
docker compose up -d --build
```

The first run builds the server image (5 to 15 minutes), creates the database with its two
roles, runs the migrations, starts the server and then Caddy. It ends with lines such as
`Container cwc-caddy-1  Started`. Step 3 checks that everything is right.

**If it fails:** `docker compose logs db` (the database's first start: "the secret … is
missing or empty" means step 2.3 was skipped), `docker compose logs migrate`, `docker compose
logs server`. The database's first-start script runs only on an empty volume; after fixing a
first start that failed half-way, start again from an empty database with
`docker compose down && docker volume rm cwc_db-data` (this deletes the database: only on a new
site without data; leave Caddy's volumes, which hold the certificate).

### 2.7 The first administrator

```sh
docker compose run --rm server create-admin --id admin --email ops@example.org
```

It asks `Password for admin:` and `Repeat the password:` (nothing is shown while typing). A
password has only letters and digits, at least 6 (the app's rule); use a long one, at least 20,
from your password manager. You should see `Created the administrator account admin` at the
end. It works once: with an administrator in the database it refuses.

## 3. Checks after the first start

Run them now, and again after every update (step 7). Commands with `docker compose` run on the
VPS in `/srv/Clean-Water-Crowdsourcing/deploy`; the `curl` commands run on **your own
computer**, so that they go through the internet like a visitor's.

### 3.1 The services

```sh
docker compose ps --all
```

You should see `db` and `server` with `Up … (healthy)`, `caddy` with `Up …`, and `migrate`
with `Exited (0)`. `migrate` runs at every `up` and exits; `backup` is not listed (it runs only
when called).

**If it fails:** `server` stays `(health: starting)` for up to about two minutes after a start;
if it becomes `unhealthy` or keeps restarting, read `docker compose logs server`.

### 3.2 The migrate and server logs

```sh
docker compose logs migrate | grep -E 'Database roles|Migrations done'
docker compose logs server | grep -E 'Database schema at version|Started ServerApplication'
docker compose logs server | grep -E ' (WARN|ERROR) ' || echo "no warnings"
```

You should see (with timestamps in front, and the schema version of your release; 5 for
v1.1.1):

```
… Database roles: migrations as cwc_owner, the server as cwc_app
… Migrations done: the database schema is at version 5
… Database schema at version 5; migrations run separately (CWC_DB_MIGRATIONS=external)
… Started ServerApplication in … seconds (process running for …)
no warnings
```

The server warns at start-up about settings you should still make: "The privacy notice
(/privacy) does not name who runs this site" (step 2.4), "The web client's map uses the
OpenStreetMap volunteer tiles" (the tile settings), or "can change or delete security log
events" (a database role mix-up). Fix the setting in `.env` and run `docker compose up -d`.

### 3.3 Caddy got the certificate

CI never starts Caddy, so this is the first time it runs with your domain:

```sh
docker compose logs caddy | grep 'certificate obtained successfully'
```

You should see one JSON line with `"msg":"certificate obtained successfully"` and your host
name. **If it fails:** look at Caddy's errors with
`docker compose logs caddy | grep '"level":"error"'`. The usual causes: the DNS record does not
point to this VPS yet (step 2.1), ports 80/443 are blocked (step 1.3, or the provider's own
firewall in its web console), or a wrong `AAAA` record. Caddy retries by itself; do not
restart it in a loop (certificate authorities limit how often you may ask).

### 3.4 From the outside

On your own computer:

```sh
curl -sI http://cwc.example.org/ | head -n 3
curl -fsS https://cwc.example.org/api/v1/auth/csrf; echo
curl -s -o /dev/null -w '%{http_code}\n' https://cwc.example.org/actuator/health
curl -sI https://cwc.example.org/signin | grep -i '^strict-transport-security'
```

You should see, in this order:

```
HTTP/1.1 308 Permanent Redirect
Connection: close
Location: https://cwc.example.org/
{"headerName":"X-CSRF-TOKEN","token":"…"}
404
strict-transport-security: max-age=31536000 ; includeSubDomains
```

`/actuator/health` answers 404 on purpose: the health endpoints are for the containers, and
Caddy does not serve them to the internet.

### 3.5 The privacy notice

```sh
curl -fsS https://cwc.example.org/privacy | grep -E 'id="(operator-name|backup-retention)"'
```

You should see your operator name and your backup sentence from step 2.4, e.g.
`This site is run by <span id="operator-name">Example Water Trust</span>.` Read the whole page
once in a browser (`https://cwc.example.org/privacy`): it is what your visitors read about
their data. It is not legal advice; you are responsible for the notice where you run the site
(README, [Privacy (server)](../README.md#privacy-server)).

### 3.6 In a browser and in the desktop app

1. Open `https://cwc.example.org/signin`, sign in as the administrator from step 2.7: the map
   opens, and **Accounts** and **Security log** are in the menu. The map shows tiles from your
   provider (not OpenStreetMap's) with its credit line.
2. In the desktop app (1.1.0 or newer), on the sign-in page under **Reports are kept**, choose
   **Connect to a server…**, enter `https://cwc.example.org`, and create an account (or sign in).
3. File a water source report in the desktop app, then see it on the map in the browser.
4. The **Security log** page (as the administrator) lists your sign-ins and the registration.

## 4. Backups

### 4.1 Every night, on the VPS

`docker compose run --rm backup` writes a `pg_dump` backup to `deploy/backups` and keeps the
newest `CWC_BACKUP_KEEP` (14) (README, [Backups](../README.md#backups)). Try it once:

```sh
cd /srv/Clean-Water-Crowdsourcing/deploy
docker compose run --rm backup
sudo ls -l backups
```

You should see `backup.sh: wrote /backups/cwc-cwc-<UTC time>.dump (… bytes)`, and the file in
the listing. `deploy/backups` belongs to root and is private (mode 0700), hence `sudo`.

The nightly job runs from **root's** crontab, because the off-site copy (4.3) reads the
backups. Open it with `sudo crontab -e` and add one line (02:17, a quiet hour, before the
server's own housekeeping at 03:17; the off-site part follows in 4.3):

```
17 2 * * * cd /srv/Clean-Water-Crowdsourcing/deploy && docker compose run --rm -T backup >> /var/log/cwc-backup.log 2>&1
```

The log grows by a few lines a night. Let logrotate (part of Ubuntu) keep a year of it:

```sh
sudo tee /etc/logrotate.d/cwc-backup >/dev/null <<'EOF'
/var/log/cwc-backup.log {
    su root adm
    monthly
    rotate 12
    compress
    missingok
    notifempty
}
EOF
sudo logrotate --debug /etc/logrotate.d/cwc-backup
```

`--debug` only shows what it would do: you should see `/var/log/cwc-backup.log` named and no
`error:` lines. (`su root adm` is what Ubuntu's `/etc/logrotate.conf` sets for every file; it
is repeated here because `/var/log` is group-writable and a test of this file alone does not
read that setting.)

A backup on the same disk does not survive the disk, the VPS or the provider account: the
off-site copy below is not optional.

### 4.2 The off-site storage

The copies are encrypted on the VPS with [age](https://age-encryption.org) to a key whose
**secret half is never on the VPS**: it lives only in your password manager. The VPS can
encrypt new copies but not read old ones. They are uploaded with [rclone](https://rclone.org)
to S3-compatible object storage, with a key that can list, read and upload files but not delete
them; the storage deletes old copies by itself.

S3 has no "upload but never replace" right: a key that can upload can also **overwrite** a file
of the same name. The nightly script never does (`--ignore-existing`, step 4.3), but someone with
root on the VPS can. What protects the copies against that depends on the setup:

- **Setup A, with object lock (use this one).** The storage refuses to delete or overwrite a
  locked version before its lock ends, whatever key asks. A break-in on the VPS can **neither
  read nor destroy** copies younger than N days (it can only put new versions on top, which you
  see in 4.4, and the locked earlier versions stay).
- **Setup B, without object lock** (only if your provider has none). Versioning keeps an
  overwritten copy as an earlier ("noncurrent") version for M days. A break-in can still not
  read the copies, but it can overwrite them: you notice that with the weekly check (4.4), and
  you can get the earlier versions back for M days. So M must be longer than the time between
  your checks.

Set up at your storage provider (each provider's console names these differently; see its
documentation):

1. **A private bucket**, e.g. `cwc-backups`, in the region you chose, with **versioning**.
   For setup A, turn on **object lock** when you create it (most providers allow this only at
   creation; it needs versioning), in **compliance mode** with a **default retention of N
   days** (N is your period, e.g. 30). Every uploaded copy is then locked until N days after its
   upload. Governance mode is not enough: a key with the right permission can lift it.
2. **Deletion rules** (lifecycle rules) for the whole bucket. This is the pruning: the provider
   runs them every day, and they need no credentials on the VPS. With versioning, one rule is
   not enough: when a file "expires", the storage only puts a delete marker on top of it, and the
   data stays as a noncurrent version until a second rule removes that. So set all of these:
   - **current versions expire** N days after they were uploaded (this adds the delete marker);
   - **noncurrent versions are deleted** M days after they became noncurrent (this deletes the
     data; the days count from when the version became noncurrent, not from the upload):
     **M = 1** in setup A, **M = 14** in setup B (longer than the weekly check, 4.4);
   - **expired delete markers are removed** (markers with no versions left under them);
   - **incomplete multipart uploads are removed** after 1 day (an interrupted upload otherwise
     stays in the bucket, invisible in listings and billed).

   With object lock the rules still do the pruning: a delete marker can be put on a locked
   version (that hides it but deletes nothing), and the storage deletes a noncurrent version
   only once its lock has ended. In setup A the lock ends N days after the upload, about when
   the rules reach the copy anyway. An overwritten copy stays locked, and so kept, until its
   own N days are over.
3. **An access key for this bucket only** that may list, read and upload files, but **not
   delete** them and cannot change the bucket's settings, its lock or its rules. If it may also
   list versions, step 4.4 can check them from the VPS. Note the endpoint URL, the region, the
   key id and the secret. (In setup A a key that can delete could still only add delete markers
   or delete unlocked versions; leave the right out all the same. In setup B a key without the
   right to delete is required: if your provider cannot issue one, use another provider.)

**How long the copies are really kept:** the rules run once a day and the provider can be up to
about a day late with them, so a copy is gone **about N + M + 1 days** after its upload:

| Setup | N | M | Copies kept | The sentence for `CWC_PRIVACY_BACKUP_RETENTION` (step 2.4) |
|---|---|---|---|---|
| A, object lock | 30 | 1 | about 32 days | "… encrypted copies are kept by our storage provider for about 32 days and then deleted." |
| B, no object lock | 30 | 14 | about 45 days | "… encrypted copies are kept by our storage provider for about 45 days and then deleted." |

That total is what your visitors are told. Write it into `CWC_PRIVACY_BACKUP_RETENTION`, or
choose the period you want to state and set N to that period minus M + 1 days (e.g. 45 days
stated, M = 14: N = 30).

On **your own computer** (not the VPS), install age (`apt install age`, `brew install age`, or
the project's releases) and create the key pair:

```sh
age-keygen -o cwc-backup-key.txt
```

It prints `Public key: age1…`. Put the **whole file** (it starts with `# created:` and holds the
`AGE-SECRET-KEY-1…` line) into your password manager, then delete the file. Without it the
copies cannot be decrypted, by you either: keep it as carefully as the data.

On the **VPS**:

```sh
sudo apt-get install -y age rclone
sudo install -d -m 0700 /etc/cwc-offsite /var/lib/cwc-offsite
echo 'age1…' | sudo tee /etc/cwc-offsite/recipients.txt     # the public key from age-keygen
sudo tee /etc/cwc-offsite/rclone.conf >/dev/null <<'EOF'
[offsite]
type = s3
provider = Other
endpoint = https://s3.example.net
region = example-region-1
access_key_id = KEY-ID-FROM-ITEM-3
secret_access_key = SECRET-FROM-ITEM-3
no_check_bucket = true
EOF
sudo nano /etc/cwc-offsite/rclone.conf                         # put in the real values
sudo chmod 600 /etc/cwc-offsite/rclone.conf /etc/cwc-offsite/recipients.txt
```

(`provider = Other` works for any S3-compatible storage; rclone also knows many providers by
name, see <https://rclone.org/s3/>. `no_check_bucket = true` is needed because the key may not
create buckets.) The storage key lives only in this file (mode 0600, root only) and in your
password manager, never in `deploy/.env`, the repository or a script.

### 4.3 The off-site copy, every night

The script encrypts every backup that has not been uploaded yet and uploads it; a night that
fails is caught up the next night. Install it as `/usr/local/sbin/cwc-offsite-copy`:

```sh
sudo tee /usr/local/sbin/cwc-offsite-copy >/dev/null <<'SCRIPT'
#!/usr/bin/env bash
# Encrypts the backups in deploy/backups that are not off-site yet (age, to the public key in
# recipients.txt) and uploads them (rclone, remote "offsite" in rclone.conf). Runs as root.
set -euo pipefail
umask 077
backups=/srv/Clean-Water-Crowdsourcing/deploy/backups
conf=/etc/cwc-offsite
sent=/var/lib/cwc-offsite/sent          # one empty file per uploaded copy
target=offsite:cwc-backups              # remote:bucket

mkdir -p "$sent"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
shopt -s nullglob
for dump in "$backups"/cwc-*.dump; do
    name="${dump##*/}.age"
    if [[ -e "$sent/$name" ]]; then
        continue
    fi
    age -R "$conf/recipients.txt" -o "$work/$name" "$dump"
    # --ignore-existing: a copy of that name already there (an earlier attempt) is kept as it is.
    rclone --config "$conf/rclone.conf" copyto --ignore-existing "$work/$name" "$target/$name"
    touch "$sent/$name"
    rm -f -- "$work/$name"
    echo "cwc-offsite-copy: $name is off-site"
done
# The markers are tiny; forget those older than any copy can be.
find "$sent" -type f -mtime +400 -delete
SCRIPT
sudo chmod 755 /usr/local/sbin/cwc-offsite-copy
sudo /usr/local/sbin/cwc-offsite-copy
sudo rclone --config /etc/cwc-offsite/rclone.conf lsl offsite:cwc-backups
```

Change `target` if your bucket has another name. You should see
`cwc-offsite-copy: cwc-cwc-<UTC time>.dump.age is off-site` for each backup, and the files in the
listing. Then extend the line in root's crontab (`sudo crontab -e`) so that the copy follows the
backup:

```
17 2 * * * cd /srv/Clean-Water-Crowdsourcing/deploy && docker compose run --rm -T backup >> /var/log/cwc-backup.log 2>&1 && /usr/local/sbin/cwc-offsite-copy >> /var/log/cwc-backup.log 2>&1
```

**If it fails:** `AccessDenied` (or `403 Forbidden`) means the key lacks the right to list,
read or upload in that bucket, or `no_check_bucket = true` is missing. The script stops at the
first error and tries the rest the next night. A copy that is already in the bucket under the
same name is never replaced (`--ignore-existing`); an interrupted upload leaves no file there,
so it is simply tried again. With object lock, an error that asks for a `Content-MD5` or
checksum header means the provider wants one for locked buckets: see rclone's S3 documentation
for your provider.

### 4.4 Are backups being made?

Once a week, or after any change:

```sh
sudo tail -n 20 /var/log/cwc-backup.log
sudo ls -lt /srv/Clean-Water-Crowdsourcing/deploy/backups | head -n 3
sudo rclone --config /etc/cwc-offsite/rclone.conf lsl offsite:cwc-backups | sort -k2,3 | tail -n 3
```

You should see a `backup.sh: wrote …` and a `cwc-offsite-copy: … is off-site` line for last night,
the newest dump from last night, and its copy.

**Then check that no copy was overwritten.** Every copy is uploaded once and never replaced.
The deletion rules of 4.2 do leave earlier versions behind, though: at N days a copy gets a
delete marker, and its data stays as an earlier (noncurrent) version for M more days, plus up
to a day. So there are always some: about 14 in setup B, one or two in setup A. Tell them apart
from overwrites by the date in the name. The cut-off is N days ago:

```sh
date -u -d '30 days ago' +cwc-cwc-%Y%m%dT%H%M%SZ      # N = 30
```

Names that sort before it are expired copies, names after it are live ones (e.g. with N = 30,
on 15 March the cut-off is 13 February). If the key may list versions, from the VPS:

```sh
sudo rclone --config /etc/cwc-offsite/rclone.conf lsl --s3-versions offsite:cwc-backups | sort -k4
```

This lists every current version under its plain name and every earlier version with `-v` and a
version date added to its name. (`AccessDenied` means the key may not list versions: use the
console, with its versions shown.)

- **Expected:** an earlier version with **no plain name beside it**, whose name is before the
  cut-off. That is an expired copy waiting for the noncurrent rule; the console shows it under a
  delete marker.
- **An overwrite:** for a name **after** the cut-off, an earlier version next to the current
  one; or a current version whose last-modified time in the **console** is later than the night
  in its name plus a few hours (`cwc-cwc-20260101T021700Z.dump.age` should show 1 January, soon
  after 02:17 UTC). Use the console for the times: it shows the storage's own, while the times
  `rclone lsl` prints are the ones rclone stored, which whoever uploads can choose.

Look at the console once a month in any case: nothing older than the period you stated (step
4.2, N + M + 1 days; the rules work), no plain name more than a couple of days before the
cut-off (the expiry rule runs), and no copies deleted early.

**If you find an overwrite,** treat it as a break-in on the VPS: rotate the storage key in the
storage console first, then investigate the VPS. The earlier versions are the real copies. With
object lock they are kept until N days after their upload; without it, for M days after the
overwrite, so act at once. Restore from such a version by downloading it on your own computer,
from the console, or with a current rclone there (1.61 or later; Ubuntu 24.04's package is
older) and `--s3-version-at` with a time before the overwrite. Then follow the off-site variant
of the drill (step 5).

The real test is the restore drill (step 5).

## 5. The restore drill

A backup that has never been restored is a hope. Do this drill once now, then every three
months, and after changing anything in steps 4.1 to 4.3. The full restore procedure is
[deploy/RESTORE.md](../deploy/RESTORE.md); the drill follows it with these differences:

- **The live site keeps running:** skip RESTORE.md step 1 (do not stop the server).
- **The roles exist** already: skip creating them in step 2.
- **Restore into `cwc_restore_test`**, never into `cwc`: in step 2 and 3, write
  `cwc_restore_test` wherever RESTORE.md says the database `cwc`, and **do not** run its
  `drop database if exists cwc` (the drill drops only `cwc_restore_test`).
- **Check with SQL** instead of signing in (RESTORE.md step 4 checks a live server).
- **Drop the test database** afterwards.

On the VPS, in `deploy/`:

```sh
cd /srv/Clean-Water-Crowdsourcing/deploy
newest="$(sudo ls backups | grep -E '^cwc-cwc-[0-9]{8}T[0-9]{6}Z\.dump$' | sort | tail -n 1)"
echo "$newest"
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U postgres <<'SQL'
drop database if exists cwc_restore_test;
create database cwc_restore_test owner cwc_owner;
revoke all on database cwc_restore_test from public;
grant connect, temporary on database cwc_restore_test to cwc_owner;
grant connect on database cwc_restore_test to cwc_app;
SQL
sudo docker compose cp "backups/$newest" db:/tmp/restore.dump
docker compose exec db sh -c \
  'PGPASSWORD="$(cat /run/secrets/db_migration_password)" pg_restore --exit-on-error --single-transaction \
     -h localhost -U cwc_owner -d cwc_restore_test /tmp/restore.dump; status=$?; rm -f /tmp/restore.dump; exit $status'
```

You should see the name of last night's backup, then `DROP DATABASE` (with a notice
`database "cwc_restore_test" does not exist, skipping` unless an earlier drill left one behind,
which is replaced), `CREATE DATABASE`, `REVOKE`, `GRANT`, `GRANT`, then nothing from
`pg_restore` (it prints only errors). The copy in the container is removed even if `pg_restore`
fails.

Check it, comparing the restored copy with the live database:

```sh
docker compose run --rm -T -e CWC_DB_URL=jdbc:postgresql://db:5432/cwc_restore_test migrate 2>&1 | grep 'Migrations done'
for database in cwc cwc_restore_test; do
  docker compose exec -T db psql -U postgres -d "$database" -At -c \
    "select current_database(), (select count(*) from accounts), (select count(*) from source_reports),
            (select count(*) from purity_reports), (select max(occurred_at) from security_log)"
done
docker compose exec db psql -U cwc_app -d cwc_restore_test -c 'delete from security_log'
```

You should see:

- `Migrations done: the database schema is at version 5` (your release's version): the
  restored schema history is complete and the migration role works on it;
- two lines `cwc|…` and `cwc_restore_test|…` with the numbers of accounts, water source reports
  and purity reports, and the time of the newest security log event: the same, or a little
  lower in the restored copy (what was written since the backup);
- `ERROR:  permission denied for table security_log`: the runtime role still cannot change the
  security log.

Then drop the test database:

```sh
docker compose exec db psql -U postgres -c 'drop database cwc_restore_test'
```

You should see `DROP DATABASE`.

**With an off-site copy (every second drill):** the copy, not just the local backup, must be
readable. On your own computer, download the newest `cwc-cwc-….dump.age` (the storage console,
or rclone with a read key), take the key file from your password manager, and decrypt:

```sh
age -d -i cwc-backup-key.txt -o restore.dump cwc-cwc-20260101T021700Z.dump.age
scp restore.dump you@203.0.113.10:
```

Delete the key file from your computer again. On the VPS, do the drill above with
`/home/you/restore.dump` in place of `backups/$newest` (`docker compose cp /home/you/restore.dump
db:/tmp/restore.dump`), then delete it with `rm /home/you/restore.dump`; delete your local
`restore.dump` too. Both hold the whole database.

## 6. Monitoring

- **Is the site up?** Use an uptime check from **outside** the VPS: a hosted uptime monitoring
  service (an HTTP keyword check), or a cron job on another machine. Check
  `https://cwc.example.org/api/v1/auth/csrf` every few minutes, expect status 200 and the text
  `"token"` in the answer, and have it alert you by e-mail or on your phone. Many such services
  also warn before the certificate expires; turn that on. (`/actuator/health` answers 404 from
  outside on purpose, step 3.4.) A cron job on another Linux machine can be as simple as:

  ```sh
  */5 * * * * curl -fsS --max-time 20 https://cwc.example.org/api/v1/auth/csrf | grep -q '"token"' || echo "cwc.example.org is down"
  ```

  (cron mails the output, if that machine can send mail.)
- **Disk space**, once a week and after updates:

  ```sh
  df -h /
  docker system df
  sudo du -sh /srv/Clean-Water-Crowdsourcing/deploy/backups
  ```

  Keep at least 20 % of the disk free. Old images build up with updates. After a rebuild the
  previous server image is left without a tag: `docker image prune` deletes such untagged
  images only. `docker image prune -a` also deletes tagged images that no container uses, such
  as the previous release's PostgreSQL and Caddy images and the build's base images (the next
  build downloads those again). `docker builder prune` deletes the build cache (the next build
  is slower). None of them touches the volumes, so the data stays.
- **The certificate:** Caddy renews it by itself, long before it expires. Read the e-mails that
  reach `CWC_ACME_EMAIL`, but do not rely on them (Let's Encrypt has stopped sending expiry
  reminders): the uptime check's certificate warning, or this, tells you the date:

  ```sh
  echo | openssl s_client -connect cwc.example.org:443 -servername cwc.example.org 2>/dev/null | openssl x509 -noout -enddate
  ```
- **Logs:** `docker compose logs --since 24h server | grep -E ' (WARN|ERROR) '`, and
  `docker compose logs --since 1h caddy` for the requests. Every container keeps at most 5 × 10
  MB of logs (README, [Run your own server](../README.md#run-your-own-server), "Logs").

## 7. Updates and going back

**When:** every release. Releases bring the fixes of PostgreSQL, Caddy and Java too: the
images are pinned, so the VPS gets them only through a release (README,
[Run your own server](../README.md#run-your-own-server), "Base images and their updates"). Expect
a release soon after a security fix, and at least one a month while base-image updates are
waiting. Read the release's CHANGELOG section first. (Docker Engine itself is updated with
`apt-get`, once a month: step 1.4.)

### 7.1 Update

In a quiet hour, on the VPS:

```sh
cd /srv/Clean-Water-Crowdsourcing/deploy
git status --short                    # must be empty: no local changes to tracked files
docker compose run --rm backup        # a fresh backup, just before the update
docker compose exec -T db psql -U postgres -d cwc -At -c \
  "select version from flyway_schema_history where success and version is not null order by installed_rank desc limit 1"
git fetch --tags
git checkout v1.1.2                   # the new release
docker compose up -d --build
```

Note the schema version the `psql` line prints (e.g. `5`) and the name of the backup: you need
both to go back. `.env`, `secrets/` and `backups/` are not tracked by git and stay as they are.
Then do **all of step 3** again (3.1 to 3.6; 3.2 shows the new schema version).

**If it fails:** if `migrate` fails, Compose does not start the new server: read
`docker compose logs migrate`, and go back (7.2).

### 7.2 Going back

What happens with the older release depends on whether the update migrated the database (the
version from 3.2 is higher than the one you noted):

- **The schema version did not change:** check out the older tag and start it; nothing else.

  ```sh
  git checkout v1.1.1
  docker compose up -d --build
  ```

  Then check as in step 3. If the older release's `migrate` fails or its server does not start
  (its log says `The database schema does not match this server: …`), restore the backup as
  below all the same. That happens, for example, when a newer migration that cannot run in a
  transaction failed half-way and left its changes and a failed entry in the schema history.
- **The schema version changed:** restore the backup you made before the update. The older
  release would start on the newer schema (its `migrate` only warns, e.g. `Schema "public" has
  a version (6) that is newer than the latest available migration (5) !`, puts back its own
  runtime grants, and its server accepts newer migrations that succeeded), but its code was not
  written for the newer tables, so it can fail or write wrong data. So, in `deploy/`, with the
  name of the backup from 7.1:

  ```sh
  docker compose stop caddy server
  git checkout v1.1.1
  docker compose build
  backup=cwc-cwc-20260101T021700Z.dump        # the backup you made in 7.1
  sudo test -s "backups/$backup" && echo found
  ```

  **Stop here unless it printed `found`:** the next commands replace the database, so the
  backup must be there first (`sudo ls backups` lists the names). Then, in the same shell:

  ```sh
  docker compose exec -T db psql -v ON_ERROR_STOP=1 -U postgres <<'SQL'
  drop database if exists cwc;
  create database cwc owner cwc_owner;
  revoke all on database cwc from public;
  grant connect, temporary on database cwc to cwc_owner;
  grant connect on database cwc to cwc_app;
  SQL
  sudo docker compose cp "backups/$backup" db:/tmp/restore.dump \
    && docker compose exec db sh -c \
      'PGPASSWORD="$(cat /run/secrets/db_migration_password)" pg_restore --exit-on-error --single-transaction \
         -h localhost -U cwc_owner -d cwc /tmp/restore.dump; status=$?; rm -f /tmp/restore.dump; exit $status' \
    && docker compose up -d
  ```

  These are steps 2 to 4 of [deploy/RESTORE.md](../deploy/RESTORE.md) (`deploy/backups` is
  root-only, hence `sudo` for the copy). You should see `DROP DATABASE`, `CREATE DATABASE`,
  `REVOKE`, `GRANT`, `GRANT`, nothing from `pg_restore`, and the containers starting. The `&&`
  starts the site only if the copy and the restore succeeded: if `pg_restore` printed an error,
  the containers stay stopped and `cwc` is empty. Do not run `docker compose up -d` then (its
  `migrate` would create an empty schema and the server would serve an empty site); fix the
  cause, e.g. the backup's name, and run the SQL and the restore again. Then do
  RESTORE.md step 4's checks and step 3 of this runbook; 3.2 shows the version you noted in
  7.1. Everything written since that backup is lost, and everyone signs in again.

### 7.3 PostgreSQL's Debian release

The database image's tag names its Debian release (`-trixie`). Moving to another Debian release
is a step of its own, with a reindex, never part of a normal update: README,
[Run your own server](../README.md#run-your-own-server), "PostgreSQL's Debian release". A
release that does it says so in its CHANGELOG section.

## 8. Importing desktop databases (optional)

If people used the desktop app on their own computers before, their accounts and reports can be
copied to the server, **before you announce the site** (README,
[Importing a desktop database](../README.md#importing-a-desktop-database-server)). For each
desktop database:

1. On the desktop computer, close the app, then copy the file to the VPS:
   `scp ~/.cwc/cwc.db you@203.0.113.10:cwc.db`.
2. On the VPS, back up first, then try it (`--dry-run` writes nothing):

   ```sh
   cd /srv/Clean-Water-Crowdsourcing/deploy
   docker compose run --rm backup
   docker compose run --rm --user "$(id -u):$(id -g)" -v "$HOME/cwc.db:/import/cwc.db:ro" \
     server import-sqlite /import/cwc.db --dry-run --on-conflict=rename
   ```

   You should see a report starting with `DRY RUN, no rows were written.`, then the accounts and
   reports it would import, rename or skip. Read it; the README explains every option.
3. Run it again without `--dry-run`:

   ```sh
   docker compose run --rm --user "$(id -u):$(id -g)" -v "$HOME/cwc.db:/import/cwc.db:ro" \
     server import-sqlite /import/cwc.db --on-conflict=rename
   ```
4. Delete the copy: `rm ~/cwc.db` (it holds password hashes and e-mail addresses).

People sign in with their old usernames (or the renamed ones the report lists) and passwords.
