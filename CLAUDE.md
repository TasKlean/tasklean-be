# CLAUDE.md

Rules and pointers. The **reasoning** behind them lives in [PROJECT_BIBLE.md](PROJECT_BIBLE.md) (domain model, schema, API catalog, security architecture, patterns, gotchas) — when a rule here looks arbitrary, the bible says why. When either file disagrees with the code, the code is right and the file is stale.

Java 21, Spring Boot 4.2.0, Maven 3.10.2, Postgres 16. Package root `com.tasklean.api`.

**Every dependency carries a one-line comment saying why it is there** - keep it when you touch one. A few versions (`hibernate`, `postgresql`, `tomcat`, `commons-codec`, `logback`) are **overridden ahead of the parent** for published fixes; drop the override once a parent release carries it. Dependabot watches the pom weekly, grouped, with majors ignored.

**Security audit** (2026-11-19, `5be8015`) lives outside the repo at `~/security-audit-skill/tasklean-be/run-1/` — `REPORT.md`, `FINDINGS-DETAIL.md`, `NEEDS-VALIDATION.md`, `findings.json`. A later security-audit run reads it as its prior run.

## Quick reference

```bash
./mvnw spring-boot:run      # API on :8080 (dev profile, seeded)
./mvnw clean compile        # Fast error check
./mvnw test                 # All tests
./mvnw test -Dtest=JwtServiceTest                                  # One class
./mvnw test -Dtest="AuthServiceTest#login_validCredentials_ok"     # One method
./mvnw test -Dtest="com.tasklean.api.auth.**"                      # One package
./mvnw clean package        # Build JAR

docker-compose up -d        # Postgres 5432, Mailpit (SMTP 1025, UI 8025), LocalStack S3 4566,
                            # RabbitMQ (5672, UI 15672)
docker-compose stop         # Stop, keep data
docker-compose down -v      # Wipe DB; migrations + seed re-run on next start

docker exec -it tasklean-db psql -U dev -d tasklean_dev
```

- **Mail in dev** → http://localhost:8025 (no account, no quota, last 500 in memory only).
- **Broker in dev** → RabbitMQ from `docker-compose`, management UI http://localhost:15672 (`dev`/`devpass`). The topology is declared in code, so a fresh broker needs no setup. The volume mounts `/var/lib/rabbitmq/mnesia`, **not** the home directory - mounted one level up it takes `.erlang.cookie` with it and the broker cannot read it back on a Windows host.
- **Bucket in dev** → LocalStack creates it and applies CORS on every start (`docker/localstack/`), so a fresh clone needs no `S3_*` values. Prod is Cloudflare R2, `docs/bucket-setup.md`.
- **Seed data** → `db/seed/R__seed_data.sql`, a Flyway repeatable migration on the dev profile only; re-runs when its checksum changes.
- **Contract** → live spec `/v3/api-docs`, Swagger UI `/swagger-ui.html`. `OpenApiSpecExporter` rewrites `docs/openapi.json` on every dev startup when it changed. Commit it; **never hand-edit it**.

## Architecture

One package per aggregate under `domain/<entity>`, each holding `Entity`, `Controller`, `Service`, `Repository` and `dto/`.

`notification` is the one that goes further, because it holds three things rather than one: the **record** at the top level (entity, controller, service, repository, purger, `dto/`), the **catalog** in `catalog/` (what events exist and what each carries - the enums plus `NotificationContext`), and the **sending** in `dispatch/` (hand-off, publisher port, dispatcher, recipient resolution, channel hand-off). Split because they change for different reasons: adding an event touches only the catalog, putting a broker in the middle touches only `dispatch`, and the read side touches neither.

### Identifiers

- **A client never sees an internal PK** — not in a path, a query parameter or a response body. Entities with a `uid` (`user`, `group`, `task`, `groupmember`, `upload`, `auditlog`, `category`/`tag` since V38, `device`/`taskcompletion` since V39, `notification` since V41) are addressed by it. **Every entity a client can name now carries one.** A settings row carries none because nothing ever names it - `/api/user-settings` identifies nobody and `/api/group-members/{memberUid}/settings` names the *membership*. A PK is the join currency inside the server, resolved from a uid or from the JWT we signed; it never crosses the boundary. **A page cursor is part of that boundary** - it is handed to a client and Base64 decodes in one line, so what it carries is published; V42 was the last PK to leave.
- **Publishing a uid instead of an id is not a free swap.** An id off a lazy association is served by the proxy; a uid is a **non-id** field, so the finder needs that path in its `@EntityGraph`. That is why all three notification finders fetch `createdBy`, `task` and `group`.
- **Inside a household a person is named by their membership, not their account.** `task.assigned_to`/`created_by`/`default_assignee` and `task_completion.attributed_to` are FKs to `group_member`, so every group-scoped write takes a membership uid and responses publish `MemberSummaryResponse` (`memberUid`, name, picture — no account uid). `GroupResponse`/`MyGroupResponse` carry `myMemberUid` so "is this mine?" needs no roster read. The audit trail keeps both, an account event belonging to no household.
- **A collection belonging to a parent names the parent in the path**; only real filters stay in the query string. `GET /api/groups/{uid}/members|categories|tags|tasks|task-names|task-stats`. Creating one is flat (`POST /api/tags` with `groupUid` in the body).
- **URIs stay flat** — no path deeper than `collection/item/collection`, and one prefix per controller. So an item endpoint carries no parent id, and `@groupSecurity.canViewMember`/`canManageMember` resolve the membership's group first.

### Cross-cutting rules

These recur across packages; each is stated once here.

- **An optional query parameter contributes no predicate, never a typed `is null` test** — Postgres refuses an untyped `:param is null` outright. Either cast it (`AuditLogSpecs`) or declare one typed finder per shape (label lists, task history).
- **The null trap in SQL**: a comparison against null yields unknown and `NOT unknown` is still unknown, so a negative case must spell it out (`due IS NULL OR NOT (...)`). This dropped undated chores from both sides of `overdue`, and it is why a keyset never orders by a nullable column.
- **A `@PreAuthorize` resolver runs before the call with no session open.** An id read off a lazy proxy is free; anything further is a hop that needs the row, so such a finder fetches exactly what the rule walks and nothing else.
- **A resolver's lookup stays unfiltered** so a soft-deleted row resolves and the *service* answers 404, while an outsider still gets 403. Collapsing the two would tell a stranger which uids exist.
- **A filter narrows and can never widen.** Authorization constrains the query first and a filter is composed **onto** that predicate, never in place of it - so naming somebody else's row returns nothing rather than reaching past the rule.
- **Work with a different shape from the service around it gets its own component** (`RecurrenceSchedule`, `DueDateRule`, `MyGroupFilter`, `TaskBoardFilter`, `AuditLogVisibility`, `TaskAssignmentReset`, `MembershipClosure`, `UploadSweeper`, `TaskMissSweeper`) — provable without a mock, and one job per class.
- **A timestamp a caller sends in is an `OffsetDateTime`** (`@DateTimeFormat(iso = DATE_TIME)`), converted to UTC at the boundary - the audit feed's `dateFrom`/`dateTo`, a task's `nextDueDate`, the share's window. Responses stay naive UTC. A naive inbound value would shift the caller's range by their own offset and report nothing wrong. **A caller's range is half-open**, so adjacent ranges cannot both claim a boundary row.

### `domain/` per aggregate

The model itself is in the bible; these are the invariants that new code breaks most easily.

**`group` / `groupmember`** - the Group is the authorization boundary, a user does nothing outside a membership, and `GroupController` serves the group's own sub-collections. The roster takes `status` (`ACTIVE` default, `FORMER`, `ALL`).
- **An active group always has an active admin.** The last-admin guard refuses to demote or remove the final one; `MembershipClosure` answers the same invariant with **succession** rather than a refusal - longest-standing survivor inherits, and an emptied household is deleted rather than left holding a live invite code.

**`category` / `tag`** - one naming rule, shared so a tag typed onto a task and a category made in settings agree what the same name is. Bible: **Naming a category or a tag**, **Who may rename a tag**, **Tagging a task**.
- Unique per household **regardless of case** (V33, unique index on `(group_id, lower(name))`), normalised through `LabelNames` - trim, collapse inner whitespace, case untouched.
- The index is **not** partial on `is_active`, so a deleted name stays taken and re-creating one **revives the original row**, uid included. A twin would orphan the tasks and `task_tag` rows still pointing at it.
- A rename is checked against deleted rows **in the service**, or the index turns a 409 into a constraint violation.
- Deleting a **category** is a 409 while live tasks are filed under it; a **tag** has no such check.
- **Rights differ per field.** A category is admin-write, member-read (`@categorySecurity`). A **tag is created by any member, who may set its colour**; only renaming or deleting needs the admin (`@tagSecurity`) - so the PUT is admitted on membership and `TagService` refuses the rename itself.
- **A task carries its tags by name** (`tagNames`, capped by `FieldLimits.TASK_TAGS`): `TagResolver` reuses, revives or creates, and `TaskService` syncs `task_tag` to the difference. That join row is the **one place anything is hard-deleted**. An absent `tagNames` means no tags, like every field of a PUT.

**`task`** - bible: **Reading the board**, **Task lifecycle**.
- **No caller-set `status`**: created `TODO`, completing it makes it `COMPLETED`, `POST /{uid}/archive` retires it. One derived exception - a finished chore given a recurrence is reopened to `TODO` with `dateCompleted` cleared, since left `COMPLETED` it is a repeating chore every screen hides. The author comes from the JWT, never the request.
- **A due date cannot be set in the past** (`DueDateRule`, `TASK_DUE_DATE_PAST`, 400), on an edit only when it **moves** there - a PUT carries the whole task, and a missed round keeps its anchor in the past by design. Judged by date in the **caller's own offset**. A recurring chore with no due date is a 400.
- **All recurrence lives in `RecurrenceSchedule`**, which takes a cutoff rather than a `Clock`. A roll counts from the **due date**. `recurrence_pattern` is **server-set**; `CUSTOM` has no arithmetic yet.
- **The board** (`GET /api/groups/{uid}/tasks`, any member) composes `Specification`s and answers `TaskBoardPage`. Three things to keep: `carryingTag` is an **`exists` subquery** (a join multiplies a task and corrupts the total); the **ordering lives in the specification** with the `Pageable` unsorted (`PRIORITY_HIGH_FIRST` needs a `CASE`); the fetch and ordering are **skipped on the count query**. **It takes no deleted-row flag** - a deleted chore is not work.
- **A string-typed column with a CHECK constraint gets an `@Enumerated(EnumType.STRING)` enum**, not a `String`: `TaskStatus`, `TaskPriority`, `RecurrenceType`, `UserRole`, `GroupRole`, `UploadStatus`, `UploadPurpose`. Against a CHECK-constrained column a bad value is a **500 from Postgres** instead of a 400 from validation. (`notification.event` is **deliberately** a `String`, with no CHECK: a notification outlives the catalog, so an enum would make a retired event render a whole list unreadable, and a CHECK would make adding one a migration. Read through `NotificationEvent.find`, which ignores a name the catalog no longer has.) **Notification settings are the deliberate exception**, and they are not columns at all: a document keys its choices by `NotificationEntityType` and `NotificationEvent` **name**, because the event catalog is meant to grow and shrink without a migration and a `CHECK` listing every event would make adding one a schema change. The read side ignores a name the catalog no longer has (`NotificationEvent.find`) rather than failing on it; writes come through a validated enum, so nothing unknown is stored on purpose. `TaskStatus.OPEN` is the one definition of "still waiting".
- **`overdue` is derived, never stored**: past due *and* in `TaskStatus.OPEN`, defined once for filter and response.
- **A reference into another household is a 404, not a 403**, resolved before any tracked field moves so a refused request leaves the task untouched. A *filter* naming nothing is an empty page.
- `@taskSecurity.canView` is membership, `canEdit` is creator-or-group-admin via `GroupSecurity.callersMembershipId`.
- **A membership that ends releases its chores** (`TaskAssignmentRelease`, from `GroupMemberService.deactivate` and `MembershipClosure.end`) - left assigned, a chore reads as somebody's when that somebody has gone.

**`taskcompletion`** - one scheduled round and what became of it (`due_date`, `outcome`, `minutes`, `date_completed`). Bible: **Recording a round of a chore**, **Writing off a round nobody did**.
- **A round ending hands the chore back from `assigned_to` to `default_assignee`**, whatever the outcome, so recording a round credits a person without handing them the chore. `TaskAssignmentReset` owns it because two paths end a round; a one-off still claims on completion. Naming an owner fills an open round only **as the owner arrives**. Audited only when the chore really changes hands, and down **both** paths that end a round.
- **Only the assignee may record a round**, and an unassigned one-off is claimed in the same call. Somebody else's chore is a **403** - the caller can see it on their board. The rule is in the service, not a `@PreAuthorize`, since it must load and lock the row to claim it anyway.
- **Early is allowed, one round ahead only** - and that cap is what closes a **double tap** (409, `TASK_ROUND_ALREADY_AHEAD`). **A skip is never early** (`TASK_ROUND_NOT_DUE`): it asserts a round went by and nobody did it.
- **Every comparison is by date, not instant** - a due date carries the time of day the chore was created at.
- **The row is locked first** (`findForUpdateByUid`, graph-free: `FOR UPDATE` cannot apply to the nullable side of an outer join). The `exists` check on `(task_id, due_date)` is not the race guard but the one for an anchor moved *back* onto a recorded round.
- **Only the newest entry may be undone, and not on an archived chore** (`TASK_ARCHIVED`, 409): an undo puts the chore back to `TODO`, so one let through would return a retired chore to every board. `uq_tc_task_due` being partial on `is_active` (V32) frees that round again.
- **History keysets on `(date_completed, uid)`, never the nullable due date** (V34 carried the composite, V42 rebuilt it on the uid). The resumed page compares the pair as a **tuple**, which Postgres pushes into the index condition where the equivalent or-form can only be a filter above it - legal only because both columns are `NOT NULL`. `findLatestByTask` keeps the **row id** as its tiebreak: there it decides which round an undo takes back, so it has to be insertion order.
- **`TaskMissSweeper`** writes off a round nobody did (hourly; a work list of uids, then each chore locked and committed on its own). One `MISSED` row **per missed round**, no minutes, capped by `maxRoundsPerTask`. **A written-off round stays recordable** - the anchor stays parked on it and a late completion **reuses that row**. `isPast` compares by date, exactly as the recording guard does. Transactions come from a `TransactionTemplate`: a self-call would bypass the proxy and run every sweep in no transaction at all.

**`taskstats`** - the share (`GET /api/groups/{uid}/task-stats`, members only). Only `DONE` counts; minutes fall back through `coalesce(tc.minutes, tc.task.estimatedTimeMinutes, 0)`; **the zeros come from the roster, not the aggregate**, which only knows who did something. A former member who worked in the window is listed and flagged, so `totalMinutes` always equals the sum of its rows. Bible: **Reading the share**.

**`auditlog`** - read-only, no request DTO. Write rules under **Audit trail**.
- Reads compose `Specification`s (`AuditLogSpecs` + `AuditLogFilter`) rather than a finder per shape. Everything the read path is built from is **package-private**; keep it that way.
- The actor is fetched by a specification, not an `@EntityGraph`, and that fetch is **skipped on the count query** Hibernate would reject.
- An entry publishes `entity: {type, ref, name}`, `name` coming off the row already loaded for the reference. Populated for `TASK`/`GROUP`/`CATEGORY`/`TAG`, **null for `GROUP_MEMBER`/`USER`** - the trail names a target only where the entry's own message already names it.

**`upload`** - the one entity with a `status` rather than `is_active` (`PENDING`/`ATTACHED`/`SUPERSEDED`/`DELETED`). Its `storage_key` stays internal like a PK, and image bytes never pass through this process.
- **A key is never stored because a client said so.** An image is attached only after `UploadService` has checked the row (still pending, this caller's, this target's) and the object (there, declared length and type, and leading bytes that really are that format). **The byte check is the real guard** - the bucket stores whatever content type it is handed.
- **Four purposes** (`UploadPurpose`): household photo (its admin), avatar (themselves), chore reference picture (`TASK_PHOTO`, targeted at the **household**, no task existing yet) and round proof (`COMPLETION_PHOTO`, targeted at the **chore**). A chore with `requiresPhotoProof` refuses a `DONE` without one (409, `TASK_PHOTO_PROOF_REQUIRED`); a **skip is exempt**.
- **An upload's target is provenance, not an association** - `user_id`/`group_id`/`task_id` carry **no FK** (V35), like `audit_log.entity_id`: a note of what was signed once, which must outlive what it describes. The **photo pointer keeps its FK**. A dangling target is safe only because the read rule **fails closed** (bible **Gotchas** 12-13).
- **Reading images back comes in two shapes.** `GET /{uid}` is one image, gated by `@uploadSecurity.mayRead`; `POST /batch` is up to `FieldLimits.SIGN_BATCH` of them - a board page's worth - gated on `isAuthenticated()` and narrowed row by row inside, since which of them are the caller's differs per row. A POST because its input is a list, not because it writes. **The rule itself lives in `UploadVisibility`, once**, for both paths: a second copy of "who may see this image" is a security bug waiting to happen. A uid the caller may not read, one that is unknown and one already swept are all **left out of the answer** rather than refused - reporting per uid would turn one request into a hundred-probe existence oracle. Its audience costs two queries whatever the batch size, so never put the single read in a loop.
- **A chore's or round's picture is signed into the read that already authorized it** (`photoSignedUrl` on `TaskResponse`/`TaskCompletionResponse`), so a board page carries its pictures rather than sending the client back per image. `PhotoUrls` does one `findByUidIn` for a whole page; the rule is `UploadVisibility.attachedToGroup`, which asserts only that the image really hangs on **the household the read was authorized for** - the membership was already proved, and matching the household is what makes a pointer somewhere else fail closed. Still pending, already swept or attached elsewhere means **no URL**, never an error: `photoUid` is still published, so a client can fall back. `photoSignedUrl` is **never stored** - it expires with the signature.
- `UploadSweeper` deletes the object **before** marking the row `DELETED`, and commits one row at a time, so an unreachable object is retried rather than leaked. Hence its own component.

**`device` / `notification` / `usersettings` / `notificationsettings`** - the settings pair is self-scoped with no user identifier in the path and created lazily on first write, through a `TransactionTemplate` so a lost-insert race can retry in a fresh transaction. Device activity (`last_used` + `ip_address`) has exactly one writer, `DeviceService.recordActivity` - keep it that way. **Notification settings are one jsonb document per subject** (V40), on the settings row that subject already has - `user_settings.notifications` for the account, `group_member_settings.notifications` for one membership - because they are read whole for one person, written by a full-replace PUT and never filtered. Only deliberate choices appear, so an account storing no document reads exactly as `NotificationEvent` declares, and `NotificationSettingsResolver` is a pure function of the document plus the group's silences. **The nesting is the precedence** - event beats subject beats channel - so nothing is needed to stop one choice claiming two levels, and a new event, subject or level is a new key rather than a migration. The group document is a **list of silences with no value that could switch one back on**, which is what makes "a group choice may only narrow what the account allows" a property of the shape rather than a rule in code. Quiet hours and cadence stay **typed columns**: single facts, and a digest must be able to ask "who is on `DAILY`" without reading a document.
- **Two sections of one row, written by two endpoints**, so both settings entities carry **`@DynamicUpdate`** - without it Hibernate writes every column and either endpoint would revert the other. Verified on Postgres: an unchanged jsonb column is correctly omitted. `UserSettingsService.write` is the **one** place the shared row is found-or-created.
- **Every stored document carries `@JsonIgnoreProperties(ignoreUnknown = true)`, and marks its derived accessors `@JsonIgnore`.** Hibernate builds its **own** Jackson mapper, so neither Spring's leniency nor its naming configuration reaches a jsonb column: an unmapped key **throws** (retiring a field would make every document holding it unreadable - same reason it is on `AuditFieldChange`, where entries are append-only), and an `is`-prefixed method is read as a property, so a convenience accessor silently becomes a stored key. `StoredDocumentContractTest` is the register of all three rules for every jsonb-stored record - the third being that **every component's type is one the mapper handles with no module registered**, round-tripped through a mapper built the way Hibernate builds its own. It must be round-tripped **populated**: these documents omit their null keys, so an empty one writes `{}` and proves nothing. The mapper is **pinned** in `application.properties` rather than auto-detected, since both Jackson 2 and 3 are on the classpath - and pinned to **Jackson 3** specifically, because Hibernate registers no modules and `jackson-datatype-jsr310` is not on the classpath, so on the Jackson 2 mapper a document holding a `LocalDateTime` writes fine and then cannot be read back.
- **Push is on by default for every group event; email is off for all of them.** The browser
  permission prompt is the real opt-in - nothing can be delivered before it is accepted - so an
  accepted prompt counts as consent to the set, and the way out is a settings link carried on every
  notification rather than a screen somebody has to go looking for. So `getDefaultChannels()` is
  uniform today; it stays per event because it is the shape a future change needs, and
  `NotificationSettingsResolverTest` compares an untouched channel against the catalog rather than a
  literal so that change cannot break it.
- **In-app is not a channel** - the record is always written, so a notification is never lost, only quiet. A member's per-group settings hang off the membership at `/api/group-members/{memberUid}/settings`, on the existing `@groupSecurity.isSelfMember`, because silences will not be the only thing a member keeps per group. `notification` is **self-scoped like the settings pair** - no user identifier anywhere in the API, the caller taken from the JWT, and `markAsRead` carrying ownership **inside the finder** (`findByUidAndUserIdUser`), so another person's row answers 404 rather than 403, byte-identical to a uid that never existed. Its response names nobody: the recipient is dropped - self-scoped, so it could only be the caller - and the actor, task and group are named by uid inside the context.
- **A notification carries its occurrence as a jsonb snapshot, not foreign keys** (V43): `event` plus a `NotificationContext` of refs and the names as they read at the time. The targets went the way an upload's did (V35) - provenance must outlive what it describes, so a renamed or deleted task cannot rewrite a notification somebody already received - and a snapshot needs no database to read, which is what keeps a consumer able to live outside this process. **No prose is stored**: the client renders the sentence from the context, which is what makes it translatable, and the server renders only email. Because nothing is read off an association, the finders carry **no `@EntityGraph`** at all.
- **Retention is a hard delete** (`NotificationPurger`, 30 days flat, read or unread) - the second exception to the soft-delete rule after `task_tag`, because hiding a row reclaims nothing and the table has to have an upper size. Batched, a transaction each, on `UploadSweeper`'s shape.
- **The badge is polled, so it is sized for it.** `GET /summary` reads two aggregates and no rows, carries its own **additive** rate-limit tier, and is the one place device presence is recorded - through `DeviceService.recordActivity`, still the single writer, but only when `last_used` is older than `devices.presence-window` (2 min). Unthrottled it would be the busiest write in the application. It resolves the device through the **active-only** finder: removing a device revokes its refresh token but leaves its access token valid to expiry, so the unfiltered lookup would keep writing a fresh timestamp and address onto a row its owner removed.
- **The dispatch runs in its own transaction** (`PROPAGATION_REQUIRES_NEW`). A hand-off normally happens in an `afterCommit` hook, where the producer's transaction is committed but still bound: a joined transaction there can never commit again, so every write is discarded **in silence** - the save succeeds, the log line prints, no row appears.
- **An event somebody is waiting on is published inline** (`NotificationEvent.failsRequest`), so a failed hand-off rolls the request back; everything else is published after the commit, where a failure is logged and that one notification is lost. The two differ in **what a failure costs**, and now also in what the request waits for: an essential event waits for a **publisher confirm** (`notifications.confirm-timeout`, 503 `NOTIFICATION_HANDOFF_FAILED` without one), an advisory one waits for nothing but the socket write. The fan-out itself runs on a listener thread, so no request waits for it. `notifications.transport=inprocess` restores the broker-free behaviour by binding the port to the in-process adapter instead - which is what keeps the application startable with no broker at all.
- **The broker's topology is code, not a runbook** (`NotificationTopologyConfig`): one topic exchange, four durable queues, and **a dead-letter queue per queue** rather than one shared bucket, because a parked message has to say which queue gave up on it. The dispatcher's own input queue has one too. Retries are bounded and then the message parks (`default-requeue-rejected=false`), so nothing is retried for ever. Only `notification.events` has a consumer today; the three channel queues exist and wait for stages 4 and 6.
- **A message names the class it should become, so the converter trusts only our own packages.** The default is `java.lang` and `java.util` alone, which refuses `NotificationMessage`; trusting `*` - the usual answer - turns a message into a request to construct any class on the classpath. The converter is also **pinned to Jackson 3** for the reason `hibernate.type.json_format_mapper` is: the context carries a `LocalDateTime`, `jackson-datatype-jsr310` is not on the classpath, and the deprecated Jackson 2 converter writes such a message and then cannot read it back. `NotificationTopologyConfigTest` round-trips a dated context to hold both.
- **An unroutable message is returned, not dropped** (`publisher-returns`, `template.mandatory`). A confirm says the broker took the message, not that a queue received it - the broker returns an unroutable one and then acks it - so the essential path checks the return as well as the ack.
- **A device is addressed by its `uid` (V39), not `clientDeviceId`** - that one is client-supplied, nullable on a push-only row, unique only per user, and the trust input behind `X-Device-Ip`. Every device endpoint is self-scoped, so ownership and the soft-delete filter sit **in the query** (`findByUidAndUserIdUserAndIsActiveTrue`): a removed device must stop being reachable by uid, not merely stop being listed.

### `auth/`

`AuthController` (register, login, verify, resend, forgot/reset password, refresh, logout, logout-all, google, 2fa-verify), `AuthService`, `GoogleOAuthService`, `SessionRotator` (revoke every session, reissue the caller's current device - shared by account-security and two-factor changes). Sub-packages `jwt`, `verification`, `refresh`, `passwordreset`, `twofactor`, `account`.

- **`JwtAuthenticationFilter` is stateless** - it builds an `AuthPrincipal` from the claims with **no DB load** and sets a `ROLE_<role>` authority. So deactivation and role changes take effect at **refresh**, not per request, and the access-token TTL is that staleness window.
- **A sign-in session is a `device` row plus its live refresh token.** Rotation keeps the same device, so the session identity is stable; `common/web/RequestContext` reads `X-Device-Id`/UA/IP off the request.
- **Password-reset tokens are single-use, SHA-256-hashed and 15 minutes**, revoke all sessions on reset, and are enumeration-safe. Hashing is shared via `common/SecureTokens`.
- **Two-factor sits behind a provider seam** - `TwoFactorProvider` (`enroll`/`verify`, returning the matched time step so callers can reject a replay) and `LocalTotpProvider` (RFC 6238, SHA-1/6-digit/30s for authenticator compatibility, ±1 step skew), the same port-and-adapter shape as `BucketRegistry`. The secret is stored unconfirmed until a code proves it, enable/disable rotate sessions, and `consumeCode` is the one entry point that spends a code (step-replay guard via `last_used_step`, or a single-use recovery code); it writes without opening a transaction, so callers supply one. Callers outside the package use `requireSecondFactorIfEnabled`, never the factor tables directly.
- **It is enforced at sign-in.** `TwoFactorChallengeService.challenge(user)` is called from `AuthService.login` and `GoogleOAuthService`; with a factor enabled it withholds the tokens and returns `AuthResponse.twoFactorRequired(challengeToken)`, and `POST /api/auth/2fa/verify` spends the code and issues them. The challenge is an opaque SHA-256-hashed token, **never a JWT** - `JwtAuthenticationFilter` would accept a purpose-scoped token as a full session, `extractRole` defaulting to `USER`. 5-minute TTL, 5 attempts, a new challenge drops the previous one.
- **`verify` and `login` are deliberately not `@Transactional`**, so the attempt counter and the `LOGIN_FAILED` entry survive the thrown exception.
- **`auth/account` is authenticated self-service** at `/api/account` (unlike the public `AuthController`): change/set password, Google link/unlink, deactivate. Change/set-password revoke every session then reissue the current device; all three demand a current second factor when the account has one; a Google link requires the Google email match the account email; **unlink is blocked without a password** (lockout guard); deactivate soft-deletes, revokes all sessions and ends the memberships.

### `common/` and `config/`

**`common`** - `BaseEntity`, `ApiResponse<T>`, `ErrorMessages`, `ErrorCodes`, `KeysetCursor`, `RecordStatus`, `LabelNames`, `SecureTokens`, `SecretCipher`, `validation/FieldLimits`, `exception/` (the four domain exceptions plus `GlobalExceptionHandler` and `ApiErrorController`), and the `email`, `storage`, `logging`, `web` sub-packages.

- **`SecretCipher`** is AES-256-GCM for a secret that must be **recoverable** rather than merely comparable - the TOTP secret. Key from `TWO_FACTOR_ENC_KEY`, validated at startup.
- **`ApiErrorController`** is a custom `ErrorController` rendering every `/error` dispatch as the JSON envelope, for every `Accept` header, so nothing ever returns the Whitelabel page.
- **`email`** - a template declares its content as a list of `EmailBlock`s and `EmailLayout` renders that one declaration **twice**, as HTML and as plain text, so the two cannot drift. `EmailService.send(to, content)` is the only way out to Spring Mail. A caller picks a **template**, never a subject, a body or a failure policy: add an email by adding a template, add a kind of content by adding a block, and let the block **escape** what it interpolates.
- **Every template carries a `Delivery`**: `ADVISORY` is caught and logged so a provider outage cannot undo an operation that already happened; `ESSENTIAL` rethrows as `EmailDeliveryException` (503, `EMAIL_DELIVERY_FAILED`). Pick it by asking whether the endpoint has a branch that sends **nothing** - if it does, the email must be advisory however important it is, or the error reveals which branch ran. Bible: **Email delivery policy**.
- **`storage`** - `ObjectStorage` is the bucket as the app sees it, `S3ObjectStorage` the one adapter. Everything above the port deals in keys and signed URLs, never an SDK type. **A signed URL is a credential - never log one, only the key it was signed for.**
- **A download URL is dated to the start of its window, so the same key signs to the same string.** The SDK signs at the current second, so a key asked for twice gave two URLs and a browser could never reuse the bytes; the same inputs now give the same signature, with **nothing stored** to achieve it. **The presigner cannot do this** - `S3Presigner` offers no way to say when a signature is dated - so a download is signed by `AwsV4HttpSigner` directly (`AUTH_LOCATION = QUERY_STRING`, `HttpSigner.SIGNING_CLOCK` fixed to the window's start), and the object's URL comes from `S3Utilities.getUrl` rather than string building, which is what gets path-style and virtual-host buckets and key escaping right. **Uploads still go through `S3Presigner`.**
- **The URL carries `response-cache-control: private, max-age=<ttl - window>`, inside the signature.** So the `max-age` must be the *worst-case* life left - a URL is handed out up to a whole window after its date - and `private` because a shared proxy must never keep one household's photo for the next caller. Being inside the signature also means **nothing can be appended** to one of these URLs: an extra query parameter makes the bucket answer 403, which is why an ETag cannot be carried that way. The two numbers are tied: `S3_DOWNLOAD_CACHE_WINDOW` under `S3_DOWNLOAD_TTL`, checked at startup. Effective life is `[ttl - window, ttl]`. Raising the TTL to widen caching also widens the **revocation** window, which is why it stays at 15 minutes.
- **`web`** - **`clientIp()` to record a value, `trustedClientIp()` to *overwrite* one.** An untrusted request resolves to the BFF's own egress address, so overwriting a stored user address would put infrastructure's location on the devices screen.

**`config`** - `SecurityConfig` (stateless JWT chain + rate-limit filter, BCrypt), `JwtConfig`, `CorsConfig`, `ClockConfig` (UTC `Clock` bean), `TaskSweepProperties` (`tasks.sweep.*`), `StorageProperties`/`StorageConfig` (`storage.*`), `RateLimitProperties`, `GoogleOAuthConfig`, `OpenApiConfig`, `NotificationTopologyConfig` (the broker's exchanges, queues and message converter). `@EnableScheduling` on `TaskleanApiApplication` drives six jobs: refresh-token purge, password-reset purge, two-factor challenge purge, upload sweep, missed-round sweep, notification purge. Actuator exposes a public `/actuator/health` (health only, no details).

## Conventions

### Schema and persistence

- **PKs**: `id_<entity>` column, `BIGSERIAL` in SQL, `Long` with `@GeneratedValue(IDENTITY)`.
- **Timestamps**: `BaseEntity` gives `date_created`/`date_updated` via `@CreationTimestamp`/`@UpdateTimestamp`. Entities not extending it (`GroupMember`, `Notification`, `AuditLog`, `TaskCompletion`, `TaskTag`, `TwoFactorRecoveryCode`, `TwoFactorChallenge`) manage their own `date_created`.
- **Everything is UTC**, by two mechanisms. Service-set times use the injected `Clock` - `LocalDateTime.now(clock)`, never a bare `now()`. Hibernate-managed times read the **JVM default zone**, so `TaskleanApiApplication.main` pins it to UTC before startup; remove that call and a non-UTC host writes two time regimes into one table. Tests use `@Spy Clock clock = Clock.systemUTC()`.
- **`user` and `group` are reserved words** - quoted in `@Table` and migrations alike.
- **Flyway**: `db/migration/V<N>__description.sql`. **Next available version is V44.** An applied migration is **immutable, comments included** - editing one changes its checksum and every database that ran it refuses to start.
- **RLS**: enabled on every table (V14) to close Supabase's PostgREST/anon-key path; the backend connects as the table owner and bypasses it. **Any migration creating a table must end with `ALTER TABLE <name> ENABLE ROW LEVEL SECURITY;`** - no policies, and never `FORCE ROW LEVEL SECURITY`, which would make the owner obey them too.
- **Lombok**: `@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder` on entities, `@Builder.Default` on any field with an initializer, `@RequiredArgsConstructor` for injection. `@ManyToOne` is always `LAZY`.
- **Lazy associations**: `spring.jpa.open-in-view` is **off** in base properties, so no session outlives the service call. A DTO reading an association's **non-id** fields needs those paths in its finder's `@EntityGraph`; an id alone is served by the proxy. Fetch in the query rather than wrapping the read in `@Transactional(readOnly = true)` - the graph is correct for every caller and collapses the N+1 at once. `LazyFetchContractTest` is the register; no mocked-repository test can catch a missing path, a mock never returning a proxy.

### Soft deletes

Bible: **Reads stay permissive, writes do not**, **Reaching a soft-deleted group**, **Closing an account**, **Reading what was deleted**.

- Every entity uses `is_active`, never a hard delete. The one exception is `task_tag`, a join row with no state to keep.
- **A soft-deleted row must stop being reachable by uid**: the service lookup filters it (`findByUidAndIsActiveTrue`) and answers 404, while the `@PreAuthorize` resolver keeps the unfiltered one. A delete that only hides the row from its list endpoint leaves it fully operable by uid - that was the group bug.
- **A finder's name is not the check** - `findForUpdateByUid` carries `isActive = true` inside its `@Query`. Read the query.
- **The rule bites on writes, not reads.** A platform admin lists closed accounts and a membership that ended is still fetched for the member screen; but `updateUserRole` and `addMember` take the active-only lookup, and `downloadUrl` refuses a `DELETED` upload whose object the sweeper already removed.
- **A deleted row still has a history, so a list may reach it where an item read may not.** `/categories` and `/tags` take `status` (`RecordStatus` - `ACTIVE` default, `DELETED`, `ALL`), and `/task-names?q=` is a searched, capped name list including deleted chores. **Such a list must constrain the query by the household in the path, not merely gate the call**, or resolving a uid becomes a name oracle for the whole platform.
- **Soft-deleting a row others point at is not done until those are closed too** - closing an account releases its photo, revokes every session and ends its memberships via `MembershipClosure`. Both paths that close an account must do all of it, or the gap is reachable the other way.
- **Somebody who left a household is readmitted on their original row**, never refused and never twinned - the unique `(user_id, group_id)` pair rules a second row out, so refusing made a former member permanently unaddable.

### API shape

- **Every endpoint returns `ApiResponse<T>`**.
- **An optional `code`** is serialized only when set, so clients branch on it rather than the message. Codes are constants in `ErrorCodes`, never inline. A 400 throws `InvalidRequestException` (well-formed but wrong against stored state), a 409 `BusinessRuleException` (a domain invariant would break), a 401 `AuthFailureException`.
- **Keep a code as coarse as the behaviour it drives, and never add one that narrows a deliberately vague message.** Every unusable two-factor challenge shares `TWO_FACTOR_CHALLENGE_INVALID`, and the generic login failure stays **uncoded** - a code there would reveal which of email/password was wrong.
- **Error messages live in `ErrorMessages`** when thrown from more than one service: each shared auth message is the human half of an `ErrorCodes` value, so one code must never carry two messages. A message thrown from exactly one place may stay inline.
- Validation failures are joined into one message by field; a value that would not convert at all reports `NOT_A_VALID_VALUE`, Spring's own text naming the target class and its package.
- **A list endpoint that takes a query binds its parameters as an object** (`@Valid @ParameterObject`), never loose `@RequestParam`s: a `@Size` or `@Max` on a bare parameter throws `ConstraintViolationException`, which has no handler and answers **500** to what is plainly a 400.
- **A list that can grow without bound is cursor-paged**, answering a page object rather than a bare array, over a keyset with the **uid** as tiebreak via `KeysetCursor` - Base64 is encoding, not secrecy, so a row id in a cursor is a published row id. The payload carries a **format marker**, because a row id reads as a valid uid and a cursor from the previous shape would otherwise resume from a position no row occupies. Offset paging shifts rows whenever the table grows at the end it counts from. **The task board is the one deliberate exception** - it needs "page 3 of 7" to render a pager, and churns far less.
- **Input length bounds**: every string field a caller can send carries a `@Size` with its maximum from `FieldLimits`, never an inline number - without one an over-long value is a 500 from Postgres instead of a 400 (a `DataIntegrityViolationException` handler backstops that with a generic 400). **Pair `@Size(min = 1, ...)` with every `@NotBlank`, and with every `@NotEmpty` on a list**, or `@Size`'s default minimum of 0 overwrites the `minLength: 1` / `minItems: 1` the spec would carry - a client generated from it then believes an empty value is legal where the API answers 400. A password being *chosen* is bounded by `@ValidPassword`; one only checked against a hash uses the looser `PASSWORD_INPUT`, so re-authentication never rejects a password predating the policy. `AuthRequestLimitsTest` fails on an unbounded auth field.
- **Password policy**: `@ValidPassword` mirrors the frontend's `tasklean-fe/src/lib/validation/password/` 1:1 - only the first failing rule is reported, and the messages are inline rather than in `ErrorMessages` so they match the FE verbatim. Reuse it; never re-implement the rules. Changing the policy means updating both implementations **and** `src/test/resources/password-policy-vectors.json`, which `PasswordPolicyContractTest` fails on drift.
- **API contract**: `docs/openapi.json` is generated by springdoc - **never hand-edited** - and rewritten on dev startup when it differs; commit it alongside the code. Descriptions come from **existing Javadoc** via therapi, so there is no second copy. **Every new controller must carry a `@Tag`**, or springdoc derives an ugly `foo-controller` one and nothing fails. A new **public** endpoint also needs an empty `@SecurityRequirements` plus its `SecurityConfig` whitelist entry. The spec omits role requirements (springdoc does not read `@PreAuthorize`) and per-operation `404`/`409`: it is authoritative on **shapes**, the bible on **behaviour**.

### Authorization (RBAC)

- Declarative via Spring method security (`@EnableMethodSecurity`), never checks scattered through services. **Every new endpoint that isn't public must carry a `@PreAuthorize`** - a missing one is an access-control hole, the default being only `authenticated()`.
- **Platform role** (`User.role`, in the JWT) via `hasRole(...)`. A `RoleHierarchy` makes `SUPER_ADMIN -> ADMIN -> USER`, so check the **lowest** role that should pass. ADMIN is read-only platform-wide; only SUPER_ADMIN does destructive or role-granting actions.
- **Group role** (`GroupMember.role`) via `@groupSecurity`, resolving the caller's **active** membership. Self-access is `@accountSecurity.isSelf(#uid)`; an image is authorized through what it belongs to via `@uploadSecurity`.
- Return the **lowest** privilege that works. Denials surface as 403.
- **A rule that differs per row is not a `@PreAuthorize`** - an expression is one boolean evaluated before the call, so it gates an endpoint and cannot narrow a list. Such a list gates on the coarse right and narrows **in the query**, in its own component (`AuditLogVisibility` for a group's trail, `UploadVisibility` for a batch of images). `@PostFilter` is not the answer: it loads what it will not show and breaks cursor paging.
- **A rule that depends on the body is not one either** - only the subject may send a `photoUid`, so `UserService.updateUser` throws `AccessDeniedException` itself. Same shape as a tag's rename.

### Audit trail

- Any mutating service method on an audited aggregate writes an entry via `AuditLogService.recordEvent(entityType, entityId, action, message, group)`. Audited: `Task`, `Group`, `GroupMember`, `Category`, `Tag`, plus auth/account events on `User` - including `LOGIN_FAILED` on every rejection where the user is known.
- Call it **after** the save, inside the same `@Transactional` method, so the entry commits atomically with the change. `login()` is the exception, deliberately non-transactional.
- Use `AuditEntityType`/`AuditAction` constants, never inline strings. Pass the owning `Group` so the acting member is attributed; `null` only for group-less events. Actor and IP come from `AuditContext` - don't pass them.
- **Account events run on anonymous endpoints**, so use `recordAccountEvent(userId, action, message)` - it sets the actor to the subject so `actor_user_id` is populated.
- Entries are append-only: never updated, never deleted.
- **A round of a chore is filed on the `TASK`**, not a type of its own, because a round never gets a `CREATE` entry and `AuditLogSpecs.visibleToMember` correlates on one - on its own id a round would be invisible to every member but the one who recorded it. Retiring a chore is `TASK_ARCHIVED`, like claiming or skipping one.
- **`COMPLETE`, `TASK_SKIPPED`, `TASK_MISSED` and `COMPLETION_UNDONE` each name their round as a field** (`changedFields: [{field: "dueDate", to: ...}]`, via `AuditChanges.value`), never in the message text, so a localized client builds its own sentence. The entry's `dateCreated` cannot stand in: a round is recordable early or late, and a sweep writes off four in one second. A one-off passes **no** changes rather than an empty set.
- **An update must say which fields it changed**: build an `AuditChanges` as the update applies its values (`set(field, getter, setter, newValue)` reads the old and applies the new; `track(field, old, new)` for an association, compared by id) and pass it to the six-argument `recordEvent`. Use the **DTO's** field names. An empty `AuditChanges` writes **no entry**, so never wrap the call in your own emptiness check; pass `null` only for an event that is not a tracked update.
- **A field's value is withheld unless you disclose it**: `set` records the name alone, `setVisible` also keeps what it moved between, `track` keeps nothing. Disclose only a value already visible on the thing itself and meaningless out of context - an enum, a flag, a number, a date, a presentational token. **Never text a person wrote, never a secret** (`inviteCode` stays names-only, its value being a join credential), **never an internal id**. A value kept here is kept for ever and shown to everyone who can see the entry.
- Adding a field to an update request DTO fails `AuditTrackedFieldsTest` until it sits in exactly one of values-shown / names-only / untracked. That test is the register of what the trail keeps.
- **An entry's `ipAddress` goes only to the person it belongs to** - never on a group trail, and on an account history only where the actor is the reader, since an admin acting on an account is recorded there with the admin's address. Map with `AuditLogResponse.from`; `withIpAddress` is the exception.

### Rate limiting

- Token-bucket (Bucket4j) in `RateLimitFilter`, after `JwtAuthenticationFilter`. Tiers in `RateLimitProperties`.
- An **authenticated** request must pass **both** a per-user and a per-IP bucket; an **unauthenticated** one is limited per IP by the endpoint tier, else the api-per-IP backstop.
- **Per-IP keys come from `ClientIpResolver`, never `getRemoteAddr()`** - behind Cloudflare the socket address is an edge node shared by unrelated users, so one abuser could exhaust a tier for everybody. The resolver also narrows IPv6 to its /64 so a user cannot rotate inside their own prefix.
- Over-limit is a **429** with `Retry-After`, written as raw JSON in the filter: filters run before MVC, so `GlobalExceptionHandler` never sees them.
- In-memory via `CaffeineBucketRegistry`; the `BucketRegistry` interface is the Redis seam for more than one instance.
- A new tier goes in `RateLimitProperties` and branches **in `RateLimitFilter`**. Tiers come in two shapes: **alternative** (the unauthenticated auth/register/refresh tiers replace the default for that path) and **additive** (`join` stacks on the per-user and per-IP buckets). An authenticated endpoint needing a tighter limit must be additive - it lives inside the `userId != null` branch, which returns before the path checks below it, so a tier placed with those is dead code.

### Logging

- SLF4J via Lombok `@Slf4j`, never `System.out`.
- **ERROR** for unexpected failures and 500s - in the request path only `GlobalExceptionHandler`'s catch-all logs a stack trace; a scheduled job that swallows an exception logs its own, no handler running behind it. **WARN** for handled-but-abnormal and security events. **INFO** for significant business events - log the `uid`, not whole entities. **DEBUG** for dev-only flow detail.
- **Never log** secrets, password hashes, JWTs or refresh tokens, verification codes, full request/response bodies (PII), **or a signed URL - that is a credential; log only the key it was signed for.**
- `requestId` and `userId` are in MDC already - don't pass them manually.
- **The baseline is automatic**: every endpoint gets a request-summary line and centralized exception logging, so a new feature only adds an explicit `INFO` for a genuine business event.
- Prod emits ECS JSON to stdout; dev stays human-readable. Logs are **ops telemetry**, distinct from the audit trail - don't duplicate it.

### Comments

Three kinds, each with a job. Keep them current - a stale comment is worse than none. **New comments stay compact; inline comments are at most two lines.**

- **File header** - a Javadoc block atop every `.java` file, one to three lines on the class's *responsibility* (what it is for, not how it works). Trivial DTOs and entities may shorten or omit it; repository interfaces get a header only.
- **Method-level** - Javadoc on public and protected methods: a sentence, then `@param` for **every** parameter, `@return` for any non-`void` return, `@throws` for each exception a caller should anticipate. Private helpers need none; custom `@Query` methods do.
- **Inline** - `//` on its own line *above* the code, never trailing, explaining the *why* behind complex or unconventional logic. Never restate what the code plainly does.

### Commit messages

`fix:` -> patch bump, `feat:` -> minor, `BREAKING CHANGE:` -> major; no prefix defaults to patch. Drives auto-versioning on production releases.

## Testing

Tests mirror `src/main/java` under `src/test/java`:

- `<Class>Test` — unit tests, no Spring context: `@ExtendWith(MockitoExtension.class)` + `@Mock` + `@InjectMocks`. Only mock **direct** dependencies.
- `<Controller>SecurityTest` — `@WebMvcTest` slices asserting endpoint `@PreAuthorize` (no DB; caller injected per request, method security via `MethodSecuritySliceConfig`, service layer `@MockitoBean`).
- `<Class>IntegrationTest` — `@SpringBootTest`. None yet; needs Testcontainers.

- **Naming**: `methodName_scenario_expectedResult`.
- **One assertion per concept** — several asserts are fine if they verify one logical outcome.
- **Test what matters**: business rules, edge cases, security boundaries. Not getters, setters or framework wiring, and **no test for the sake of coverage**.
- **Coverage**: JaCoCo writes `target/site/jacoco/jacoco.xml` during `mvn verify`, consumed by SonarCloud. DTOs, config and the main class are excluded (`sonar.coverage.exclusions`); Lombok-generated code via `lombok.config`. The gate measures **new** code. Its plugin version is **pinned** - unversioned, the build takes whatever release is newest.
- **Two agents run under surefire**, so `argLine` uses `@{argLine}` late replacement to keep jacoco's alongside mockito's. Mockito is passed explicitly because it otherwise attaches itself, which a future JDK will refuse; the jar's path comes from `maven-dependency-plugin:properties`.

## Environment

`.env` at the project root, loaded natively via `spring.config.import=optional:file:.env[.properties]`. Gitignored — create it from `.env.example`, never commit real secrets. **An empty value is not an unset one**: `MAIL_HOST=` overrides the dev default with a blank string rather than falling back, which is why `.env.example` keeps those commented out.

| Variable | Notes |
|---|---|
| `DATABASE_URL`, `DB_USERNAME`, `DB_PASSWORD` | Always required |
| `JWT_SECRET` | Min 256 bits |
| `CORS_ALLOWED_ORIGINS` | Comma-separated browser origins. Localhost default in the **dev profile only**; non-dev unset fails startup |
| `APP_BASE_URL` | Frontend origin for email links. Same dev-only default + fail-fast |
| `GOOGLE_CLIENT_ID` | Token audience; the only Google value the backend uses |
| `TWO_FACTOR_ENC_KEY` | Base64 of 32 random bytes, AES-256 key for the stored TOTP secret. Dev-only default; non-dev fails startup without it |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD` | The notification broker; all four default in dev to the compose container. Required outside dev, **even with `inprocess`** - the base profile has no defaults |
| `NOTIFICATIONS_TRANSPORT` | `amqp` (default) or `inprocess`, which binds the publisher port to the in-process adapter so the app starts with no broker |
| `NOTIFICATIONS_CONFIRM_TIMEOUT` | Optional, `5s`. How long an essential notification waits for the broker to confirm before the request fails |
| `BFF_HOP_SECRETS` | Possession proves a request came from our own frontend, so the `X-Device-Ip` it forwards can be trusted. Dev defaults to **empty** (trusts nobody); non-dev fails startup without the property. Deliberately no dev *value* — a known trust secret would be accepted if a profile were ever misread |
| `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD` | Default in dev to the Mailpit container (`localhost:1025`, no credentials). Required outside dev |
| `MAIL_FROM` | Optional, defaults to `noreply@tasklean.app`; a real provider needs a verified address |
| `MAIL_SMTP_AUTH`, `MAIL_SMTP_STARTTLS` | Optional, default true; the dev profile turns them off for Mailpit's plain SMTP |
| `S3_ENDPOINT`, `S3_BUCKET`, `S3_ACCESS_KEY`, `S3_SECRET_KEY` | The image bucket; all four default in dev to LocalStack. Required outside dev, where the bucket is Cloudflare R2 and **must stay private** (`docs/bucket-setup.md`) |
| `S3_REGION`, `S3_PATH_STYLE`, `S3_UPLOAD_TTL`, `S3_DOWNLOAD_TTL` | Optional. `S3_REGION` defaults to `auto` — R2 ignores it, the SDK demands one |
| `S3_DOWNLOAD_CACHE_WINDOW` | Optional, `450s`. How long one download URL is reused, and with the TTL what `max-age` it carries. **Must stay under `S3_DOWNLOAD_TTL`** or startup fails |
| `SPRING_PROFILES_ACTIVE` | Defaults to `dev` |

Profiles: `application.properties` (base — database, JWT, mail, bucket, all via env vars), `application-dev.properties` (verbose logging, seed data, Flyway clean enabled, 1-year JWT), `application-prod.properties` (minimal logging, ECS JSON, Flyway clean disabled).
