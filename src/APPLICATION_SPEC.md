# FIXulator — Application Specification

> **Purpose:** Living reference document for AI coding sessions.  Read this
> before touching any code.  Update it whenever a significant feature is added
> or changed.
>
> **Last updated:** 2026-12-20

---

## 1. What is FIXulator?

FIXulator is an embedded-Jetty web application that acts as a **FIX protocol
simulator**, running sessions as an initiator (dialling out) or an acceptor
(listening).  It lets QA engineers and developers:

- Manage one or more FIX sessions (connect, disconnect, configure), as initiator
  or acceptor.
- Send New Order Single, Amend, and Cancel messages through templates or raw
  compose.
- Monitor inbound/outbound messages in real-time.
- Track the full order lifecycle (New → PartFilled → Filled → Cancelled …).
- Compose and send any arbitrary raw FIX message to the active session.
- Template parameterised FIX messages with placeholders, user inputs,
  value-mapped derived fields, and enumeration dropdowns.
- Receive market data — reference data, level-2 books, trades, statistics —
  over FIX 5.0 SP2 market data sessions, on the Market info page.

Every FIX session is either **order entry** or **market data**. Which code
serves which is recorded in §19; read it before changing anything that touches
sessions.

---

## 2. Tech Stack

| Layer | Technology |
|---|---|
| Language | Java 17 |
| Build | Maven (fat JAR via Maven Shade plugin) |
| HTTP server | Embedded Jetty (started by `Main.java`) |
| Web framework | Apache Wicket 10.3.0 (server-side component model) |
| FIX engine | QuickFIX/J 2.3.1 (initiator and acceptor) |
| Serialisation | Jackson + jackson-dataformat-yaml |
| Password hashing | jBCrypt |
| CSS/JS | Bootstrap 5.3.3 + Bootstrap Icons 1.11.3 (CDN) |
| Default port | 8080 (configurable via CLI argument to `Main`) |

**Build and run:**
```bash
cd src
mvn package -q
java -jar target/fix-simulator.jar          # port 8080
java -jar target/fix-simulator.jar 9090     # custom port
```

**CSP policy:** `script-src 'self' https://cdn.jsdelivr.net` — no inline
`onclick` or `<script>` blocks.  All JavaScript uses `addEventListener` in a
`DOMContentLoaded` IIFE.

---

## 3. Package Layout

Source is grouped by **plugin**, not by technical layer.  `core/` is the platform
that loads plugins and provides the shell; each plugin under `plugins/` owns its
own ports, implementations, and UI.

Inside every plugin:

| Sub-package | Holds | Visible to |
|---|---|---|
| `api/` | Ports and shared types | Other plugins compile against this |
| `internal/` | Implementations | The plugin itself |
| `ui/` | Wicket pages/panels + their `.html`/`.js`/`.css` | The plugin itself |

> Wicket resolves markup by classpath location, so a page's `.html` (and any
> `.js`/`.css` loaded via `PackageResourceReference`) must stay in the same
> package as its class.  Move them together, always.

```
com.npsoftdev.fixsimulator
├── Main.java                       — entry point, starts Jetty
│
├── core/                           — the platform
│   ├── FixSimulatorApplication.java  — Wicket WebApplication; wires all
│   │                                   services; hosts IRequestCycleListener
│   │                                   for remember-me
│   ├── FixSimulatorSession.java      — WebSession; authenticatedUser,
│   │                                   activeSessionId, activityDirection
│   ├── AppHome.java                  — resolves the runtime home holding
│   │                                   data/, logs/, fix-gateway.cfg
│   ├── plugin/                     — the plugin contract itself
│   │   ├── SimulatorPlugin.java      — id, label, icon, NavSection, pageClass,
│   │   │                               initialize(app)
│   │   ├── PluginRegistry.java
│   │   └── NavSection.java           — OVERVIEW | MONITORING | ADMIN
│   ├── ui/                         — app shell, owned by no plugin
│   │   ├── BasePage.java (+ .html)   — topbar, session switcher, nav, seqno
│   │   │                               modal, userZoneId()
│   │   ├── app.css
│   │   ├── HomePage.java (+ .html)   — dashboard: stats + recent messages
│   │   ├── JsEscape.java             — public; used by pages in every plugin
│   │   └── PagePermissions.java      — page → required Permission mapping
│   ├── logging/
│   │   ├── LogFileService.java       — port: read the active Logback file
│   │   ├── DefaultLogFileService.java  — 5 MB cap per readFrom; UTF-8 safe
│   │   │                                 across the read boundary
│   │   └── SystemLogsPage.java (+ .html/.css/.js)
│   └── desktop/                    — the tray-resident desktop shell
│       ├── TrayIntegration.java      — tray icon: Open / Exit; no-ops headless
│       ├── StartupNotice.java        — one-time "it lives in the tray" dialog
│       ├── DesktopSettings.java      — desktop.yaml; the "don't show" flag
│       └── AppIcon.java              — the icon, painted at the requested size
│
└── plugins/
    ├── connection/                 — 1. FIX connections
    │   ├── api/       ConnectionService, MessageLogService, SessionFacade,
    │   │              FixMessageListener, SessionPurpose
    │   ├── internal/  GatewayConnectionService, GatewayMessageLogService,
    │   │              LiveSessionFacade, MarketDataDictionary
    │   ├── ui/        ConnectionManagementPage, FixActivityPage (+ .js),
    │   │              ComposeMessagePanel (+ .js)
    │   └── DefaultFixGatewayPlugin.java
    │
    ├── marketdata/                 — 6. market data (needs connection)
    │   ├── api/       MarketDataService, SymbolSnapshot, Instrument, FeedState
    │   ├── internal/  GatewayMarketDataService, SymbolBook, MarketDataMessages,
    │   │              MdEntry, WatchlistStore, MarketDataSettings
    │   ├── ui/        MarketInfoPage (+ .js/.css), MarketDataFeedResource
    │   └── MarketDataPlugin.java
    │
    ├── order/                      — 2. orders + trades (needs connection)
    │   ├── api/       OrderService, TradeService
    │   ├── internal/  GatewayOrderService, GatewayTradeService,
    │   │              OrderTradeCacheService
    │   ├── ui/        OrdersPage, TradesPage
    │   └── DefaultOrderManagerPlugin.java  — also wires template + user services
    │
    ├── template/                   — 3. templates, dynamic values, mappings
    │   ├── api/       TemplateService, TemplateRepository, ValueMappingService,
    │   │              DynamicValueRegistry, FixMessageBuilder, MessageDispatcher,
    │   │              PlaceholderResolver, FieldSpec, FieldValue,
    │   │              FixMessageTemplate, TemplateScope, PlaceholderType,
    │   │              MessageSnapshot, DynamicValueDefinition, FixHeaderFields
    │   ├── internal/  Default* (builder, resolver, service),
    │   │              InMemory* (repository, registry, mappings),
    │   │              Yaml* (repository, registry, mappings)
    │   └── ui/        FixMessageTemplatesPage, FixMessageTemplateFormPage,
    │                  TemplateFormPanel (+ .js), DynamicValuesPage,
    │                  ValueMappingsPage
    │
    ├── persistence/                — 4. persistence for every other plugin
    │   └── api/       YamlPersistenceService  — atomic write: tmp → rename
    │
    └── user/                       — 5. authentication + authorization
        ├── api/       AuthService, UserRepository, RememberMeService,
        │              UserPreferencesService, User, Permission, RoleRegistry
        ├── internal/  DefaultAuthService, DefaultRememberMeService,
        │              YamlUserRepository, YamlUserPreferencesService
        └── ui/        LoginPage (+ .css), UserManagementPage
```

### Known coupling to resolve

The grouping is done; the decoupling is not.  These are the edges that still
stop a plugin from being independently loadable:

1. `order/api/OrderService` imports `template/api/MessageSnapshot`, so plugin 2
   requires plugin 3 at compile time.  It should be optional.
2. `core/ui/HomePage` calls `FixActivityPage.parseTags/msgTypeName/buildSummary`
   — the dashboard reaches into a plugin page for FIX formatting.  Those helpers
   were made `public` so the split would compile; they belong in a shared
   FIX-format utility.
3. `persistence` exposes the concrete `YamlPersistenceService` as its `api`.
   Extracting a `PersistenceService` port would let a plugin persist elsewhere.
4. `DefaultFixGatewayPlugin` is instantiated nine times as a generic nav-entry
   holder for unrelated pages.  Nav registration and plugin identity should be
   separate concerns.

---

## 4. Data Files (all under `<app home>/data/`)

The **app home** is resolved by `core/AppHome.java`:

1. `-Dfixulator.home=<path>` — explicit override, wins everywhere.
2. `FIXULATOR_HOME` environment variable — same, for service managers.
3. `-Dfixulator.packaged=true` (set by the jpackage launchers) — the per-user
   application-data directory: `%LOCALAPPDATA%\FIXulator`,
   `~/Library/Application Support/FIXulator`, or `$XDG_DATA_HOME/fixulator`.
4. Otherwise the working directory — unchanged development behaviour.

Installed builds must not use the working directory: jpackage installs into
`/Applications`, `C:\Program Files`, or `/opt/fixulator`, none of which a normal
user may write to.

| File | Contents | Written by |
|---|---|---|
| `users.yaml` | User accounts | `YamlUserRepository` |
| `users.yaml.sample` | Starter template (committed) | manual |
| `remember-me-tokens.yaml` | Browser remember-me tokens (30-day TTL) | `DefaultRememberMeService` |
| `user-preferences.yaml` | Per-user last-active-session prefs | `YamlUserPreferencesService` |
| `templates.yaml` | FIX message templates | `YamlTemplateRepository` |
| `dynamic-values.yaml` | Custom dynamic value definitions | `YamlDynamicValueRegistry` |
| `value-mappings.yaml` | Named key→value mapping tables | `YamlValueMappingService` |
| `orders-*.yaml` | Persisted order maps per session | `GatewayOrderService` |
| `trades-*.yaml` | Persisted trade maps per session | `GatewayOrderService` |
| `messages-*.yaml` | Persisted message log per session | `GatewayMessageLogService` |
| `desktop.yaml` | Tray/startup-notice preferences (per install, not per user) | `DesktopSettings` |
| `market-watchlists.yaml` | Per-user market data session + watched symbols | `WatchlistStore` |
| `market-data.yaml` | `maxSymbolsPerUser` (default 10); written with defaults on first start | `MarketDataSettings` |
| `dictionaries/FIX50SP2-marketdata.xml` | Patched FIX 5.0 SP2 dictionary for market data sessions (generated) | `MarketDataDictionary` |

**Gitignore rule:** `*.yaml` is ignored; `*.yaml.sample` is tracked.
`src/fix-gateway.cfg` (written during tests) is also ignored.

---

## 5. FIX Session Configuration

Stored in `fix-gateway.cfg` in the app home (or on the classpath as a fallback).
Managed through the Connection Management page.  Uses QuickFIX/J
`FileStoreFactory` so sequence numbers survive restarts.

### Session purpose

Every `[SESSION]` carries `SessionPurpose=ORDER_ENTRY` or `SessionPurpose=MARKET_DATA`
(`connection/api/SessionPurpose`; QuickFIX/J ignores the key). A session without
one predates market data: `DefaultFixGatewayPlugin.migrateSessionPurposes` marks it
`ORDER_ENTRY` at startup and persists the file. The Connection Management page sets
it through a *Purpose* dropdown; choosing *Market data* fixes the version to
FIX 5.0 SP2 / `FIXT.1.1`.

A market data session gets extra per-session settings from
`applyMarketDataSettings` — order entry sessions are untouched:

| Setting | Why |
|---|---|
| `UseDataDictionary=Y`, `TransportDataDictionary=FIXT11.xml`, `AppDataDictionary=<data>/dictionaries/FIX50SP2-marketdata.xml` | Without a dictionary QuickFIX/J cannot split repeating groups: each MD entry overwrites the last. |
| `ValidateUnorderedGroupFields=N` | **Load-bearing.** SME's entry fields are not in dictionary order; with this on, QuickFIX/J stops parsing at the first such field and silently drops the rest of the message. |
| `ValidateIncomingMessage=N`, `ValidateFieldsOutOfOrder=N`, `AllowUnknownMsgFields=Y`, … | SME puts body fields after groups and `LastUpdateTime` after the W entries — legal FIX that strict settings refuse. A simulator should show what the venue sent. |
| `SLF4JLogIncomingMessageCategory=quickfixj.msg.incoming.marketdata` | Kept at WARN in `logback.xml`; set it to INFO to trace a feed. |

`MarketDataDictionary` derives the dictionary at runtime from the `FIX50SP2.xml`
inside quickfixj-core, adding `AggressorSide (2446)` to the W and X entry groups and
`TradeID (1003)` to the W entry group. The stock dictionary lacks them, and an
unknown entry field ends the group early — SME's integration notes warn about
exactly this.

### Initiator and acceptor sessions

Each session gets its own **`Connector`**, chosen by its `ConnectionType`:
`SocketAcceptor` for `acceptor`, `SocketInitiator` for everything else.
`DefaultFixGatewayPlugin.isAcceptor` makes that call.

> **The connector type must match the session's `ConnectionType`.** Handing an
> acceptor session to a `SocketInitiator` does **not** throw — it creates no
> session, never fires `onCreate`, and so the session never reaches `sessionIDs`
> and disappears from the UI while its config sits correctly in the `.cfg` file.
> That was a real bug; `ConnectorSelection` in `DefaultFixGatewayPluginTest`
> pins the behaviour down.

Sessions are created by `Connector.start()`, not by the constructor — for an
acceptor that happens as it binds its port. `startSessionConnector` therefore
starts the connector *before* looking the session up to log it out.

**Acceptor lifecycle:** the connector binds its port as soon as the session
starts, while the session itself stays logged out until the user presses
Listen — mirroring an initiator, whose connector runs without dialling.
Listen (`Session.logon()`) is what lets an inbound logon succeed. Two acceptor
sessions cannot share a port, since each owns a separate connector.

### The Connect / Listen control

`ConnectionService.getSessionActivity` collapses status and user intent into the
three states the control renders, so `BasePage` and `ConnectionManagementPage`
share one definition rather than each deriving it:

| Activity | Meaning | Control |
|---|---|---|
| `IDLE` | never started, or stopped | **Connect** / **Listen** (green) |
| `PENDING` | initiator dialling, or acceptor bound and waiting | **Stop Connecting** / **Stop Listening** (amber) |
| `ESTABLISHED` | counterparty logged on | **Disconnect** (red), unchanged |

`PENDING` is exactly "enabled by the user but not logged on" — a distinction
`getStatus()` cannot make, since a session retrying a refused connection and one
the user never started are both outside `CONNECTED`. A counterparty dropping
while the session is still enabled returns it to `PENDING`, not `IDLE`, because
the session is still trying.

A session that fails to start — an acceptor whose port is taken, most likely —
is logged and skipped rather than aborting startup, so the UI stays available
to fix the configuration.

---

## 6. Authentication & Session Persistence

### Login flow
1. `LoginPage` validates credentials via `AuthService.authenticate` (BCrypt).
2. Session limit check via `AuthService.canStartSession`.
3. `session.bind()` → `session.signIn(user)` → `AuthService.registerSession`.
4. `FixSimulatorApplication.restoreActiveSession` restores the last-selected
   FIX session (validates against live connection list; ignores stale IDs).
5. A remember-me token is generated (`DefaultRememberMeService.createToken`),
   persisted to `data/remember-me-tokens.yaml`, and written as an `HttpOnly`
   browser cookie (`FIXSIM_REMEMBER_ME`, 30-day `Max-Age`, path `/`).

### Remember-me auto-login (on every anonymous request)
An `IRequestCycleListener.onBeginRequest` in `FixSimulatorApplication` checks
for the `FIXSIM_REMEMBER_ME` cookie, resolves the token, looks up the user, and
auto-signs in — exactly like a manual login, including calling
`restoreActiveSession`.

### Sign-out
`BasePage` sign-out link: unregisters session, deletes the server-side token,
clears the cookie (Max-Age=0), invalidates the Wicket session.

### FIX session selection
`BasePage` topbar session switcher persists the chosen session ID via
`UserPreferencesService.setLastActiveSession` immediately on switch.

---

## 7. User Record Fields

```java
String       username        // login name, immutable after creation
String       displayName     // shown in topbar
String       passwordHash    // BCrypt, null = no password
String       email
List<String> roles           // "Admin" | "Tester"
boolean      active          // false = cannot log in
int          maxSessions     // 0 = unlimited concurrent sessions
String       timezone        // IANA timezone ID, null = UTC
                             // e.g. "Asia/Bangkok", "America/New_York"
```

**Roles:**
- `Admin` — User Management, System Logs; implies Tester permissions.
- `Tester` — FIX connections, orders, trades, templates, activity, compose,
  market data (`VIEW_MARKET_DATA`).

---

## 8. Timezone Handling

`BasePage.userZoneId()` resolves the authenticated user's `timezone` field to a
`java.time.ZoneId`, falling back to UTC for null/blank/invalid values.

All timestamps in the UI use this zone:
- **Dashboard:** "last updated" clock, recent-message timestamps.
- **FIX Activity:** row timestamps (`HH:mm:ss.SSS`).
- **Orders → Send Time:** FIX tag 60 `TransactTime` parsed as UTC
  (`yyyyMMdd-HH:mm:ss[.SSS]`) then reformatted in user's zone.
- **Trades → TransactTime:** same parsing + reformatting.

Timezone is set per user in the User Management edit modal (dropdown of ~25
curated IANA zones, displayed as `(UTC+07:00) Asia/Bangkok`).

---

## 9. FIX Message Templates

### FieldValue variants (sealed interface)

| Variant | Purpose |
|---|---|
| `Literal(value)` | Fixed wire value |
| `UserInput(name, displayName, defaultValue)` | Free-text field shown in the form |
| `Placeholder(type)` | Auto-generated at send time (ORDER_ID, TRANSACT_TIME, …) |
| `Derived(sourceTag, mappingName)` | Looks up `sourceTag`'s resolved value in a named mapping table |
| `Enumeration(options)` | Dropdown; `options` is `List<String>` of `KEY:LABEL` pairs (e.g. `"1:Buy"`) or plain values (backward compat) |

### Enumeration KEY:LABEL format
Options are stored as comma-separated strings in the template YAML.
`KEY` is the FIX wire value; `LABEL` is shown in the UI.
Plain values (no colon) are treated as key = label.

### Template scope
`Global` — visible to all sessions.
`Session(sessionId)` — visible only to that session.
`findVisibleTo(sessionId)` returns the union of Global + matching Session.

### Integration with Orders page
When a template is applied to the New Order or Amend form:
- The Side (tag 54), Order Type (tag 40), and TIF (tag 59) dropdowns are
  populated from the template's `Enumeration` fields for those tags.
- Extra `UserInput` / `Enumeration` fields beyond the standard set are rendered
  below the core fields as "Additional Fields".
- Standard tags handled by the form: `{55, 54, 44, 38, 40, 59, 41}`.

### Message builder two-pass resolution
Pass 1: resolve everything except `Derived`.
Pass 2: resolve `Derived` using the results of Pass 1.
This makes declaration order irrelevant for Derived fields.

### Engine-owned tags
`FixHeaderFields.ENGINE_OWNED = {8, 9, 10, 34, 35, 49, 52, 56}`
These are set by the QuickFIX/J engine and are silently skipped by the builder
and stripped by `captureFromMessage`.

### Persistence
Templates are persisted to `data/templates.yaml` (`YamlTemplateRepository`),
value mappings to `data/value-mappings.yaml` (`YamlValueMappingService`), and
custom dynamic values to `data/dynamic-values.yaml` (`YamlDynamicValueRegistry`).
All three are wired in `DefaultOrderManagerPlugin` and share one
`YamlPersistenceService` instance, so every write is atomic (tmp → rename).

`InMemoryTemplateRepository` and `InMemoryDynamicValueRegistry` remain as the
non-persistent implementations of their ports — neither is wired into the
running application; only the former has a unit test.

### Seeded built-in templates
`DefaultOrderManagerPlugin` seeds:
- `built-in.nos.default` — New Order Single (D): ClOrdID (ORDER_ID), Symbol
  (UserInput), Side/OrdType/TIF (Enumeration defaults), Qty/Price (UserInput),
  SecurityID/IDSource (Derived from Symbol via `symbol-to-isin`).
- `built-in.ocrr.default` — OrderCancelReplaceRequest (G): same fields plus
  OrigClOrdID (UserInput).

---

## 10. Compose Message Panel (`ComposeMessagePanel`)

Reusable Wicket `Panel` (offcanvas drawer) present on FIX Activity, Orders, and
Trades pages.

**Features:**
- Session info strip (auto-refreshes every 5 s via Ajax timer).
- Raw FIX text area + delimiter field.
- **Parse button** — client-side only; shows field-by-field breakdown with tag
  names and decoded values from `window.FIX` namespace (set by
  `ComposeMessagePanel.js`).
- **Send button** — calls `ConnectionService.sendRaw(sessionId, raw, delim)`.
  Engine sets session-level tags (8/49/56/34/52/10); user input for those tags
  is ignored.

**JS architecture:**
- `ComposeMessagePanel.js` — loaded by the panel's `renderHead()`; exports
  `window.FIX = { TAG_NAMES, VALUE_DECODERS, parseFix, escHtml }`.
- `FixActivityPage.js` — consumes `window.FIX` for the message detail modal.

---

## 11. FIX Activity Page

- Shows all inbound/outbound FIX messages plus application events (SYSTEM
  direction) for the active session.
- **Ordering:** newest-first (service returns messages in reverse-insert order).
- **Filters:** Direction (All/Sent/Received), Hide Heartbeats checkbox;
  persisted in `FixSimulatorSession` so they survive page navigations.
- **Detail modal:** click a row to see all parsed tags with names and decoded
  values; also shows raw FIX string.
- **"Create Template from FIX Message":** captures the raw message into a new
  template via `TemplateService.captureFromMessage`, then navigates to the
  template edit form.
- Auto-refreshes every 3 s.

---

## 12. Orders Page

### New Order dialog (`newOrderModal`)
Standard fields: Symbol, Side, Qty, Price, OrdType, TIF (all loaded from
template where available).  ClOrdID is auto-generated.  Extra template fields
rendered below as "Additional Fields".

### Amend Order dialog (`amendOrderModal`)
Pre-filled from the order row's FIX fields.  New ClOrdID is auto-generated.
OrigClOrdID shown as read-only strip.

### Cancel
Direct button on each row; sends OrderCancelRequest (F) immediately.

### Table + filters
Filters: ClOrdID (text), Symbol (text), Side (dropdown), OrdType (dropdown),
TIF (dropdown), Status (dropdown).  All filters trigger AJAX re-render.

### Tooltip on action buttons
Shows the name of the applied template (populated by `DefaultOrderManagerPlugin`
via `findTemplate(msgType)`).

---

## 13. Trades Page

Shows only execution reports with ExecType PartialFill (1), Fill (2), or
Trade (F).  Filters: ExecID, ClOrdID, ExecType, Symbol, Side.  Pagination 20
per page.  Auto-refresh every 3 s.

---

## 14. Key Design Decisions

1. **Sealed `FieldValue`** — new variants require editing only `FieldValue.java`
   and `DefaultFixMessageBuilder.java`.  Do not move resolution logic into
   variants.

2. **Two-pass builder** — Pass 1: all non-Derived; Pass 2: Derived against
   resolved map.  Declaration order is irrelevant.

3. **Engine-owned tag exclusion is centralised** in `FixHeaderFields`.  Both
   `captureFromMessage` and the builder consult it.

4. **`MessageDispatcher` is narrower than `SessionFacade`** — only `dispatch`.
   This keeps the template stack testable with a lambda mock.

5. **FIX model fields hold wire codes** — `NewOrderModel.side` stores `"1"` /
   `"2"`, not `"BUY"` / `"SELL"`.  Display labels come via `IChoiceRenderer`
   backed by `List<FieldChoice>`.  The old `sideCode()` / `ordTypeCode()` /
   `tifCode()` helpers were deleted.

6. **`ComposeMessagePanel` is self-contained** — installs its own Ajax timer
   for the session info strip.  Host pages just `add(new ComposeMessagePanel(...))`
   and optionally pass components to refresh on send.

7. **Remember-me uses an `IRequestCycleListener`** not a filter or
   `AuthorizationStrategy`, so the auto-login always runs early enough for
   subsequent authorization checks to see the authenticated session.

8. **`restoreActiveSession` validates** the saved FIX session ID against the
   live connection list before restoring it.  Stale IDs are silently ignored.

9. **Atomic YAML writes** via `YamlPersistenceService`: write to `.tmp` sibling,
   then rename (POSIX atomic; best-effort on Windows).  All YAML repos share
   one `YamlPersistenceService` instance per data directory.

10. **CSP blocks inline JS.** All JS uses `addEventListener('DOMContentLoaded',
    function() { ... })` inside an IIFE.  Never add `onclick=` attributes or
    `<script>` blocks that aren't loaded via Wicket's `renderHead`.

---

## 15. Conventions

- **Java 17.** Records, sealed types, `instanceof` patterns OK.
  Type-pattern switches are **NOT** available (preview in 17, stable in 21).
  Use `if (x instanceof Foo f)` chains.
- Every port/interface in `template/` and `user/` should implement
  `Serializable` (Wicket serialises page state).
- `BasePage` subclass + paired `.html` file + plugin registration in
  `FixSimulatorApplication.registerBuiltInPlugins()` for new pages.
- YAML files go under `./data/` (relative to working directory =
  `System.getProperty("user.dir")`).
- Comments explain *why*, not *what*.
- Do not add docstrings, comments, or type annotations to code you didn't
  change.

---

## 16. Navigation Structure (sidebar)

```
OVERVIEW
  Dashboard

FIX TESTING   (NavSection.MONITORING)
  Orders
  Trades
  FIX Activity
  Market info

ADMIN
  FIX Connections
  FIX Message Templates
  Dynamic Values
  Value Mappings
  User Management
  System Logs
```

Permission gating:
- `View FIX Message Templates` — Tester role
- `View Manage FIX Connections` — Admin role
- `View User Management` — Admin role
- `View System Logs` — Admin role
- `View Market Data` — Tester role (Market info page and its feed)

---

## 17. Plugin Architecture

`PluginRegistry` holds `List<SimulatorPlugin>`.  Each plugin has an `id`,
`label`, `iconClass`, `NavSection`, optional `pageClass`, and `initialize(app)`
method.

`DefaultFixGatewayPlugin` — registers pages and wires the QuickFIX/J engine.
`DefaultOrderManagerPlugin` — wires `OrderService`, `TradeService`,
`TemplateService`, `ValueMappingService`, `UserRepository`, `AuthService`,
`LogFileService`; seeds built-in templates; restores persisted orders/trades/messages.
`MarketDataPlugin` — wires `GatewayMarketDataService` as a `MARKET_DATA`
listener on the gateway, exposes `MarketDataService`, mounts the feed resource.
Registered after the order manager, whose `initialize` sets the `AuthService`
the feed checks.

---

## 18. Desktop Shell (tray icon + startup notice)

An installed build starts a web server and nothing else — no console, no
window.  Without a tray icon the only way to stop it on Windows is to kill
`FIXulator.exe` from Task Manager.  `core/desktop/` closes that gap.

### Tray icon (`TrayIntegration`)

Installed by `Main` **after** the server is up, so the tooltip only ever
advertises an address that is actually serving.

| Menu item | Does |
|---|---|
| `Open FIXulator` | Opens the UI in the default browser |
| `Exit FIXulator` | Removes the icon, stops Jetty, ends the process |

Double-clicking the icon is a shortcut for `Open FIXulator`.

The icon is **painted, not loaded** (`AppIcon`): tray sizes vary by OS and
display scale, and downscaling a fixed bitmap to 16 px is what makes tray icons
look muddy.  It mirrors the navbar brand — a `#0d1117` rounded square with the
`bi-activity` pulse in blue.  The badge is opaque on purpose; a bare glyph
would have to pick one colour and would then vanish against either a light or a
dark taskbar.

**Everything is best-effort.**  `install` returns `false` — leaving the server
running exactly as before — when the host is headless, when the desktop has no
tray, or when `-Dfixulator.tray=false` is set.  Nothing else may assume a tray
exists.

On macOS, `apple.awt.UIElement=true` is set before the first AWT class loads, so
a tray-resident app gets no Dock icon and no Cmd-Tab entry — both would be dead
ends, since there is no window to switch to.

### Exit must exit

`Main.shutdown` starts a 5-second watchdog before calling `server.stop()`, and
halts the JVM if the orderly shutdown has not finished by then.  An Exit that
does not exit is the exact problem the tray icon exists to solve, so a hung FIX
connector must not be able to put the user back in Task Manager.  The menu
handler runs it on its own thread; blocking the AWT event thread would freeze
the menu mid-click.

### Startup notice (`StartupNotice`)

Shown once, on the first run, and only when a tray icon was actually installed —
telling a user to quit from a tray that isn't there would be worse than saying
nothing.  It states the URL, that closing the browser does not stop the
simulator, and how to quit; it names the tray the way the host OS does
("notification area" on Windows, "menu bar" on macOS).

The **"Don't show this message again"** checkbox is saved on any dismissal,
including the window's X — the checkbox is an instruction, not part of the
answer — to `desktop.yaml` via `DesktopSettings`.

Two details that are load-bearing:

- The dialog is owned by a temporary always-on-top `UTILITY` frame.  A dialog
  owned by `null` opens *behind* whatever the user is working in, which for a
  first-run explanation defeats the point.
- Paragraphs use explicit `<br><br>`.  Swing's HTML 3.2 renderer collapses
  block margins inside a `JLabel`, running the text into one wall.

`DesktopSettings` uses Jackson directly rather than `YamlPersistenceService`:
`core` must not depend on a plugin — the dependency runs the other way.  Reads
and writes are forgiving; the worst case of a failure is that the notice
appears once more.

---

## 19. Order Entry vs Market Data

Every FIX session has a `SessionPurpose`. Most of FIXulator predates market data
and is **order entry** only; market data is a separate plugin. The gateway is the
only place both meet. Keep this table current when adding anything that touches
FIX sessions.

| Area | Order entry | Market data | Shared |
|---|---|---|---|
| Session selection | Topbar switcher (`BasePage`, `FixSimulatorSession.activeSessionId`, `UserPreferencesService.lastActiveSession`, `restoreActiveSession`) — lists `ORDER_ENTRY` only | Market info page selector (`MarketDataService.selectSession`, saved in `market-watchlists.yaml`) — lists `MARKET_DATA` only | — |
| Message handler | `DefaultOrderManagerPlugin.OrderManagerListener` → `GatewayOrderService`, `GatewayTradeService`, `OrderTradeCacheService` | `GatewayMarketDataService` | `DefaultFixGatewayPlugin` routes by `FixMessageListener.accepts(purpose)`; the default is order entry, so a listener written without thinking about purpose never sees market data |
| Pages | Orders, Trades, FIX Activity, Compose panel, FIX Message Templates (session scopes list order entry sessions only) | Market info (`MarketInfoPage`, `MarketDataFeedResource`) | Dashboard (lists all sessions with a purpose badge), FIX Connections (Purpose column and field) |
| Session settings | `UseDataDictionary=N`, as always | Patched FIX 5.0 SP2 dictionary + lenient validation (§5) | `buildPerSessionSettings` builds both |
| Message log (FIX Activity) | Every message | Everything except `X` (incremental refresh), which would grow the in-memory log without bound; W/Y/y/x/V are kept | `GatewayMessageLogService` |
| Persistence | `orders-*`, `trades-*`, `cache/` | `market-watchlists.yaml`, `market-data.yaml`, `dictionaries/` | `fix-gateway.cfg` (`SessionPurpose` per session), `fix-store/` |
| Permission | `VIEW_SEND_MANAGE_ORDERS`, `VIEW_MANAGE_TRADES`, `VIEW_FIX_ACTIVITIES`, template permissions | `VIEW_MARKET_DATA` | `VIEW_MANAGE_FIX_CONNECTIONS` |

---

## 20. Market Data (Market info page)

Implements the *SME Market Data Interface Specification (FIX 5.0 SP2), Draft 4*
(23 Dec 2026) as a subscriber: reference data, level-2 books, trades and
statistics, trading phases, and call auctions.

### Flow
1. Market data session logs on → `GatewayMarketDataService.onLogon` sends
   `SecurityListRequest (x)` (`559=4`, `263=1`) and one `MarketDataRequest (V)` per
   watched symbol: `263=1`, `264=0`, `265=1`, no `267` — full book, every entry
   type, including the auction entries `Q` and `A`. Asking for everything is what
   makes `RptSeq` a gap check.
2. `SecurityList (y)` fragments are collected per `SecurityResponseID` until
   `LastFragment=Y`; the result feeds the symbol picker (`<datalist>`) and each
   card's reference data. Because the request asked for updates (`263=1`), SME
   resends the whole list when reference data changes — at each new business day,
   with new reference prices and bands — and it replaces the held list. A venue
   that refuses `263=1` (`560=1`, `1607=3`, as Draft 2 did) gets a one-off request
   instead. Adding a symbol the venue does not list is refused once the list is
   known.
3. **Trading status comes with the market data subscription** — no
   `SecurityStatusRequest (e)` is sent. SME follows each `W` with a
   `SecurityStatus (f)` (`UnsolicitedIndicator=N`) and sends another on every phase
   change (`Y`), with the subscription's MDReqID in `SecurityStatusReqID (324)`;
   so an `f` for a replaced subscription is recognised and ignored, like its `X`s.
   `Text (58)` is `PHASE_ID|Title`, a literal `|` inside the field. The `W` itself
   carries only the status code (`MDSecurityTradingStatus (1682)`) and
   `TradeDate (75)`: a known phase is kept if the code still matches, otherwise the
   card shows the code until the `f` arrives.
4. `W` replaces the symbol's `SymbolBook`; `X` entries are applied in order. An
   entry whose `RptSeq` is at or below the last applied one is skipped (already in
   the snapshot); a jump of more than 1 is a **gap**: unsubscribe, resubscribe
   under a *new* MDReqID (so in-flight updates for the old one are ignored), state
   `RESYNCING` until the new `W`. Auction entries are part of the sequence:
   `Q` (indicative price and volume) and `A` (imbalance volume, `TradeCondition`
   `P` more buyers / `Q` more sellers) are replaced by `0`/`1` and removed by `2`;
   neither exists outside a call auction. During an auction bids and offers may
   cross, and uncross trades carry no `AggressorSide`.
5. A `W` for a live book with no new request is SME resynchronising a slow
   subscriber: counted as a resync, treated as any snapshot. A `W` with a new
   `TradeDate` is the new business day, not a resync. `RptSeq` no longer restarts
   at a new day (Draft 3); the fresh `W` resets the book either way.
6. `Y` → state `REJECTED` with the venue's text. Logout → `DISCONNECTED`, last
   state kept on screen; every symbol is resubscribed at the next logon.

### Subscriptions are shared, watchlists are per user
A symbol is subscribed once per session — one MDReqID — however many users watch
it, and unsubscribed when the last watcher removes it or switches session.
Watchlists persist across sign-out and restarts. `maxSymbolsPerUser`
(`market-data.yaml`, default 10, `-Dfixulator.marketdata.maxSymbolsPerUser`
overrides) is a **soft** limit: it refuses additions but never removes symbols.

### Getting updates to the browser fast
Wicket Ajax timers lock and serialise the page on every request — fine every few
seconds, too heavy many times a second. So the cards are drawn by
`MarketInfoPage.js` from `MarketDataFeedResource`, a plain JSON resource mounted at
`/market-info-feed` that touches no page:

- **Long polling.** The browser sends the version it holds (`since`); the request
  waits (≤20 s, rechecking session status each second) until something it shows
  changes, so updates appear immediately with no traffic in between.
- **Deltas, coalesced.** Each answer carries only the symbols whose
  `SymbolSnapshot.version` exceeds `since`, each at its *latest* state; a burst of
  updates collapses into one answer instead of queueing.
- **Bounded redraws.** Requests are ≥100 ms apart (≤10 redraws/s); drawing waits
  for `requestAnimationFrame` and writes only cells whose text changed. A hidden
  tab polls every 2 s without waiting.
- **Bounded server threads.** A user may hold 4 waiting requests; more answer at once.

Actions (session select, subscribe, connect/disconnect) are ordinary Wicket Ajax
components; removing a symbol is an `AbstractDefaultAjaxBehavior` the script calls
with `Wicket.Ajax.get`. The page never captures a service reference.

### Threading
Feed messages arrive on QuickFIX/J threads, page reads and watchlist changes on
web threads. Each session's state is guarded by its own monitor, watchlists by
`watchLock` (never taken while holding a session monitor). Outbound requests go
through one ordered sender thread, so a QuickFIX/J callback never blocks on a
send.

### Trading status on the card
The phase badge shows the phase title (`Pre-Open1`, `Open1`, `Closed`…),
coloured by `SecurityTradingStatus`: 17 ready to trade green, 21 pre-open (call
auction) amber, 18 not available grey, 2 halt red; its tooltip gives the code in
words and the phase ID. Beside it: the `TradingSessionSubID` in words, when the
phase began, and the trade date. While a call auction runs an amber strip shows
the indicative price × volume and the imbalance and its side.

### Not implemented
- `SecurityStatusRequest (e)`: not needed — the status arrives with the market data
  subscription. (Following instruments without subscribing their book would need it.)
- Not published by SME yet: halts (`326=2` is shown if it comes), the official
  closing price entry, trade count, intraday reference data changes
  (`SecurityListUpdateReport (BK)`). Change versus reference is computed by
  FIXulator from the last trade and the reference price.

