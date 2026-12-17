# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Stocka Backend — a Spring Boot 4.0.6 REST API (Java 25) providing JWT-based authentication and role-based authorization. Uses MariaDB 11 for persistence and Maven for builds.

## Build & Run Commands

```bash
# Start MariaDB (required before running the app)
docker compose up -d

# Build
./mvnw clean package

# Build (skip tests)
./mvnw clean package -DskipTests

# Run in dev mode (with live reload via DevTools)
./mvnw spring-boot:run

# Run all tests
./mvnw test

# Run a single test class
./mvnw test -Dtest=BackendApplicationTests
```

The app runs on port **9095**. MariaDB is exposed on host port **3307**.

## Architecture

Module-based layout under `src/main/java/com/stocka/backend/modules/`:

```
modules/
├── auth/          Controller + service for signup/login
├── bootstrap/     RoleSeeder (order=1) and AdminSeeder (order=2) run on startup
├── health/        GET /health (public)
├── contract/      OutputKind + OutputCatalog (copy of rpi4-system/contract/catalog.json) + GET /contract/catalog
├── roles/         Role entity (USER, ADMIN) + repository
├── security/      SecurityConfiguration, JwtAuthenticationFilter, JwtService
├── users/         User entity, UserController, AdminController, UserService
├── oauth/         OAuth 2.1 authorization server for MCP connectors (login/consent pages, DCR, CIMD, connected apps)
├── mcp/           MCP server at /mcp (resource server chain, tools, resources, prompts)
├── timelines/scene/  Scene document model, operations (SceneEditor), validator and summary shared by REST and MCP
└── timelines/show/   stocka-show package + .belen.zip bundle generated server-side (ShowPackageBuilder, ShowBundleWriter)
```

Each module follows **Controller → Service → Repository** layering with constructor-based DI.

### Authentication & Security

- Stateless JWT auth (HMAC-SHA256, 24h expiration, JJWT library)
- `JwtAuthenticationFilter` extracts Bearer token, validates, and sets `SecurityContext`
- BCrypt password encoding
- Public endpoints: `/auth/**`, `/health`. Everything else requires authentication.
- Role-based access via `@PreAuthorize` annotations (e.g. `hasRole('ADMIN')`)
- User entity implements `UserDetails`; email is used as the Spring Security username
- Sign-in with Google (`/auth/oauth/google/*`) is off unless `oauth.google.enabled` (`GOOGLE_OAUTH_ENABLED`) is
  `true`: disabled it answers 404 `auth.oauth_disabled`, and enabling it under a `prod` profile fails on startup
  (`GoogleOAuthProperties`). The frontend mirrors it with `NUXT_PUBLIC_OAUTH_GOOGLE_ENABLED` (button hidden, BFF 404).
  Production signs in with email + password + 2FA only; the frontend carries the requested destination in `?next=`
  (`app/utils/nextPath.ts`) through login, signup, verification and expired sessions.

### Database

- MariaDB 11 via Docker Compose (container: `stocka-bd`, port 3307→3306)
- Spring Data JPA with `ddl-auto=update` (auto schema migration)
- H2 available as test-scoped dependency
- Entities: `User` (ManyToOne → `Role`), `Role` (enum: USER, ADMIN)

### Bootstrap Seeders

On startup, `RoleSeeder` creates USER/ADMIN roles, then `AdminSeeder` creates a default admin account. Both are idempotent (skip if data exists).

## API Endpoints

| Method | Path           | Access        | Description              |
|--------|----------------|---------------|--------------------------|
| GET    | `/health`      | Public        | Health check             |
| POST   | `/auth/signup` | Public        | Register user; optional `next` (same-origin path) travels in the verification link as `/verificar-email?token=&next=` |
| POST   | `/auth/login`  | Public        | Login, returns JWT       |
| GET    | `/users/me`    | Authenticated | Current user profile     |
| GET    | `/users`       | ADMIN         | List all users           |
| POST   | `/admins`      | ADMIN         | Create admin user        |
| POST   | `/webhooks/resend` | Public (Svix-signed) | Resend webhook events (only when `EMAIL_PROVIDER=resend`) |
| GET    | `/contract/catalog` | Authenticated | Output catalog (kinds, actions, board rules) shared with the belén player |
| GET    | `/organizations/{orgSlug}/search/status` | any member | Semantic index status (XEYE) |
| POST   | `/organizations/{orgSlug}/search/reindex` | OWNER, MANAGER | Rebuild the organization's semantic index |
| POST   | `/admin/search/reindex` | ADMIN | Rebuild every organization's semantic index |
| POST   | `/admin/attachments/thumbnails/backfill?batch=` | ADMIN | Generate the thumbnails of up to `batch` (1..500) IMAGE attachments that have none; `{processed, generated, failed, remaining}`, repeat until `remaining` is 0 |
| GET    | `/.well-known/oauth-authorization-server`, `/.well-known/oauth-protected-resource[/mcp]` | Public | OAuth discovery (RFC 8414 / RFC 9728) |
| GET/POST | `/oauth2/authorize`, `/oauth2/token`, `/oauth2/jwks`, `/oauth2/revoke` | OAuth clients | Spring Authorization Server endpoints |
| POST   | `/oauth2/register` | Public (rate-limited) | Dynamic client registration (RFC 7591), public clients only |
| GET/POST | `/auth/connect/login`, `/auth/connect/2fa`, `/oauth2/consent` | Browser | Login + consent pages of the authorization server (Thymeleaf) |
| POST   | `/mcp` | MCP access token | MCP server (Streamable HTTP, stateless, JSON-RPC) |
| GET/DELETE | `/users/me/connected-apps[?clientId=]` | Authenticated | OAuth clients the user authorized; revoke |
| POST   | `/organizations/{orgSlug}/timelines/{id}/duplicate` | OWNER, MANAGER, USER | Copy of the timeline and its scene (scene version 1); optional `{name}`, else the first free `"<name> (còpia N)"` in the `Accept-Language` (`timelines.copy_name*`); 409 `timelines.name_conflict`. MCP: `timeline_duplicate` |
| POST   | `/organizations/{orgSlug}/timelines/{id}/scene/ops` | OWNER, MANAGER, USER | Apply scene operations atomically (see `SceneOp`) |
| GET    | `/organizations/{orgSlug}/timelines/{id}/scene/summary` | any member | Compact scene view with validation findings |
| POST   | `/organizations/{orgSlug}/timelines/{id}/scene/validate` | any member | Validation report of the scene |
| GET    | `/organizations/{orgSlug}/timelines/{id}/show` | any member | `stocka-show` v3 package built server-side (404 no scene, 422 `timeline_shows.invalid` + issues) |
| GET    | `/organizations/{orgSlug}/timelines/{id}/bundle` | any member | `.belen.zip` (`show.json` + `assets/` + `manifest.json`) streamed; 404 `timeline_shows.asset_not_found` |
| POST   | `/player/heartbeat` | Public (`Authorization: Device <token>`, 120/min per IP) | Heartbeat of a registered belén player; 204 / 401 `devices.token_invalid` |
| GET    | `/player/logs/cursor` | Public (`Authorization: Device <token>`, 240/min per IP with the next row) | How far each log file of the player is stored: `{files: {name: end}, since}` |
| POST   | `/player/logs?file=&from=` | Public (`Authorization: Device <token>`) | Raw bytes `[from, from+len)` of a log file; idempotent, `{file, end, stored}`; 409 `devices.log_offset_mismatch` (`params.expected`), 413 `devices.log_too_large` |
| GET/POST | `/devices/{uuid}/logs/cursor`, `/devices/{uuid}/logs?file=&from=` | Authenticated, may control a device with that player uuid | The belén app carrying the log of a player without Internet; 404 `devices.not_found` |

### Domain endpoints (under `/organizations/{orgId}/...`)

Org membership roles: `OWNER`, `MANAGER`, `USER`, `SPECTATOR` (read-only).

| Method | Path                                          | Access (org role)         | Description                     |
|--------|-----------------------------------------------|---------------------------|---------------------------------|
| POST   | `/locations`                                  | OWNER, MANAGER            | Create location (root or child) |
| GET    | `/locations` / `/locations/tree` / `/{id}`    | any member incl. SPECTATOR| List/tree/detail                |
| PATCH  | `/locations/{id}`                             | OWNER, MANAGER            | Rename / move (no cycles)       |
| DELETE | `/locations/{id}`                             | OWNER, MANAGER            | Soft-delete (must be empty)     |
| POST   | `/piece-types` (+`/{id}/attributes`)          | OWNER, MANAGER            | Create types and attributes     |
| GET    | `/piece-types` / `/{id}`                      | any member                | List / detail                   |
| PATCH  | `/piece-types/{id}` (+`/attributes/{attrId}`) | OWNER, MANAGER            | Rename, toggle required, etc.   |
| DELETE | `/piece-types/{id}` (+`/attributes/{attrId}`) | OWNER, MANAGER            | Soft-delete (no pieces)         |
| POST   | `/pieces`                                     | OWNER, MANAGER, USER      | Create piece                    |
| GET    | `/pieces` (filters) / `/{id}`                 | any member                | Paginated list / detail         |
| PATCH  | `/pieces/{id}`                                | OWNER, MANAGER, USER      | Update fields/values            |
| DELETE | `/pieces/{id}`                                | OWNER, MANAGER, USER      | Soft-delete                     |
| GET    | `/pieces/{id}/history`                        | any member                | Diff-based history              |
| POST   | `/pieces/{id}/attachments`                    | OWNER, MANAGER, USER      | Upload IMAGE, DOCUMENT or AUDIO (`durationMs` optional) |
| GET    | `/pieces/{id}/attachments(?kind=)`            | any member                | List                            |
| GET    | `/pieces/{id}/attachments/{aid}/download`     | any member                | 302 to presigned URL            |
| GET    | `/pieces/{id}/attachments/{aid}/content`      | any member                | Streams the bytes through the backend (what the frontend and the editor use: browsers never reach R2, which Spanish ISPs block during LaLiga matches); `ETag` `"att-<id>-orig"` + `Cache-Control: private, max-age=1y, immutable`, 304 on `If-None-Match` |
| GET    | `/pieces/{id}/attachments/{aid}/thumbnail`    | any member                | JPEG thumbnail of an IMAGE (long side `PIECE_THUMBNAIL_MAX_SIDE`, 512) generated at upload, same immutable cache, `ETag` `"att-<id>-thumb"`; without one (other kinds, not yet backfilled, undecodable) the original with `max-age=300` |
| DELETE | `/pieces/{id}/attachments/{aid}`              | OWNER, MANAGER, USER      | Soft-delete + best-effort R2 rm |
| GET    | `/pieces/export(?format=csv\|xlsx&filters)`   | any member                | Bulk export (CSV/XLSX), filtered |
| GET    | `/pieces/import/template(?format=)`           | OWNER, MANAGER, USER      | Empty header-only template       |
| POST   | `/pieces/import(?format=&mode=&dryRun=)`      | OWNER, MANAGER, USER      | Bulk import; dry-run preview then all-or-nothing commit |
| GET    | `/devices`                                    | any member (admin-owned org) | Registered players with `online` + last heartbeat |
| POST   | `/devices`                                    | OWNER, MANAGER (admin-owned org) | Register a player; returns the heartbeat token once |
| PATCH  | `/devices/{id}`                               | OWNER, MANAGER            | Name, `localUrl`, `pin` (all optional; empty clears; 409 `devices.name_taken`) |
| PATCH  | `/devices/{id}/connection`                    | OWNER, MANAGER, USER      | Editor saves `localUrl`, `pin`, `deviceId` after reaching the Pi on the LAN |
| DELETE | `/devices/{id}`                               | OWNER, MANAGER            | Soft-delete (name renamed `::deleted::<id>`) |
| POST   | `/devices/{id}/rotate-token`                  | OWNER, MANAGER            | New heartbeat token; the old one dies immediately |
| GET    | `/devices/{id}/logs`                          | any member (admin-owned org) | Log files kept in Stocka: `{file, day, size, lines, firstAt, lastAt, syncedAt}` |
| GET    | `/devices/{id}/logs/{file}(?tail=&download=)` | any member (admin-owned org) | The file as the player wrote it, or its last lines (≤ 5000); `text/plain` |
| GET    | `/devices/{id}/logs/archive?from=&to=`        | any member (admin-owned org) | Zip of the files of a period (≤ 62 days) |
| GET    | `/devices/{id}/usage(?from=&to=&zone=&visitGap=)` | any member (admin-owned org) | Push-button statistics of a period (default last 30 days): totals, per day/hour, weekday × hour, hold time, outcomes, moment of the show |
| GET    | `/devices/{id}/usage/export` (same params)    | any member (admin-owned org) | The same as an Excel report (`.xlsx` from a template, charts included, one row per event); 422 `devices.usage_too_large` |

Ports (`/organizations/{orgId}/ports`, gated to admin-owned orgs) carry a closed `kind` from the
output catalog v3 (`relay`, `gpio_expander`, `led_strip`, `led_segment`, `motor`, `audio`, `moving_head`,
`sensor`; the projector kind `video` disappeared on 2026-10-20, migration `V25__contract_v3.sql` cleans its rows,
`button` became `sensor` with `onActive: play` on 2026-10-21, `V26__motors_and_sensors.sql`, and the relay action
`pulse(duration)` became `double_pulse(first_press, gap, second_press)` on 2026-10-22, `V27__relay_double_pulse.sql`,
which also turns the legacy `focoOff` into a `double_pulse` 5 / 0.05 / 0.1) plus a
per-kind `config` validated by `PortConfigValidator`. A relay takes either `pin` (native GPIO, optional `activeLow`)
or `expander` + `channel` (0–15) naming a `gpio_expander` port (MCP23017: `chip`, `bus`, `address` 0x20–0x27,
`activeLow`), mirroring strips and segments: channel unique per expander, address unique per bus, rename cascades,
delete refused while relays depend on it (`ports.expander_in_use`), and GPIO 2/3 reserved for I2C while an expander
exists (`ports.i2c_pin_reserved`). Relay actions are `turn_on(time?)`, `turn_off(time?)` (time = clip length) and
`double_pulse(first_press, gap, second_press)`: closed, open, closed, then open; three required seconds that are not the
clip length, meant as static values of the piece-type action. A relay may be **on at rest** (`defaultOn`, 2026-12-08,
no migration, native or on an expander): the player switches it on when it starts and puts it back on whenever the show
ends or stops, a test is released and in the safe state; only a `turn_off` clip or cutting the port on the device
(the cut survives a restart) switches it off. It travels in `hardware.<relay>.defaultOn`, so it is inside the show hash. Motors are H-bridge outputs: `pinForward` + `pinReverse` or `expander` +
`channelForward` + `channelReverse` (`ports.motor_outputs_invalid`, `params.reason`), required `maxTimeForward` /
`maxTimeReverse` (hard cuts), optional `limitForward` / `limitReverse` naming `sensor` ports (`ports.sensor_not_found`;
deleting one in use is `ports.sensor_in_use`, renaming cascades), `lockOnTimeout`, `switchDelayMs`; actions `forward`,
`reverse` (time = clip length) and `stop`. Sensors (infrastructure) take `pin` or `expander` + `channel` like relays
(`ports.pin_or_expander`), `activeLow` (default true), `pull` (no `down` on an expander), `debounceMs` and `onActive`
`none|play|stop_show|panic`; expander channels are shared by relays, motors and sensors. A sensor with
`source: measured` (2026-10-23, no migration) instead reads a value through a `model` of `profiles.sensor`
(`SensorProfile`: `wiring` `i2c`/`onewire`/`trig_echo`, `addresses`, `quantities` with unit and range, `pollMs`):
`vl53l0x`, `hc-sr04` (`pinTrig` + `pinEcho`), `ds18b20` (`Port.pin` + optional `deviceId`), `bme280` (`quantity`);
`threshold` inside the quantity range, `activeWhen` `above|below`, `hysteresis`, `pollMs`; any inconsistency is
`ports.sensor_config_invalid` with `params.reason`. I2C sensors share the bus with the expanders: one device per
`bus:address` (the profile's first address by default, `ports.i2c_address_conflict`) and GPIO 2/3 reserved while any
I2C device exists. V26 converts old motors
(`pinR`/`pinL`/`sensorPin`/`downTime`/`maxUpTime` → new keys + a `<motor>-límit` sensor) and renames the type actions
`start_up`/`start_down` to `forward`/`reverse`. Moving heads (`moving_head`: `profile`
`varytec-hero-wash-712z`, `address` 1–512) must fit `profiles.moving_head.<id>.channels` inside the 512-channel
universe without overlapping (`ports.dmx_address_range` / `ports.dmx_address_conflict`); piece types may declare a `kind`, in which
case their actions are validated against the catalog by `ActionCatalogValidator`. Since 2026-11-06 a moving head also
keeps its **named positions** (`config.positions`, catalog type `positions`: list of `{name, pan?, tilt?, zoom?,
intensity?, color?, white?}` in the units of `set`; `HeadPositions`, validated against the profile ranges by
`PortConfigValidator` → `ports.position_invalid` + `params.reason`), and `set` takes a `position` param (catalog type
`position`): the clip names a position and each port the clip drives goes to **its own** values, so one piece type
"Cabezal" serves every head. `ShowPackageBuilder.resolvePosition` writes the resolved values into the show (explicit
clip params win, the name never travels; `E_POSITION_UNKNOWN` when a port lacks it, also in `SceneValidator` through
`PortRef.positions`); `hardware.<head>.positions` travels with the config and the Pi resolves `set(position=)` too
(test mode). `set.from_position` (same type) animates **from one position to another in one clip**: the export writes an
immediate `set` to the start position right before the timed one (same `t`, stable order). The frontend saves them from the device page («Desa com a posició» after moving the head with sliders).
Plan: `../timeline-editor/docs/plan/posiciones-cabezal.md`. The catalog JSON
is a byte-identical copy of `rpi4-system/contract/catalog.json` (also copied to
`timeline-editor/app/data/catalog.json`): change it there first.

Devices (`modules/devices/`, `/organizations/{orgSlug}/devices`, same gating as ports) are the Raspberry Pi
players of an organization. Registering one returns a heartbeat token (`bht_` + 32 random bytes base64url)
exactly once; the row keeps only its sha256 (`token_hash`, unique) and first 8 chars (`token_prefix`). The Pi,
when it has Internet, posts `POST /player/heartbeat` (public, rate-limited `player.heartbeat.ip` 120/min) with
`Authorization: Device <token>` and `{deviceId, state, showHash?, showName?, showTimelineId?, overrides?, version?, uptimeS?,
netMode?, error?, alerts?}` (alerts: last ≤ 20 `{code, port, message, at}`, stored in `last_alerts` and exposed as
`lastAlerts`); `DeviceService.recordHeartbeat` binds `device_id` on the first call (a different uuid
later is accepted and logged at WARN), stores every `last_*` column and `last_ip` from `ClientIpResolver`.
`online` = `lastSeenAt` within `stocka.devices.online-window` (`DEVICES_ONLINE_WINDOW`, default `PT5M`);
`heartbeatUrl` in the creation response comes from `stocka.devices.heartbeat-base-url`
(`DEVICES_HEARTBEAT_BASE_URL`, defaults to `stocka.oauth.issuer`; blank derives it from the request).
Since `V30__device_local_connection.sql` (2026-10-25) a device also keeps `local_url` (where the editor reaches
it on the LAN, normalized like the editor's `normalizePiUrl`: `scheme://host[:port]`, 8080 for plain http,
`devices.local_url_invalid`) and `pin` (6 digits, `devices.pin_invalid`, stored in clear because the editor sends
it to the Pi; exposed as `pin` only to `@orgSecurity.canControlDevices` = not SPECTATOR, `hasPin` for everyone):
the editor's «Dispositius» list is exactly the registered devices, so every computer and phone finds them
configured. The
device token is never an API credential: `JwtAuthenticationFilter` only reads `Bearer` and the REST chain
rejects it with 401. Since `V31__device_logs.sql` (2026-10-26) Stocka also keeps the players' **log**: the Pi writes one
file per day (`system-YYYY-MM-DD.log`) and uploads what is missing by file and byte offset itself when it has Internet
(`/player/logs`, device token) while the belén app carries it when it has not (`/devices/{uuid}/logs`, user session,
device found by the uuid the Pi generates among the orgs where the user `canControlDevices`). `DeviceLogService`
trims what is already stored under a lock on the device row, so the Pi and an app never store a byte twice; pieces
live gzipped in R2 (`device-logs/<deviceRowId>/<file>/<from>-<to>.log.gz`) and `device_log_chunks` only indexes them
(day, offsets, lines, first/last time, source `DEVICE`/`USER`). `stocka.devices.logs.*` (`DEVICE_LOGS_*`): retention
180 days (nightly `purgeExpired`), 2 MiB per upload, 5000 tail lines, 62-day archives. Plan:
`../timeline-editor/docs/plan/dispositivos-y-registro.md`. Since `V36__device_usage_events.sql` (2026-12-17) Stocka also
keeps the **usage of the push button**: the Pi writes `usage-YYYY-MM-DD.log` (one JSON line per event: `boot`, `press`,
`show_start`, `show_end`, `clock`; see `../rpi4-system/CLAUDE.md`) and it travels as one more log file, so nothing changes in
the protocol. `DeviceLogService.append` hands the new bytes of a `usage-*` file to `DeviceUsageIngestor`, which stores one
`device_usage_events` row per line (unique `(device_id, boot_id, seq)`, so a repeated upload stores nothing; unknown types
and broken lines are skipped; times in UTC) and re-times the events a Pi wrote before it knew the time from `mono` once a
reliable event of the same boot arrives (`time_reliable`, `time_corrected`). Usage files are hidden from the log list and
never purged (rows and R2 pieces are kept for good, to compare one Christmas with the next). `DeviceUsageService` computes
`DeviceUsageStatsDto` over a period in a zone (`stocka.devices.usage.*`, `DEVICE_USAGE_*`: zone `Europe/Madrid`, at most 400
days, visit gap 20 s, 200 000 events per report): presses, shows started, presses while the show ran and at which point of
the timeline (20 buckets and per show), hold time, wait after a show, outcomes, per day, per hour, weekday × hour, and
**visits** = an estimate of people (presses closer than the gap, or made during a show the button started, are one visit;
a push button cannot tell people apart). `UsageReportWriter` fills `resources/reports/device-usage.xlsx` (sheets in Catalan:
Resum with the charts, Per dia, Per hora, Setmana, Distribucions, Moment del show, Registre; cells by `UsageReportLayout`)
and streams it; the template is generated by `UsageReportTemplateGenerator` in the test sources
(`./mvnw test -Dtest=UsageReportTemplateTest -Dusage.template.write=true`), never edited by hand. MCP: `devices_list`,
`device_usage_stats` (`DeviceTools`, read scope). The frontend device page shows it («Ús del polsador») and downloads the Excel.
Table `devices` (`V24__devices.sql`; `V28` adds `last_show_timeline_id`, the timeline the active
show was exported from, exposed as `lastShowTimelineId`), soft-deleted with the org cascade.

Import/export share the piece column schema (fixed columns + one column per
attribute, named `"<Type> / <DisplayName>"` or `"Org / <DisplayName>"`).
References are by human-readable name: `owner_email`, `location_path`
(`Almacén/Estante`), `piece_types` (`;`-separated). `mode=create` (default) or
`upsert` (match existing by `serialNumber`); `dryRun=true` validates without
writing and returns a per-row report; `dryRun=false` rejects with 422 (writing
nothing) if any row is invalid. Blank cells mean "leave unchanged" — import never
clears fields, and attachments are out of scope. Caps:
`stocka.pieces.import-export.max-{import,export}-rows`.

### Email providers

Three interchangeable providers behind a single `EmailService` interface, selected via
`app.email.provider` (`EMAIL_PROVIDER` env var):

| Provider | When to use | Behavior |
|----------|-------------|----------|
| `local` (default) | Local dev | Renders the email and writes the HTML to `${EMAIL_LOCAL_DIR:target/emails}` |
| `smtp`            | Self-hosted SMTP / MailHog | Sends through `JavaMailSender` |
| `resend`          | Production / staging | Sends through Resend HTTP API with idempotency keys + Spring Retry exponential backoff; webhooks land at `POST /webhooks/resend` |

Templates (Thymeleaf, under `resources/templates/email/`) and i18n bundles
(`messages_{es,ca,en}.properties`) are shared across providers.

Resend variables:
- `EMAIL_PROVIDER=resend`
- `EMAIL_FROM=onboarding@resend.dev` — sandbox: only delivers to your Resend account email.
  Verify a domain at https://resend.com/domains and switch to `Stocka <no-reply@your-domain>`.
- `RESEND_API_KEY=re_...` — required.
- `RESEND_WEBHOOK_SECRET=whsec_...` — **optional**. When empty/unset, the `/webhooks/resend`
  endpoint is not registered (sending still works). Set it to the Svix signing secret from
  the Resend webhook config to enable the endpoint. Format: `whsec_` followed by standard
  base64 (alphabet `[A-Za-z0-9+/]`, no underscores) — copy verbatim from the Resend dashboard.
- `RESEND_MAX_RETRIES` (default `3`) and `RESEND_INITIAL_BACKOFF_MS` (default `500`) tune the
  retry policy applied to HTTP 429 / 5xx / network errors.

### Email notifications (lifecycle events and digests)

`PieceService`, `LocationService`, `PieceTypeService` (and `ContactService` when linking a contact migrates
its pieces) publish a `ResourceLifecycleEvent` (`PIECE`/`LOCATION`/`PIECE_TYPE` × `CREATED`/`EDITED`/`DELETED`;
attachments and the bulk import publish nothing). `ResourceLifecycleEventListener` (after commit, async) upserts
one row per `(org, kind, resourceId)` in `pending_resource_events`; `PendingResourceEventFlusher` (every
`NOTIF_FLUSH_INTERVAL_MS`, 15 s) hands the rows whose last event is older than `NOTIF_WINDOW_MS` (60 s) to
`PendingResourceEventDispatcher`, which reduces first/last action (`CREATED`+`DELETED` = nothing) and fans out to
every member but the actor according to `notification_preferences` (`NotificationPreferenceService.resolveOrDefault`;
default = pieces `CREATED`, `OWNED_ONLY`, nothing for locations/types). Since `V33__notification_delivery.sql`
(2026-10-29) each preference carries a `delivery` (`NotificationDelivery`): `INSTANT` sends one
`resource-lifecycle` email per resource right there; `BATCHED` (default) and `DAILY` park the event per recipient
in `notification_outbox` (`NotificationOutboxEntry`: snapshots of name, actor and URL). `NotificationDigestFlusher`
runs a tick (same interval) and a cron (`NOTIF_DIGEST_CRON`, `0 0 20 * * *`, zone `NOTIF_DIGEST_ZONE`,
`Europe/Madrid`); `NotificationDigestDispatcher.processGroup` sends one `activity-digest` email per
`(recipient, org)` when due (`BATCHED`: newest event older than `NOTIF_BATCH_WINDOW_MS`, 30 min, on a tick;
`DAILY`: on the cron; `INSTANT`: leftovers at the next tick), marks the rows `sent_at`, discards the rows of users
who left or lost their verified email, and the cron purges sent rows older than `NOTIF_RETENTION_DAYS` (30). The
digest groups the lines by kind and action (`ActivityDigestEmails`, times printed in the digest zone) and its Resend
idempotency key is `activity-digest/sha256(to|batchKey)` with `batchKey` = `org/firstId-lastId/count`. Endpoints:
`GET/PUT /users/me/notification-preferences[/{orgId}]` (`delivery` optional in the body, defaults to `BATCHED`).

### Storage (Cloudflare R2)

Attachments live in Cloudflare R2 via the AWS S3 SDK v2 (`software.amazon.awssdk:s3`). In dev
you can opt-in to the local fallback (`LocalR2StorageService`, active when
`stocka.r2.use-local=true`), which writes files to `${stocka.r2.local-dir:/tmp/stocka-r2/}`
and serves them through `LocalR2DownloadController` at `/dev/r2/**`.

**Production requires** `R2_USE_LOCAL=false` (the default), `R2_BUCKET`, `R2_ENDPOINT`,
`R2_ACCESS_KEY` and `R2_SECRET_KEY`. `R2Properties` fails fast on startup when
`use-local=true` and any active Spring profile contains `prod`, so attachments cannot be
silently written to ephemeral container storage in production (issue #17).

Per-piece attachment limits (configurable via `stocka.pieces.attachment.*`):
- IMAGE: jpg/png/webp/gif, max 25 MB, max 50 per piece.
- DOCUMENT: any MIME (incl. images), max 100 MB, max 50 per piece.
- AUDIO: mp3/wav/ogg/flac/m4a (what VLC plays on the belén RPi), max 50 MB, max 50 per piece;
  carries `durationMs` measured by the client. The timeline editor names the asset
  `<attachmentId>-<filename>` and reads the bytes from `/content`.

Every IMAGE also gets a **thumbnail** (2026-10-29, `V32__attachment_thumbnails.sql`): `AttachmentThumbnailService`
decodes the upload with source subsampling (a 16 384 px picture never materializes at full size), applies the
EXIF orientation (Thumbnailator), flattens transparency on white and writes a JPEG of at most
`stocka.pieces.attachment.thumbnail-max-side` px (`PIECE_THUMBNAIL_MAX_SIDE`, 512; quality
`PIECE_THUMBNAIL_QUALITY`, 0.82) stored at `<r2_key>.thumb.jpg`; WebP input needs the TwelveMonkeys reader on the
classpath. Columns `width`/`height` (displayed size of the original), `thumb_key`, `thumb_width`, `thumb_height`,
`thumb_size_bytes`; `PieceAttachmentResponseDto` exposes `width`, `height`, `hasThumbnail`. A generation or upload
failure never blocks the upload (the row keeps `thumb_key` NULL and `/thumbnail` falls back to the original). After
deploying, run `POST /admin/attachments/thumbnails/backfill` until `remaining` is 0 for the images uploaded before.
The frontend list/detail/gallery and the editor's catalog and board use `/thumbnail` as a plain `<img src>` through
their cookie proxies (browser cache + 304); only the lightboxes load `/content`.

### Semantic search (XEYE)

Optional, off by default. With `XEYE_SEARCH_ENABLED=true` and `XEYE_API_KEY` (an XEYE key with the
scopes `lists:write`, `trainings:write` and `search`), module `search/` keeps one public XEYE list
per organization (`stocka-org-<id>`, table `search_lists`) with one element per active piece
(table `search_entries`): `text` = name · serial, `description` = types, free text, location path,
owner and attribute values (`PieceSearchDocument`), `params.pieceId`. Piece lifecycle events
index/remove elements asynchronously (`PieceLifecycleSearchListener`); `SemanticSearchTrainer`
batches trainings like the activity digest (2026-10-29, `V35__search_training_last_change.sql`): every
change sets `pending_since` (first one) and `last_change_at` (always); a tick every
`XEYE_TRAINING_CHECK_MS` trains the pending lists whose **last** change is older than
`XEYE_TRAINING_DELAY` (30m), and a cron (`XEYE_TRAINING_CRON`, `0 0 0 * * *`, zone `XEYE_TRAINING_ZONE`,
`Europe/Madrid`) trains whatever is still pending; a list busy training (409) waits for the next quiet tick.
`GET /pieces?q=` then ranks through XEYE (`PieceSearchRanker` → `SemanticSearchRanker`, hits under
`XEYE_MIN_SCORE` dropped, at most `XEYE_MAX_RESULTS`), applies the structural filters on top and
falls back to `LIKE` when the feature is off, nothing is indexed yet or XEYE fails. On startup
`SemanticSearchBootstrap` indexes every organization that has no list yet (so enabling the key on
an existing installation backfills by itself); a full rebuild (`/search/reindex`) recreates every
element in two batch calls and is the fix when types/locations were renamed (those are not
re-indexed until the piece is edited). XEYE's own docs: https://xeye.es/docs.

### MCP server and OAuth 2.1

Assistants (Claude.ai, Claude Code, Cursor…) connect to `https://<backend>/mcp` with OAuth 2.1 + PKCE; the
backend is also the **authorization server** (Spring Security 7's authorization server, JDBC tables from
`V22__oauth_server.sql`). Three ordered security chains: `@Order(1)` `OAuthServerConfiguration` (`/oauth2/**`,
`/auth/connect/**`, `/.well-known/oauth-authorization-server`; the only chain with sessions, 10 min),
`@Order(2)` `McpSecurityConfiguration` (`/mcp`, protected resource metadata; resource server validating
RS256 tokens with `aud` = `MCP_RESOURCE_URL`), `@Order(3)` the REST chain. Tokens never cross: SPA JWTs are
refused by `/mcp`, MCP tokens by the REST API.

- Client registration: Client ID Metadata Documents (`CimdRegisteredClientRepository`, URL client ids, cached
  documents, `OAUTH_CIMD_TRUSTED_HOSTS` marks "verified" apps), anonymous DCR (`DynamicClientRegistrationController`,
  `OAUTH_DCR_ENABLED`), or rows inserted by hand in `oauth2_registered_client`. All public clients; loopback redirects
  (`localhost`, `127.0.0.1`) match on any port (`OAuthRedirectUriValidator`).
- Scopes (`OAuthScope`): `read`, `inventory:write`, `timelines:write`, `hardware:write`, `org:manage`, `delete`,
  `offline_access`; writes imply `read`; `delete` and `org:manage` are unticked by default on the consent page; the
  organization role still applies on top. Refresh tokens only with `offline_access`, rotated, capped by
  `OAUTH_REFRESH_ABSOLUTE_TTL` (`OAuthRefreshTokenGenerator`); public clients refresh with `client_id` only
  (`PublicClientRefreshAuthentication`).
- Access tokens: RS256 JWT (`OAUTH_JWK_PRIVATE_KEY`, PKCS#8 RSA PEM; ephemeral key outside `prod`), 30 min,
  claims `sub` = user id, `aud`, `email`, `tokenVersion`, `client_name` (`OAuthTokenCustomizer`). `/mcp` accepts a
  token only while its `oauth2_authorization` row exists (`McpAuthenticationConverter`), so revoking from
  "connected apps" (`ConnectedAppService`) is immediate.
- Tools: one `ToolSource` bean per domain in `modules/mcp/tool` (`ToolDefinition` = name, description, input
  record annotated with `@Param`, scope, hints, handler). `McpToolRegistry` is the only class touching the MCP SDK:
  it checks the scope, rate-limits per user, converts arguments, restores the `SecurityContext` on the SDK worker
  thread (services read the current user from it), serializes `structuredContent` + JSON text, and maps every
  exception to `{error, message, hint, params}` (`ToolErrorMapper`). JSON Schemas come from `ToolSchemas`
  (records → properties; `SceneOp` → `oneOf`). Resources (`stocka://guide`, `stocka://catalog`,
  `stocka://schema/scene`, `stocka://org/{slug}/overview`) and prompts live in `resource/` and `prompt/`.
- Port bindings of an item (2026-10-30; several ports per type with a track per port since 2026-11-04): `Item.ports`
  plus optional `portTypes` (port id → piece type the port plays for that item, or a list of type ids when the same
  port plays several types of the piece; absent = the port's own type; `PortTypesSerializer` writes a single role as a
  number so older scenes do not change). Compatibility is by kind (a relay port fits any relay type of the piece), the
  actions of a type drive the ports playing it (`ExecutionPlan` lists the port once per role, `ShowPort.pieceTypeId`),
  and `SceneValidator`/`ExecutionPlan` report `E_PORT_TYPE_MISMATCH` (role not a type of the piece),
  `E_PORT_KIND_MISMATCH` and `W_PORT_SHARED_ROLES` (one port plays several types of the piece: chosen on purpose, the
  tracks of all of them drive it). A type may drive **several ports** (a piece with two independent lights or motors):
  `Track.portId` (`SceneDocument.Track`, optional, lives in the scene JSON, no migration) makes a track drive only that
  port of the item, so the piece gets a track per relay; a track without port drives every port playing the action's
  type (`W_PORTS_TOGETHER` when there are several). Ops: `add_track {itemId, port?}`, `set_track_port {trackId, port?}`,
  `add_clip {itemId, port?}` (the port's track, created if missing); a clip on a port track must be of a type the port
  plays (`SceneEditor` refuses it in `add_clip`/`update_clip`/`move_clip`, `SceneValidator` and the export report
  `E_TRACK_PORT_MISMATCH`; a port the item is no longer bound to is `E_TRACK_PORT_UNBOUND`, and `set_item_ports`
  frees the tracks of a port it unbinds). The editor mirrors it (`utils/portRoles.ts`: one list per type with
  `addTypePort`/`moveTypePort`, «Pista» button per port, port tracks named «Peça · Port» on the timeline). The
  `show.json` does not change (events are per port), so neither the Pi nor the belén app are touched. Plans:
  `../timeline-editor/docs/plan/puertos-por-tipo.md`, `../timeline-editor/docs/plan/pistas-por-puerto.md`.
- Timelines are edited through `SceneOp` batches (`SceneEditor`, `SceneValidator`, `SceneSummary`,
  `SceneJsonCodec` keeps unknown editor fields) with optimistic `version`; since 2026-10-23 a show lasts until the
  end of its last clip (`SceneDocument` derives `durationMs`; the stored value only counts without clips; op
  `set_duration` removed); the same engine backs
  `POST …/scene/ops` for the editor. `shift_clips {fromMs, deltaMs, trackIds?}` (2026-12-05) adds or removes time in the
  middle of a show: every clip starting at or after `fromMs` moves by `deltaMs` (all tracks unless `trackIds`); a
  negative amount removes the stretch right before `fromMs` and is refused when it would go before 0, when a clip that
  stays starts inside it or when a clip would land on one of its own track that ended before it; clips already running
  at `fromMs` stay and the log names them. The editor mirrors the rules in `utils/shiftClips.ts` (Shift + dragging a
  clip's right edge pushes what follows; «Show → Afegeix o treu temps al cursor…»). Adding a tool = one `ToolDefinition` in the domain's `ToolSource` + a test.
- Show export (`modules/timelines/show`): `ShowPackageBuilder` is a 1:1 Java port of the editor's
  `utils/showPackage.ts` chain (`ExecutionPlan` ← `exportBundle.ts`, `ShowHardware`, `ShowCoerce`, `StripLayout`,
  `AudioAssets`, `ShowValidator` ← `contract/validate.py`); `ShowCanonicalJson` is the canonical form + sha256 of
  `tools/show_hash.py`, so the backend, the editor and the RPi agree on `meta.hash` (golden test:
  `belen-2026` → `sha256:6e46887d…`, `ShowPackageBuilderTest`/`ShowControllerIntegrationTest`). `ShowService`
  feeds it from `JpaSceneContext`, the org's ports and the AUDIO attachments of audio pieces (asset name
  `<attachmentId>-<file>`, unresolvable names are `E_ASSET_MISSING`). The scene's optional `schedule` (2026-10-23,
  `SceneDocument.Schedule`: `rule` `allow`/`block` + `windows` `{days, from, to}`, rules in `ScheduleRules`, op
  `set_schedule`, `E_SCHEDULE` in `SceneValidator`) is exported as `mode.schedule` (inside the hash, omitted when absent;
  `E_SCHEDULE_INVALID` / `W_SCHEDULE_UNUSED` in `ShowValidator.validateSchedule`): the Pi only lets a short press of an
  `onActive: play` sensor start the show inside the schedule, once it knows the time; `meta.pieces` (2026-10-26, outside
  the hash, omitted when empty) names the pieces bound to each hardware port (a piece on a strip also names its segment)
  so the player and the belén app show them next to each port (since 2026-11-12 a piece whose ports play different types is written «Piece · Type» on each one, «A / B» when a port plays several; mirrored in the editor's `piecesByPort`); `ShowBundleWriter` streams the
  `stocka-bundle` zip (`StreamingResponseBody`, assets STORED, manifest last). MCP tool: `timeline_show_export`.
- Config: `stocka.oauth.*` (`OAUTH_*`), `stocka.mcp.*` (`MCP_*`), `spring.ai.mcp.server.*` (protocol `STATELESS`,
  annotation scanner off). Tests enable everything through `src/test/resources/application.properties` and
  create the JDBC tables with `oauth2-schema-h2.sql`. End-to-end: `OAuthFlowIntegrationTest`,
  `McpToolsIntegrationTest` (helper `OAuthTestClient`). User guide: `docs/mcp.md`; design: `docs/plan/mcp-oauth.md`.

## API Testing

Bruno collections are in `bruno/`. See `bruno/README.md` for the recommended test sequence.

## Raspberry Pi del belén

Claude Code tiene acceso SSH directo a la Raspberry Pi que ejecuta el player (`ssh rpi4b '<comando>'`).
Todo lo relativo a la conexión, el despliegue y el estado del arranque está en `../rpi4-system/CLAUDE.md`.

---

## Core Purpose

The main objective of this backend is to allow users to manage **organizations** and their associated **assets ("pieces")** in a structured and flexible way.

Each user belongs to one or more organizations and can manage the pieces within those organizations depending on their permissions.

---

## Key Features

### 1. Authentication & User Management

* User registration and login
* Authentication (JWT-based or session-based)
* Role-based access control (RBAC)
* Association of users with organizations

### 2. Organization Management

* Create, update, and delete organizations
* Assign users to organizations
* Manage organization-level permissions

### 3. Piece Management (Core Domain)

Each **piece** represents an asset belonging to an organization.

A piece includes:

* Basic attributes (name, description, etc.)
* Custom attributes based on its type
* Associated images and files
* Ownership information
* Location within a hierarchical structure

### 4. Piece Types

* Define reusable **piece types**
* Each type can have its own schema of attributes
* Pieces inherit structure from their type

### 5. File & Image Storage

* All media (images and files) are stored in **Cloudflare R2**
* Backend handles upload, retrieval, and deletion
* References to files are stored in the database

### 6. Ownership

* Each piece can have one or more **owners**
* Ownership can be used for filtering, permissions, or tracking

### 7. Location System (Hierarchical)

* Locations are structured as a **tree**
* A location can contain:

  * Sub-locations
  * Pieces
* Enables flexible organization (e.g., warehouse → shelf → box)

---

## Storage

* Cloudflare R2 for object storage (images/files)

---

## Design Principles

* **Modularity**: Clear separation between domains (users, organizations, pieces, locations, etc.)
* **Scalability**: Designed to support growing data and users
* **Extensibility**: Piece types and attributes allow flexible data modeling
* **Security**: Authentication and authorization enforced across all endpoints
* **Maintainability**: Clean architecture and consistent coding practices

---

## Future Considerations

* Audit logs for tracking changes
* Advanced permissions system
* Search and filtering capabilities
* Pagination and performance optimizations
* Caching layer (e.g., Redis)
* Event-driven features (webhooks, notifications)

---

## Open Questions

(To be defined as the project evolves)

* What authentication strategy will be used (JWT, OAuth, etc.)?
* Will users belong to multiple organizations simultaneously?
* What level of granularity is required for permissions?
* How complex should piece-type attribute schemas be?
* Should location trees support reordering and drag-and-drop semantics?

---

## Summary

This backend serves as the central system for managing organizational assets in a structured, extensible way. It integrates relational data (MariaDB), object storage (Cloudflare R2), and a modern Java backend (Spring Boot), all packaged in a Dockerized environment for easy deployment.

---

## Skills a aplicar siempre

En cualquier tarea que toque código de este repo, lee y aplica las siguientes skills. Su contenido se carga automáticamente abajo gracias a las `@`-references:

- **Siempre** (cualquier cambio de código Java):
  - @.claude/skills/java-coding-standards/SKILL.md
  - @.claude/skills/java-springboot/SKILL.md
- **Cuando escribas o modifiques tests** (`src/test/...`):
  - @.claude/skills/java-junit/SKILL.md
- **Cuando añadas o modifiques tipos públicos** (clases, interfaces, métodos `public`):
  - @.claude/skills/java-docs/SKILL.md
- **Solo si tocas integración con Cloudflare R2** (almacenamiento de imágenes/ficheros):
  - @.claude/skills/cloudflare/SKILL.md
