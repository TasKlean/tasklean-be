# TasKlean Project Bible

Deep context, architecture decisions, domain model, and patterns for the TasKlean backend API.

## What TasKlean is

TasKlean is a household task management **PWA** (Progressive Web App) for families, roommates, and couples. Tagline: **"Clean tasks, clear minds"**. Domain: **tasklean.app**.

It solves the problem of household chores slipping through the cracks by providing task visibility, assignment, accountability, and notifications across group members. Users form groups (households), create recurring and one-off cleaning tasks, assign them to members, and track completions with optional photo proof.

The backend is a Spring Boot REST API. The frontend will be **Next.js + TailwindCSS** in a separate repo (not started yet). Expected frontend origin is `localhost:3000` in dev (based on OAuth redirect URI).

### MVP features

- User registration (email/password + Google OAuth) and JWT authentication
- Groups with invite codes — users can be in **multiple groups**
- Two roles: GroupAdmin (create/manage group, invite/remove members) and GroupMember
- Task creation with: name, description, photo, priority, time estimate, recurrence, tags, categories
- Task types: recurring vs one-off
- Task assignment to group members
- Task completion with optional photo proof
- Notifications and pinging members about tasks
- Filter/search tasks by assignee, priority, status, tags, categories
- List and calendar views

### Future features (not MVP)

- Task rotation and fairness dashboard
- Reward/gamification system
- Task templates
- Task dependencies
- Analytics and insights

## Domain model

### Entity relationship map

```
User (1) ──── (*) Device
  │
  │ (1)
  ▼
GroupMember (*) ──── (1) Group
  │                      │
  │                      ├──── (*) Category
  │                      ├──── (*) Tag
  │                      └──── (*) AuditLog
  │
  ├──── (*) Task (created_by, assigned_to, default_assignee)
  │         │
  │         ├──── (*) TaskTag ────── Tag
  │         ├──── (*) TaskCompletion
  │         └──── (0..1) Category
  │
  └──── (*) AuditLog (group_member_id)

User (1) ──── (*) Notification
User (1) ──── (*) RefreshToken
User (1) ──── (0..1) UserTwoFactor
User (1) ──── (*) TwoFactorRecoveryCode
User (1) ──── (*) TwoFactorChallenge (pending sign-ins)
User (1) ──── (0..1) UserSettings
User (1) ──── (*) NotificationSettings (one per notification type)
```

### Core aggregate: Group

Everything revolves around the Group. A User does nothing alone — they must be a GroupMember to create tasks, be assigned tasks, or complete tasks. A user can be a member of **multiple groups** simultaneously (e.g., one for family, one for roommates). The Group is the authorization boundary: users can only interact with entities belonging to groups they're members of.

### Entity details

| Entity | PK | Has UID | Extends BaseEntity | Soft-delete | Notes |
|---|---|---|---|---|---|
| User | `id_user` | Yes (`uid`, 100 chars) | Yes | `is_active` | Also has `google_sub` for OAuth; `role` (platform role: `SUPER_ADMIN`/`ADMIN`/`USER`); two photo columns — `photo_uid` (an upload of ours, V31) winning over `photo_url` (Google's picture) |
| Group | `id_group` | Yes (`uid`, 500 chars) | Yes | `is_active` | Has `invite_code` for joining, and `photo_uid` — an FK to `upload(uid)`, never a URL (V25) |
| GroupMember | `id_group_member` | Yes (`uid`, 500 chars, V23) | No | `is_active` + `date_left` | Junction with `role` (`GROUP_ADMIN`/`GROUP_MEMBER`); unique on `(user_id, group_id)`. The uid is how the REST API addresses a membership |
| Task | `id_task` | Yes (`uid`, 500 chars) | Yes | `is_active` | Central domain object; `photo_uid` is an FK to `upload(uid)`, never a URL (V32) |
| Category | `id_category` | Yes (`uid`, 500 chars, V38) | Yes | `is_active` | Scoped to group; unique on `(group_id, lower(name))` (V33). The uid is how the REST API addresses it |
| Tag | `id_tag` | Yes (`uid`, 500 chars, V38) | Yes | `is_active` | Scoped to group; unique on `(group_id, lower(name))` (V33); joined to tasks through `task_tag`. The uid is how the REST API addresses it |
| TaskTag | `id_task_tag` | No | No | No (hard delete via CASCADE) | Junction; unique on `(task_id, tag_id)` |
| TaskCompletion | `id_task_completion` | Yes (`uid`, 500 chars, V39) | No | `is_active` | One scheduled instance of a task and what became of it (V32): `due_date`, `outcome` (`DONE`/`SKIPPED`/`MISSED`), a `minutes` snapshot and `completion_photo_uid`. `group_member_id` is nullable - it names who the instance is attributed to, and an unassigned task leaves nobody to name. The uid is how the REST API addresses an entry; the history keyset still breaks ties on the PK |
| Device | `id_device` | Yes (`uid`, 500 chars, V39) | Yes | `is_active` | Per-device record: one browser or app that signed in. `client_device_id` (stable id from `X-Device-Id`), `ip_address` (last seen, refreshed on token rotation — not the sign-in address), `user_agent`. Created only at sign-in, so `client_device_id` is always set on a row this code makes. `is_active=false` means the user removed it; `date_created` is the first-ever sighting, which survives a removal. Addressed by `uid`, not by `client_device_id`, which is client-supplied |
| PushSubscription | `id_push_subscription` | Yes (`uid`, 500 chars, V44) | Yes, to `device` (unique) | None — the row *is* the switch | One device's Web Push address: `endpoint` (up to 1000 chars) plus the `p256dh` and `auth` keys, exactly as the browser serialises a `PushSubscription`. Deleted rather than flagged when push is turned off, when the device is removed, or by `PushSubscriptionSweeper` once its device has had no session for 30 days — the sender reports nothing, holding no knowledge of this API at all. `endpoint` is indexed but **not** unique: two accounts on one browser share one |
| Notification | `id_notification` | Yes (`uid`, 500 chars, V41) | No | None | Has `is_read` + `read_at`; `type` is a free-form column whose canonical values are `NotificationEvent` names. On a `uid` since V41, so no entity a client can name is left on its PK. Its response drops the recipient entirely - every endpoint is self-scoped - and names the actor, task and group by uid |
| AuditLog | `id_audit_log` | Yes (`uid`, 100 chars, V26) | No | None | Immutable; polymorphic via `entity_type` + `entity_id` |
| Upload | `id_upload` | Yes (`uid`, 100 chars, V24) | Yes (`date_attached`) | `status`, not `is_active` | One row per upload the API has signed for. Holds the internal `storage_key`, the declared `content_type`/`size_bytes`, the requesting user and the target group. **The only entity with a `status` instead of `is_active`** (`PENDING`/`ATTACHED`/`SUPERSEDED`/`DELETED`) — nothing is deleted from the table, but there are four meaningful states here, not two |
| RefreshToken | `id_refresh_token` | No | No | `is_revoked` | SHA-256 hashed token; 14-day expiry (configurable via `jwt.refresh-expiration`); `CASCADE` on user delete; nullable `device_id` (rotation keeps the same device = stable session identity) |

### Ownership chain

```
User → GroupMember → Task → TaskCompletion
                  → Task → TaskTag
Group → Category
Group → Tag
Group → AuditLog
User  → Device
User  → Notification
User  → RefreshToken
```

Tasks are created by and assigned to GroupMembers, not Users directly. This is deliberate — a user's permissions within a group are mediated through their membership.

### GroupMember roles

The `role` column is CHECK-constrained to `'GROUP_ADMIN'` or `'GROUP_MEMBER'` (the `GroupRole` enum, V17). Self-referential FKs `added_by` and `removed_by` record the **acting membership**, and `GroupMemberResponse` exposes each as a user summary. They are written by `addMember` (the adder's membership), `removeMember` (the remover's, or the member themselves when leaving) and the group-delete cascade (the deleting admin's, including on their own row). Because they point at a membership rather than a user, a SUPER_ADMIN acting from the platform dashboard has nothing to point at and the column stays **null** by design - and join-by-invite leaves `added_by` null, since nobody added them. Populating them made `GroupMemberResponse` resolve two lazy hops, so `getMembers`/`getMember` are `@Transactional(readOnly = true)`: without it they would work only while `spring.jpa.open-in-view` stays at its default of on.

### Task lifecycle

- **Statuses**: `TODO`, `IN_PROGRESS`, `COMPLETED`, `ARCHIVED` - the `TaskStatus` enum behind the column's CHECK constraint. **No caller ever sends one**: a task is created `TODO`, completing it is what makes it `COMPLETED`, and archiving has its own endpoint. A free `status` on the request DTO let a caller mark a chore done without a completion row, which is to say without a history. `TaskStatus.OPEN` is the one definition of "still waiting to be done" (`TODO`, `IN_PROGRESS`), shared by every caller that needs it
- **Priorities**: `HIGH`, `MEDIUM`, `LOW` - the `TaskPriority` enum, same CHECK constraint
- **Recurrence types**: `DAILY`, `WEEKLY`, `MONTHLY`, `CUSTOM` (CHECK constraint, nullable)
- **Archiving vs deleting**: `POST /api/tasks/{uid}/archive` sets `status = ARCHIVED` - off every board, still counted in a share. Deleting sets `is_active = false` and the task stops being reachable by uid. Archiving twice writes **no second entry**, because an empty `AuditChanges` means nothing moved
- **A due date a caller sends is not a timestamp** (V47): a `LocalDate` plus an optional `LocalTime`, both on the group's clock, because it is an appointment rather than a moment. It was an `OffsetDateTime` converted to UTC, which meant "20:00 Tuesday" named a different hour to each member and "sometime Tuesday" had no way to be said at all. A time with no day is a **400**, and so is a recurring task with no day: `due_date` is the schedule's only anchor, and nothing later would supply it
- **Assignment ends with the membership**: `TaskAssignmentRelease` unassigns every `OPEN` task of a membership that ends, from both paths that end one (`GroupMemberService.deactivate`, which covers removal and leaving, and `MembershipClosure.end`). Left assigned, a chore reads as somebody's when that somebody has gone, and nobody else claims it. A `COMPLETED` or `ARCHIVED` task keeps its assignee - there it records who did the work, not who owes it. No audit entry of its own: the `MEMBER_REMOVED`/`MEMBER_LEFT` entry already says why. The group-delete cascade deliberately skips it, since no board will read that household again
- **Recurrence**: all of it lives in `RecurrenceSchedule` (`domain/task`) - `next` for one step on, `rollForward` for the first due date past a cutoff, `anchorFor` for the pattern to store. It takes a cutoff rather than a `Clock`, so every rule is provable without a mock. **Each of the three takes the `Group`, because a step is one day, week or month of its calendar rather than a fixed period**: a due date is stored as a moment, a local day is 23 or 25 hours twice a year, and adding to the moment therefore lost a day of a daily task each spring, repeated one each autumn, and moved a weekly task to a different weekday permanently. `anchorFor` reads the day of the month on that calendar for the same reason - a task due late in a zone behind UTC is stored on the next UTC day, which recorded the 31st as the 1st. The cutoff `rollForward` compares against needs no zone at all, both sides being moments; only *which day* a due date falls on does, and that is settled inside each step. **A step into the hour the clocks skip resolves forward by the gap and keeps the new time**, the following step counting from there - accepted rather than handled, being one hour once a year for a task due 02:00 or 02:30, and removed outright by storing the day and time separately. `RecurrenceType` is the enum behind the column's CHECK constraint
- **Recurrence pattern**: JSONB column, **server-set, never sent by a caller**. `due_date` is the single schedule anchor, so DAILY and WEEKLY need no pattern at all; MONTHLY stores `{"dayOfMonth": N}` taken from the first due date, so a February clamp cannot ratchet the schedule earlier for good. `CUSTOM` is unimplemented
- **Photo proof**: `requires_photo_proof` flag, set by the task's creator; the photo is an upload of ours in `TaskCompletion.completion_photo_uid` (V32), never a URL
- **Completion**: each instance is its own `TaskCompletion` row, so a recurring task accumulates history. `UNIQUE (task_id, due_date) WHERE is_active` is what stops one instance being recorded twice; a one-off task has no `due_date`, and nulls are distinct in Postgres, so that case is guarded by `status = COMPLETED` instead. The endpoints that write and read those rows are in *Recording a round of a chore*
- **Nudging** (`POST /api/tasks/{uid}/nudge`): any member tells whoever holds a task that somebody is waiting on it. Any member, since asking is not a right over the task - but it must be **assigned**, still **`TaskStatus.OPEN`**, and not the caller's own, each refused with a 409 of its own (`TASK_NOT_ASSIGNED`, `TASK_NOT_OPEN`, `TASK_NUDGE_SELF`). A nudge says *this is yours and it is waiting*, so a task nobody holds has nothing to nudge about and the fix is to assign it; a finished or retired one is waiting on nobody, and its holder could do nothing about it. It **changes nothing**, so it answers no body and writes no audit entry: the trail records changes to a task, and the holder's own notification already names who nudged them and when. The read is transactional only because naming the actor walks from their membership to their account.
- **A nudge is bounded rather than recorded.** The cooldown is a rate-limit tier keyed by the caller *and* the task - one an hour - with a second, per-caller tier (10/h) in front of it, so one member cannot work through a group's whole board at somebody. A refusal answers **429 with `Retry-After`**. Both costs are accepted: a deploy resets every cooldown, and the limiter runs before the task rules, so a nudge they then refuse still spends the hour - once, an exhausted bucket consuming nothing. Nothing is stored, so there is no record of who nudged whom beyond the recipient's own notification.

<a id="naming-a-category-or-a-tag"></a>
### Naming a category or a tag

Both are group-scoped labels and share one naming rule, because a tag typed into a task and a
category created from the household settings have to agree on what counts as the same name.

- **A name is unique per household regardless of case** (V33: a unique index on `(group_id, lower(name))`, replacing the byte-for-byte `unique(group_id, name)`). Without it "Kitchen" and "kitchen" coexist, which is fatal for a typeahead a member types freely into: they would be offered both and pick one at random.
- **Names normalise on the way in** through `LabelNames.normalise` - trimmed, with any run of whitespace inside collapsed to a single space. Case is deliberately left alone: the household sees the name as they typed it, and uniqueness is the index's job rather than something to flatten the display for.
- **The index is not partial on `is_active`, so a deleted name stays taken** - and that is what makes re-creating one a **revival of the original row** rather than an insert. It has to be: a soft-deleted category still has tasks pointing at `category_id`, and a soft-deleted tag still has its `task_tag` rows, so a twin by the same name would leave all of that attached to a row nothing displays. Reviving sets the row active again and applies the new colour and icon, keeping its id, its **uid**, its `date_created` and one continuous audit trail - a client holding the label's uid from before the delete is addressing the same row afterwards. Verified live: create, delete, re-create with different case and spacing, same id back.
- **A rename checks the name against deleted rows too**, in the service rather than leaving it to the database — the index covers them, so letting it through would surface as a constraint violation instead of a 409. The check excludes the row being edited, or saving a colour change alone would report a category as a duplicate of itself.
- **Deleting a category is refused with 409 while live tasks are filed under it**, naming how many. Archived and completed tasks count: they still show their category on every history and share screen, so clearing it as a side effect of tidying the list destroys more than it tidies. A tag has no such check, which is the difference between a classification and a label.
- **Colours are `@Pattern`-validated** as `#RRGGBB`. The column is `VARCHAR(7)`, so nothing else ever fit; before this a value like `red` was stored happily and rendered as nothing.

<a id="who-may-rename-a-tag"></a>
### Who may rename a tag

A tag is a member's label, so **any member creates one and may give it a colour**, while renaming or
deleting one stays with the group admin. That splits one endpoint across two rights, and the split
is per **field** of the body, which is exactly what a `@PreAuthorize` cannot express: an expression
is one boolean evaluated before the call.

So `PUT /api/tags/{uid}` is admitted on **membership** (`@tagSecurity.canView`) and `TagService`
throws `AccessDeniedException` itself when the name is changing and the caller is not the
household admin - the same shape as `PUT /api/users/{uid}` refusing a `photoUid` from anyone but
the subject. Two details:

- **The rule only fires when the name actually moves**, so a colour-only edit never looks up a membership. The name stays `@NotBlank`, so a member changing a colour echoes the name back - this is a PUT, and a PUT carries the whole state.
- **Changing only the case counts as a rename.** The stored spelling is what the household sees, and `TagResolver` hands that spelling back whenever anybody types the name onto a task, so letting one member restyle it would quietly restyle everyone's.

A category has no such split: it is the household's filing system, so a group admin owns every
field of it.

<a id="tagging-a-task"></a>
### Tagging a task

A task carries its tags **by name**, not by reference: `tagNames` on the create and update requests,
up to `FieldLimits.TASK_TAGS` of them. By reference the frontend would have to `POST /api/tags`
first and then save the task, which is two round trips and an orphan tag whenever the second call fails.
`TagResolver` turns the names into rows, and `TaskService` syncs `task_tag` to the result.

- **A name resolves to what the household already has, or becomes a new tag.** Normalised through `LabelNames`, matched case-insensitively against every tag the household has ever had, and deduplicated before anything is written - two spellings of one label in a single request would otherwise break the unique constraint on `task_tag` as a 500. A name held by a **deleted** tag revives that row, so the label comes back onto everything it was already on.
- **An existing tag keeps the household's own spelling.** Typing `kitchen` where `Kitchen` exists lands on that tag without renaming it, for the reason under **Who may rename a tag**.
- **Only the difference is written.** The rows to drop are deleted and the missing ones inserted, leaving the rest alone: reinserting everything on each save would reset `date_created` on rows nothing touched, which is the only record of when a task was tagged. A join row is **hard**-deleted, the one place in the schema that happens - it holds no state of its own, so there is nothing left to keep once the label comes off.
- **Resolution runs before the task's current tags are read.** It can revive a tag that is already linked to this task; read first and that join row looks missing, so it would be inserted a second time and break the constraint.
- **Rows pointing at a deleted tag are left alone by the sync.** The caller cannot see those labels, so an edit of theirs is no consent to remove them - and removing them would stop reviving the tag from bringing it back here.
- **An absent `tagNames` means no tags**, like every other field on the request: omit `description` and it clears, omit `assignedToUid` and the task returns to the pool. A PUT is the whole state.
- **The trail records `tagNames` by name only.** A tag is text a member wrote, and a household's trail is kept for good and read by all of them. A tag born this way does get its own `TAG`/`CREATE` entry (`restored` on a revive), so a label appearing in the household is still accounted for.
- **Tags are read back through `TagRepository.findActiveByTask`, not a collection on `Task`.** A `@OneToMany` would ride along on the graph-free finder `TaskSecurity` uses, and this is also the shape the board needs: the same query by many task ids. Inactive tags are filtered in that query, which is what keeps a deleted label off the tasks still holding its join rows.

There is no cross-household case to refuse, unlike `categoryUid`: a tag is resolved **by name within
the task's own household**, so another household's tag is not reachable to begin with.

### Reading the board

`GET /api/groups/{uid}/tasks` is the household's chore list, and the first endpoint here paged by **page number**. Every parameter is optional:

| Parameter | Values | Meaning |
|---|---|---|
| `page` / `size` | from 0, and 1-`PAGE_SIZE` (100); `TASK_PAGE_SIZE` (20) by default | which page, and how big |
| `status` | repeatable `TODO` / `IN_PROGRESS` / `COMPLETED` / `ARCHIVED` | the states to keep; naming none is `TaskStatus.OPEN` |
| `assignedToUid` | a membership uid | whose chores |
| `unassigned` | `true` | the household pool; contradicts `assignedToUid`, which is a 400 |
| `categoryUid` / `tagUid` | a uid | filed under, or carrying, one label. Compared against the label's own `uid` inside the specification, so neither costs a lookup, and one naming nothing is an empty page rather than a 404 - a filter narrows, it does not assert. Sent empty it is no filter at all, which a `Long` used to get for free by binding to null |
| `priority` | repeatable `HIGH` / `MEDIUM` / `LOW` | the priorities to keep; an unprioritised chore matches none of them |
| `overdue` | `true` / `false` | past its due date, or not |
| `q` | up to `SEARCH_TEXT` (100) characters | matched case-insensitively against the **name** only |
| `sort` | `DUE_ASC` (default), `DUE_DESC`, `PRIORITY_HIGH_FIRST`, `CREATED_DESC`, `NAME_ASC` | the ordering; `PRIORITY_HIGH_FIRST` puts the unprioritised last |

It answers `TaskBoardPage {items, page, size, totalPages, totalTasks}` - its own shape, not Spring's `Page`, whose JSON carries a dozen fields a client never reads and changes between Spring versions.

Seven decisions worth keeping:

- **It is the group's sub-resource, so `GroupController` serves it** - the same rule as the roster and the two label collections. A household's chores are a collection *of* the household, which belongs in the path; only `q`, `sort` and the rest are filters. A cross-household list, when one is wanted, is `GET /api/tasks/mine`, after `GET /api/groups/mine`.
- **Page numbers, not a cursor - the one deliberate exception** to the rule under **AuditLog design**. A client needs "page 3 of 7" and a total to render a pager at all, which a keyset cannot give, and a chore list churns far less than an append-only feed. The known cost is that a page shifts if the matching set changes between requests; the `id_task` tiebreak on every ordering bounds it to ties, not to the whole page.
- **The narrowing composes `Specification`s** (`TaskBoardSpecs` + `TaskBoardFilter`), exactly like the audit feed: eight optional filters are 2⁸ finders otherwise, and an absent filter must contribute no predicate rather than a typed `is null` test. The household scope is composed **onto**, never replaced.
- **`carryingTag` is an `exists` subquery, not a join.** A join returns a row per matching join row, which multiplies a task across the page and corrupts the total the page numbers are derived from.
- **The ordering lives in the specification, and the `Pageable` goes in unsorted.** `PRIORITY_HIGH_FIRST` cannot be named as a property: `TaskPriority` is `@Enumerated(STRING)`, so the column sorts HIGH, LOW, MEDIUM. It needs a `CASE` expression, and splitting the orderings across two places would leave two places to look. Undated chores sort last either way, via a leading `CASE WHEN due_date IS NULL` key - Postgres puts nulls last on ASC but first on DESC, and the Criteria API has no `NULLS LAST` to say it with. A task with no time of day sorts after the timed ones on its day, by the same trick.
- **The fetch and the ordering are both skipped on the count query**, guarded on `query.getResultType()`. A fetch join there leaves the association with no owner in the selection and Hibernate rejects the statement outright; an `order by` on a count is wasted work. The content query carries all five joins, and the page's tags come from **one** batch query (`TaskTagRepository.findActiveByTasks`), skipped entirely when the page is empty - five statements for a page, whatever its size.
- **`overdue` is derived, never stored**, and defined once for both the filter and the response: a due date in the past *and* a status in `TaskStatus.OPEN`. A stored flag is wrong for every row between the due moment and the next write. In SQL the negative case has to spell the null out - `due IS NULL OR NOT (…)` - because comparing a null due date yields unknown and `NOT unknown` is still unknown, which dropped undated chores from **both** sides of their own filter.

A uid naming nobody, or somebody in another household, is an **empty board** rather than a 404, matching `AuditLogFilter`: a board is a filter, and a filter that matched nothing is not a missing resource. `idx_task_group_status_due` on `(group_id, status, next_due_date)` came with V32 for this query; V47 added `idx_task_group_status_due_date` beside it on the civil `due_date`, and a later migration drops the original with the column.

<a id="recording-a-round-of-a-chore"></a>
### Writing off a round nobody did

A neglected chore used to sit on a stale anchor for ever: nothing recorded that its round had come
and gone, so its history had a hole and its due date stayed in the past. `TaskMissSweeper` closes
that every 30 minutes, in `UploadSweeper`'s shape - a work list of uids, then each chore **locked and committed
on its own**, so one chore that cannot be swept costs that chore and not the run. It is its own
component for the same reason: the work is per-task rather than one statement.

What it writes is a `TaskCompletion` with `outcome = MISSED`, attributed to whoever was on the hook
and to **nobody** when the chore was unassigned (a miss then belongs to no one in particular), with
**no minutes** - the work did not happen - and then rolls the anchor on and leaves the chore `TODO`.
It also files a `TASK_MISSED` entry per round on the chore's trail, **with no actor**: nobody decided
this one, the day passed, so the entry names the household and the chore and no member. One per round
rather than one per sweep, as the history keeps one row per round, and the `dueDate` each entry names
is what tells several of them apart - their timestamps cannot, being the same second. Its hand-back stays unaudited, the `TASK_MISSED` entry already saying the
round ended.

- **One row per missed round**, not one row and a jump. Four days of neglect must not read as one
  missed day. `maxRoundsPerTask` bounds it, so a chore neglected for months catches up over
  successive runs rather than writing an unbounded number of rows in one transaction.
- **A round written off is still recordable**, which is the whole shape of this. The miss is
  written as soon as the day passes, but the anchor is **left parked on that round** until its
  successor comes due, so a late completion lands on the round it was actually for and **reuses
  that row** - `uq_tc_task_due` allows one live row per round, so history holds one entry, a `DONE`
  whose `date_completed` is later than its `due_date`. "Missed" is a live state, not a permanent
  record; lateness is what survives, and it is derivable from the two dates the row already keeps.
- **A chore that cannot name a next round never rolls at all**, so it stays recordable for good: a
  one-off has only the one round, and `CUSTOM` has no arithmetic yet. Asking `RecurrenceSchedule`
  for a next round on either would throw and cost that chore its sweep on every run for ever.
  Archived, soft-deleted and undated chores are out, and `TaskStatus.OPEN` is what "still waiting"
  means here as everywhere else.
- **`isPast` is an instant**, the grace past the due moment - while `requireRoundIsDue` stays a
  **date** on the group's calendar. They answer different questions and no longer have to agree: a
  task is recordable all of its own day *and* written off shortly after its deadline, so a round is
  never neither. Being an instant is what frees the work-list query from needing a zone, and it is
  why a 09:00 task is no longer reported as outstanding at 16:00.
- **`tasks.sweep.grace` holds the write-off off**, a `Duration` defaulting to **30 minutes**. It must
  stay **at or above one sweep step**, or the push saying a task is due now and the push saying it
  was missed land in the same run. Hence the half-hour grid: the picker offers half-hour times, the
  sweep runs on the same beat, and a write-off lands on time rather than up to a step late. It does
  not decide how long a round stays *recordable* - the cadence does that.
- **Transactions come from a `TransactionTemplate`, not `@Transactional`.** Calling an annotated
  method on the same bean bypasses the proxy, which would have run every sweep in no transaction at
  all - a silent failure, since the writes would still work.

Two guards it keeps from the recording path: the chore is **locked** before anything is written, so
a member recording the very round being written off cannot be overtaken, and the `exists` check on
`(task_id, due_date)` steps past a round already recorded rather than breaching the unique index and
costing the whole chore's sweep.

**The work list is a candidate list, not an answer.** A chore on a rolling cadence is selected
whenever its round has passed, since its anchor may still need moving on; one that cannot roll is
selected only until its round has a row. Without that second half a stuck one-off would sit at the
head of every run - the list is ordered oldest round first - and starve everything behind it.

**It does not change the share** while a round stays missed. A missed round carries no minutes and
the share counts `DONE` only; the moment somebody does it late the row becomes a `DONE` and the
minutes land in the week it was **done**, not the week it was due, which is what `date_completed`
is for.

### Reading the share

`GET /api/groups/{uid}/task-stats` answers who did how much over a window. Members only
(`@groupSecurity.isMember`), served by `GroupController` for the same reason the board is - it is a
view of the group - with the work in its own `taskstats` package. **No migration was needed**: V32's
`idx_tc_member_completed (group_member_id, date_completed)` is already member-and-window, which is
exactly what the aggregate groups by.

Four rules decide what a number here means:

- **Only `DONE` counts.** A skip asserts the work did not happen and a miss means nobody did it, so
  neither is anybody's contribution.
- **The window is on `date_completed`**, when the work was actually done - not `due_date`, which
  round it was - and is **half-open**, so adjacent weeks cannot both claim a round on the boundary.
  A caller sends `OffsetDateTime`, converted to UTC at the boundary exactly as the audit feed's
  range is; a naive value is a 400 rather than a window silently shifted by the caller's offset.
- **Zeros come from the roster, not the aggregate.** The query only knows who did something, so the
  active roster is what puts a quiet member on the share at 0 - dropping them would read as if they
  were not in the household at all.
- **Minutes fall back**: `coalesce(tc.minutes, tc.task.estimatedTimeMinutes, 0)`, so a round
  recorded before the snapshot existed still counts for something.

A **former member is listed when they did work in the window**, flagged `former`, and never at zero.
Their work happened, so leaving it out would leave `totalMinutes` disagreeing with its own rows and
quietly rewrite a week that somebody had already looked at. Active members are always listed; only
the leftovers of the aggregate are looked up among past memberships, so a household with no departed
contributors never runs that second query.

Two things deliberately absent. There is **no `sharePercent`** - each row carries `minutes` and the
response carries `totalMinutes`, so the percentage is presentation, and computing it here only
invites the two sides to round differently. And the default window is **Monday to Monday on the
group's own calendar**, each end converted on its own rather than seven days added to the first: a
week containing a clock change is an hour short or long, so arithmetic on the instant would land
beside the boundary instead of on it.

### Recording a round of a chore

Doing the work, and what the schedule does afterwards. A round is one `TaskCompletion` row -
`due_date` (which round), `outcome`, `minutes`, `date_completed` (when it was actually done) - and
`task.due_date` is the anchor it moves.

`POST /api/tasks/{uid}/complete` and `/skip` answer **201**; `/claim` and `PUT /{uid}/assignee` move
the assignee; `GET /{uid}/completions` reads the history; `GET` and `DELETE /api/task-completions/{uid}`
read and undo one entry.

- **Which round was due is not when it was done.** The row keeps both, because a chore due on the 8th
  and ticked off on the 20th is one fact about the schedule and another about the person. A share
  reads `minutes`, a calendar reads `due_date`, and a history list reads `date_completed`.
- **Recording a round credits a person, it does not hand them the chore.** A chore carries two
  memberships: `assigned_to` is who has **this** round, `default_assignee` is **whose chore it is**.
  A round ending hands the first back to the second, whatever the outcome - done, skipped or written
  off as missed - so `default_assignee = null` is a rotating chore, `default_assignee = John` is
  "always John", and the two differing is somebody covering for one round. The reset lives in
  `TaskAssignmentReset`, not in either caller, because two paths end a round: a member recording one
  and `TaskMissSweeper` writing off one nobody did. A **one-off is the exception** and still claims
  on completion - it is finished, so there is no next round for an owner to take back.
- **Naming an owner fills an open round, but only as the owner arrives.** A PUT is whole-state, so
  the form sends both pickers every time; filling the round whenever an owner exists would make
  "John owns this, but this round is open" impossible to ask for. The service compares the stored
  default against the incoming one and fills only on the transition from nobody to somebody.
- **The hand-back is audited only when the chore really changes hands.** "Always John" is silent
  every round; a cover ending is recorded as `TASK_ASSIGNED`. The sweeper's hand-back writes nothing
  at all, like `TaskAssignmentRelease`: nobody chose it, and the missed round already says why.
- **A missed round hands the chore back too**, which is the one cost of treating a miss as a round
  like any other: somebody assigned a chore can shed it by letting it pass. The `MISSED` row is
  attributed **before** the reset, since the hand-back clears the very field it reads.
- **Undo restores the schedule, not the assignment.** The row cannot tell a round somebody was given
  from one they picked up, so a repeating chore goes back to its owner rather than to whoever was
  credited - and that needs no extra column.
- **Only the assignee may record it, and an unassigned one-off is claimed in the same call.** Two
  requests to do one thing is a worse API than one that says what happened. Somebody else's chore is a
  **403**, not a 404: the caller can see it on their board, so pretending it is absent is the worse
  answer. The rule is in `TaskCompletionService`, not a `@PreAuthorize`, because the service has to
  load and lock the row to claim it anyway - the same per-field split as a tag's colour.
- **Giving a finished chore a cadence reopens it.** A one-off completed and then made repeating
  is set back to `TODO` and its `dateCompleted` cleared - the one place a PUT moves a status, and
  recorded on the trail as `status COMPLETED -> TODO` so a reader can see why a done chore is
  waiting again. Left as it was it became unreachable rather than wrong: the board's default filter
  is `TaskStatus.OPEN`, the sweeper's work list carries `status in :open`, and `overdue` needs
  `OPEN` too, so the chore vanished from every screen while its card still read done. Keyed on the
  stored status being `COMPLETED` rather than on the recurrence having just arrived, so a row
  already stuck in that state is repaired by its next save. Deliberately **not** handled: reopening
  it onto the very round the one-off was completed on leaves a recorded round under the anchor, so
  completing it is a 409 until the successor comes due - the same documented path as an admin moving
  an anchor backwards.
- **A chore may be recorded before its due date, but only one round ahead.** Doing it early is
  work that really happened, and the roll counts from the **due date**, so a Saturday chore done on
  Wednesday is next due the Saturday after rather than the following Wednesday - the schedule does
  not slide. The cap is `TASK_ROUND_ALREADY_AHEAD` (409): an entry for a round still ahead of today
  means the chore is already running early, and it lifts as soon as that round has itself passed.
- **The cap is also what closes the double tap.** That used to be the not-due refusal - the first
  request rolled the anchor into the future and the second found nothing due - so removing it
  without putting the cap in its place would have let two taps book two rounds, since behind the
  lock both requests are legal. A **skip** keeps the old guard (`TASK_ROUND_NOT_DUE`): it asserts a
  round went by and nobody did it, which cannot be true of one still ahead, so "skip next week, I'm
  away" still needs an endpoint that says so.
- **Compared by date, not instant** - a due date carries the time of day the chore happened to be
  created at, so comparing instants would leave a chore due Saturday unrecordable until Saturday
  evening.
- **A due date cannot be set in the past** (`DueDateRule`, `TASK_DUE_DATE_PAST`, a 400), but on an
  edit only as it **moves** there. A PUT carries the whole task, so refusing every past date would
  leave an overdue chore unable to be renamed or reassigned without rescheduling it first - and a
  round written off as missed keeps its anchor parked in the past by design. Unchanged is judged by
  **date on the group's calendar**, both sides read through it: a stored UTC date against a local one
  disagrees across midnight, so a chore due at a late local time - stored on the next UTC day - would
  have read as a move and been refused outright, which is the whole failure this looser rule exists
  to avoid. Reading both sides the same way is what makes that class of bug structurally impossible
  rather than merely handled.
- **`GroupClock` is the only thing that reads a group's zone**, and every rule about which *day*
  something falls on goes through it: what day it is there (`today`), what time it is there (`nowAt`),
  which of its days a stored moment belongs to (`dayOf`), and when one of its days begins
  (`startOfDay`). It **throws rather
  than defaulting to UTC** for a group without a zone - a default there is precisely the
  one-calendar-for-everybody behaviour the column was added to replace. `startOfDay` goes through
  `atStartOfDay(zone)`, so a day whose midnight the clocks skip gets its first real instant instead
  of one that never happened, which is what makes a boundary built from it exact every day of the
  year. Its own component for the same reason `RecurrenceSchedule` and `TaskDue` are: work with a
  different shape from the service around it, shared by several rules, provable without a mock.
- **What a day-long due date means is stated once** (`TaskDue`). A null `due_time` is "sometime
  that day", so the deadline is the end of the day rather than any moment within it - and that one
  rule decides both whether a task reads as overdue and whether the sweep writes its round off.
  `isPast` is static and pure, so `TaskResponse.from` can share it; `deadlineOf` needs the group's
  zone and goes through `GroupClock.startOfDay`, so the end of a day whose midnight the clocks
  skip is that day's first real instant rather than one that never happened.
- **A corrected zone may take the tasks with it** (`keepTaskTimes`). Since V47 what is stored is
  the day and time somebody typed, so changing the zone alone leaves every task reading exactly as
  it did and simply meaning a different moment. That is right for a zone recorded wrong in the first
  place and wrong for a household that has actually moved, and only the admin knows which - hence a
  flag on the request rather than a rule. **Keeping the times of day is now the free answer**, so it
  is keeping the moments that costs a rewrite, which is what an absent flag asks for.
  `TaskTimeZoneShift.keepMoments` reads each outstanding day and time on the old clock and writes
  the same instant back on the new one, which is why `updateGroup` captures the previous zone **before** the
  tracked sets apply the new one: taken afterwards there is nothing left to convert from. It locks
  the group, two admins correcting at once each shifting by their own delta being unrecoverable
  afterwards. Only the round a task is **parked** on moves with it - without that the sweep would
  write the same round off twice and a late completion would duplicate it - while every earlier
  round is history and is neither read nor moved. A destination already holding an active round is
  skipped and logged, `uq_tc_task_due` ruling the move out and a forced one parking the anchor on a
  round nothing can resolve. A task with no time of day is left alone: "sometime Tuesday" names no
  moment to keep. The trail keeps the **instruction**, not a count: a request field and a flag,
  where a count would read as a property the group does not have.
- **The due-date rule is judged on the group's own clock**, not the caller's. The offset on the field
  still says which *moment* the caller meant; the group's zone says which of its days that moment
  falls on. Judged on the caller's offset instead, somebody west of the group could store a time the
  group's calendar had already gone past. Its own component for the same reason as
  `RecurrenceSchedule` - arithmetic over a date and the clock, so both write paths share one rule and
  it is provable without a mock.
- **The row is locked before anything is read off it** (`TaskRepository.findForUpdateByUid`, which is
  graph-free because `FOR UPDATE` cannot be applied to the nullable side of an outer join). The
  `exists` check on `(task_id, due_date)` is **not** the double-tap guard - behind the lock a second
  caller always reads an anchor the first already moved. It catches an anchor moved *back* onto a
  recorded round, which an admin editing `dueDate` is the way to do, and turns the unique index's
  500 into a 409.
- **`minutes` is a snapshot, and a skipped round gets none of it.** Reported minutes win, the task's
  estimate fills in otherwise, so a later edit to the estimate cannot rewrite what last month's share
  said. `SKIPPED` stores null: nobody spent that time, and a share must not read as though they had.
- **Only the newest entry may be undone** (`TASK_COMPLETION_NOT_LATEST`), and the undo is exact rather
  than a guess, because the entry stores the `due_date` it was recorded for. Taking back an earlier one
  would put the anchor behind rounds that already happened. Whoever the entry is attributed to may undo
  it, or the household's admin - somebody has to be able to correct a record for a member who has gone.
  The row goes `is_active = false` and is then a 404 by id, and V32's unique index being **partial on
  `is_active`** is what frees that round to be recorded again. An undo that moves the chore back to its
  owner files the same `TASK_ASSIGNED` entry a round ending does: both paths that change hands are
  audited, or one act reads as two different things depending on which way it happened.
- **An archived chore's history cannot be undone** (`TASK_ARCHIVED`, 409), the same code the recording
  path refuses on. Not because a retired chore is read-only, but because an undo sets the status back
  to `TODO`: allowed, it would return the chore to every board as a side effect of correcting its
  history. Checked on the locked row, so an archive landing mid-undo cannot slip past it, and before
  the newest-entry test, so a refusal writes nothing. There is **no un-archive endpoint**, so this
  makes a round recorded in error on a chore that was then retired permanent - and it still counts
  toward that household's share.
- **The history pages on `(date_completed, uid)`, not on the due date.** A keyset has to
  order by a column that **cannot be null**: comparing a null due date yields unknown, so every
  instance of an undated one-off was unreachable by any cursor - silently, with the page before it
  reporting no next page at all. The same three-valued-logic trap as `overdue` under *Reading the
  board*, and worth treating as a pattern rather than two bugs. V34 carried the composite, V42
  rebuilt it on the uid.
- **The resumed page compares the pair as a tuple**, `(dateCompleted, uid) < (:completedAt, :uid)`.
  Hibernate emits a row constructor verbatim and Postgres pushes it into the **index condition**,
  where the equivalent "older, or the same instant and a smaller uid" can only be a filter above
  it - so that form re-walks every row between the start of the task's history and the cursor.
  Measured at 200k rows: 18 buffers against 2579. Legal only because both columns are `NOT NULL`,
  a tuple comparison against a null yielding unknown; and only available here because the finder is
  HQL - the audit feed composes `Specification`s and the criteria API has no row constructor.
- **Two finders, not one with a null guard.** An absent cursor must contribute no predicate, and
  Postgres refuses a bare `:param is null` outright (`could not determine data type of parameter $2`).
  The audit feed casts; here two typed queries are plainer than a cast.
- **The authorization resolver fetches the task** (`findWithTaskByUid`). A resolver runs
  with no session open, and an entry's `task` is a lazy proxy, so `getTask().getGroup()` is a second hop
  that has to load the row. `TaskSecurity` gets away with the same line because its root is a loaded
  `Task`; a join row sits one level further out from the household.

### The notification record

A notification is **what happened, to whom, as it read at the time** - not a sentence and not a set of pointers. Since V43 the row is `event` plus a `context` jsonb, and nothing else about the occurrence.

**`event` is a free-form VARCHAR with no CHECK, deliberately.** It is read through `NotificationEvent.find`, which ignores a name the catalog no longer carries. An `@Enumerated` column would make a retired event throw on *every* list the holder reads; a CHECK would make adding an event a schema change. The catalog is meant to grow and shrink, so the column has to tolerate a name that outlived it.

**The context is a snapshot, not an association.** Three reasons that are one reason - the record has to outlive what it describes:

- Prose is not stored, because the client renders the sentence. That is what makes it translatable, and recovering who did what to which task out of a finished sentence means re-parsing the structure rendering threw away. The server renders only email, which needs long-form anyway.
- The targets went the way an upload's did (V35): a renamed or deleted task must not retroactively rewrite a notification somebody already received. `created_by` was at the wrong granularity besides - it named an account, while the context names a membership.
- A snapshot needs no database to read, so a channel consumer can live outside this process. That is what keeps the deployment question open rather than decided by the schema.

Because nothing is read off an association, the finders carry **no `@EntityGraph`** - the opposite of V41, where publishing uids instead of ids forced three of them.

**Recipients are accounts, not memberships.** `user_id` and nothing else: some events reach somebody who has no membership in the group concerned, and the API is self-scoped anyway, so a notification is only ever listed for the person it belongs to.

**Retention is a hard delete** - 30 days flat, read or unread (`NotificationPurger`). The second exception to the soft-delete rule after `task_tag`, and for the same kind of reason: hiding a row reclaims nothing, and this table must have an upper size that does not depend on how heavily anybody uses the app. Unread is included on purpose - a notification nobody opened in a month is not news.

**Reading** - `GET /api/notifications` is cursor-paged on `(date_created, uid)`; `GET /summary` reads an unread count and the newest moment and no rows at all, because it is the call a client polls. The poll also stamps `last_used`, through `DeviceService.recordActivity` - still the single writer - but only when it is older than `devices.presence-window`. Unthrottled, the badge would be the busiest write in the application. **That stamp is for the devices screen alone.** It was meant to gate push as well, and the throttle is what made it unfit: a device that polled ten seconds ago can carry a stamp 110 seconds old. Whether a push is *displayed* is now the receiving device's decision, taken in its service worker, so the server holds no presence at all - see **Who decides a push is worth showing**.

### How a notification gets raised

A producer says what happened and nothing more: `NotificationHandoff.raiseGroupNotification(event, context)` for a group event, `raiseAccountNotification(event, userUid, context, secret)` for an account notice. Everything downstream is derived from the catalog.

**A producer says it in one line, through its aggregate's own component.** `TaskNotifications` and `GroupNotifications` sit between the eight producers and that door: each builds the context its events declare and raises, so `TaskService` writes `taskNotifications.archived(task, caller)` rather than assembling a snapshot by hand. Five producers raise task events and three raise group and membership ones, which is what made the prelude worth owning once - and more than the prelude, the **stake set**, which is one rule (`assigned_to`, `default_assignee`, `created_by`, plus whoever a round was attributed to) that seven events share and no producer should be free to compute its own way. It also moves the testing: context is proved once per event in `TaskNotificationsTest` and `GroupNotificationsTest`, and a producer's own test asserts only that it called the right method, instead of fifteen scattered assertions on a snapshot's shape.

**A field the catalog declares is mandatory, and the penalty is silence.** `NotificationDispatcher` drops an occurrence that left one out - an ERROR line and nothing else, no 500 and nothing failing at compile time - so a field that *some* occurrences cannot supply must not be declared however often it happens to be there. Three of them were: `RECURRENCE` on two task events and `DUE_DATE` on three recorded-round events, each absent on a one-off task by design (`recurrence_type` is nullable with no `NONE`; a one-off round has no due date), and `ACTOR` on eight group and membership events, absent whenever a platform admin acts from **outside** the household - which for `addMember` is the only caller there is, `hasRole('SUPER_ADMIN')` with no group clause. Wired as declared, those twelve events would have gone silent for exactly the cases they most need to cover. A producer may still fill an undeclared field, and does. The guard is in `TaskNotificationsTest` and `GroupNotificationsTest`, each asserting the raised context against `event.getContext()` rather than a literal, with a one-off task and an actorless caller as their own cases - verified by re-introducing the defect and watching the right test name fail.

**Two allow-lists, because an update event is the noisiest thing in the catalog.** `TASK_UPDATED` reaches everybody with a stake on any edit, and a PUT carries the whole task, so the list is what the field has to be for the edit to be news: name, due date, recurrence, photo-proof, and a reopen. Description, priority and time estimate stay quiet, and category, tags and the photo were never in it. The assignment fields are deliberately out: they have their own events, and left in, one edit that moved the holder would tell them twice - once as assigned, once as updated. `GROUP_UPDATED` does the same with name and photo, the invite code being `INVITE_CODE_ROTATED`'s business. An empty filtered list raises nothing at all, which is the same discipline `AuditChanges` already keeps.

**Where a holder changes, two things are news to two people.** `TASK_UNASSIGNED` goes to whoever had the task - never the round ending, which is `TASK_HANDED_BACK`, and never a membership ending, which is `TASK_RELEASED` to the admins. It names the previous holder and not the new one, a notification carrying one person and that person being the one it left. Four paths move a holder and only `assignTask` ever said anything: creating a task already assigned to somebody told them nothing, and editing one to hand it over told them nothing either, which is the way most people actually do it. The edit's condition is **that the holder moved**, compared by id, not that a holder is present - a PUT sends the same holder back on every unrelated edit, so the looser test would have announced an assignment each time a description was fixed.

**The one event that reaches somebody who has left.** Every recipient rule narrows the group's active memberships, which is right for all but one case: the person being removed is on the roster at the moment it happens and off it by the time the dispatch runs, so `MEMBER_REMOVED` reached everybody except its own subject - the one piece of group news they cannot learn any other way, their task list simply stopping. The exception is declared on the **event** (`reachesDepartedSubject`, true for that one alone) rather than written into the resolver or into `SELF`, for the same reason `failsRequest` and `includeActor` are: widening the rule would let every event carrying it reach somebody who has left, which is exactly the behaviour the active filter exists to prevent. The dispatcher adds the missing membership to the roster before resolving - unfiltered, with the user fetched, since the name and the address are read off it - and **checks its group**, or a uid belonging to another group would be notified about this one. Nothing is raised earlier to avoid this: the fan-out happens after the commit either way, so the membership is inactive by then however early the hand-off was made.

**A notification says whether it is about the person reading it.** A client rendering "Alice removed Charlie" has no way to know it is talking to Charlie: the bell shows every group at once, and a membership uid is per group. So the row keeps `about_recipient` (V45), published as `aboutMe`, and the comparison - `recipient.memberUid == context.targetMemberUid` - is made where both halves are to hand, which is the only moment they ever are. That is why `NotificationRecorder` now takes memberships on the group path and a bare `User` on the account one: an account notice has no group, so nothing could name a membership to compare against, and the two paths having separate methods is what makes that provable rather than conventional. Stored rather than resolved on read for the same reason the context is a snapshot - it has to outlive the membership - and because a per-read lookup would undo V43's whole point, a notification needing no database but its own row. It would also have to reach past the soft-delete filter, `MEMBER_REMOVED` being delivered to somebody the roster no longer holds. Most events answer themselves: `SELF` resolves to the target, so a `SELF`-only event is always about its recipient, and `TASK_RELEASED`, `MEMBER_JOINED` and `MEMBER_LEFT` never are. The three that genuinely need the field are `MEMBER_ADDED`, `MEMBER_REMOVED` and `MEMBER_READMITTED`, which go to the subject and the group at once - and they are the three a wrong sentence reads worst on. The alternative was publishing the caller's own membership uid, which would have cost the response its property of naming nobody.

**An event about several things at once is raised once.** Removing a member holding twelve tasks sent the admins twelve notifications, one per task, because the raise sat inside the loop that released them. `TASK_RELEASED` now names the member and how many (`TARGET` and `TASK_COUNT`) instead of naming a task, and `TaskAssignmentRelease` raises once after its loop. The cost is honest: the notification can no longer link to a particular task, so an admin opens the board - which they were going to do anyway, having several to reassign. The alternative scaled the wrong way, somebody holding twenty burying every other notification the admins had on their way out.

**The way out points somewhere the recipient can open.** Every notification carries a `settingsUrl`, which is what makes push-on-by-default defensible - the alternative being a screen somebody has to go looking for. `NotificationSettingsLink` builds that group's own screen, `/app/groups/{uid}/settings/notifications`, except for `GROUP_DELETED` and `MEMBER_REMOVED`, where it falls back to the account screen: the group is gone, or no longer theirs, so its settings page is as unreachable as the group. The exception reads off the catalog (`leavesGroupUnreachable`) rather than a seventh positional flag, and the notification service makes the same call for its email footer, so the two repositories have to agree. It takes the event **by name**, a stored notification outliving the catalog; an unknown name links to the group, right for all but those two. **The in-app row and the push both carry this one value** - the sender substitutes nothing there, dropping only the *open* button - so a wrong route is wrong on two channels at once, which is how `?group=` survived unnoticed until the frontend's real routes were read.

**Two message shapes, sealed, and the split is by what may be kept.** `RaisedNotification` permits exactly two: `NotificationMessage` for a group event, `AccountNotificationMessage` for an account notice, which adds the subject's uid and the credential three of the templates interpolate. A type of its own rather than two more fields on the first, because the context is the half that gets **stored** as the in-app record - so a group notification has no field for a credential at all, and a reset token cannot reach a stored row by mistake rather than by somebody remembering not to put it there. Sealed, so the dispatcher's two paths are exhaustive at compile time and a third shape cannot be added without every reader being made to say what it does with it. The two are **not interchangeable**, and each path says so: an account notice raised as a group event would look for a group it never has, and a group event raised as an account notice would reach one person instead of everybody with a stake.

**Everything on a queue is sealed, under its own key.** `NotificationWire` turns any message into three fields - `id`, `event`, and the whole rest serialised and encrypted - AES-256-GCM through a second `SecretCipher` keyed by `NOTIFICATION_ENC_KEY`. Its own key and not the two-factor one on purpose: the sender has to read a reset token, and handing it the key to every stored 2FA secret to do that is a far larger blast radius than the job needs. `EncryptionConfig` declares the two, `@Qualifier` picks between them, and `lombok.config` copies that annotation onto the generated constructor - without that line the injection is ambiguous at startup rather than at compile time.

**The driver is retention, not the happy path.** A message lives in its queue for about forty milliseconds. A dead-letter queue has no consumer, so a message that parks lives there until somebody comes for it - and what a hop-2 message holds is an email address and the credential meant for it, side by side, while even hop 1 holds a device name, the address it signed in from, and every group, task and member name. That pairing, kept indefinitely and readable to anyone with the management password or a copy of the broker's disk, is the exposure worth closing; the forty milliseconds never were.

**So the credential is plaintext inside the envelope.** One lock per hop and never a lock inside a lock. Asked for the other way round - hop 2 sealed, hop 1 left alone, which is what the notification service originally proposed - the dispatcher would have had to *decrypt* the hop-1 credential and reseal it inside the hop-2 envelope, a decrypt this API does not otherwise do. Sealing both hops removes that entirely: the credential simply rides in the clear inside each envelope, and a sender stops needing to know which events carry one. **`NotificationHandoff` holds no cipher at all.** Sealing sits *below* the publisher port, in the AMQP adapters, so nothing above the port knows the wire is encrypted - and `notifications.transport=inprocess`, which serialises nothing, therefore encrypts nothing.

**`id` and `event` stay outside it.** The id because every log line on both sides carries it and the sender's replay tool selects on it while holding no key. The event for a stronger reason: **a message whose payload will not decrypt must still be nameable**, or a wrong key leaves a dead-letter queue full of messages nobody can categorise. That is also why `NotificationWire.open` names the id and the event when it fails, and nothing of the payload - the cause can carry a fragment of what is being protected. No AAD, deliberately: binding the envelope to those two would stop a blob being moved between messages, but the recipient travels *inside* the envelope so a moved blob cannot be redirected at anybody, and the gain does not pay for changing a cipher both sides already share.

**What that costs.** A wrong `NOTIFICATION_ENC_KEY` used to park three of sixteen account events; now it parks every message on every queue and stops the dispatcher too. Nothing in either codebase can check that the two sides' keys match - only a real message proves it - so the mitigation is one value in one shared environment group, never copied by hand. Rotation becomes a two-service operation and needs both sides accepting two keys during the overlap, which is worth designing before it is needed rather than during an incident. And a human can no longer read a message off the management UI, which is a real debuggability cost and exactly why `id` and `event` are kept out of the envelope.

**The hand-off carries a resolved recipient, never an entity.** `ChannelHandoff` takes a `ChannelMessage` or an `AccountEmailMessage` - the event, the context and a `NotificationRecipient` of uid, membership uid, email address and `AppLocale`. An entity cannot cross a queue, and a sender that had to look an address or a language up could not live outside this process, which is the whole point of the context being a snapshot. The dispatcher resolves both from the `user_settings` row it already reads for the notification choices, falling back to `DEFAULT_LOCALE` where there is no row - so the language costs no extra query.

**The wire format is a committed schema, and the records are held to it.** `docs/notification-messages.schema.json` (JSON Schema 2020-12) describes one `sealedEnvelope`, shared by all four queues, and a payload definition per shape across both hops - a producer's raised event, and one resolved notification per channel queue. It is the one truth the notification service generates its types from. The envelope is deliberately **one** definition and not one per queue: the shape is identical and the queue is what distinguishes them, exactly as the queue already distinguishes the channel. `NotificationMessageContractTest` serialises a fully populated instance of each sealed record with the converter's own mapper and validates it, so drift fails the build rather than a consumer at three in the morning. A **payload is validated before it is encrypted, with no key involved**, which is what lets the sender run the same assertion from its own side. The `message/` records the dispatcher passes around are not in that test: they never touch JSON, so holding them to a schema would assert something that cannot happen. Three of them are the deliberate exception - `NotificationRecipient`, `PushRecipient` and `WebPushSubscription` live there because the in-process messages carry them, but the payloads embed them as well, so they are `$defs` on the schema and they do carry Jackson annotations. They sit on the `message/` side because that is the direction the dependency already runs: a payload may know a value object, not the reverse. Two assertions, because one is not enough: `additionalProperties: false` catches a field added to a record, and comparing the key sets catches one removed, an absent optional field being legal. Two deliberate asymmetries in the schema - `event` is a plain string, never an enum, because adding or retiring one must touch no schema (`locale` *is* enumerated: that set is closed and a sender needs a template per value); and `dueDate` carries no offset, being naive UTC like every timestamp this API publishes, so it does **not** satisfy `format: date-time` and a consumer whose date type demands RFC 3339 needs its own type for that field.

**The package is three packages**, because it holds three things that change for different reasons. The **record** at the top level is what a user reads: entity, controller, service, repository, the purge, `dto/`. The **catalog** (`catalog/`) is the vocabulary - which events exist, what each is about, who hears it, which channels carry it, what context it travels with. **Sending** (`dispatch/`) is the pipeline. Adding an event touches only the catalog; putting a broker in the middle touches only `dispatch`; the read side touches neither.

**And `dispatch/` is four packages, cut the same way.** Its top level is what notifications *do*, and reads as a table of contents: the one door the rest of the app knows (`NotificationHandoff`, 18 call sites across `auth/` and `task/`), the brains (`NotificationDispatcher`, `RecipientResolver`, `NotificationRecorder`), the two ports (`NotificationPublisher`, `ChannelHandoff`) and the two names the broker needs (`SealedMessage`, `NotificationQueues`). Below it, `transport/` is how a notification travels, `wire/` is what goes on a queue, `message/` the shapes passed around in here. The cut is not cosmetic: **`transport/` turns out to be exactly the six beans carrying `@ConditionalOnProperty(notifications.transport)`** - both publishers, both channel hand-offs, the listener and the parked-message logger - so swapping the broker, or dropping it for `inprocess`, is a one-folder change, with the ports sitting above it as the visible seam. Dependencies run one way only, `transport` -> `wire` -> `message`; `message/` imports nothing from its siblings, and the javadoc cross-references from a message to its payload are **fully qualified rather than imported** precisely so that stays true - they are the only arrows that ever pointed back, and they were never code.

**`SealedMessage` is pinned to the top level.** `NotificationTopologyConfig` trusts one package for deserialisation and the check is `packageName.equals(trustedPackage)` - `DefaultJacksonJavaTypeMapper` compares, it does not prefix-match - so a subpackage would refuse every consumed message at runtime with nothing failing at compile time. Its fully qualified name is also the `__TypeId__` header the notification service reads, so moving it would change the wire format across two repositories and strand anything published before the deploy and consumed after it. The round-trip in `NotificationTopologyConfigTest` catches the first of those three; nothing catches the other two.

**Two hand-off paths, and the difference is who is waiting.** An event whose `failsRequest` is true - a verification code, a resend - is published **inline**, inside the caller's transaction, so a failed hand-off rolls the request back and the caller is told. Everything else is published **after the commit**: announcing a change that can still roll back is worse than losing one notification, and a failure there is logged because there is nothing left to undo.

That is a policy about **what a failure costs**, and with the broker in it is also the difference in what the caller waits for. An essential event waits for a **publisher confirm** - a 503 `NOTIFICATION_HANDOFF_FAILED` if the broker does not answer within `notifications.confirm-timeout` - because reporting success for a verification code the broker never took leaves somebody waiting for an email that will not come. An advisory one waits for the socket write and nothing more. The **fan-out runs on a listener thread** either way, so no request waits for a roster read, a settings read and N inserts.

A confirm is not a delivery guarantee and not a routing one. The broker acks an unroutable message **after** returning it, so an ack alone reads as success for something no queue ever received - hence `publisher-returns` with `template.mandatory`, and the essential path checking the return as well as the ack. What a confirm does buy is ownership: past it, the message survives a broker restart and redelivery is the broker's problem rather than the request's.

`notifications.transport=inprocess` binds the port back to the in-process adapter, which is what keeps the application startable with no broker at all - and the reason S3 could be built without touching a single domain class.

**The topology is code** (`NotificationTopologyConfig`), so a fresh broker in any environment ends up identical and nobody has to click through a management UI. One topic exchange, four durable queues - the dispatcher's input plus transactional email, account email and push - and **a dead-letter queue per queue** rather than one shared bucket, because a parked message has to say which queue gave up on it and a failed push mixed in with failed email tells you nothing. One dead-letter exchange serves all of them, the routing key being the parked queue's own name. **All four queues are read now, and the hand-off is three symmetric overloads with no gate in front of them.** It held one for as long as push was on by default for all twenty-four group events with nothing consuming the queue - publishing then would have put an undeliverable message on it for every notification the application raises and, with a channel TTL, parked each one in the dead-letter queue that is supposed to mean something genuinely failed. `NotificationChannel` has two values and both now have a sender, so keeping the gate would have meant a set holding every value of the enum and a predicate that could only ever return false: a rule in appearance and dead code in fact, which reads as though some channel somewhere is still being held back. It was removed rather than extended. Nothing replaced it, deliberately - whether a channel reaches somebody is what the settings document decides, per person and per event, and the one blunt instrument that remains is `notifications.transport=inprocess`, which takes the broker out entirely rather than silencing one queue.

**A channel queue expires its news; the dispatcher's input deliberately does not.** Twelve hours on the three channel queues. A sender that has been down since yesterday should not then deliver yesterday's news, and the in-app record was written before any channel was consulted, so letting the message go loses nothing anybody can see. `notification.events` carries no expiry: that queue is work to do rather than news to deliver, and expiring one of its messages would throw a notification away before anything had so much as decided who it was for. An expiry dead-letters like any other failure, so a channel's dead-letter queue holds stale news beside genuine failures - which is the second reason it drops its oldest first.

**A dead-letter queue is bounded, and never dead-letters itself.** Seven days and a message cap, oldest dropped first: nothing consumes one, so unbounded it keeps a parked message for ever, and a parked message is the one most likely to be carrying a credential. A week is long enough that a weekend does not lose one, and not longer than that for the same reason it is bounded at all. The dispatcher's own gets **20000 against a channel's 5000** - everything passes through `notification.events` first, so a failure there parks every notification in the system while a channel failure parks only that channel's share; it is also the likelier failure, the dispatcher doing the reads, the resolution and the inserts where a sender only sends, and its messages are the smaller of the two, carrying no recipient. Oldest-dropped rather than publish-refused, so a flood of stale failures cannot stop a fresh one from parking - which is the one anybody is going to look at. And **no `x-dead-letter-exchange` on a dead-letter queue**: with a TTL, one would park its own expiries back into itself, for ever. An expired message is simply gone, which is the point.

**Changing a queue's arguments is a migration, and a quiet one.** Rabbit answers a redeclaration whose arguments differ with `PRECONDITION_FAILED`, and - verified against a real broker rather than assumed - the application *still starts*, the listener *still attaches* and notifications *still flow*. Only the bound is missing, logged six times at ERROR and otherwise invisible. So changing one means deleting that queue first on every broker that already holds it, and the thing to check afterwards is the startup log, never whether the app came up.

**A message names the class it should become, which is a deserialization surface.** Spring AMQP defaults to trusting `java.lang` and `java.util` alone - so it refuses `NotificationMessage`, and the usual answer to that is to trust `*`, which turns a message into a request to construct any class on the classpath. One package is trusted and nothing else - and now only because `SealedMessage` is in it: with one envelope on every queue that is the only class a header ever names, and a payload is read into a type this code chose rather than one the message asked for. That is also why the hop-1 listener cannot pick a handler by type any more: one `@RabbitListener`, and the payload shape comes from the event's class. The converter is **pinned to Jackson 3** for the same reason `hibernate.type.json_format_mapper` is: a context carries a `LocalDateTime`, `jackson-datatype-jsr310` is not on the classpath, and the deprecated Jackson 2 converter writes such a message and then fails to read it back - a failure that would surface only once a message was already on a queue. `NotificationTopologyConfigTest` round-trips a dated context *through the envelope*, holding both halves at once - the converter carrying a `SealedMessage` under a one-package trust list, and the wire's own mapper carrying a date with no modules registered. Verified by pointing it at the Jackson 2 converter and watching it fail.

**The listener's size is stated, not inherited.** Two consumers scaling to four, prefetch 10 against a container default of 250. The ceiling is not the broker: one dispatch is several queries and up to a roster's worth of inserts in its own transaction, drawn from the same connection pool - Hikari's default ten - that every HTTP request uses, so a generous consumer count would starve the requests rather than speed the queue up. A short queue absorbs a burst instead; a large prefetch is work already taken off the queue and lost on a restart, and buys nothing with few consumers.

**A parked message says so, at ERROR** (`ParkedNotificationLogger`). Nothing else watches those queues - health exposes no details and no metrics are scraped - so without it a notification that failed for good is lost in silence. It replaces the container's default recoverer and still rejects the message afterwards, so the message is genuinely parked and can be inspected or replayed rather than consumed away by the thing reporting it. Queue, message id, type and cause only: never the body, which carries names and, on the account queue, a credential. Deliberately **not** a health indicator - one stuck message would mark the whole application unhealthy, which some hosts answer with a restart loop.

**Retries are bounded and then the message parks.** The first delivery plus two redeliveries - `max-retries` counts retries, not attempts, and Boot 4 both renamed it and changed what it counts, so the old `max-attempts` binds to nothing and is silently ignored - `default-requeue-rejected=false`, and the message goes to its dead-letter queue rather than round the loop for ever. A conversion failure - an event name the catalog no longer has, say - is not retryable and still spends those attempts before parking, which briefly holds up the one consumer. Accepted: it needs a deploy skew or broker credentials to happen, and parking is the right outcome.

**The dispatch runs in its own transaction** (`PROPAGATION_REQUIRES_NEW`), and this is not a detail. The common path runs in an `afterCommit` hook, where the producer's transaction is committed but still bound to the thread. A joined transaction there can never commit again, so every write is discarded **in silence** - `saveAll` succeeds, the log line prints the count, and no row appears. No mocked test catches it.

**Fan-out is the dispatcher's, not the producer's.** It reads the catalog, resolves the recipients (`RecipientResolver`), writes the in-app record, then asks `NotificationSettingsResolver` per recipient and channel. Two settings queries for the whole fan-out whatever its size, as `UploadVisibility` does. The record is written **before any channel is consulted** - in-app is not a channel, so a notification is never lost, only quiet.

An **account notice takes the short path**: no group, no roster, no settings - the recipient is the subject by definition and N20 makes the notice unconfigurable - so it is the user lookup, the in-app record, and one hand-off to the account-email queue. **A subject that lookup cannot find is retried, not dropped**: an essential notice is published from *inside* the producer's transaction, so the dispatch can read before that commit has landed. Acking there lost a verification code in silence while the request still answered 200, so it throws instead - a retry two seconds later finds the row, and a subject that genuinely is not there parks where somebody can see it.

The group lookup is **unfiltered**, because an event about a group being deleted is raised against a group on its way out and still has to reach the people who were in it. So is the user lookup behind an account notice, and for the same kind of reason: "your account was deactivated" is a notice about the row no longer being active. A message missing a field its event declares is **dropped with an ERROR** rather than half-delivered: it would reach nobody, or the wrong people, with nothing to show it had happened.

### Who decides a push is worth showing

**The receiving device, not the server.** Every live subscription is published to. When the push
arrives, that device's service worker asks `clients.matchAll` whether it has a focused, visible
client of its own: if it has, it shows no OS notification and messages that client instead; if it
has not, it shows one. The server holds no presence of any kind and takes no part in the decision.

A server-side registry was planned and deleted unbuilt - an in-memory note of which devices had
polled recently, read by the push fan-out to skip them. Three things decided against it.

- **It was approximate at the one moment precision mattered.** It could only answer "polled within
  roughly 45 seconds", which is wrong in both directions: a tab closed ten seconds after a poll
  still read present, so that notification deliberately never buzzed, and a sleeping laptop with
  the tab open read present too. `visibilityState` is the truth when the push lands.
- **It was wrong after every restart.** Held in memory, a deploy marked every device absent and
  buzzed everybody once; across two instances it was wrong by default.
- **It had to be per device**, because a laptop with a tab open must not silence the phone in
  somebody's pocket - which is why the gate had to live in the per-device fan-out rather than the
  dispatcher. A device deciding for itself gets that from the shape of the thing.

**The worker must fail open, and this is the load-bearing rule.** It shows the notification unless
it has *positively* confirmed a focused, visible client. The two failure directions are not
symmetric: a redundant buzz is an annoyance, while a swallowed one is a notification the user never
learns existed - and because the server cannot distinguish a shown notification from a swallowed
one, nothing here can detect it. That is also what keeps the design inside the platform's rules: a
push that displays nothing spends a per-origin silent-push allowance, and exhausting it makes the
browser substitute its own "this site has been updated in the background". Chromium exempts a
visible client explicitly; other engines are unverified, and under fail-open the allowance is never
spent at all.

**What it costs.** A push is sent to a foreground device knowing it may display nothing - roughly
one redundant send per notification while somebody is actually in the app, and none when they are
not. It is bounded by the number of devices in the foreground, one or occasionally two, never the
device count, and such a send only ever reaches a device already awake and in use; the payload is
encrypted to the subscription's own keys, so travelling further than it is used exposes nothing new.
An always-on device - a kitchen tablet left showing the board - is the one case where the redundancy
is permanent rather than occasional, and it is still one request per notification.

### Which devices a push is sent to

**Every signed-in device of the recipient, and no others.** The dispatcher resolves the recipient's
settings as it does for email, then fans the notification out **once per subscription** rather than
once per person - a laptop and a phone are two sends, and the two differ in nothing but the address.

Three facts have to agree before a device is sent to, and each is a different thing:

- **The person wants push for this event**, which is the settings document - the same resolution
  email goes through, so a silence narrows both.
- **The device is still theirs**, which is `device.is_active`. Removing a device must stop it being
  reachable, not merely stop it being listed.
- **The device is still signed in**, which is a **live refresh token** - and this is the one that is
  easy to get wrong, because nothing writes it down. Logging out revokes tokens and touches neither
  the device row nor its subscription; eight code paths revoke them; and a token can simply reach
  its fourteen days with no code running at all. A mirrored flag would be wrong after any of those,
  so `findDeliverableForUsers` asks the question in SQL instead: an active device whose user is in
  the roster, with a refresh token that is unrevoked and unexpired.

That query also answers the roster **once**, not once per recipient, like the two settings reads it
sits beside - the dispatch runs on a listener thread sharing a ten-connection pool with every
request, so a query per person is the shape that starves the application rather than the queue.

**A send is named apart from the notification it came from.** One occurrence becomes several
messages, so the AMQP `message_id` is `<notificationId>:<subscriptionUid>` - the notification id
alone would make every log line and every replay selection ambiguous across a person's devices. The
notification id stays the prefix, so a replay tool can still select on the occurrence.

**Turning push off is a delete.** The subscription row's existence *is* the setting, which is why
there is no flag beside it to fall out of step with what the browser actually holds.

### A dead address, and why nobody reports one

A browser can revoke an address on its own - site data cleared, an idle registration pruned. The
push service then answers `410 Gone`, and only the sender ever sees that, while only this API can
delete the row. An internal endpoint for the sender to report it was built, verified and then
**removed**, because pressure-testing it showed the thing it was preventing was already prevented.

**The session gate bounds it.** A dead address is only ever *sent* to while its device still holds a
live refresh token. Such a device is in use, so the app re-subscribes on its next open and the `PUT`
**replaces the row** - unique per device, so there is nothing to reconcile. If the user never
returns, the refresh token expires within fourteen days and the gate closes the address out. Either
way the pointless sends stop without anybody being told anything.

**So what was left was garbage, not a fault**: a row nothing would ever reclaim.
`PushSubscriptionSweeper` drops addresses whose device has had no session for thirty days, on
`NotificationPurger`'s shape - batched, a transaction each, daily. Both halves of its predicate earn
their place: the token test alone would drop the address of somebody who signed out yesterday, and
the date test alone one on a device in daily use whose address simply has not changed.

**What this buys is the sender's independence.** It holds no knowledge of this API whatsoever - no
base URL, no route, no shared secret - and has exactly one integration, the broker it already
speaks. The HTTP call would have added a second, of the kind that fails when we redeploy.

**Two rules move to the sender and the client instead**, and both are requirements rather than
suggestions. The sender treats `410` and `404` as **permanent**: ack and drop, never retry. Letting
one park would be bounded by the dead-letter queue's seven-day TTL, but drop-head at 5000 means
routine 410s would *evict a genuine failure* before anybody saw it - the cost is the queue's
meaning, not its size. And the client **re-subscribes on startup**, checking
`pushManager.getSubscription()` and `PUT`ting when it is absent or changed; without that, somebody
who clears site data silently stops receiving push for good.

If push volume ever makes the redundant sends worth counting, the answer is a **feedback queue**,
not an HTTP call: the sender already holds the connection, the credentials and the cipher key, so a
message travelling API-ward costs it nothing new.

**What it buys back.** The messaged client refreshes the badge and the list at once rather than
waiting up to a poll interval, which is most of what dropping the WebSocket cost: no socket, no
handshake auth through the BFF, no ticket mechanism. Suppression reads as instant rather than merely
quiet.

### AuditLog design

Polymorphic via `entity_type` (VARCHAR) + `entity_id` (BIGINT) - string discrimination, not JPA `@Inheritance`. Scoped to a group and optionally to a group member.

**Writing**

- `AuditLogService.recordEvent(entityType, entityId, action, message, group)` is the single write path. It runs in the **caller's transaction**, so an entry is persisted only if the operation commits, and resolves actor and IP from the request context through `AuditContext`.
- Actions are the `AuditAction` enum, types the `AuditEntityType` constants (both uppercase). A `null` group is allowed, for auth/account events.
- Both write paths stamp a `uid` (V26) - the API addresses an entry like every other row, so it is generated here rather than defaulted in SQL.
- **Actor attribution**: `actor_user_id` (V15) records the authenticated caller, so the actor survives a group-less event and the case where actor ≠ subject (one user deleting another's account). `group_member_id` still records the actor's role context for group-scoped events. Public `/api/auth/**` routes have no caller, so `actor_user_id` is null there and the user is named by `entity_id`.
- **Account events use `recordAccountEvent(userId, action, message)`**, which sets the actor to the subject, since the security context on an anonymous endpoint has nobody.

**Reading: two scopes, both authorized**

- `GET /api/audit-logs/groups/{groupUid}` is gated on **active membership** (or a platform `ADMIN`, who reads across households); `GET /api/audit-logs/account` is self-scoped - the subject comes off the token, the path names nobody, so being signed in is the whole check.
- A caller outside the group, an unknown uid and a soft-deleted group all answer **403 identically**, which keeps a household's existence and its roster from leaking. A platform `ADMIN` passes the gate and then gets the group's 404.
- **There is deliberately no endpoint addressing an arbitrary `entityType`/`entityId` pair.** The previous one answered `entityType=USER` for anybody - another person's sign-in history, IP addresses included.

**Who sees which rows** - `AuditLogVisibility` picks the query.

- An admin of the group, or any platform role above `USER`, reads the whole trail. A plain member reads the entries **they are the actor of, plus every entry about an entity whose `CREATE` entry names them**. Being *assigned* a task is not creation and grants nothing.
- What a member created is read **off the trail**, not off the entities: only `task` carries a `created_by` column, while a `CREATE` entry names the actor for every type. So the rule needs no schema change and holds for types added later.
- **A round of a chore is filed on the chore** (`entity_type = TASK`, the task's id) for `COMPLETE`, `TASK_SKIPPED`, `TASK_MISSED` and `COMPLETION_UNDONE` alike. There is no `TASK_COMPLETION` type, and that follows from the rule above rather than being a naming choice: a round never gets a `CREATE` entry, so on its own id the correlation finds nothing and the entry is visible only to the member who recorded it - the chore's own author included, making "who did my chore" unanswerable for everybody but an admin. On the chore, every round rides the chore's `CREATE` entry and the task's feed carries its whole life. The cost is that one round can file three entries on one chore (the round, a claim, a hand-back).
- **Which round an entry is about is a field, not text**: `changedFields: [{field: "dueDate", to: "2026-11-24T09:00"}]` on all four, through `AuditChanges.value`, which records a value that moved from nothing. The entry's own `dateCreated` cannot stand in - a chore is recordable early and late, an undo happens whenever somebody notices, and a sweep writes off four rounds in one second. The date is not also left in the message, so there is one source and a localized client renders its own sentence. A one-off passes **no** changes rather than an empty set, an empty one writing no entry at all.

**Why this one is not declarative** - the project's one deliberate departure from *authorization lives in `@PreAuthorize`*.

- A `@PreAuthorize` expression is one boolean evaluated before the call: it can authorize one named thing but cannot narrow a collection.
- `@PostFilter` can, and is wrong here on three counts: it loads the whole household's trail to hand a member three rows, costs a lookup per row for the *did I create this* test, and is incompatible with cursor paging - the `LIMIT` lands in SQL and the discarding happens after, so a page comes back short with no way to tell whether more exist.
- Splitting the feed into an admin URL and a `/mine` URL would keep it declarative; weighed and rejected, because the narrowed query is identical either way (the split only relabels the filter as the endpoint's meaning) and every audit screen would branch on the caller's role.

**Paging** - `AuditLogPage {items, nextCursor, total}`, keyset on `(date_created DESC, uid DESC)`.

- An offset would shift rows between requests, and a trail grows at precisely the end an offset counts from. The **uid** is the tiebreak, or two entries written in the same instant repeat or are skipped. A tiebreak needs only a total, stable order, so a random uid serves - it is compared only among rows sharing one identical timestamp, never across them.
- `KeysetCursor` (in `common`, shared with a task's history) Base64-encodes that pair behind a **format marker** and refuses anything it did not issue with a 400 and `PAGE_CURSOR_INVALID` - decoding a corrupt cursor as "start again" would loop a retrying client over page one forever. The marker is what retires the previous shape safely: a row id reads as a perfectly valid uid, so without it a `timestamp|123` cursor would resume from a position no row occupies and quietly return the wrong page.
- **Base64 is encoding, not secrecy**: the pair reads straight out of a cursor and a forged one is accepted. What makes that safe is that **authorization narrows the query before the keyset predicate is composed in**, so a forged cursor only repositions inside rows the caller may already read. It used to leak platform-wide cardinality, any signed-in caller being able to decode a row id off their own feed; V42 closed that by moving the tiebreak to the uid, which the feed already publishes.
- The read asks for **one row more than the page holds**, so a `nextCursor` is handed out only when a further entry really exists rather than whenever a page came back full; the extra row is trimmed before the refs are resolved.
- `total` is a second query, always answered, and on the narrowed path it counts **what that member may read** - a total over the whole trail would promise pages that never arrive.
- V27's composites supply the **ordering**, so no page ever sorts (measured at 200k rows: an index scan, no sort node). The keyset predicate itself is a different matter: written as "older, or the same instant and a smaller tiebreak", Postgres can only apply it as a **filter** above the index condition, so a page re-walks every row between the newest in its scope and the cursor, linearly in how deep the cursor is: 1811 rows mid-scope, 3539 rows and 2579 buffers near the far end of a 4000-row group, against 18 buffers for the same page expressed as a tuple comparison. A tuple pushes into the index condition, but the JPA criteria API cannot express one, and this feed composes `Specification`s because its filters are optional - so it keeps the or-form, and a task's history, built from HQL, does not. Pre-existing and unchanged by V42. The narrowed path is dearer - Postgres builds the *what did I create* set as a hashed subplan, once per request rather than per row, and no index covers `(group_id, action, actor_user_id)`. Immaterial at household scale and deliberately left alone.

**Filtering** - all of it on `AuditLogQueryRequest`, beside the paging parameters.

- **A filter narrows and can never widen**: it is composed **onto** the visibility predicate, so a plain member naming another member's task gets nothing rather than reaching past the rule. The composition order is not an implementation detail.
- `entityType` + `entityRef` name one kind of entity and one entity, the way the API addresses it elsewhere. `entityRef` needs `entityType` beside it, the same identifier meaning different rows per type. An **unknown `entityType` is a 400** - the set is closed, so it can only be a typo - while an `entityRef` **resolving to nothing is an empty feed, not an error**, the trail outliving what it describes.
- `actorRef` keeps one person's entries, named by the **user uid** the entry's own `actor` carries, so a feed round-trips into a filter with no second lookup. On a group trail it is a group admin's filter: a plain member may name only themselves, anybody else is a **403**. That is a product decision, not a security one - under `and` a member filtering by somebody else would see only rows already visible to them. The account scope allows any actor, every row there being that account's already. **The rights are checked on the reference, before it is resolved**: deciding after the lookup would answer 403 for a real stranger and an empty feed for a uid that does not exist, telling a member which uids are real. The rights come back from `AuditLogVisibility.inGroup` as a `GroupTrail` alongside the scope, both turning on the same group-role lookup.
- `dateFrom`/`dateTo` are **`OffsetDateTime`**, and the one place the API does not match what it returns (`dateCreated` goes out naive UTC). Accepting a naive local time would silently shift the range by the caller's offset and report nothing wrong; requiring an offset turns that into a 400 on the first request. The range is **half-open**, or two adjacent ranges both claim the boundary entry; to cover a day the client names the start of the next. `dateFrom` after `dateTo` is a 400, bounds that meet are legal and answer nothing.
- **Filters compose before the keyset predicate**, so all of them narrow one statement and paging stays stable however narrow the feed is - the sort key is unique regardless. `total` counts the filtered feed **without** the cursor predicate, so it is the size of the feed rather than of what is left. The client must **re-send every filter with the cursor**: a cursor belongs to one filter, and replaying it under another returns a correct window of the new feed having silently skipped rows. V30 adds `(group_id, actor_user_id, date_created DESC, uid DESC)` so an actor-filtered feed resumes without sorting everything that actor ever did; `entity_type` is filtered after the scan, one index per filter combination not being worth it.

**Why specifications** - the reads compose `AuditLogSpecs` rather than declaring a query per shape, so `AuditLogRepository` is `JpaRepository` + `JpaSpecificationExecutor`.

- A feed is a scope, a visibility rule, an optional filter and a cursor; spelling out every combination as its own `@Query` is the growth this avoids. A new filter is a method on `AuditLogSpecs` plus a field on the request.
- It also removed a real defect: an optional parameter in JPQL needs a **typed** `is null` test (`cast(:afterTs as LocalDateTime) is null`, Postgres refusing a bare `? is null` as untyped), while an absent specification contributes no predicate at all. A task's history pays that cost the other way, with **two finders** - see *Recording a round of a chore*.
- The actor is fetched by `AuditLogSpecs.withActorFetched()` rather than an `@EntityGraph`, there being no declared finder to annotate, and that fetch **must not reach a count query** - Hibernate rejects a fetch whose owner is not in the selection, so the specification checks the query's result type. `AuditLogSpecsTest` guards both; `LazyFetchContractTest` only sees annotations.
- **Everything the read path is built from is package-private** (`AuditLogSpecs`, `AuditLogFilter`, `AuditLogVisibility`, `AuditEntityRefs`, `AuditContext`): the package offers the entity, the repository, the service and the two constant classes and nothing else. A helper here is an implementation detail and a new one should stay one.
- The entity is addressed by **string** inside a specification, so those paths are private constants rather than inline literals - a mistyped one compiles and fails only on the first query that walks it, which no mocking sees.
- Two parameters is already enough to **bind as an object**: a `@Max` on a bare parameter throws `ConstraintViolationException`, which has no handler and answers **500** to what is plainly a 400.

**What a read returns** - `AuditLogResponse {uid, action, actionMessage, entity: {type, ref, name}, actor, ipAddress, changedFields, dateCreated}`.

- No internal key appears in it: the entry is addressed by its own `uid`, and the stored `entity_id` is translated into the identifier the API addresses that entity by.
- `AuditEntityRefs` translates **per page and per type** - one query for every `TASK` id in the page, one for every `GROUP`, and since V38 one each for `CATEGORY` and `TAG`. Every type the trail can hold is uid-addressed, so an `entityRef` is always a uid and an unknown type resolves to nothing rather than being parsed as an id. The lookup is by **the id the trail stored**, so an entry written before V38 still resolves. A per-row resolve would be a query per entry on the project's most-read feed.
- A target that no longer exists resolves to `ref: null` rather than failing - the trail is append-only and outlives what it describes - and the `type` still stands, so an entry always says what kind of thing it was about.
- **The entity's `name` comes off the same row** (`AuditEntityRef {ref, name}`), which is what makes an entry about a **deleted** chore or label renderable at all. The rows are loaded already, resolving the uid being what loads them, so the name is free. Without it a client had to look the target up by uid, and that lookup 404s once the target is deleted - exactly the entry a reader most wants to understand.
- `name` is populated for `TASK`, `GROUP`, `CATEGORY` and `TAG` and **deliberately null for `GROUP_MEMBER` and `USER`**. The rule is *the trail publishes a name where the entry's own message already publishes it*: a chore's message reads `Task "Dishes" deleted`, so the name is already out, while a membership's reads `Member removed from group` and an account's `Password changed`, naming nobody. Resolving a person there would disclose what the message chose to withhold - and `GroupMember` has no name of its own, only a lazy `user` a non-transactional read could not walk anyway.
- **`entity.name` is the name now, `actionMessage` holds the name as it was.** After a rename the two differ, and that is correct: the message is the record of what happened, `name` is what to put on anything the reader can click.
- `actor` is the `UserSummaryResponse`, so "Alice Johnson created task X" renders from one row; it is null on entries written by the public auth endpoints. It is fetched in the query rather than lazily - see *Why specifications*.
- **`ipAddress` is shown only to the person it belongs to.** A group trail never carries one: it is read by every member, and a member's address is theirs rather than the household's. An account history carries one **per entry**, and only where the actor is the reader - an account's own history also holds what somebody else did to it (a super-admin's `ROLE_CHANGED` or `ACCOUNT_DELETED` is recorded on the *target* user, with the admin's address), so a per-feed rule would hand the subject an administrator's IP. The split lives in two factories, `AuditLogResponse.from` (no address) and `withIpAddress`; the plain name being the safe one, a third feed added later leaks nothing by default.

**What an update changed** - `changed_fields` (V28, `JSONB`, nullable, no GIN index), as `AuditChanges` collects them.

- Before it, an `UPDATE` entry said only that something was edited: a rename, a description edit and a photo swap on one group were three identical rows, and `rotateInviteCode` records `UPDATE` on `GROUP` too, so a rotation was indistinguishable from a rename.
- **A value is withheld unless the call site discloses it** (V29 turned each element from a bare name into `{field, from, to}`). `set` records the name alone, `setVisible` keeps what the field moved between, `track` keeps nothing. The default is the safe one for the same reason `ipAddress` is: the trail is append-only and a group's is read by every member, so a value kept here is kept for ever and shown to everyone who can see the entry.
- **Disclose only a value already visible on the thing itself and meaningless out of context** - an enum, a flag, a number, a date, a presentational token. Never text a person wrote (`name`, `description`), never an image key, never a secret (`inviteCode` is tracked **by name** and must stay that way, its value being a join credential), and never an internal id - `assignedToUid` names the field only, a membership uid saying nothing to a reader, and "assigned from Bob to Alice" needing the member resolved to a name, which is a later change. Type is a hint, not the rule: `categoryUid` is a reference and withheld, while `priority`, `status` and `recurrenceType` are enums whose values a reader most wants.
- The old value must be read before the setter overwrites it, so **`set(field, getter, setter, newValue)` does both in one call** rather than leaving a tracked field nobody set. `track(field, old, new)` is for an association, compared **by id** - two loads of one row are not the same object. Blank text and absent text compare equal, so a form posting an empty box over an empty column is not a change.
- **An update that changed nothing writes no entry at all**, and the skip lives in `recordEvent` rather than at the 8 call sites: an empty `AuditChanges` means "nothing moved" while a null one means "not a tracked update" and always writes.
- Field names are the **DTO's**, not the column's (`dueDate`, `assignedToUid`), the FE rendering them.
- `AuditTrackedFieldsTest` is both the guard and the register: it reflects over each request DTO and fails until every field sits in exactly one of **values shown** / **names only** / **untracked**, so "which values does the trail persist" is answered by opening one file. It guards a silent failure - a new DTO field wired into an update without a tracking call audits as nothing at all - and a second, a field quietly moved into the disclosing bucket. Two tracked fields have no DTO and are not in it: both `role` changes take an enum, and `inviteCode` is rotated by an endpoint with no body.

**What's audited**

- **Domain (group-scoped)**: `Task`, `Group`, `Category`, `Tag` CREATE/UPDATE/DELETE; `GroupMember` MEMBER_ADDED / ROLE_CHANGED / MEMBER_REMOVED / MEMBER_LEFT (leaving is its own action, distinct from being removed); a chore's rounds **on the `Task` itself** - COMPLETE, TASK_SKIPPED, TASK_MISSED, COMPLETION_UNDONE - plus TASK_CLAIMED, TASK_ASSIGNED and TASK_ARCHIVED, each its own action so a feed can tell them apart without reading the changed fields.
- **Auth/account (group-less)**: REGISTER, LOGIN, LOGOUT, ACCOUNT_DELETED, user profile UPDATE, EMAIL_VERIFIED, PASSWORD_RESET, and LOGIN_FAILED on every credential rejection **where the user is known**. A login attempt for an unknown email is not audited - `entity_id` is `NOT NULL` and there is no user id to record, so it stays a WARN in the ops log only.

## Database design

### Schema conventions

- **Column naming**: `snake_case` throughout. PK is `id_<entity>`, FKs are `<referenced_entity>_id` or descriptive (`created_by`, `assigned_to`, `added_by`).
- **Types**: `BIGSERIAL` for PKs, `VARCHAR(N)` for bounded strings, `TEXT` for unbounded, `TIMESTAMP` for dates (no timezone in column — application enforces UTC via injected `Clock` bean), `BOOLEAN` for flags, `JSONB` for structured data.
- **Defaults**: `is_active DEFAULT TRUE`, `date_created DEFAULT NOW()`, `date_updated DEFAULT NOW()`, `is_read DEFAULT FALSE`.
- **Reserved words**: `user` and `group` are quoted as `"user"` and `"group"` everywhere — SQL, JPA `@Table`, and Spring Data queries.
- **Cascades**: `ON DELETE CASCADE` on `device → user`, `task_tag` FKs, `refresh_token → user`, `refresh_token → device`, `user_settings → user`, `group_member_settings → group_member`, and all three two-factor tables → `user`. All other FKs have no cascade — application handles deletion logic.

### Indexes

Every FK column is indexed. Additional indexes on:
- `user`: `email`, `uid`, `google_sub`
- `group`: `uid`, `invite_code`
- `task`: `group_id`, `assigned_to`, `default_assignee`, `status`, `priority`, `uid`
- `notification`: `(user_id, is_read)` composite for unread queries
- `audit_log`: `(entity_type, entity_id)` composite, `date_created` for time-range queries, `actor_user_id` for by-user activity queries
- `refresh_token`: `token` (unique, for lookup by hashed value), `user_id` (for bulk revocation), `device_id` (per-device revocation + active-session lookup)
- `user_settings`: unique `user_id` (one row per user; the UNIQUE constraint backs every lookup, so no separate index)
- `group_member_settings`: unique `(group_member_id)` - one settings row per membership, found only by that membership
- `user_two_factor`: unique `user_id` (one factor per user; the UNIQUE constraint backs every lookup)
- `two_factor_recovery_code`: unique `(user_id, code_hash)` — per user, not global: two users colliding is not an error, one user holding the same code twice is
- `two_factor_challenge`: unique `token_hash` (lookup by hashed token), `user_id`, `expires_at` (for scheduled cleanup)
- `device`: unique `(user_id, client_device_id)` (one row per user per device; multiple NULLs allowed for push-only/legacy rows)

### Migration sequence

| Version | Table | Dependencies |
|---|---|---|
| V1 | `user` | None |
| V2 | `device` | `user` |
| V3 | `group` | None |
| V4 | `group_member` | `user`, `group`, self-referential |
| V5 | `category` | `group` |
| V6 | `tag` | `group` |
| V7 | `task` | `group`, `group_member`, `category` |
| V8 | `task_tag` | `task`, `tag` |
| V9 | `task_completion` | `task`, `group_member` |
| V10 | `notification` | `user`, `task`, `group` |
| V11 | `audit_log` | `group_member`, `group` |
| V12 | `email_verification` + `user.is_email_verified` column | `user` |
| V13 | `refresh_token` (with indexes on `token` and `user_id`) | `user` |
| V14 | Enables Row Level Security on all tables (no new table) | all tables |
| V15 | Adds `audit_log.actor_user_id` column + index (no new table) | `user` |
| V16 | Adds `user.role` column (platform role, CHECK-constrained; no new table) | `user` |
| V17 | Renames `group_member.role` values `ADMIN`/`MEMBER` → `GROUP_ADMIN`/`GROUP_MEMBER` (migrates data + CHECK) | `group_member` |
| V18 | `password_reset_token` | `user` |
| V19 | Repurposes `device` for sessions (nullable `device_token`; adds `client_device_id`/`ip_address`/`user_agent` + unique `(user_id, client_device_id)`); adds `refresh_token.device_id` FK (no new table) | `device`, `refresh_token` |
| V20 | `user_settings` (one row per user: `theme`, `locale`; unique `user_id`, cascade on user delete) | `user` |
| V21 | `notification_settings` (one row per user per notification type: `in_app`, `email`; unique `(user_id, type)`, cascade on user delete). **Replaced by V40** - it was never read by anything | `user` |
| V22 | `user_two_factor` (one factor per user: `provider`, `factor_ref`, `secret_encrypted`, `digest`, `is_enabled`, `confirmed_at`, `last_used_step`), `two_factor_recovery_code` (hashed, single-use), `two_factor_challenge` (hashed opaque token, `expires_at`, `attempts`, `consumed_at`); all cascade on user delete | `user` |
| V23 | Adds `group_member.uid` + unique index (backfilled; no new table) | `group_member` |
| V24 | `upload` (one row per signed upload: `uid`, internal `storage_key`, `purpose`, `content_type`, `size_bytes`, `status`, `date_attached`; CHECK on both enums) | `user`, `group` |
| V25 | Replaces `group.photo_url` with `photo_uid` FK to `upload(uid)` — a group photo is an upload of ours, not a pasted URL (existing links discarded) | `group`, `upload` |
| V26 | Adds `audit_log.uid` (backfilled with `gen_random_uuid()`, then `NOT NULL` + unique) — the trail was the last readable table handing out its PK | `audit_log` |
| V27 | Swaps `idx_al_group_id` and `idx_al_entity` for the keyset composites `(group_id, date_created DESC, id_audit_log DESC)` and `(entity_type, entity_id, date_created DESC, id_audit_log DESC)` — each covers the index it replaces as a prefix. V42 later rebuilt both on the uid | `audit_log` |
| V28 | Adds `audit_log.changed_fields` JSONB — an update entry names the fields it touched instead of saying only that something was edited | `audit_log` |
| V29 | Converts `changed_fields` from a list of names to objects, so a field whose value is safe to keep carries it too | `audit_log` |
| V30 | Adds `idx_al_group_actor_keyset` — a group trail narrowed to one actor still pages by keyset | `audit_log` |
| V31 | Adds `user.photo_uid` FK to `upload(uid)` — a profile picture can be an upload of ours. Only adds: `photo_url` stays as the Google fallback, and nothing is backfilled | `user`, `upload` |
| V32 | Widens `task_completion` into an instance record (`due_date`, `outcome`, `is_active`, `minutes`; `group_member_id` nullable; partial unique on `(task_id, due_date)`), and moves both task and completion photos onto `upload(uid)` | `task`, `task_completion`, `upload` |
| V33 | Replaces the plain `unique(group_id, name)` on both labels with a unique index on `(group_id, lower(name))` — a name is taken regardless of case, and (not being partial on `is_active`) stays taken after a delete | `category`, `tag` |
| V34 | Adds `idx_tc_task_completed` on `(task_id, date_completed DESC, id_task_completion DESC)` for the history keyset, and drops `idx_tc_task_id`, which it covers as a prefix. V42 later rebuilt it on the uid | `task_completion` |
| V35 | Adds `task_id` (no FK) so a completion photo records which chore it was signed for, and drops `fk_upload_user` and `fk_upload_group` - an upload's target is provenance, not an association | `upload` |
| V36 | Drops `NOT NULL` from `task.priority` - a chore nobody triaged is its own state, and the `CHECK` needs no change since `NULL IN (...)` is unknown rather than false | `task` |
| V37 | Adds `task.default_assignee` FK to `group_member` plus its index - whose chore it normally is, beside `assigned_to`, which is whose round it is now | `task` |
| V38 | Gives `category` and `tag` a `uid` - backfilled, then NOT NULL and unique, which is also the index every lookup needs - so a label is addressed like everything else a client holds on to | `category`, `tag` |
| V39 | Gives `device` and `task_completion` a `uid`, the same backfill-then-constrain shape - the last two rows a client named by its row id. Nothing had to be repaired behind them: a device is named only by its own endpoints, and a round is audited on the `TASK`, so no `entity_id` ever held one | `device`, `task_completion` |
| V40 | Notification settings become **documents**: drops the unread `notification_settings`, gives `user_settings` the account document plus typed `quiet_hours_start`/`end` and `email_cadence`/`push_cadence` columns, and creates `group_member_settings` for one membership's silences. Read whole for one person, written by a full-replace PUT, never filtered - so the nesting carries the precedence and a new event or level needs no migration | `user_settings`, `group_member` |
| V41 | Gives `notification` a `uid`, backfill-then-constrain like V38/V39 - the last entity a client named by its row id, and the last response body carrying one. Nothing pointed at a notification by any means (it is not an audited entity type), so there was no reference to repair | `notification` |
| V42 | Rebuilds every keyset composite on the **uid** instead of the row id - V27's two, V30's one and V34's one. Base64 is encoding, not secrecy, so the old tiebreak was a published row id; the uid is what these feeds already name their rows by. Entries roughly double in width, per-page cost is unchanged, and `findLatestByTask` still uses the leading columns | `audit_log`, `task_completion` |
| V43 | A notification stops holding prose and foreign keys and starts holding its occurrence: `type` becomes `event`, a `context jsonb NOT NULL` arrives, and `title`, `message`, `created_by`, `task_id` and `group_id` go. Pre-existing rows are **deleted**, not backfilled - they carry no occurrence to recover. Adds the keyset composite `(user_id, date_created DESC, uid DESC)`, which covers `idx_notif_user_id` as a prefix | `notification` |
| V44 | Creates `push_subscription` — one Web Push address per device, in its own table because `device` is rewritten on every token refresh and every throttled presence stamp. Drops `device.device_token` and its index, the FCM-era column nothing ever wrote; the dev seed re-keys onto `client_device_id`, which is also what keeps its re-run idempotent. The endpoint index is deliberately non-unique | `push_subscription`, `device` |

| V45 | Gives `notification` an `about_recipient` flag, published as `aboutMe` - the dispatcher alone holds both halves of `recipient.memberUid == context.targetMemberUid`, and a notification has to outlive the membership it was compared against. Backfilled from the stored context, and it is what keeps the response naming nobody | `notification` |
| V46 | Where a day begins: `group.time_zone` (NOT NULL, IANA, no default - added with one so existing rows were valid, then dropped) plus `user_settings.time_zone` and `tz_device_fixed`. The group's zone is what every rule about it answers from; the account's is what a person reads timestamps in | `group`, `user_settings` |
| V47 | A due date becomes a civil appointment: `task.due_date DATE` + `task.due_time TIME` with a CHECK that a time needs a day, and `task_completion.due_date` becomes the **day** a round was for. Converted on the group's own clock, a time ending in `:59` read as the app's old "no time chosen" marker and becoming a real null. `next_due_date` and the renamed `legacy_due_date` are left behind deliberately, carrying their original values, so the conversion can be checked where real data exists | `task`, `task_completion` |
| V48 | The same conversion for the third copy V47 missed - `notification.context->'dueDate'`, the jsonb snapshot, whose pre-V47 rows held a moment the new `LocalDate` cannot read and which aborted the whole notification list rather than one row. Same rule, verified to land on the day V47 wrote on the matching round; it raises rather than finishing while any unreadable shape remains | `notification` |

Next available version: **V49**.

### Dev seed data

Dev-only seed data lives in `src/main/resources/db/seed/R__seed_data.sql` — a Flyway **repeatable migration** that runs after all versioned migrations. The dev profile adds `classpath:db/seed` to `spring.flyway.locations`; prod only has `classpath:db/migration`, so seed data never touches production.

The seed creates a realistic dataset: 3 users (alice@ Google-linked; bob@/charlie@ email+password, dev password `DevPass1!`), 2 groups, 5 group members (including a multi-group user), categories, tags, 8 tasks with varied statuses/priorities/recurrence, task-tag associations, completions (one with photo proof), notifications (read/unread mix), audit log entries, devices, and settings (only alice@ has saved user settings, plus one notification override at each of the three levels so the resolver's precedence is visible in dev, and one household mute on bob@ — charlie@ exercises the lazy default path with no rows at all).

All inserts use `ON CONFLICT DO NOTHING` or `NOT EXISTS` checks for idempotency. To add data, edit `R__seed_data.sql` — Flyway detects the checksum change and re-runs it on next startup.

**Fresh reset**: `docker-compose down -v` + restart wipes everything and re-applies all migrations + seed.

### Hibernate strategy

`ddl-auto=validate` — Hibernate validates entities against the Flyway-managed schema at startup but never modifies it. All schema changes go through migrations.

`open-in-view=false`, set in base `application.properties` against Boot's default. Boot's default binds a JPA session to the whole request, so a lazy association resolves anywhere - including while Jackson serializes, past every exception handler. Off, the session ends with the service call, and a response that needs an association says so in its finder. Base rather than per profile, so dev fails exactly where prod would. See **Fetching what a response needs**.

## API design

### Response envelope

Every endpoint returns `ApiResponse<T>`:
```json
{ "success": true, "message": null, "data": { ... } }:
{ "success": false, "message": "User not found", "data": null }
{ "success": false, "message": "Email not verified…", "code": "EMAIL_NOT_VERIFIED", "data": null }
```

### Error codes

An error envelope may carry a machine-readable `code` next to the human `message` (serialized only when
set). Constants live in `common/ErrorCodes.java`; a 401 gets one by throwing
`AuthFailureException(message, code)`.

| Code | Thrown by | Meaning for the client |
|---|---|---|
| `EMAIL_NOT_VERIFIED` | login, after a correct password | send them to the verify-code screen |
| `ACCOUNT_DEACTIVATED` | login / Google / 2FA verify, after credentials check out | account is soft-deleted, offer support |
| `PASSWORD_INVALID` | `/api/account/**` re-auth (change password, deactivate, 2FA setup/disable/regenerate) | flag the password field, keep the form open |
| `TWO_FACTOR_CODE_INVALID` | 2FA enable / verify / disable, and any credential change on `/api/account` while two-factor is on | flag the code field, let them retype |
| `TWO_FACTOR_CHALLENGE_INVALID` | 2FA verify: unknown, expired, spent, out of attempts, factor removed | restart the sign-in |
| `NOTIFICATION_HANDOFF_FAILED` | register (503), when the broker will not take the message | tell them to try again shortly; nothing was created |

Rules for adding one:
- A code is never finer-grained than the message it accompanies. The five unusable-challenge cases share
  one code *and* one message on purpose, so a caller learns nothing about a token they don't hold.
- The generic login failure (unknown email / wrong password / OAuth-only) stays **uncoded** — a code there
  would be an account-enumeration oracle. `AuthServiceTest` asserts the thrown type carries no code.
- Codes that name account state (`EMAIL_NOT_VERIFIED`, `ACCOUNT_DEACTIVATED`) are only reachable *after*
  the caller proved ownership, which is why the login flow checks the password first.
- `NOTIFICATION_HANDOFF_FAILED` is deliberately **not** returned by forgot-password or
  resend-verification, even though those also depend on an email. See **Email delivery policy**.

### Where email comes from

**This application sends no email.** There is no mail dependency, no `spring.mail.*`, no template and no
`EmailService`: an endpoint raises a notification, the dispatcher resolves the recipient and publishes to
a channel queue, and the **notification service** - a separate Go process - renders and sends. So adding
an email is a catalog entry here plus a template there, and the provider, the sender address and every
word of the copy live in that service's environment and repository, not this one.

What the old `common/email` package learned is worth knowing, because the same constraints apply wherever
the rendering ended up: both body parts always (multipart/alternative, since a text part is the fallback
and an HTML-only message scores worse with spam filters); a button carries its URL in full underneath it;
**whatever is interpolated must be escaped**, the sign-in alert printing a device name derived from the
caller's own `User-Agent`; tables and inline styles, px and hex, because Outlook on Windows renders with
Word's engine; the logo attached inline rather than linked, so it renders without the reader allowing
remote images; and dark mode honoured where it can be, Gmail ignoring it on every platform and
force-inverting instead.

### Email delivery policy

A failed send can no longer fail a request - the send happens in another process, after the hand-off. What
survives is the same judgement one step earlier: **`NotificationEvent.failsRequest` decides whether a
failed hand-off fails the request.** True publishes inline, inside the caller's transaction, so a refusal
rolls the domain change back and the caller is told to retry; false publishes after the commit, where a
failure costs that one notification and never the action somebody just took.

**The choice is not "how important is this email".** It is *does this endpoint have a branch that sends
nothing* — because if it does, an error on the sending branch tells the caller which branch ran:

| Flow | `failsRequest` | Why |
|---|---|---|
| `register` | **true** | **Both** branches email (verification code, or the "account already exists" notice to the real owner), so an outage fails both identically and leaks nothing |
| `forgot-password` | false | Unknown or deactivated addresses are a silent no-op, so a 503 for a real one would be an account-existence oracle. The user simply gets no email — accepted deliberately |
| `resend-verification` | false | Same shape: a no-op for unknown or already-verified addresses |
| `verify-email`, `google` | false | The welcome email. Both senders are `@Transactional`, so failing the request would roll back the verification or the account creation itself - a mail outage would stop people finishing sign-up |
| everything else | false | The operation already committed |

So exactly two of the sixteen account events are essential: `VERIFICATION_CODE_SENT` and
`REGISTRATION_ON_EXISTING_EMAIL`. The second creates nothing, and is essential precisely because it
exists to avoid revealing account existence - it has to fail in step with the branch it is hiding.
`VERIFICATION_CODE_RESENT` was once declared essential on the reasoning that a resend has no silent
branch, which is exactly backwards: `resendVerification` is a no-op for an unknown or already-verified
address, so a 503 for the addresses that do exist is the difference a caller needs to tell them apart.

**Every way the broker can refuse answers one 503**, `NOTIFICATION_HANDOFF_FAILED`: unreachable,
unconfirmed, refused, unroutable. The unreachable case is the likeliest and the one that escapes most
easily - the send throws before any confirm can arrive, so left unwrapped it bypassed the policy entirely
and answered a generic 500.

What the cutover removed, besides the 830 lines: the old latency problem (an advisory send was synchronous,
so a slow provider added up to the 5s SMTP timeout to the request) and `AccountEventDeliveryContractTest`,
the register that paired every `ACCOUNT` event with its template both ways. The notification service holds
its own equivalent, but **its event list is hand-maintained from ours** - so a seventeenth account event
added here fails nothing on either side until a message hits that service's unknown-event path.

### Generated contract

The authoritative contract is **`docs/openapi.json`**, generated by springdoc (3.x, the line that tracks Spring Boot 4.x) from the controllers, DTOs and Bean Validation annotations. The catalog below is a human orientation summary, not the contract — when the two disagree, the spec is right.

- **Live spec** at `/v3/api-docs`, **Swagger UI** at `/swagger-ui.html`. Both are generated from the running context, so they always match the code. Both are **disabled in prod** (`springdoc.api-docs.enabled=false`) — the endpoint map is not something to publish.
- **The committed file keeps itself current**: `OpenApiSpecExporter` (dev profile only) rewrites `docs/openapi.json` on startup whenever the generated spec differs, and leaves it alone otherwise. Output is key-sorted and pretty-printed so diffs are readable and don't churn, and `servers` is pinned to a relative `/` so the file doesn't depend on which port the app ran on.
- **Descriptions come from Javadoc**, not annotations: therapi retains it at runtime, so a method's Javadoc becomes the operation summary/description, `@param` documents path parameters and `@return` the response. Improving a comment improves the spec; there is no second copy to maintain.
- **Auth is modelled, authorization is not.** A global bearer-JWT requirement marks every endpoint as needing a token, and the public auth endpoints opt out with an empty `@SecurityRequirements`. springdoc does not read `@PreAuthorize`, so **which role** an endpoint needs is not in the spec — a client cannot predict a 403 and must handle it at runtime.
- **Shared error responses** (`400`/`401`/`403`/`429`/`500`) are attached by rule in `OpenApiConfig` rather than annotated per operation: `400` only where an operation takes a body or parameters, `403` only where it is not public. `404` and `409` are left per-operation on purpose — any automatic rule would be wrong somewhere (`POST /api/groups/join` returns 404 with no path variable; a list endpoint with one never does).
- **What the spec cannot say**: semantics. "Rejoining does not restore an admin role", "unknown and soft-deleted invite codes return the same error" — that knowledge lives in this document. The spec is authoritative on shapes, this file on behaviour.

### Endpoint catalog

Paths, identifiers and **who may call them**. `docs/openapi.json` is authoritative on shapes; the named cross-references below carry the behaviour.

| Resource | Base path | Id | Operations | Who, and the catches |
|---|---|---|---|---|
| User | `/api/users` | `/{uid}` | GET `/me`, GET, GET all, PUT, DELETE, PUT `/{uid}/role` | No POST - creation goes through the auth flow. `/me` resolves the caller from the JWT. GET all is platform ADMIN; role change and DELETE are **SUPER_ADMIN only** (a user closes their own account at `/api/account/deactivate`). `PUT /{uid}` is the subject or a SUPER_ADMIN, and takes a `photoUid` **only the subject may send**. A read answers `photoUid` *or* `photoUrl`, never both. DELETE soft-deletes, releases the photo, ends the memberships and revokes every session - see **Closing an account**, **Setting a profile photo** |
| Account | `/api/account` | - | POST `/change-password`, `/set-password`, `/deactivate`; GET+POST+DELETE `/connected-accounts`; GET `/2fa`, POST `/2fa/setup`, `/2fa/enable`, `/2fa/disable`, `/2fa/recovery-codes` | Self-scoped, caller from the JWT. Change/set password revoke every session then reissue the current device. Google link requires the Google email match the account email; **unlink is refused without a password** (lockout guard). `/2fa*` enrolls the authenticator factor, which **is** enforced at sign-in. Change/set password and deactivate each demand a current second-factor code while two-factor is on - see **Authentication flows** |
| Group | `/api/groups` | `/{uid}` | Full CRUD, GET `/mine`, POST `/join`, POST `/{uid}/invite-code`; and the household's sub-collections GET `/{uid}/members`, `/categories`, `/tags`, `/tasks`, `/task-names`, `/task-stats` | POST generates the uid + invite code and makes the creator GROUP_ADMIN. `/mine` carries each `myRole`, narrowed by `q`, repeatable `role` and `sort` (**Filtering a list endpoint**); `/join` redeems a code; rotation is GROUP_ADMIN. **The sub-collections are served here because they are part of the group resource**, so the household names itself in the path and only real filters stay in the query string. The roster admits a member **or a platform ADMIN** and takes `status` (`ACTIVE`/`FORMER`/`ALL`); the labels, board, name list and share are **members only with a platform ADMIN refused** - the deliberate asymmetry. Labels take `status` (`ACTIVE`/`DELETED`/`ALL`). Every response carries `memberCount` and `GET /{uid}` carries `myRole`; PUT attaches the photo by upload uid, POST refuses one. See **Reading a group's former members**, **Reading what was deleted**, **Reading the share**, **Reading the board** |
| Task | `/api/tasks` | `/{uid}` | POST, GET one, PUT, DELETE, POST `/{uid}/archive`, `/{uid}/complete`, `/{uid}/skip`, `/{uid}/claim`, `/{uid}/nudge`, PUT `/{uid}/assignee`, GET `/{uid}/completions` | POST takes `groupUid` in the body and needs membership of it; the **author comes from the JWT**. GET one is any member; PUT, archive and DELETE are the **author or that household's admin** (`@taskSecurity`), so no platform role reaches a chore from outside the home. The request carries **no `status`** - archiving is its own endpoint. `/complete` and `/skip` only the assignee may call, and refuse a round that is not due yet; `/{uid}/completions` is the cursor-paged history. `/nudge` is any member and answers no body, refusing a task nobody holds, one that is no longer open, and the caller's own. An assignee or category **from another household answers 404**, not 403. `tagNames` goes in and `tags` comes back. See **Task lifecycle**, **Recording a round of a chore**, **Tagging a task** |
| Category | `/api/categories` | `/{uid}` | POST, GET one, PUT, DELETE | The household's filing system: reading is any member (`@categorySecurity.canView`), **writing is its group admin** (`canManage`). POST takes `groupUid`, which an edit cannot change. DELETE is **409 naming the count** while a live task is filed under it. **The list is not here** - it is `GET /api/groups/{uid}/categories`, the group identifying the collection rather than filtering one. See **Naming a category or a tag** |
| Tag | `/api/tags` | `/{uid}` | POST, GET one, PUT, DELETE | The one resource with a **per-field** write rule: **any member creates one and sets its colour**, while renaming or deleting changes every task carrying it and so belongs to the group admin. PUT is therefore admitted on membership and the rename refused inside `TagService`. DELETE has **no usage check**, unlike a category - the `task_tag` rows go and the label stops being shown. The list is the typeahead at `GET /api/groups/{uid}/tags?q=`. See **Who may rename a tag** |
| GroupMember | `/api/group-members` | `/{memberUid}` | POST, GET one, PATCH `/{memberUid}/role`, DELETE | A membership is addressed by **its own uid**. Each `@PreAuthorize` resolves the membership's group and then the caller's role in it, so a membership in a group the caller is not in is **403**. The response carries a `UserSummaryResponse`, so a roster renders from one call; `addedBy`/`removedBy` are the same shape. POST is **SUPER_ADMIN only** - a household admin invites by sharing the code, the only route that asks the joiner's consent. **DELETE is both removal and leaving**: the service compares the caller to the membership's user and records `MEMBER_LEFT` instead of `MEMBER_REMOVED`, so one endpoint yields two events |
| TaskCompletion | `/api/task-completions` | `/{uid}` | GET one, DELETE (undo) | **Recording is not here** - a round is written by `POST /api/tasks/{uid}/complete` or `/skip`, and read back as a chore's history at `GET /api/tasks/{uid}/completions`. This resource is the single entry: GET needs membership of its household (`@taskCompletionSecurity.canView`), and DELETE undoes it - **whoever it is attributed to, or that household's admin**, and only the newest entry, compared by uid, and never on an archived chore. An entry attributed to **nobody** (a missed round) is undoable by nobody. An unknown uid is **403**, an undone one **404** to a member - the resolver's lookup is unfiltered and the service's is not. See **Recording a round of a chore** |
| Upload | `/api/uploads` | `/{uid}`, `/batch` | POST, GET one, POST batch | Signed URLs for images; **the bytes go browser-to-bucket and never pass through the API**. POST records a `PENDING` row and returns a 5-minute signed PUT whose **content type and exact length are part of the signature**, so the bucket itself refuses anything else. Who may ask depends on the purpose (`@uploadSecurity.mayCreate`), so a signature is never handed to somebody who could not use the result. GET returns a short-lived signed read URL rather than a redirect, so the envelope still applies: a pending upload is readable only by whoever asked for it, an attached one by whoever may see what it hangs on. `POST /batch` signs up to `SIGN_BATCH` (128) of them at once, for a screen that shows many; it is a read whose input is a list, so it answers **200** and creates nothing. See **Who may read an uploaded image** |
| AuditLog | `/api/audit-logs` | - | GET `/groups/{groupUid}`, GET `/account` | Two scopes and nothing else. The group scope admits **any active member** and narrows per row - an admin reads all of it, a plain member their own actions plus the history of what they created. A non-member, an unknown uid and a soft-deleted group all answer **403 alike**, so neither existence nor membership leaks. Both are cursor-paged, return a page rather than a bare list, and take `?entityType=&entityRef=&actorRef=&dateFrom=&dateTo=`, with `actorRef` on a group trail reserved to an admin unless a member names themselves. See **AuditLog design** |
| Device | `/api/devices` | `/{uid}` | GET (mine), PATCH (rename), PUT/DELETE `/{uid}/push-subscription`, POST `/{uid}/logout`, DELETE `/{uid}`, DELETE (all mine) | Self-scoped, **no `userId` anywhere** - not a parameter and, since V39, not in the response either. GET carries `activeSession`/`currentDevice` flags. Ownership and the active test are **in the query**, so a removed device is 404 by uid rather than still renamable. Collection DELETE removes **every** device and revokes every session including the caller's own, so the client must redirect to sign-in. A device is created only at sign-in: the FCM-era `POST` went in V44 with `device_token`. The subscription is a **PUT** because the device names it, there is only ever one, and a browser re-sends the same one on every start |
| Push | `/api/push` | — | GET `/vapid-key` | Its own prefix, because a literal segment under `/api/devices` would sit beside `/{uid}` and read like one. Authenticated rather than public: subscribing needs a session anyway, so it adds no public route to whitelist. The key is public by design; serving it is what keeps one place deciding what the pair is |
| UserSettings | `/api/user-settings` | - | GET, PUT | Self-scoped, **no identifier in the path**. `theme` (LIGHT/DARK/SYSTEM) + `locale` (EN/DE/SL). The row is created lazily on the first PUT and a GET with none returns the defaults **without writing**; two first-time PUTs racing is safe, the loser retrying in a fresh transaction |
| NotificationSettings | `/api/notification-settings` | — | GET, PUT | Self-scoped, **no path variable at all**. GET resolves every configurable event against the caller's overrides and the catalog's defaults, so a client never needs to know the defaults, and reports the channel and subject switches **as saved** (null = genuinely unset) so a parent toggle can render as neither on nor off. PUT carries the **whole state** - an override it leaves out is removed - which is why there is one write endpoint rather than a per-item one and a batch. Account notices are absent from both: they are not settings. **Preferences only** - nothing reads them yet |
| GroupMemberSettings | `/api/group-members/{memberUid}/settings` | — | GET, PUT | A member's own per-household preferences, today the events they have silenced there. On `@groupSecurity.isSelfMember`, so a household admin and a platform SUPER_ADMIN are both refused: these are one person's private settings. PUT replaces the whole mute set. The response also resolves every event **for that household**, so the screen needs one read rather than combining two |
| Notification | `/api/notifications` | `/{uid}` | GET, GET `/unread`, GET `/unread/count`, PATCH `/{uid}/read` | **Self-scoped**: no user identifier anywhere, the caller taken from the JWT, `isAuthenticated()` on all four. `markAsRead` scopes by owner **in the finder**, so another person's notification is a 404 and never a 403 - there is no existence oracle. Publishes no internal id since V41: the recipient is gone (self-scoped, so it could only be the caller) and the actor, task and group are named by uid. Publishing a uid off a lazy association reads a **non-id** field, so all three finders fetch `createdBy`, `task` and `group`. The list is still a bare array rather than a cursor page, and `type` is still a `String` - both belong to the notifications phase |

### Attaching an uploaded image

A key is never stored because a client said so. `PUT /api/groups/{uid}` takes a `photoUid`, and `UploadService.attachGroupPhoto` refuses it unless **all** of this holds: the row exists, it is still `PENDING`, its purpose is `GROUP_PHOTO`, it was signed for **this caller**, it was signed for **this group**, the object is in the bucket, its length and content type are the ones signed for, and its **leading bytes are that format** (`ImageSignature`). Only then does the group's column change, the row become `ATTACHED`, and the previous photo's row become `SUPERSEDED` so the sweep can collect an object nothing points at.

**The byte check is not belt-and-braces, it is the actual guard.** A content type is the uploader's assertion and the bucket stores whatever header it is handed: a local run proved a file of PHP accepted as `image/png` by the bucket and refused here. Every failure answers one 400 with `UPLOAD_NOT_USABLE` — which check caught it is our business, and the caller's remedy is the same either way.

### What an upload records about its target, and why it carries no foreign key

An `upload` row is two things at once: a **live handle on a stored object** (`status`,
`storage_key` - what the sweeper works from), and a **record of a decision already taken** - this
caller was granted a signed URL, for this purpose, for this target. The second part is provenance.
It describes a past event, so it has to outlive what it describes, which is the same reason
`audit_log.entity_id` is a bare `BIGINT` naming a row in any table and constrained to none.

So the two directions are not the same kind of reference:

| Direction | Foreign key | Why |
| --- | --- | --- |
| `task`/`group`/`user`.`photo_uid` → `upload.uid` | **Kept** | A real association - the thing carries that image and must never point at a row that is not there. It can only block hard-deleting an *upload*, and nothing does: the sweeper moves a row to `DELETED`, it never removes one |
| `upload`.`user_id`/`group_id`/`task_id` | **Dropped** (V35) | Provenance - and the constraint charged a reference cycle for integrity this service already enforces |

The cycle was the cost: both tables pointed at each other, so neither row could be hard-deleted
while an upload named it - a deadlock that only breaks by nulling one side by hand. Dropping the
provenance keys breaks all three at once (`user` and `group` had them since V24/V25). **Never reach
for `ON DELETE CASCADE` onto `upload` instead** - the row holds the `storage_key`, the only record
of the object in the bucket, so cascading it away leaks the file with nothing left to find it.

Three things make that safe, and all three have to stay true: the value is **ours, not the
caller's** (`requireTarget` resolves and validates the target before the row is written, so the
constraint guarded against a bug in this service rather than bad input); a dangling target
**denies** access, because the read rule asks whether the caller is a member of that household and
nothing answers yes for one that is gone (**Gotchas** 13); and `BIGSERIAL` **never reuses an id**,
so a new household cannot inherit an old one's images.

A **completion photo records both** its chore and its household - the chore is what an attach has to
match, the household is what the read rule asks about. That is what lets every purpose but an avatar
answer the one rule (`sharesGroup`), and why nothing in `UploadSecurity` walks an association, which
matters because a resolver runs before the call with no session open. Storing the chore alone cost a
two-hop lazy read (`upload → task → group`) that threw `LazyInitializationException` and could only
be caught by running it.

The chore id is **not** a security boundary, which is worth being honest about: a member holding
proof signed for one chore could sign another for the chore they actually meant, so matching it
catches a client bug, not an attacker. It is kept because, with the foreign key gone, it costs one
nullable `BIGINT`.

Two shapes follow from the upload naming its target: **a photo cannot be set at create time** (the group does not exist yet to be named, so a `photoUid` on `POST /api/groups` is a 400), and **re-sending the photo a group already has is a no-op** so a repeated save is harmless. Sending no `photoUid` clears the picture.

### Setting a profile photo

`PUT /api/users/{uid}` takes the name parts and a photo **uid**, never a URL. `UserRequest` used to carry a `photoUrl` that `updateUser` wrote straight to the column, so any authenticated caller could point their picture at a host of their choosing - and `UserSummaryResponse` then served it to every member of every household they are in, on rosters, member pickers and the audit trail. V25 had already made exactly this change for groups (`photo_url` to a `photo_uid` FK, existing links discarded); the user column was simply left behind.

So a user's `photo_url` has **one** writer: Google, at provisioning. `createGoogleUser` sets it, `linkGoogleAccount` sets it only when the column is empty, and a repeat Google sign-in never touches it. What a person can change is `photo_uid`, by sending the uid of a `USER_PHOTO` upload of their own - `UploadService.attachUserPhoto` proves the row and the object exactly as the group path does, and clearing it lets the Google picture show again. `AuditTrackedFieldsTest` is what keeps a `photoUrl` from quietly reappearing on the DTO: a new field fails it until somebody classifies it.

**A photo uid is the one field only the subject may send.** `PUT /api/users/{uid}` admits a SUPER_ADMIN as well, and an absent `photoUid` means *clear the picture* - so an administrative name correction with no photo field would wipe somebody's avatar. `UserService.updateUser` therefore refuses a `photoUid` from anyone but the subject with a **403**, and re-sets what is already stored on a non-self edit, so an admin cannot reach the column either way. That is the second rule here a `@PreAuthorize` cannot state (after `AuditFilterRights`): the expression is evaluated before the call and this one depends on the body. `attachUserPhoto` then re-checks the subject itself, so the service is not relying on its caller.

**A response publishes the picture as a uid, never a URL.** `UserResponse` and `UserSummaryResponse` carry `photoUid` *or* `photoUrl` and never both: ours wins, and `ProfilePhoto.of` is the one place that decides, so the two mappers cannot drift. The precedence lives here rather than in the client because it is the behaviour asked for - an uploaded picture must beat the one Google provisioned - and a client reading the two fields in the wrong order would silently keep showing the old face forever.

Signing the URL into the body was considered and rejected when the upload design was agreed: the bucket is private, the client resolves a uid through `GET /api/uploads/{uid}`, and a freshly signed URL in every response would change on each read, which makes `next/image` re-optimise the same picture over and over. A uid is stable, so the frontend can cache the signed URL it gets for that uid for the 15 minutes it lives. The group photo already worked this way (`GroupResponse.photoUid`); this makes a person's work the same way.

**The photo goes with the account.** Both ways an account ends - `UserService.deleteUser` and `AccountService.deactivate` - release the photo and clear the column, exactly as deleting a group does. Left `ATTACHED`, nothing would ever collect the object; marking it superseded hands it to `UploadSweeper`. A deactivation is reversible by an admin flipping `is_active`, and the picture does not come back - which is the right way round for a face.

The sign-in address is absent for a different reason. `email` was `@NotBlank` on the DTO and ignored by the service, so the client was required to send a value that did nothing. Changing the address that signs you in is a credential change, not a profile edit - it belongs with `/api/account`, behind re-authentication and a verification round, whenever it is built.

### Collecting the images nothing points at

A signed upload the browser abandons, and a photo that has been replaced, both leave an object in the bucket that nothing will ever ask for. `UploadSweeper` (`@Scheduled`, every 6 hours) deletes those objects and marks their rows `DELETED`: a `PENDING` row after `storage.pending-grace` (24h) and a `SUPERSEDED` one after `storage.superseded-grace` (1h, which must outlast `download-ttl` or a URL already handed out would break). `storage.sweep-batch` caps one run at 200 objects, so a backlog drains over several runs instead of one long one.

**Two orderings matter.** The object is deleted *before* the row is marked: interrupted in between, the next run deletes an object that is already gone, which the port treats as success — whereas marking first would leak the object for good, since nothing would look at that row again. And each row commits on its own, outside any shared transaction, so an unreachable object costs that object and not the run; the row keeps its status and is retried. This is why the sweep is its own component rather than a method on `UploadService`, whose other writes are one statement inside one transaction.

An `ATTACHED` row is never collected, so a live photo is never at risk: the group's column and the row's status change in the same transaction.

Unlike the rate limiter, this needs no seam for running more than one instance: two sweeps racing would delete the same objects and run the same idempotent update, which wastes bucket calls and breaks nothing.

### Filtering a list endpoint

`GET /api/groups/mine` is the first list endpoint that takes a query, and sets the shape for the rest. Three parameters, all optional, all narrowing the caller's **own** list - so filtering changes nothing about authorization:

| Parameter | Values | Meaning |
|---|---|---|
| `q` | up to `SEARCH_TEXT` (100) characters | matched case-insensitively against the group's name **and**, separately, its description |
| `role` | repeatable `GROUP_ADMIN` / `GROUP_MEMBER` | the roles to keep; naming neither or both is the whole list |
| `sort` | `NAME_ASC` (default), `NAME_DESC`, `JOINED_DESC`, `CREATED_DESC`, `MEMBERS_DESC` | the ordering, with name as every other one's tiebreak |

Four decisions worth keeping:

- **The parameters are an object, not loose `@RequestParam`s.** That is what makes an over-long `q` a 400 rather than a 500 - see **Input length bounds**. It also lets springdoc document the whole query from the DTO's own Javadoc, with no `@Parameter` annotations to drift.
- **The filter is its own component.** `MyGroupFilter` depends on nothing, so every ordering and every narrowing is provable without a mock, and `GroupService` keeps one job. Same reasoning as `UploadSweeper`: the work has a different shape from the service around it.
- **It runs in memory, deliberately.** The caller's whole list is already loaded because `memberCount` needs an aggregate per group, a user is in single-digit households, and `MEMBERS_DESC` sorts on a count that is not a column - no Spring Data `Sort` can express it. Java's `Collator` at `PRIMARY` strength also reproduces the frontend's accent-insensitive name compare, which `lower()` in Postgres would not. If groups-per-user ever stops being small, the narrowing moves into JPQL and only this one class changes.
- **Strict, not forgiving.** An unknown `sort` or an over-long `q` is a 400, because the frontend normalizes its own URL before sending: an invalid value arriving means a hand-edited URL or a broken client, and falling back silently would hide both.

The frontend holds the same query in its URL with its own vocabulary (`?show=admin`, `?sort=name-asc`) and maps it on the way out; its tokens are a frontend concern, and the enum names here are the contract.

Two things this does **not** add: pagination (the response is still a bare array, so a page would change the envelope for every existing caller) and a rate-limit tier of its own - a 300ms-debounced search sits well inside `api-per-user`'s 120/min.

### Naming a person inside a household

Every group-scoped write takes a **membership** uid - `assignedToUid` and `defaultAssigneeUid` on a
task, `memberUid` on the assignee PUT, `assignedToUid` on the board's filter - because
`task.assigned_to`, `task.created_by`, `task.default_assignee` and
`task_completion.attributed_to` are foreign keys to `group_member`, never to `user`. So the matching responses are keyed the same way, through `MemberSummaryResponse`
(`memberUid`, name, last name, picture): what a client reads off a task goes straight back into the
edit form, the assignee PUT and the "my chores" filter, with no lookup in between.

They used to publish `UserSummaryResponse`, whose uid is the **account's**. Nothing could be done
with it. A member cannot read another account - `GET /api/users/{uid}` is admin-or-self - and no
group-scoped write accepts one, so its only property was being globally stable, which let anyone
sharing a household correlate the same person across every household they are both in. It was
there because the mapper reached for the summary that already existed, not because anything
decided it.

- **`GroupResponse` and `MyGroupResponse` carry `myMemberUid`.** Without it membership-keying is
  worse than what it replaced: a client still could not answer "is this mine?" without reading the
  whole roster to find itself. It is null on `GroupResponse` when the caller is not a member.
- **`MemberSummaryResponse.from` goes through `UserSummaryResponse`** rather than beside it, so
  which of an account's two pictures a response publishes stays decided in `ProfilePhoto` alone.
- **The audit trail keeps the account.** `AuditLog` stores `group_member_id` *and* `actor_user_id`,
  because an account event - a login, a password change - happens in no household at all. That one
  is genuinely dual and stays as it is.
- **`GroupMemberResponse` still nests a `UserSummaryResponse`.** Its membership uid is already the
  top-level `uid`, so the nested account uid is redundant by the same argument, but Phase 1 shipped
  to the frontend against it. Tidying it is a breaking change to a live contract, not a free one.

### Reads stay permissive, writes do not

The soft-delete rule - a deleted row stops being reachable by uid - bites on **writes**. A read may
still answer, and in two places it deliberately does: a platform admin lists closed accounts through
`findAll`, so `getUserByUid` resolves one too, and a membership that ended is still fetched for the
member screen, because `date_left` and `removed_by` are the record of who removed whom and the
response exists to show it. `GroupMemberService` states the split in two comments sitting next to
each other, and that is the pattern to copy rather than re-derive.

What a write must never do is land on a closed row:

- **`updateUserRole` takes `findByUidAndIsActiveTrue`.** Granting a platform role to an account
  nobody can sign in to hands privilege to nothing, and leaves a role the trail cannot explain.
- **`addMember` admits an active account only**, on both its branches. Adding a closed one back
  undoes what `MembershipClosure` did on closure and leaves a household a member who can never
  answer - one who could then inherit the last admin's seat when the real admin leaves.
- **Somebody who left is readmitted on their original row**, not refused and not twinned. The
  unique `(user_id, group_id)` pair rules a second row out, so the old check - an unfiltered
  `isPresent()` answering "User is already a member of this group" - made a former member
  permanently unaddable, and said something false while doing it. `GroupService.rejoin` is the
  self-service half of the same act; the two differ only in the role they land on, a self-join
  forcing `GROUP_MEMBER` while an admin gives the role they asked for.
- **`downloadUrl` refuses a `DELETED` upload.** `UploadSweeper` deletes the object before marking
  the row, so signing for one hands out a URL that only 404s.

A finder's *name* is not the check. `findForUpdateByUid` carries `and t.isActive = true` inside its
`@Query`, so a sweep for "finders without `IsActiveTrue` in the name" reports it, and the three
honest call sites behind it, as holes. Read the query.

### Reaching a soft-deleted group

A soft delete has to make the row unreachable, not merely absent from its list. `GET /api/groups/mine` always filtered on the group's own `is_active`, so a deleted group vanished from the list correctly - but every by-uid path used the unfiltered `findByUid`, so a member could still read the group, **rename it**, list its members, rotate its invite code and sign new uploads against it. Fixed by routing every service lookup through `findByUidAndIsActiveTrue`.

Deleting a group then cascades, in one transaction: `GroupService.deleteGroup` deactivates the group, calls `GroupMemberService.deactivateAllForGroup` (every active membership → inactive, `date_left` stamped, one `MEMBER_REMOVED` audit entry each), and calls `UploadService.releaseGroupPhoto` before clearing `photo_uid`.

Five decisions worth keeping:

- **An attached photo must be released, not left attached.** `UploadSweeper` collects only `PENDING` and `SUPERSEDED` rows, so a deleted group's `ATTACHED` photo would be an object nothing ever collects - a permanent orphan in the bucket. The cascade also closes the read path for free: `UploadSecurity.mayRead` resolves through group membership, so a former member's signed URL dies with their membership.
- **The lookup is filtered in the services, not in `GroupSecurity`.** Authorization still resolves membership through the unfiltered lookup, so the `@PreAuthorize` passes and the service throws 404. If the security bean filtered instead, a member of a deleted group would get **403**, which says "not yours" about something that was theirs. A stranger still gets 403 and learns nothing about whether the group exists.
- **The cascade skips the last-admin guard.** `GroupMemberService.deactivate` refuses to deactivate a group's only admin, which is what keeps a living group governable. Reusing it here would make a single-admin group **undeletable**, so `deactivateAllForGroup` deliberately bypasses it - there is no group left to keep governable. A test pins this.
- **An inactive membership refuses writes but still reads.** `updateMemberRole` and `removeMember` resolve through an active-only lookup, so a left or removed membership is a **404** to both - before, a role change wrote `GROUP_ADMIN` onto a row nobody holds, and a second removal stamped a fresh `date_left` over the first and audited a second `MEMBER_REMOVED`. Reads stay permissive on purpose: the row carries `date_left` and `removed_by`, which is how the API answers who removed whom, so `getMember` keeps working after the member is gone.
- **Joining was already safe.** `joinByInviteCode` filtered on `is_active` from the start and answers the same way for an unknown and a deleted code, so a stale invite never resurrects a group.

### Closing an account

An account closes two ways - the subject through `POST /api/account/deactivate`, a platform admin through `DELETE /api/users/{uid}` - and both have to close the same things, because whatever one of them forgets is a hole only reachable the other way. Each sets `is_active=false`, releases the photo, **revokes every refresh token**, and ends the account's group memberships through `MembershipClosure.closeFor`. The admin path used to do none of the last two: the account renewed itself at the next refresh, and stayed on every roster as a current member.

**The invariant succession exists to protect:** *an active group always has at least one active admin whose account is live.* Nothing declared it before - it held only because `GroupMemberService`'s last-admin guard refuses to remove or demote a group's final admin, which is also why an active group could never reach zero members except through `deleteGroup`. Closing an account is the one thing that can break it, and does so without ever calling the guarded path.

- **The guard is skipped, not reused.** Refusing to close an account because its holder is some household's only admin would trap somebody in an account they are entitled to close - and on the admin path it would let a household veto a platform decision. So `closeFor` ends the memberships directly, the way `deactivateAllForGroup` does, and answers the invariant with succession instead of a refusal.
- **The longest-standing survivor inherits.** When the departure took the last admin, the oldest surviving membership (`dateJoined`, then id as the tiebreak) is promoted to `GROUP_ADMIN` - deterministic, so the same closure always picks the same heir and the choice cannot be steered by the order rows come back in. Audited `ROLE_CHANGED` with the role **shown**, exactly as an ordinary role change records it, and logged at INFO because it is an authorization-relevant change.
- **A household with nobody left is deleted.** Not left empty: an empty group still holds a live invite code, so whoever has it could join a group with no admin - unmanageable, unnameable, undeletable by anyone but platform staff. `closeFor` hands it to `GroupService.deleteGroup`, which already releases the photo and cascades.
- **Every departure is written before any household is repaired.** A succession check run inside the ending loop would still count the departing member as their group's admin, so the repair pass is separate. A test pins the ordering, because nothing about the code's shape forces it.
- **A dead admin is not an admin.** `findSurvivingMemberships` requires `user.isActive` as well as the membership's own flag, so a group whose only admin closed their account *before* this existed inherits a live one the next time anybody leaves. That is also why succession reads one query rather than reusing the role count.
- **Attribution follows who acted, not who left.** `removed_by` points at a *membership*, so the subject's own closure points the row at itself and audits `MEMBER_LEFT`, while an admin closure audits `MEMBER_REMOVED` and points at the admin's membership **of that group** - or leaves the column null when they are not in it. Same rule `removeMember` already applies; `DELETE /api/users/{uid}` threads the caller's id down for it.
- **Its own component.** `MembershipClosure` is not a method on `GroupMemberService` because repairing a household reaches `GroupService.deleteGroup`, and `GroupService` already depends on `GroupMemberService`. A separate bean keeps the dependency one-way.

The query is the one part unit tests cannot reach - a mocked repository never runs JPQL - so it is covered by startup validation plus a live run: self-deactivation and admin deletion both verified end to end against dev, including succession on pre-existing groups, the emptied-household delete, a revoked refresh token, and all three attribution shapes read back from the table.

### HTTP status codes

- `200` — success (GET, PUT, PATCH, DELETE, login)
- `201` — created (POST, register)
- `400` — validation failure (MethodArgumentNotValidException), malformed body (HttpMessageNotReadableException), bad param/enum type (MethodArgumentTypeMismatchException), or a write the database refused (DataIntegrityViolationException — the backstop under **Input length bounds**), or a request that is well-formed but unusable against stored state (`InvalidRequestException`, which carries an `ErrorCodes` value)
- `401` — unauthorized (missing/invalid token, bad credentials, deactivated account)
- `403` — authenticated but not authorized (AccessDeniedException from `@PreAuthorize`)
- `404` — ResourceNotFoundException, or an unknown route (NoResourceFoundException)
- `405` — wrong HTTP method on a known path (HttpRequestMethodNotSupportedException)
- `409` — DuplicateResourceException, or a violated domain invariant (BusinessRuleException)
- `500` — catch-all `@ExceptionHandler(Exception.class)` for anything unhandled; logs the stack trace (with requestId/userId) and returns a generic message — never leaks internal details

All error responses use the JSON `ApiResponse` envelope, never the Whitelabel HTML page: `ApiErrorController` (a custom `ErrorController`) renders any `/error` dispatch — including errors raised outside the MVC handler — as JSON, for every `Accept` header.

### Identifiers in URLs

- Entities with a `uid` (User, Group, Task, GroupMember, Upload, AuditLog, Category, Tag, TaskCompletion, Device) are addressed by `/{uid}`. A uid is an opaque external identifier; a PK belongs to a row never referenced outside the API. **Only Notification is still on its `Long` id**, and it goes with that phase.
- **The rule covers query parameters and response bodies, not just paths.** `?groupId=<pk>` on the old member endpoints was what forced `GroupResponse`, `MyGroupResponse`, `GroupMemberResponse` and `UserResponse` to publish their internal ids - all five were fixed together.
- **A subordinate row a client has to address gets a uid** rather than having its PK exposed: `group_member` gained one in V23, `category` and `tag` in V38, `task_completion` and `device` in V39.
- **Why the labels were rotated (V38).** They had been a deliberate exception, addressed by `id` with the household named by `groupUid`, and it did not hold up: a `TagResponse` is embedded in **every** task's response, so the most-read endpoint in the product handed a primary key to the frontend on every row, and `TaskResponse`, `TaskUpdateRequest` and the board's filters carried the same key in and out. A label is not a row a client names once - it is held, bookmarked, filtered by and sent back. The rotation took the whole surface at once (6 paths, both responses' identifier, 4 task-side fields, both authorization resolvers, the trail's references), because a half-rotated identifier is worse than either end of it.
- **Why the last two were rotated (V39).** "A row a client names once and forgets" was the standing excuse for both, and neither held. A history entry is the thing an undo button is wired to and the identifier every row of a chore's history carries, so the most-read list in the tasks feature published a PK per row. A device is a row the settings screen renames, logs out and removes - three writes, each by id. Both went with the labels' lesson applied: the whole surface at once, paths, responses, resolver and service alike.
- **A device is not addressed by `client_device_id`**, though it looks like a ready-made identifier. It is nullable (a push-only row has none), client-supplied, unique only per user, and the trust input behind `X-Device-Ip` - an address and a value we validate should not be the same string.
- **Two leaks went with it.** `DeviceResponse` was publishing `userId`, a raw PK, on an endpoint that is self-scoped by definition, and echoing back the push `deviceToken` the caller had just sent. Both dropped rather than rotated: neither had a reader.

**URI shape.** Two rules keep the surface predictable:
- **No path deeper than `collection/item/collection`.** `GET /api/groups/{uid}/members` is the limit; `/api/groups/{uid}/members/{memberUid}` is not. An item of a sub-collection is addressed at its own top-level collection instead.
- **Every controller owns one URI prefix.** `GroupMemberController` is `/api/group-members`, not a second controller mapped under `/api/groups`. The one place a resource appears under another is a *collection* that genuinely belongs to the parent, and it is served by the parent's controller — `GET /api/groups/{uid}/members` lives on `GroupController`.
The cost is that an item-level endpoint has no parent id in the path, so authorization resolves the parent from the item (`@groupSecurity.canManageMember(#memberUid)` loads the membership, reads its group, then checks the caller's role there) — one extra lookup, in exchange for URIs that stay flat as the domain grows.

**Reading what was deleted** — the same problem as former members, one entity further out. A category, a tag and a chore are all soft-deleted, the trail keeps their history, and a client reading that history has to be able to **name** them and to **offer them as a filter**. Those are two needs, and they are answered separately.

Naming is answered on the feed, by `entity.name` above: no lookup, so nothing has to return deleted rows for a name to appear. Offering them as a filter needs a list, and the shape depends on how big the list is:

| Collection | Shape | Why |
|---|---|---|
| Categories, tags | `?status=ALL` on `GET /api/groups/{uid}/categories` and `/tags` (`RecordStatus`: `ACTIVE` by default, `DELETED`, `ALL`) | A household has a dozen labels, so a client holds the whole list and reads a name straight off it |
| Chores | `GET /api/groups/{uid}/task-names?q=` - uid, name and `isActive`, searched, capped at 25, deleted ones included | Unbounded, so it cannot be held client-side; and it must not be the board |
| The board | unchanged, live chores only | A board is the household's work, and a deleted chore is not work |

Three things that decide this shape. **The board takes no deleted flag at all** - it was the obvious place and it is the wrong one: a deleted chore in a pager corrupts "page 3 of 7" with rows nobody can act on, and `TaskBoardSpecs.liveInGroup` combines the household and the active test in one predicate, so splitting it to make `is_active` optional puts the household's own scope one bug away from being droppable. **The picker searches rather than pages** - nobody clicks load-more through a dropdown to find "Dishes", they type three letters, so `q` narrows and a cap of 25 bounds it; a capped search result is not an unbounded list, which is why it answers a bare array rather than a page object. And **the household must constrain the query, not merely gate the call**: `searchNames` filters on `group.idGroup`, because a lookup that resolved a uid without it would be a name oracle for every household on the platform, readable by anyone with one membership anywhere.

The filter itself needed nothing: `AuditEntityRefs.resolveId` has always resolved an `entityRef` through the *unfiltered* uid lookups, deliberately, so picking a deleted chore already returns its trail. `TaskNameResponse` names nothing but the chore, so its finder is graph-free - and must stay that way, the picker being a read outside any transaction (`LazyFetchContractTest.choreNameFinder_staysLean`).

**Reading a group's former members** — a membership is deactivated rather than deleted, so a group keeps a row for everyone who was ever in it, and `GET /api/groups/{uid}/members?status=ALL` is how a client reaches them. It exists for one concrete need: the audit trail's `actorRef` filter takes a **user** uid and matches a departed actor perfectly well, but a client had no way to *list* the people who had left, so the picker was incomplete and a departed name cost one `GET /api/group-members/{uid}` per unresolved reference.

This adds **no disclosure**. `GET /api/group-members/{memberUid}` already served a departed membership to any current member - `canViewMember` resolves the target through the *unfiltered* `findByUid` and then checks the caller's active membership - and the trail already renders departed people, since an entry's `actor` is a `UserSummaryResponse` off `actor_user` with no active filter. `GroupMemberResponse` was already carrying `isActive`, `dateLeft` and `removedBy`, with `removedBy.user` in the finder's entity graph. The change removes an N+1 from a disclosure that existed; it does not create one.

Three things keep it honest, each with a test. The **gate does not move** (`hasRole('ADMIN') or @groupSecurity.isMember(#uid)`), and `isMember` resolves the caller's *active* membership, so `status=ALL` is not a way for a former member to keep reading a roster - verified live at **403 on all three statuses** for a non-admin who had left. The **group lookup stays first**, on `findByUidAndIsActiveTrue`: deleting a group deactivates every membership, so a `FORMER` read that reached past it would answer with the whole former household of a deleted group. And the **response gains no fields**, so no internal id appears and `UserSummaryResponse` still omits email and account state - a member who has since deactivated their account discloses nothing about that.

A finder per status rather than one unfiltered read narrowed in memory, which would load rows only to discard them. The list needs no paging and a client needs no de-duplication: `rejoin` reactivates the existing row under a unique `(user_id, group_id)`, so it is one row per person per group forever. Why a parameter and not a second route like `/all-members`: two routes for one resource mean two `@PreAuthorize` expressions that have to stay identical, and nothing fails when they drift.

## Security architecture

### Current state

Email/password and Google sign-in are both implemented. All endpoints except `/api/auth/**` require a valid JWT Bearer token. Two-factor (authenticator-app TOTP) can be enrolled at `/api/account/2fa` and **is enforced at sign-in**: login and Google sign-in return a challenge instead of tokens, and `POST /api/auth/2fa/verify` completes it.

### Row Level Security (Supabase)

Supabase auto-exposes every `public`-schema table through its PostgREST API using the public `anon` key. To close that path, **RLS is enabled on all tables** (V14 migration) with **no policies** — which denies all access to the `anon`/`authenticated` API roles. The Spring backend is unaffected because it connects as the table **owner**, and owners bypass RLS (we deliberately do *not* use `FORCE ROW LEVEL SECURITY`). All authorization stays in the service layer with our own JWT; we do not use Supabase Auth, so `auth.uid()` policies aren't applicable. **Every new table's migration must enable RLS** (see CLAUDE.md conventions).

### Token architecture (implemented)

**Access token (JWT)**:
- HMAC-SHA signed JWT with claims: `sub` (email), `userId` (internal PK), `uid` (public identifier), `role` (platform role), `iat`, `exp`
- Expiration: **15 minutes** (configurable via `jwt.expiration` in ms; dev profile overrides to 1 year for easier local testing, itself overridable via the `JWT_EXPIRATION` env var — e.g. set it low in Compose to exercise refresh/rotation)
- Secret: min 256 bits, configured per profile via `jwt.secret`
- Library: jjwt 0.13.0

**Stateless authentication**: the token carries everything needed to authenticate *and* authorize a request (identity + platform role), so `JwtAuthenticationFilter` builds an `AuthPrincipal` (record: `userId`, `uid`, `email`, `role`) straight from the claims with **no database load per request**. The trade-off is *bounded staleness*: a role change or account deactivation only takes effect at the next token **refresh**, so `RefreshTokenService.refresh` re-checks `is_active` (revokes all tokens + denies if deactivated) and re-reads the role into the new access token. The access-token TTL (15 min in prod) is that staleness window. Instant revocation would need a store-backed blocklist (e.g. Redis) — deliberately deferred.

**Why the token carries the internal PK.** The `userId` claim is an internal primary key, and everywhere else those are kept out of the API surface — so this is a decision, not an oversight. It is acceptable because the access token never reaches an untrusted holder: the web client is a BFF that seals both tokens inside an **encrypted** (JWE) httpOnly cookie, so the browser holds ciphertext it cannot read and only our own server opens it. The claim is what keeps `JwtAuthenticationFilter` free of a database load — without it `AuthPrincipal` could carry only the uid, and every service resolving an actor would need a `findByUid`, one query per request on paths that currently do none.
**The condition that reverses this:** a client that holds the access token directly — a native mobile app, or a browser SPA without the BFF — can read the claim, and then it should come out (resolving uid → id behind an immutable cache, since that mapping can never go stale). Until then the exposure is bounded, and note what makes it harmless: **no endpoint accepts a client-supplied user PK**, so learning one buys nothing. `/api/notifications?userId=` was the exception; it is gone, so the claim now buys nothing anywhere.

**Refresh token (opaque)**:
- 32-byte cryptographically random value (via `SecureRandom`), Base64url-encoded
- Stored in DB **SHA-256 hashed** (not plaintext) — raw token only sent to client
- Expiration: **14 days** (configurable via `jwt.refresh-expiration` in ms)
- **Single-use with rotation**: each refresh revokes the old token and issues a new pair
- Logout revokes **all** refresh tokens for the user
- Scheduled cleanup (`@Scheduled`, every 6 hours) purges expired and revoked tokens from DB (the other scheduled jobs: the password-reset token purge, the hourly two-factor challenge purge, `UploadSweeper`, `TaskMissSweeper`, `NotificationPurger` and `PushSubscriptionSweeper`)
- Entity: `RefreshToken` (table `refresh_token`, V13 migration)

### Client session architecture (decided)

The Spring API stays a **pure, stateless Bearer API for all clients** — it never issues cookies or handles CSRF. Each client stores tokens the way that's safe for its platform, and the browser-only cookie/CSRF concern is pushed to the web layer:

- **Web (Next.js)** — a **BFF (Backend-For-Frontend)**: the Next.js *server* logs in against Spring, holds the access + refresh tokens server-side, and hands the browser only an **httpOnly, Secure, SameSite cookie**. Browser JS never sees a JWT (immune to XSS token theft). Browser ↔ Next.js uses the cookie (+ CSRF token on mutations, `SameSite=Lax`); Next.js ↔ Spring uses `Authorization: Bearer` server-to-server. On refresh, the BFF gets the rotated pair from Spring and **re-writes the cookie** (persistent cookie ~ refresh TTL gives a rolling 14-day session; an absolute cap is a future hardening).
- **Mobile (React Native or Flutter)** — talks to Spring **directly** with `Authorization: Bearer`, storing tokens in **OS-backed secure storage** (iOS Keychain / Android Keystore — never AsyncStorage/SharedPreferences). On rotation it overwrites the stored tokens.

Rationale: mobile wants Bearer + secure device storage (cookies are unnatural on native), so making Spring cookie-based would burden mobile. Keeping Spring Bearer-only serves web (via BFF) and mobile (directly) from one unchanged API. This is why CSRF stays disabled on Spring — no browser talks to it directly.

### Request flow

0. `RequestLoggingFilter` (highest precedence, runs before the Spring Security chain) mints/adopts a `requestId`, puts request context into MDC, and logs a summary line on completion — so even 401s are logged and correlated
1. `JwtAuthenticationFilter` (runs before Spring's authorization check) extracts the Bearer token from the `Authorization` header
2. If valid: builds an `AuthPrincipal` from the token claims (no DB load) and places it into `SecurityContextHolder` with a `ROLE_<platform role>` authority
3. If missing/invalid: request continues as anonymous
4. `RateLimitFilter` (after the JWT filter) applies token-bucket limits — per-user **and** per-IP when authenticated, per-IP by tier otherwise (IP via `ClientIpResolver`, never `getRemoteAddr()`); over-limit → 429 + `Retry-After`
5. Spring's `authorizeHttpRequests` rules decide allow/deny based on whether SecurityContext has an authenticated principal
6. Denied requests → `JwtAuthenticationEntryPoint` returns 401 JSON matching `ApiResponse` envelope

### Security filter chain config

- CSRF disabled (stateless API, tokens in JSON body — will need revisiting if refresh tokens move to httpOnly cookies)
- Session policy: `STATELESS` (no server-side sessions)
- CORS: configurable origins (`cors.allowed-origins`), credentials enabled, `Authorization` + `Content-Type` headers
- Public paths: `/api/auth/**`, `/actuator/health`, `/error`
- All other paths: `authenticated()`
- Password encoding: BCrypt

### Password policy

Registration passwords are enforced by a custom Bean Validation constraint — `@ValidPassword` → `PasswordPolicyValidator` (`common/validation`) — on `RegisterRequest.password`. Rules: **8–64 characters**; at least one each of **uppercase, lowercase, digit, and a special** (any non-alphanumeric, so a space counts); and **not obviously guessable** (a short common-password list, seen through lowercasing, leet-substitution, a stripped trailing digit/symbol tail, all-same-character, and consecutive runs). Enforced **only at register** — login and Google provisioning are untouched (no lockouts, no policy leak on login). Empty/missing password is part of the same constraint (no separate `@NotBlank`), so one constraint owns the whole policy.

**Messages are deliberately descriptive** (per-rule 400s, e.g. "Add a number."), not generic: the policy isn't a secret, a policy miss is a client 400 not a server error, and the mobile client (direct Bearer, no BFF) needs the specific message to tell the user what to fix.

**It is a 1:1 mirror of the frontend** (`tasklean-fe/src/lib/validation/password/policy.ts` + `rules.ts`) — same rules, messages, and check order, reporting only the first failing rule. The frontend is the UX layer; the backend is the real boundary (the API can be called directly). The two are kept honest by **shared contract vectors**: `src/test/resources/password-policy-vectors.json` (canonical here, mirrored in the FE) lists `(password → expected message)` cases both suites run (`PasswordPolicyContractTest`), so drift fails on whichever side changed. Change the policy → edit both implementations and the vectors.

**Alternatives considered:** [Passay](https://www.passay.org) (the standard Java password-policy library) and Spring Security 6.3's `CompromisedPasswordChecker` / `HaveIBeenPwnedRestApiPasswordChecker`. Hand-porting won because the requirement was byte-identical parity with the FE's wording — Passay would need a custom message resolver and custom dictionary/sequence rules to match, adding moving parts and divergence risk. `CompromisedPasswordChecker` is the clean built-in for the (still-open) real breached-password check.

**Caveats (both intentional, matching the FE):** BCrypt truncates at 72 bytes, so a 64-character *multibyte* password is effectively capped (still strong — not a hole); and `[A-Z]`/`[a-z]` are ASCII-only, so an all-non-Latin password is nudged to "add a letter."

### Input length bounds

Every string field a caller can send to an auth endpoint carries a `@Size`, and the maximums live in one place: `common/validation/FieldLimits`. Domain requests are being brought under the same rule as each feature phase reaches them — `GroupRequest` and `GroupMemberRequest` are done (`GROUP_NAME`, `DESCRIPTION`, `PHOTO_URL`, `UID`); the remaining domain DTOs still rely on the backstop below. Most are a column width, so the point is *where* an over-long value is refused. Without a bound it reaches Postgres, which rejects it as error 22001 — a `DataIntegrityViolationException` with no handler of its own, so a 101-character first name came back as a **500 with a stack trace**, not a 400. The frontend did not catch it either: its name rules have no maximum, so the request went out.

- **Two password tiers, deliberately different.** `PASSWORD` (64) is the policy's own maximum and applies to a password being *chosen* — it is what `@ValidPassword` enforces. `PASSWORD_INPUT` (256) applies to a password only ever checked against a stored hash (login, re-authentication): re-authentication must not reject a password that predates the policy, and BCrypt reads no more than 72 bytes of it anyway. The frontend draws the same line (`passwordRule` vs `anyPasswordRule`).
- **`EMAIL` is 254**, RFC 5321's limit and the number the frontend's own rule uses, which sits inside the 255-character column.
- **`@Size(min = 1, ...)` is paired with every `@NotBlank`.** `@Size`'s default minimum is 0, and springdoc writes it over the `minLength: 1` that `@NotBlank` puts in the spec — so a bare `@Size(max = ...)` quietly documents an empty string as acceptable. Optional fields (`middleName`, the re-authentication passwords, the second-factor codes) keep a bare maximum and a `minLength` of 0, which is what they mean.
- **A bound on a query parameter needs the parameter to be an object.** `@Validated` + `@Size` on a bare `@RequestParam` throws `ConstraintViolationException`, which `GlobalExceptionHandler` has no handler for — a 500 for what is plainly a 400. Binding the parameters into a request object and marking it `@Valid` throws `MethodArgumentNotValidException` instead, which is already a 400. `MyGroupFilterRequest` is the first of these, bounding its search text by `SEARCH_TEXT` (100, mirroring the frontend's own `QUERY_MAX_LENGTH`).
- **What Google sends is clamped, not refused.** `given_name`, `family_name` and `picture` go straight into bounded columns, and the account holder edits that profile, so `GoogleOAuthService` clips them to the column width — being unable to sign in at all is worse than a trimmed name. Same reasoning as the user-agent in `RequestContext`.
- **A backstop for everything still unbounded**: `DataIntegrityViolationException` maps to a generic 400 rather than falling through to the catch-all, so a field no `@Size` covers yet fails as a bad request. The message stays generic because naming the constraint would reveal whether an address already has an account, and the log line carries **only the SQL state** — a unique-violation message quotes the offending value, which on these tables is PII.
- **The rule is enforced by a test, not by memory.** `AuthRequestLimitsTest` scans every `*Request` class under `com.tasklean.api.auth` by reflection and fails if a string field has neither `@Size` nor `@ValidPassword`, so a field added later cannot arrive unbounded.
- **Not covered: the size of the body itself.** There is no cap on a JSON request body — Tomcat's form-post limit does not apply to `application/json`, so a multi-megabyte body is still parsed in full, bounded only by the per-IP rate limit. `@Size` cannot help there: Bean Validation runs every constraint on a field, so `@Email` still sees the whole oversized string. Capping it needs a filter (or the edge) and is deliberately left for later.

### Rate limiting

Token-bucket rate limiting (Bucket4j) in `RateLimitFilter`, added to the security chain right after `JwtAuthenticationFilter` so it can key by user id. In-memory (Caffeine) — fine for a single instance; the `BucketRegistry` interface is the seam to swap in Redis if the app ever runs more than one instance.

- **Keying:** an **authenticated** request must pass **both** a per-user bucket and a per-IP bucket; an **unauthenticated** request is limited per IP by the endpoint's tier.
- **Tiers** (`ratelimit.*` in `RateLimitProperties`, overridable per env): auth 10/min, register 5/hour, refresh 20/min, forgot-password 5/hour, reset-password 10/min, two-factor verify 10/min, api 120/min per user + 300/min per IP, join 10/hour per user, upload 20/hour per user, notification-summary 30/min per user. The upload tier is additive and sits on the exact path `/api/uploads`, so asking for signatures is quotaed while reading images back — `/{uid}` and `/batch` alike — stays on the api tiers, one screen reading many. **That exact match is load-bearing**: widened to a prefix it would cap image reads at twenty an hour. The two-factor tier is keyed by IP and caps code guessing across fresh challenges; the 5-attempt cap only covers one challenge.
- **The notification-summary tier is additive too**, and it exists because that endpoint is *polled* rather than clicked: at a 30-second cadence it would quietly spend a share of the api tier that a whole screen's worth of reads also needs. Sized to the cadence with headroom, not to a user's patience. It sits inside the `userId != null` branch, which returns before the path checks below it - a tier placed with those would be dead code.
- **The nudge tiers are additive, and there are two of them** - `nudge` per caller (10/h) and `nudgeTask` per caller-and-task (1/h), checked in that order. The second *is* the cooldown rather than an abuse limit, which is why its capacity is 1 and why a nudge is not stored anywhere. Per task alone would bound nothing, a group with fifty tasks being fifty nudges at one member; the broader one first also stops a caller minting a bucket per invented uid in a registry that evicts by size as well as by time. `nudgeTask` is the one tier keyed on **part** of the path rather than a whole one.
- **The join tier is additive, not alternative.** `POST /api/groups/join` is authenticated, so it passes the per-user and per-IP api buckets *and* its own tighter `join` bucket. Every other tier replaces the default; this one stacks, so a guessable 8-character invite code keeps the general api protections as well.
- **Client IP** comes from `ClientIpResolver`, not `getRemoteAddr()`. Behind Cloudflare the socket address is an edge node shared by unrelated users and rotating per connection, so keying on it made one abuser's quota everybody's: a single attacker could exhaust the 10/min `auth` tier for every user at once. The resolver yields the end user's address for our own frontend's traffic and the caller's own address for anyone else — see **Client IP resolution**.
- **Rejection:** 429 with a `Retry-After` header and the JSON `ApiResponse` envelope (written directly — filters run before Spring MVC). Skips `/actuator/**` and `/error`; disable entirely with `ratelimit.enabled=false`.
- **Deferred (seams, not built):** a Redis-backed store (only if >1 instance) and a Cloudflare edge layer (volumetric DDoS shield). Per-account buckets on login and forgot-password are the natural next control, since an attacker can rotate IPs but not the victim's email.

### Client IP resolution

`common/web/ClientIpResolver` is the single place the end user's IP is determined, for two consumers with different needs: attribution (the audit trail, new-sign-in emails) wants *who acted*; `RateLimitFilter` wants a key *the caller cannot choose*. It returns both the address and whether it came from a trusted hop.

Browsers never reach the API directly — the Next.js BFF calls it server-to-server — and Render fronts both services with Cloudflare. So `getRemoteAddr()` (with `server.request.header.forwarded.strategy=web-server`, which resolves the *immediate* caller) is a Cloudflare edge address, never the user. The BFF therefore reads `CF-Connecting-IP` off the browser's request and forwards it as `X-Device-Ip`.

Any caller can send that header, so it is honoured only when `X-Internal-Hop` carries a configured `BFF_HOP_SECRETS` value — possession proves the request came from our own frontend. Without that gate a `curl` loop rotating `X-Device-Ip` would mint a fresh bucket per request and there would be no rate limit at all.

| Condition | IP | `trustedHop` |
| --- | --- | --- |
| `X-Internal-Hop` matches a secret **and** `X-Device-Ip` is a valid IP literal | `X-Device-Ip` | `true` |
| else `CF-Connecting-IP` is a valid IP literal (a direct caller — Cloudflare sets it from the TCP peer, so it is unforgeable) | `CF-Connecting-IP` | `false` |
| else | `getRemoteAddr()` | `false` |

- **Validation** uses Guava `InetAddresses.isInetAddress` — literal-only, so a crafted value can never reach a DNS resolver (`InetAddress.getByName` would have). Plus a 45-character cap, which is both the longest valid IPv6 literal and the `ip_address` column width on `device` and `audit_log`, so a client-supplied value cannot fail an insert. Anything else falls to the next rung.
- **Secrets are a comma-separated list** so rotation is possible: add the new value, switch the frontend, drop the old. Entries under 32 characters fail at startup. Empty means no caller is ever trusted — the safe degradation, and the dev default.
- **Throttling keys narrow IPv6 to its /64** (`throttleKey`), since one user is routinely handed a whole /64 and would otherwise rotate inside it for free. Storage keeps the exact address.
- **Two deliberate warnings:** a present-but-unmatched `X-Internal-Hop` (a rotation gone wrong, or probing), and a trusted hop that sent no usable `X-Device-Ip` (a frontend bug that silently collapses every user into one bucket). Neither ever logs the secret.
- **Nothing depends on the undocumented `CF-*` passthrough.** If that header never arrives, rung two is skipped and behaviour is the pre-change behaviour.

`RequestContext` exposes the result two ways, and the difference is load-bearing:

| | Returns | Used by |
| --- | --- | --- |
| `clientIp()` | the best address available, whatever its provenance | the audit trail, new-sign-in emails, a brand-new `device` row |
| `trustedClientIp()` | the address **only** when a trusted hop vouched for it, else `null` | every write that would *overwrite* a stored address |

No rung is forgeable — Cloudflare sets rung two, rung three is the socket — so the distinction is about **accuracy**, not spoofing. Untrusted BFF traffic resolves to the frontend's own egress address, so overwriting a real user address with it would put infrastructure's location on the devices screen. Hence: write anything on create (nothing better exists, and the new-sign-in email reads it), overwrite only what a trusted hop vouches for. A future native client calling the API directly is untrusted yet does send the user's own address, so that condition has to widen when one ships.

### Auth endpoints

| Endpoint | Status | Response |
|---|---|---|
| `POST /api/auth/register` | 201 | Neutral message echoing only the email, no tokens/uid/name (identical whether or not the email exists — enumeration-safe) |
| `POST /api/auth/login` | 200 | Access JWT + refresh token + user info (rejects unverified users) |
| `POST /api/auth/verify-email` | 200 | Access JWT + refresh token + user info (on valid code) |
| `POST /api/auth/resend-verification` | 200 | Generic success message (enumeration-safe, always 200) |
| `POST /api/auth/forgot-password` | 200 | Neutral message — emails a reset link if the account exists (enumeration-safe, always 200) |
| `POST /api/auth/reset-password` | 200 | Sets the new password from a valid token; revokes all sessions (then sign in again) |
| `POST /api/auth/refresh` | 200 | New access JWT + new refresh token (rotates old refresh token; keeps the same device) |
| `POST /api/auth/logout` | 200 | "Logged out successfully" (revokes the current device's refresh tokens — per-device) |
| `POST /api/auth/logout-all` | 200 | "Logged out of all sessions" (revokes every refresh token for the user the token identifies) |
| `POST /api/auth/google` | 200 | Access JWT + refresh token + user info (verifies a Google ID token; provisions or links the account) |
| `POST /api/auth/2fa/verify` | 200 | Completes a challenged sign-in: challenge token + authenticator or recovery code → access JWT + refresh token (401 for a wrong code, an expired/spent challenge, or 5 failed attempts) |

### Account (settings) endpoints

Authenticated, self-scoped (`AccountController` at `/api/account`, caller from the JWT — not public, so bearer is required).

| Endpoint | Status | Response |
|---|---|---|
| `POST /api/account/change-password` | 200 | Verifies the current password and, while two-factor is on, a second-factor code; sets the new one, rotates sessions (revoke all, keep current device); returns a fresh access + refresh pair |
| `POST /api/account/set-password` | 200 | Sets a password on a Google-only account (none yet); needs a second-factor code while two-factor is on; same session rotation + new tokens |
| `GET /api/account/connected-accounts` | 200 | `{passwordSet, googleLinked}` |
| `POST /api/account/connected-accounts/google` | 200 | Links Google (verified token; refused if already linked, the Google email differs from the account email, or the Google account belongs to another user) |
| `DELETE /api/account/connected-accounts/google` | 200 | Unlinks Google (refused if no password is set — would leave no way to sign in) |
| `POST /api/account/deactivate` | 200 | Soft-deletes the account + revokes all sessions; a password account must confirm its password, a Google-only account is confirmed by the session, and either must add a second-factor code while two-factor is on |
| `GET /api/account/2fa` | 200 | `{enabled, pendingSetup, confirmedAt, recoveryCodesRemaining}` |
| `POST /api/account/2fa/setup` | 200 | `{secret, otpauthUri}` for the authenticator app; stores the secret unconfirmed (409 if two-factor is already on) |
| `POST /api/account/2fa/enable` | 200 | Confirms setup with a code → 10 one-time recovery codes + a fresh access/refresh pair (all other sessions revoked) |
| `POST /api/account/2fa/disable` | 200 | Removes the factor + every recovery code; returns a fresh pair (other sessions revoked) |
| `POST /api/account/2fa/recovery-codes` | 200 | 10 new recovery codes, invalidating the previous set; sessions untouched |

### Authentication flows

Every public flow below is **enumeration-safe**: the response does not differ by whether the address exists.

**Email registration** - validate (`@Email`, `@ValidPassword`, `@NotBlank` names), then look up the email.
- **Already exists**: email the owner an "account already exists" notice and return the **same neutral response** - no create, no 409.
- **New**: BCrypt the password, create the user with a random uid, send a 6-digit code (5-minute expiry).
- Either way the response is `AuthResponse.registrationPending(email)` - the email and a neutral message, no JWT, uid or name.
- The verification email carries a prefilled link `${APP_BASE_URL}/verify-email?email=&code=` plus the raw code as a fallback. **Nothing verifies on GET**, so a mail scanner's prefetch cannot spend the single-use code; the link only lands on the FE page.

**Email verification** - find by email filtering out the already-verified, match a non-expired code, set `is_email_verified`, delete the user's codes, send the welcome, issue a JWT. Every failure (unknown email, already verified, wrong or expired code) returns the same generic "Invalid email or code".

**Resend verification** - sends a new code when the account exists and is unverified, and always answers 200 with the same generic message.

**Forgot password** - unknown or deactivated is a **silent no-op**; a Google-only account gets a "you use Google" email; a password account gets a single-use token (256-bit random, stored SHA-256-hashed via `SecureTokens`, 15-minute expiry, prior tokens invalidated) emailed as `${APP_BASE_URL}/reset-password?token=`. Always the same neutral 200, and rate-limited per IP against email-bombing.

**Reset password** - look the token up **by its hash** (unused, unexpired) → set the new password → **mark the email verified**, mailbox control being proven → mark the token used → **revoke every refresh token** → email a notice → audit `PASSWORD_RESET`. No JWT is issued; the user signs in again. Invalid, used and expired all answer generically.

**Email login**

- Find by email (generic 401 if absent) → **verify the password first** (generic 401 if wrong, or if the account is OAuth-only with no hash) → *only then* surface account state: `is_active` (401, `ACCOUNT_DEACTIVATED`) then `is_email_verified` (401, `EMAIL_NOT_VERIFIED`) → issue the access JWT + refresh token.
- **Checking the password before revealing any state** is what keeps a wrong guess indistinguishable from an unknown email, while the verify-prompt still reaches a legitimate user who proved ownership.
- An account with **both** a password and a linked `google_sub` signs in either way.

**Token refresh** - hash the incoming token → find a non-revoked match → expired revokes it and 401s → inactive revokes **all** the user's tokens and 401s → revoke the old → issue a new access JWT carrying the **current** role + a new refresh token. **This is the point where a deactivation or role change made mid-session takes effect.**

**Logout** - per-device revokes every refresh token on *that token's* device (a legacy token with no device revokes only itself); `/api/auth/logout-all` is the same lookup revoking every token for the user.

**Sessions and devices** - a sign-in is a `device` row plus its live refresh token.

- `DeviceService.resolveLoginDevice` finds-or-creates by the `X-Device-Id` header, naming the device from the user-agent via `UserAgentParser`. Rotation reissues on the same device, so the session identity survives.
- Rotation also calls `DeviceService.recordActivity`, the **single writer** of device activity: it advances `last_used` and refreshes `ip_address` only when the hop is trusted, so an address cannot sit on a network the user has left while the timestamp keeps moving. Both writes live in one method precisely so they cannot drift apart again. The address is therefore at most one access-token lifetime of *activity* stale - an idle session does not rotate and reports neither new time nor new place.
- A first sign-in on an unseen `(user, device)` emails an alert, keyed on device/UA rather than IP to avoid mobile-IP noise. It is **not** suppressed for a brand-new account, despite meaning three emails in the first minute: "the user has no other active devices" is also true right after `DELETE /api/devices`, so suppressing on device state would go quiet exactly when somebody wipes their sessions over a suspected compromise.
- **Removal is final, and a return counts as new.** `deleteMyDevice` soft-deletes and revokes that device's tokens, but the login lookup is by `(user_id, client_device_id)` and deliberately ignores `is_active`, that pair being unique - a removed device must reuse its row rather than get a second. So a row found inactive is treated as **newly seen**: `isNew` is true, the only input `createRefreshToken` reads, so the return alerts and audits exactly like a first sighting. It also resets `device_name` from the user-agent, a device the user deliberately removed not deserving the name they gave it; an ordinary re-login keeps a rename. `date_created` is left alone, so the column means first-ever sighting. `logoutMyDevice` does **not** deactivate - revoking a session leaves a known device known, so a re-login after it is correctly quiet.
- **Client headers are bounded at the `RequestContext` boundary**, each to its column, so an oversized header cannot fail an insert. `X-Device-User-Agent` is **truncated** to 512, the browser and OS tokens sitting at the front so a clipped value still names the device; `X-Device-Id` over 255 is **rejected**, being an identity key and half of a unique index - clipping it would fold two devices onto one row, and the login then simply has no device. `X-Device-Ip` is validated separately (see **Client IP resolution**).
- The Next.js BFF forwards `X-Device-Id`, `X-Device-User-Agent` (the real browser UA, the transport one being the BFF's), `X-Device-Ip` (from `CF-Connecting-IP`) and `X-Internal-Hop` on login/google/verify/refresh. A login with no device id is degraded but allowed: no device, no alert. The caller manages devices through the self-scoped `/api/devices` endpoints.

**Two-factor at sign-in**

- With a confirmed factor, the password and Google paths stop short of issuing tokens: `TwoFactorChallengeService.challenge` drops any earlier pending challenge, stores a new one (opaque 256-bit token, SHA-256 hashed, 5-minute TTL) and returns `{twoFactorRequired: true, challengeToken}` - no tokens, no profile fields and **no `LOGIN` entry**, nobody being signed in yet.
- `POST /api/auth/2fa/verify` rejects an unknown, expired, spent or out-of-attempts challenge with **one generic message**, re-checks `is_active` (the account may have been deactivated since the password step), re-reads the factor (two-factor turned off meanwhile invalidates the challenge), and spends the code through `TwoFactorService.consumeCode`.
- A wrong code increments `attempts` (cap 5), audits `LOGIN_FAILED` and 401s. Success consumes the challenge, issues the pair - which creates the device row and any new-sign-in alert - audits `LOGIN`, and emails the owner if a recovery code was used.
- **The challenge is deliberately not a JWT**: `JwtAuthenticationFilter` accepts any validly-signed token and defaults a missing role claim to `USER`, so a purpose-scoped JWT would authenticate as a full session.
- `verify` is **not** `@Transactional`, so the attempt counter and `LOGIN_FAILED` survive the throw - which is why the challenge lookup fetches its user via `@EntityGraph`.
- **Token refresh is not gated** - it is already past the factor.

**Google sign-in** - the client runs Google Sign-In and posts the **ID token** plus the raw per-login nonce secret `N` to `POST /api/auth/google`.

- `GoogleIdTokenVerifier` validates signature (JWKS), issuer, expiry and audience (`google.client-id`).
- **The OIDC nonce** must satisfy `token.nonce == lowercaseHex(SHA-256(N))`, binding the token to this login (anti-replay, OIDC §3.2.2.1/§16.11). Mismatch or missing is a generic 401.
- `email_verified` is required (401 otherwise).
- Then resolve: `google_sub` matches → log in; the email matches → **link** Google to the existing password account and mark it verified; no match → **provision** a new already-verified, password-less account and welcome it.
- Deactivated is a 401 with a `LOGIN_FAILED` entry; success writes `LOGIN` (returning or linked) or `REGISTER` (new). The backend needs only the client id - no client secret is used.

**Welcome email** - sent from exactly the two places a registration completes: `verifyEmail` and `createGoogleUser`, both just before the token issue so the welcome arrives ahead of the new-sign-in alert. It is deliberately **not** keyed on the address becoming verified, which would also fire when Google linking or a password reset flips `is_email_verified` on an existing account - neither creates an account, and the reset sends its own notice. The two senders are mutually exclusive (a Google account is created verified and so can never reach `verifyEmail`, which filters on unverified), so one welcome per account falls out of where the calls live rather than out of a flag. Accepted cost: an account that registers with a password, never enters its code, then signs in with Google is never welcomed.

**Account settings** - self-service on `/api/account`, the caller from the JWT.

- **Every action that replaces or removes a credential - change password, set password, deactivate - also requires a current second-factor code while two-factor is on**, through `TwoFactorService.requireSecondFactorIfEnabled`, a no-op for an account without one (an unconfirmed enrollment included, or a user mid-setup could not change their own password). It is checked *after* the password, so a wrong password never reveals whether two-factor is on, and *before* any write. This closes the case where a stolen session plus a known password was enough: without it an attacker could change the password and be left holding the only live session. The emailed reset is deliberately **not** covered - it has no session and no current password, so it needs its own design.
- **Change password**: verify the current one (409 if the account has none - set instead; 401 if wrong) → set the new → **revoke every session, then reissue the current device** a fresh pair, so this device stays signed in while others must re-authenticate → email → audit `PASSWORD_CHANGED`.
- **Set password** (Google-only account): the same rotation and tokens → email → audit `PASSWORD_SET`.
- **Connected accounts**: `GET` returns `{passwordSet, googleLinked}`. **Link** verifies a Google ID token (`GoogleOAuthService.verifyLinkToken`, mutating nothing) then refuses if Google is already linked, the Google-verified email differs from the account email, or the subject belongs to another user; else sets `google_sub`, emails, audits `GOOGLE_LINKED`. **Unlink** clears it but is **refused when no password is set** (lockout guard), emails, audits `GOOGLE_UNLINKED`.
- **Deactivate**: a password account re-authenticates with its password, a Google-only one is confirmed by the session alone → `is_active=false` → revoke all sessions → email → audit `ACCOUNT_DELETED`.
- Self-service deactivation lives here, not under the SUPER_ADMIN-only `DELETE /api/users/{uid}`, but **the two must close the same things**: `UserService.deleteUser` also releases the photo, ends the memberships and revokes every session, an account left holding live refresh tokens being only deleted until the next refresh and one left in its households still reading as a current member. See **Closing an account**. It does not re-authenticate, the caller not being the subject, and it reads through the filtered finder, so deleting twice is a 404 rather than a second `ACCOUNT_DELETED` on the trail.

**Two-factor enrollment** - authenticator TOTP on `/api/account/2fa`, caller from the JWT.

- **Setup**: re-authenticate (password when the account has one, the session alone for Google-only, as with deactivation) → refuse if already on (409) → `TwoFactorProvider.enroll` → store the secret **encrypted and unconfirmed** (`is_enabled=false`) and return `{secret, otpauthUri}`. Re-running setup replaces an abandoned attempt, so nothing stale survives.
- **Enable**: verify a code against the pending secret (401 if wrong; no recovery codes exist until this succeeds) → `is_enabled=true`, `confirmed_at`, and `last_used_step` set to the confirming code's step **so it cannot be replayed later** → issue 10 recovery codes (stored SHA-256, returned once) → revoke all sessions and reissue this device → email → audit `TWO_FACTOR_ENABLED`.
- **Disable**: password + a current authenticator *or* recovery code → **delete the factor row and all codes**, the credential tables having no `is_active` and a dead secret at rest being worse → rotate sessions → email → audit `TWO_FACTOR_DISABLED`.
- **Regenerate recovery codes**: the same confirmation, replaces the whole set, **leaves sessions alone** → email → audit `RECOVERY_CODES_REGENERATED`.
- **All code checking goes through `TwoFactorService.consumeCode`, which spends what it accepts** (`requireSecondFactorIfEnabled` is the second public entry point onto it, for callers that must not know how a factor is stored): an authenticator code at or below `last_used_step` is rejected as a replay, and a recovery code is marked used and audited `TWO_FACTOR_RECOVERY_USED`.
- Recovery codes are 10 × 8 characters from a no-look-alike alphabet, shown as `abcd-efgh` but hashed separator-free and lowercase, so any formatting the user types matches.
- A wrong code answers **401**, like a wrong current password - a client must not read it as an expired session.

**Staging/prod checklist** (all config, not code)

- `GOOGLE_CLIENT_ID` on the backend **exactly matches** the Client ID the frontend's button uses - a mismatch fails on token audience.
- The frontend's deployed origin is listed under **Authorized JavaScript origins** on that OAuth client.
- The consent screen is **published**, or the tester's account is whitelisted.
- Debug a token's `aud`/`email_verified` out-of-band with `https://oauth2.googleapis.com/tokeninfo?id_token=<token>`.

### Still to implement

- **Mobile Google login**: when native apps are added, each gets its own OAuth client id — widen the audience list in `GoogleOAuthConfig`. Use the system browser + PKCE (AppAuth), not an embedded webview (OWASP/IETF standard for native OAuth).
- Web-side httpOnly cookies live in the **Next.js BFF**, not Spring (see *Client session architecture* above) — no Spring change needed; the JSON-body token response is what the BFF/mobile consume.

### Authorization model

Two independent role systems, enforced declaratively with Spring method security (`@EnableMethodSecurity`):

**Platform role** (`User.role`: `SUPER_ADMIN` / `ADMIN` / `USER`) — global, carried in the JWT, checked with `@PreAuthorize("hasRole(...)")`. A `RoleHierarchy` bean makes `SUPER_ADMIN → ADMIN → USER` (a higher role satisfies any lower `hasRole` check).
- **SUPER_ADMIN**: full platform access, including changing platform roles (`PUT /api/users/{uid}/role`).
- **ADMIN**: support/staff — read across the platform (e.g. list all users); no destructive or role-granting actions.
- **USER**: own data + the groups they belong to.
- Self-access (a user acting on their own account) is expressed with the `@accountSecurity.isSelf(#uid)` bean, e.g. `@PreAuthorize("hasRole('SUPER_ADMIN') or @accountSecurity.isSelf(#uid)")` on update/delete.

**Group role** (`GroupMember.role`: `GROUP_ADMIN` / `GROUP_MEMBER`) — relationship-based, resolved per-request against the target group by the `@groupSecurity` bean (`isMember`/`isAdmin` by group UID, `isMemberOfGroup`/`isAdminOfGroup` by id, and `canViewMember`/`canManageMember`/`isSelfMember` by **membership UID** — these resolve the membership, read its group, and then ask the same question as the group-scoped checks). `isSelfMember` is what lets a plain member delete their own membership, which is how leaving a group shares an endpoint with being removed from one.

- **GROUP_ADMIN**: edit group, invite/remove members, change roles, rotate the invite code, manage categories and tags.
- **GROUP_MEMBER**: create/edit/delete own tasks, complete tasks, view group content, leave the group.
- The **creator of a group becomes its first `GROUP_ADMIN`** automatically (`GroupService.createGroup`).
- **Last-admin protection**: a group must keep ≥1 active `GROUP_ADMIN` — demoting or removing the last one is rejected with 409 (`BusinessRuleException`).
- **The invite code is admin-only.** Inviting is a `GROUP_ADMIN` power, so the code is returned only to an admin of that group: `GroupResponse.from(group)` omits it and `GroupResponse.withInviteCode(group)` includes it, making the exposure an explicit decision at each call site. A plain member gets `inviteCode: null` from `GET /api/groups/{uid}` and `GET /api/groups/mine`; the platform-admin listing `GET /api/groups` omits it too, since support staff have no reason to hold join codes.
- **Joining is self-service and audited.** `POST /api/groups/join` needs only authentication — holding a valid code *is* the authorization. It writes a `MEMBER_ADDED` audit entry, refuses a second join with 409, and returns the same 404 for an unknown code as for a soft-deleted group's code, so a redeemer cannot probe for codes that once existed. A user who previously left has their existing membership **reactivated** (the unique `(user_id, group_id)` constraint allows only one row) and comes back as a `GROUP_MEMBER` — rejoining never restores an admin role held before leaving, since a public code must not grant `GROUP_ADMIN`.
- **Rotation is the only revocation.** `POST /api/groups/{uid}/invite-code` issues a new code and invalidates the old one. It is immediate and total: outstanding legitimate invites die alongside a leaked code, because one code serves every invite. Per-invite expiring tokens would fix that properly and remain deferred.

**A task** is authorized through its household by the `@taskSecurity` bean, which resolves the group behind the task and then asks `@groupSecurity` about it. `canView` is membership; `canEdit` (edit, archive, delete) is **the author or a group admin** - a household needs somebody able to tidy up after a member who lost interest in a chore they created. Authorship is compared as membership ids via `GroupSecurity.callersMembershipId`, because a resolver runs before the call with no session open: an id off a lazy association is served by the proxy, while a hop to the user behind it would throw. Its lookup stays **unfiltered**, so a soft-deleted task resolves here and the service answers 404 while an outsider still gets 403 - collapsing the two would tell a stranger which uids exist.

**A category and a tag** are authorized by `@categorySecurity` and `@tagSecurity`, the same shape as `@taskSecurity` but resolving the household from a row addressed by **id** rather than a uid. Both expose `canView` (membership) and `canManage` (group admin), and the pair differ in who may write: a category is the household's filing system, so a group admin owns every field of it, while a tag is a member's label - **any member adds one and may set its colour**, and only renaming or deleting it needs the admin. That last split is per field of the body, so `canView` gates the tag's PUT and `TagService` refuses the rename itself (see **Who may rename a tag**). Both lookups stay unfiltered for the usual reason - a deleted label resolves here so the service answers 404 while an outsider still gets 403. Neither admits a platform ADMIN, and neither does the group endpoint listing them.

**Uploaded images** are authorized through whatever they belong to, never on their own, by the `@uploadSecurity` bean. `mayCreate` switches on the purpose — a group photo needs that group's admin, because changing a household's picture is a group-admin act and signing for one must not be easier than doing it; a `USER_PHOTO` must name the caller's **own** uid, since nobody uploads a picture onto somebody else's profile whatever their group role. `mayRead` is split by state: while an upload is `PENDING` it is not attached to anything, so group membership cannot stand in for ownership and only the requester may read it; once `ATTACHED` it follows the thing it hangs on. An unknown uid resolves to nothing and so fails the check — a uid is not a capability.

<a id="who-may-read-an-uploaded-image"></a>
**Who may read an uploaded image** — both switches over `UploadPurpose` are **exhaustive with no `default`**, so a new purpose does not compile until somebody states who may ask for one and who may read one. That is deliberate: inheriting another purpose's audience is exactly the mistake worth refusing to allow.

The read rule has **one** home, `UploadVisibility`, because two callers need it: `@uploadSecurity.mayRead` for a single image, and `UploadService.downloadUrls` for a batch. A rule that differs per row cannot be a `@PreAuthorize` - an expression is one boolean decided before the call and cannot narrow what comes back - so `POST /api/uploads/batch` admits any authenticated caller and narrows inside, the same shape `AuditLogVisibility` gives a group's trail. `audienceFor` resolves the caller's households once per batch and asks who shares one only when an avatar is in it, so a hundred images cost the same two queries as one; `findActiveMembersOfGroups` is never called with an empty side, Postgres refusing an `in ()` outright.

**What the batch will not tell you.** A uid is simply absent from the answer when it is unknown, when its object has been swept, or when it is not the caller's to see - all three look identical. Reporting which was which would make one request a 128-probe oracle for whether a uid exists, where the single read leaks that one uid at a time (403 against 404) and is already as much as that endpoint should say. The counterpart is that a client cannot distinguish "gone" from "not yours" either: a missing URL means render the fallback, never retry.

An attached `GROUP_PHOTO` follows its group, through the `group_id` the row carries. An attached `USER_PHOTO` has **no group at all** - it hangs on a person - so the group rule cannot apply to it and would deny every read, its owner's included. It is readable by its owner, or by anyone sharing an active group with its owner (`@groupSecurity.sharesAnyGroupWith`, one count query over the membership join). That audience is the one the feature needs: an avatar renders on rosters, member pickers and the audit trail, so owner-only would break those, while any-authenticated-caller would hand a person's face to accounts in none of their households. Verified live at 403 for a reader who shares nothing, and 200 once a shared membership is active again.

**An upload's target must exist and be active.** `UploadService.requireTarget` switches on the same purpose and resolves a different entity for each - a group through `findByUidAndIsActiveTrue`, a user through the same filtered finder on `UserRepository` - so a deactivated account stops being a nameable target and answers 404. That check is not what bounds a deactivated user's access, though: `JwtAuthenticationFilter` is stateless by design, so the access token they already hold keeps working until it expires (`jwt.expiration`, 15 minutes in prod) and only refresh re-reads `is_active`. Verified live by signing with a token held across the deactivation: 201, then 404, then 201 once the account was active again.

Denied requests (authenticated but unauthorized) return **403** via `GlobalExceptionHandler` (`AccessDeniedException`); unauthenticated requests return **401** via `JwtAuthenticationEntryPoint`.

## Configuration strategy

### Profile hierarchy

```
application.properties          ← base (database, JWT, mail, OAuth, image bucket — all via env vars)
  └── application-dev.properties   ← verbose logging, seed data, Flyway clean enabled, 1-year JWT
  └── application-prod.properties  ← minimal logging, Flyway clean disabled
```

Active profile set via `SPRING_PROFILES_ACTIVE` env var (defaults to `dev`).

### Environment variables

| Variable | Used in | Purpose |
|---|---|---|
| `DATABASE_URL` | base (all profiles) | Full JDBC URL |
| `DB_USERNAME` | base (all profiles) | Database user |
| `DB_PASSWORD` | base (all profiles) | Database password |
| `JWT_SECRET` | base (all profiles) | HMAC signing key (min 256 bits) |
| `CORS_ALLOWED_ORIGINS` | required outside dev — unset fails startup (dev profile defaults to `http://localhost:3000`) | Comma-separated browser origins allowed to call `/api/**` |
| `APP_BASE_URL` | required outside dev — unset fails startup (dev profile defaults to `http://localhost:3000`) | Frontend origin for links in emails (e.g. the verify-email link) |
| `GOOGLE_CLIENT_ID` | base (all profiles) | Google OAuth client ID (token audience; the only Google value the backend uses) |
| `S3_ENDPOINT` | required outside dev (dev defaults to the LocalStack container) | S3-compatible endpoint — `https://<account-id>.r2.cloudflarestorage.com` for Cloudflare R2 |
| `S3_BUCKET` | required outside dev (dev defaults to `tasklean-dev`) | Bucket holding uploaded images; one per environment |
| `S3_ACCESS_KEY` | required outside dev (dev defaults to LocalStack's `test`) | Bucket access key id, scoped to that one bucket |
| `S3_SECRET_KEY` | required outside dev (dev defaults to LocalStack's `test`) | Bucket secret key |
| `S3_REGION` | optional (base defaults `auto`, dev `us-east-1`) | R2 ignores it but the SDK demands a value; LocalStack wants a real one |
| `S3_PATH_STYLE` | optional (base defaults false, dev true) | Address the bucket as `endpoint/bucket/key`; LocalStack needs it, R2 serves either shape |
| `S3_UPLOAD_TTL` / `S3_DOWNLOAD_TTL` | optional (default `5m` / `15m`) | How long a signed upload / download URL lives. A signed URL is a credential, so short |
| `SPRING_PROFILES_ACTIVE` | base | Profile selector (defaults to `dev`) |

All secrets are loaded from `.env` at the project root via `spring.config.import=optional:file:.env[.properties]` in `application.properties`. No external library needed — Spring Boot 4.x reads `.env` natively as a properties source. The `.env` file is gitignored — create it locally from `.env.example`. On Render (prod), these are set as environment variables directly.

### Key base settings

- `server.port=8080`
- `spring.jpa.hibernate.ddl-auto=validate` (Flyway owns schema)
- `spring.flyway.baseline-on-migrate=true` (safe for first run)
- `jwt.expiration=900000` (15 min access token)
- `jwt.refresh-expiration=1209600000` (14 day refresh token)
- `spring.flyway.clean-disabled=false` in dev, `true` in prod

## Infrastructure

### Local development

```bash
docker-compose up -d          # Start PostgreSQL 16 (5432) + Mailpit (SMTP 1025, inbox UI 8025)
                              # + LocalStack S3 (4566), bucket and CORS created on start
mvnw.cmd spring-boot:run      # Start API on port 8080 (dev profile active by default)

docker-compose stop           # Stop all three (preserves data)
docker-compose down -v        # Destroy the Postgres container + volume (full reset)
```

Docker Compose runs Postgres, Mailpit and LocalStack — the app itself runs on the host. The Compose file reads `DB_USERNAME` and `DB_PASSWORD` from `.env` with defaults. On fresh start after `down -v`, Flyway re-runs all migrations + seed data automatically.

**Mail in dev goes to Mailpit**, the local SMTP catcher: nothing leaves the machine, so there is no account and no quota. Read it at **http://localhost:8025**; it keeps the last 500 messages **in memory only**, so a restart empties the inbox. **This application does not send to it** - the notification service does, and `docker-compose` points its container there, so a fresh clone needs no mail configuration of any kind. The `MAIL_*` values belong to that service's environment; none of them is read here, in any profile.

**The image bucket in dev is LocalStack**, and `docker/localstack/init-bucket.sh` creates the bucket and applies its CORS rules on every start, so a fresh clone uploads with no configuration and no console step. Production is **Cloudflare R2**, told apart from the local one by `storage.*` env vars alone — see `docs/bucket-setup.md` for the token, the CORS policy and the rule that the bucket must stay private. **LocalStack is MinIO's replacement because MinIO's community images now require registry credentials**, which would break clone-and-run; it is an emulator rather than an enforcer, so two differences matter. Its signature validation is off by default and would accept an upload whose size or content type differs from the one we signed for, which is why Compose sets `S3_SKIP_SIGNATURE_VALIDATION: 0` (with it set, an oversize PUT answers 403 exactly as R2 does). And it enforces no bucket policy, so an unsigned GET succeeds locally while R2 refuses it — local dev therefore cannot prove the privacy property, and the API never treats the bucket's own refusal as the only guard.

### Production

- **Backend hosting**: Render (staging + production as separate services)
- **Database**: Supabase-hosted PostgreSQL (transaction pooler on port 6543, `?prepareThreshold=0`)
- **Frontend hosting**: Vercel (for the Next.js app, when built)
- **Image storage**: Cloudflare R2, private, one bucket per environment (LocalStack locally) — household and avatar photos, chore reference pictures and round proof

The Dockerfile builds a multi-stage image (`eclipse-temurin:21-jdk-alpine` → `eclipse-temurin:21-jre-alpine`): deps resolve in their own layer (cached until `pom.xml` changes, incl. by CI's gha layer cache), then the fat jar is split into Spring Boot layers (`-Djarmode=tools … extract --layers`) so a code-only change rebuilds just the small application layer. Runs as a non-root user. The entrypoint sets `-XX:MaxRAMPercentage=75.0`; on Render the explicit `JAVA_TOOL_OPTIONS=-Xmx384m` takes precedence (fits the 512MB free tier), so the percentage only applies where no `-Xmx` is set (local/Compose).

**Health check**: Spring Boot Actuator exposes a public `/actuator/health` endpoint (whitelisted in `SecurityConfig`). Only the `health` endpoint is exposed and details are hidden (`show-details=never`), so it returns just `{"status":"UP"}` or `503` with `{"status":"DOWN"}`. The aggregate status includes a DB-connectivity check, so it doubles as a readiness probe — point Render's health check and uptime monitors at it.

### Observability (logging)

Logs are **operational telemetry** — separate from the DB-persisted **audit trail** (domain history). Don't conflate them; logs are ephemeral and for ops/debugging.

**Design** (see the Logging convention in `CLAUDE.md` for the level policy and rules):
- **Emit → ship → store.** The app only emits to **stdout** (12-factor); a drain on the infra side ships it to a store/UI. No file appenders.
- **Structured JSON in prod, human-readable in dev.** Prod sets `logging.structured.format.console=ecs` (Spring Boot 4 native structured logging — Elastic Common Schema, no extra dependency). ECS JSON is ingest-ready for Kibana and parseable by Grafana/Loki. Dev keeps the default console pattern.
- **Correlation via MDC.** `RequestLoggingFilter` (highest precedence) assigns each request a `requestId` (adopting an inbound `X-Request-Id` if present, and echoing it back in the response header) and puts `method`/`path` into MDC; `JwtAuthenticationFilter` adds `userId` once authenticated. In ECS output these become top-level fields, so logs are queryable by request or user. MDC is cleared per request to avoid leaking across pooled threads.
- **Automatic baseline.** Every request gets a summary line (method, path, status, durationMs — `/actuator/**` excluded to avoid uptime-monitor noise) and every unhandled exception is logged once (stack trace) by the `GlobalExceptionHandler` catch-all. New endpoints/services inherit this for free.

**Integrating a monitoring stack later** (not built yet): because the app already emits ECS JSON to stdout, wiring it up is an infra-side config change with zero code change — e.g. point Render's Log Stream (or a sidecar shipper like Promtail/Fluent Bit/Vector) at Grafana-Loki or Elasticsearch+Kibana. For metrics (as opposed to logs), add `micrometer-registry-prometheus` to expose `/actuator/prometheus` for Grafana to scrape.

### CI/CD

Two GitHub Actions workflows in `.github/workflows/`:

**Staging** (`ci-staging.yml`) — triggers on push to `main` and PRs to `main`:
```
compile → test → sonarcloud → build & push Docker image → deploy to Render
```
Build/push/deploy only run on push (not PRs). Uses GitHub environment `Staging` for deploy secrets.

**Production** (`ci-production.yml`) — triggers on push to `production`, PRs to `production`, and manual `workflow_dispatch` (dispatch runs compile/test/sonar only; version/build/deploy/release stay push-gated):
```
compile → test → sonarcloud → auto-version tag → build & push Docker image → deploy to Render → create GitHub Release
```
Version/build/deploy/release only run on push (not PRs). Uses GitHub environment `Production` (requires manual approval).

**Auto-versioning**: the `version` job uses `mathieudutour/github-tag-action` to bump the version tag automatically based on commit message prefixes:
- `fix:` → patch bump (e.g., `v1.0.0` → `v1.0.1`)
- `feat:` → minor bump (e.g., `v1.0.0` → `v1.1.0`)
- `BREAKING CHANGE:` → major bump (e.g., `v1.0.0` → `v2.0.0`)
- No prefix → defaults to patch

Docker image tags: **staging** pushes a moving `staging` tag plus the commit sha (`sha-abc123`); **production** pushes the version (`v1.0.1`), commit sha, and `latest`. Render points each service at its moving tag (`staging` / `latest`) so every deploy-hook fire pulls the newest image — the sha tag is the immutable rollback/audit handle. Pinning a Render service to a `sha-…` tag silently freezes it.

**Release flow**: merge `main` → `production` via PR → pipeline runs → auto-tags, builds, deploys, and creates a GitHub Release with auto-generated notes from merged PRs.

**GitHub secrets**:
- Repo-level (shared): `DOCKERHUB_USERNAME`, `DOCKERHUB_TOKEN`, `RENDER_API_KEY`, `SONAR_TOKEN`
- Staging environment: `RENDER_DEPLOY_HOOK`, `RENDER_SERVICE_ID`
- Production environment: `RENDER_DEPLOY_HOOK`, `RENDER_SERVICE_ID`

**Branch protection**: `main` and `production` branches require PRs, status checks (compile, test, sonar), and block force pushes.

## Coding patterns

### Comment conventions

Three kinds of comment, each with a job (full rules in [CLAUDE.md](CLAUDE.md#conventions)):
- **File header** — a Javadoc block atop every logic-bearing class (service, controller, filter, config, exception, component) summarising its responsibility.
- **Method-level** — Javadoc on `public`/`protected` methods with `@param` for every parameter, `@return` for non-`void` returns, and `@throws` for exceptions the caller should anticipate.
- **Inline** — `//` on its own line above complex or unconventional logic, explaining the *why* (never restating the code).

Entities and DTOs are exempt as data carriers. Repository interfaces get a file header only — their derived-query method names are self-documenting; only custom `@Query` methods get method Javadoc.

### Package layout per domain entity

```
domain/<entity>/
  Entity.java            ← JPA entity, Lombok annotations
  EntityRepository.java  ← Spring Data JPA interface
  EntityService.java     ← Business logic, @Transactional on writes
  EntityController.java  ← REST controller, thin delegation to service
  dto/
    EntityRequest.java   ← Input DTO with Jakarta validation
    EntityResponse.java  ← Output DTO with static from(Entity) factory
```

### Entity pattern

```java
@Entity
@Table(name = "entity_name")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class EntityName extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_entity_name")
    private Long idEntityName;

    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private Boolean isActive = true;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parent_id", nullable = false)
    private ParentEntity parent;
}
```

Key rules:
- Always `FetchType.LAZY` on `@ManyToOne`
- `@Builder.Default` on any field with an initializer
- Entities that don't need `date_updated` (junction tables, immutable records) skip `BaseEntity` and use `@CreationTimestamp` directly

### Response DTO pattern

```java
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class EntityResponse {
    // flat fields, no nested objects. A reference goes out as the identifier the API
    // addresses that entity by - a uid where it has one, never the internal PK
    public static EntityResponse from(Entity entity) {
        return EntityResponse.builder()
                .id(entity.getIdEntity())
                .parentId(entity.getParent().getIdParent())
                .nullableRef(entity.getNullable() != null ? entity.getNullable().getId() : null)
                .build();
    }
}
```

Response DTOs flatten relationships to IDs. Nullable FKs use ternary null-checks in the `from()` method.

### Fetching what a response needs

With `open-in-view=false` there is no session left when a DTO is built, so what a mapper reads decides what the query must fetch:

- **An id is free.** `entity.getParent().getIdParent()` is served by the proxy without a database hit, which is why the flat-DTO pattern above needs nothing extra. Most mappers here are in this group.
- **Any other field initializes the proxy.** `MyGroupResponse` reads the group's name, `GroupMemberResponse` reads the user behind the membership and behind each attribution, `TaskResponse` reads the category's uid. Those paths belong in the finder's `@EntityGraph`.
- **A uid is not an id, so giving something one moves it between those two groups.** `TaskResponse` read `categoryId` off the proxy for nothing; naming the category by uid made the same line a fetch, and the board and the task read both answered 500 until the path was declared. A read that starts naming an association by uid gains an `@EntityGraph` entry in the same change.

Fetch in the query, not by wrapping the read in `@Transactional(readOnly = true)`. Both stop the exception, but the graph is correct for every caller rather than only inside a transaction, and it fixes the N+1 in the same stroke - measured on `/api/groups/mine` for a user in two groups: 4 queries with the transaction, 2 with the graph.

A finder shared with the authorization layer stays graph-free: `GroupSecurity` reads ids and roles, so `findByUid` must not pay for joins nobody looks at. That is why `getMember` has its own `findDetailedByUid`.

`LazyFetchContractTest` asserts the paths each DTO-feeding finder declares, and that an authorization finder declares none - with one deliberate exception, `findWithTaskByUid`, since a round is a level further from the household than a chore is and `getGroup()` off a proxied task is a hop that needs the row. **The board is the one read it cannot see**: its page comes from a `Specification`, so the fetches live in `TaskBoardSpecs.withResponseFetched` and `TaskBoardSpecsTest` is their register instead. It exists because no mocked-repository test can catch this: a mock returns a fully built object, never a proxy. The real guard is the flag being off in dev, where a missing path is an immediate 500.

### Service pattern

- `@Service @RequiredArgsConstructor` — constructor injection via Lombok
- Read methods: no annotation (implicit read-only transaction via Spring defaults)
- Write methods: `@Transactional`
- Fetch entity or throw `ResourceNotFoundException`
- Duplicate checks throw `DuplicateResourceException`
- UID generation: `UUID.randomUUID().toString()` at creation time

### Controller pattern

- `@RestController @RequestMapping("/api/<plural-resource>") @RequiredArgsConstructor`
- Returns `ResponseEntity<ApiResponse<T>>`
- POST returns `HttpStatus.CREATED`, everything else returns `200`
- `@Valid @RequestBody` on input DTOs
- Thin delegation — no business logic in controllers

### Unit testing

Tests mirror `src/main/java` under `src/test/java`. No Spring context for unit tests: `@ExtendWith(MockitoExtension.class)` + `@Mock` + `@InjectMocks`, direct instantiation where there are no dependencies, `MockHttpServletRequest` for filters, AssertJ + Mockito. Naming `methodName_scenario_expectedResult`.

**Tested**: business rules, edge cases, security boundaries, error paths. **Not tested**: getters/builders/Lombok, Spring wiring, repository queries (integration work, not yet), and controller serialization beyond authorization - a `@WebMvcTest` slice asserts `@PreAuthorize` wiring and route precedence, not payload shaping, with no DB, the caller injected per request and method security behind a permissive chain (`MethodSecuritySliceConfig`).

**1549 tests across 113 classes.** Scope per class below - open the class for its case list.

*auth* - `JwtServiceTest` 11 (generation, tampered/expired/wrong-secret, claims incl. the role's `USER` default) · `AuthServiceTest` 14 (register and every login rejection; a wrong password hides an unverified account, OAuth-only answers generically, a factor returns a challenge instead of tokens) · `JwtAuthenticationFilterTest` 6 (a valid token sets the principal from claims with no DB read; anything else passes through anonymously) · `VerificationServiceTest` 8 · `RefreshTokenServiceTest` 14 (hashed storage, rotation keeping the device and delegating the touch, each refusal revoking what it should) · `PasswordResetServiceTest` 7 · `GoogleOAuthServiceTest` 19 (provisioning, linking, and every refusal incl. nonce mismatch; an oversized Google profile clipped to the columns) · `AccountServiceTest` 26 (the six self-service paths, the second factor on all three that need one) · `AccountControllerSecurityTest` 4 · `AccountSecurityTest` 4.

*two-factor* - `SecretCipherTest` 9 (round-trip, fresh IV, every tampered or foreign value rejected) · `LocalTotpProviderTest` 23 (all six RFC 6238 Appendix B vectors, ±1-step skew, malformed input rejected without throwing) · `TwoFactorServiceTest` 30 (enrol/enable/disable/regenerate, and `consumeCode`'s replay and recovery-code rules) · `TwoFactorChallengeServiceTest` 13 (issue, verify by either factor, and every refusal yielding no tokens) · `TwoFactorControllerSecurityTest` 7.

*audit* - `AuditLogServiceTest` 28 (the write path's stamping, a page resolving its refs in one call, the total counted without the cursor predicate, and IP visibility per feed) · `AuditLogVisibilityTest` 8 and `AuditLogSpecsTest` 10 (each predicate's shape against a recording criteria builder) · `AuditLogFilterTest` 20 (what a caller may ask, and the refusals that happen before any lookup) · `AuditEntityRefsTest` 10 (one query per type; which types carry a name) · `AuditChangesTest` 15 (the collector and its three disclosure levels) · `AuditContextTest` 11 · `KeysetCursorTest` 8 · `AuditLogControllerSecurityTest` 9.

*group / member* - `GroupServiceTest` 32 (lifecycle, invite-code visibility per role, `getMyGroups`, and join/rejoin) · `MyGroupFilterTest` 17 (all five orderings with no mocks; the accent-insensitive name compare mirroring the frontend) · `MembershipClosureTest` 11 (departure attribution and succession) · `GroupMemberServiceTest` 34 (the roster per `status`, attribution columns, the last-admin guard, and who the event names) · `GroupSecurityTest` 16 · `GroupControllerSecurityTest` 34 · `GroupMemberControllerSecurityTest` 13.

*user / settings / devices* - `UserServiceTest` 20 (role change, the profile edit's field tracking, and closing an account) · `UserSettingsServiceTest` 6 and `NotificationSettingsServiceTest` 12 (defaults without writing, lazy create, the lost-race retry, and that a document is stored only when something was actually chosen) · `GroupMemberSettingsServiceTest` 8 (a silence narrows, a name the catalog dropped is ignored, and a full replace clears what it leaves out) · `DeviceServiceTest` 21 (device resolution per hop trust, logout-all, activity, that nothing reaches a device through the unscoped finder, and that a stored push address is reported per device independently of the session - including on a rename) · `UserAgentParserTest` 5 · `UserControllerSecurityTest` 15 · `DeviceControllerSecurityTest` 6 · `UserSettingsControllerSecurityTest` 6 · `NotificationSettingsControllerSecurityTest` 6 · `NotificationServiceTest` 16 (ownership lives in the finder, so somebody else's notification is a 404; a cursor is handed out only when a further row really exists, belongs to the filter it was made under, and a limit sent with no value falls back to the page size rather than to zero) · `NotificationControllerSecurityTest` 13 (all four refuse an unauthenticated caller, a leftover `?userId=` is ignored rather than honoured, and the poll marks the caller's device present) · `DevicePresenceTest` 6 (the throttle, and that neither a client id somebody else registered nor a device its owner removed resolves to anything).

*notification catalog* - `NotificationEventTest` 9 (the register of the event catalog: every event declares the context its recipient rule walks, an entity-level event carries its group, a default channel is one the event can use, and an account notice is email-only and not configurable) · `RecipientResolverTest` 10 (each recipient shape, their union, and that the actor is dropped unless the event asks for them) · `NotificationSettingsResolverTest` 12 · `ReaderClockTest` 7 (a due date read forward, back, and onto the next day; both sides of the clock change taking their own offset; nothing dated and no zone each handed back untouched; and every other field surviving the rewrite) · `QuietHoursTest` 11 (inside and outside an ordinary window, both ends of one running past midnight, the half-open boundaries, the same moment answering differently in two zones, and a window starting where it ends reading as none) · `NotificationSettingsLinkTest` 6 (a group event points at that group's screen, the two that end access point at the account's, and an event the catalog no longer has still resolves) (the whole precedence matrix, a group silence over every account choice, and a stored name the catalog has dropped deciding nothing).

*notification pipeline* - `NotificationDispatcherTest` 30 (who an event reaches, that the in-app record is written before any channel is consulted, that an open quiet window hands nothing off yet still records, that the window is judged on the recipient's own zone or the group's where they have none, that a dated event is sent on the reader's clock while the record keeps UTC, that an incomplete message is refused before any roster is read, that a deleted group still reaches who was in it, and that a subject it cannot find is retried rather than dropped) · `NotificationHandoffTest` 8 (published after the commit, or inline when somebody is waiting on it; a failure after the commit cannot undo the caller's work; a credential passed through in the clear, the wire being what seals it) · `InProcessNotificationPublisherTest` 1 (the dispatch runs in its own transaction, joining being silent data loss) · `NotificationRecorderTest` 5 (a row per recipient, each with its own uid, and which of them the event is about - the target's row alone, nobody's when the event has no target, and never an account notice's) · `NotificationPurgerTest` 7 (one flat window read or unread, worked through in batches) · `AmqpNotificationPublisherTest` 9 (an advisory event waits for nothing, an essential one fails the request when the broker is unreachable, refuses, times out, or acks a message no queue received; persistent, carrying its id, and sealed) · `AmqpChannelHandoffTest` 5 (email sealed onto the shared queue, push sealed onto its own, an account notice onto a third and never the shared one, every message persistent and carrying its id, and a push keyed by the send rather than the occurrence so one parked copy can be told from its siblings) · `NotificationWireTest` 12 (what a queue is allowed to hold: that nothing but the id and the event survives sealing on any of the four shapes, that a fresh IV makes two identical notifications unrecognisable as such, that every shape round-trips including a date and a credential, and that a wrong key fails while naming the message and nothing of its payload) · `NotificationTopologyConfigTest` 8 (every queue durable with its own dead-letter queue; a channel queue expiring its news where the dispatcher's input deliberately does not; every dead-letter queue bounded, dropping its oldest first, the dispatcher's capped higher, and none of them dead-lettering itself; a dated context surviving the converter inside the envelope) · `NotificationEventListenerTest` 4 (opens the envelope and hands on either shape, chosen by the event's class, and lets both a failed dispatch and a payload that will not open out rather than acknowledging a notification it never delivered) · `NotificationMessageTest` 1 (two identical occurrences get different ids).

*label* - `CategoryServiceTest` 20 and `TagServiceTest` 22 (normalisation, the duplicate refusal, the revive, the rename checks, the `status` reads; a category's usage check against a tag's absence of one, and the tag's per-field write rule) · `TagResolverTest` 8 · `LabelNamesTest` 5 · `CategorySecurityTest` 7 · `TagSecurityTest` 7 · `CategoryControllerSecurityTest` 9 · `TagControllerSecurityTest` 8.

*task* - `TaskServiceTest` 83 (create/update field by field, standing ownership, the tag difference, the board page, the reference picture, and nudging's three refusals) · `TaskNotificationsTest` 12 and `GroupNotificationsTest` 8 (every event's context asserted against what the catalog declares, with a one-off task and an actorless caller as cases) · `RecurrenceScheduleTest` 23 (every step and clamp with no mocks; roll-forward counting from the due date; both 2026 Ljubljana changeovers for daily and weekly, a month-end task in New York, and the skipped-hour corner) · `DueDateRuleTest` 13 (create and edit, and the three cases across midnight where the stored UTC date and the caller's differ) · `TaskBoardSpecsTest` 17 and `TaskBoardFilterTest` 18 · `TaskAssignmentReleaseTest` 5 · `TaskSecurityTest` 9 · `TaskControllerSecurityTest` 30.

*round* - `TaskCompletionServiceTest` 50 (recording and its guards, the early cap and the double tap, who holds the chore next, `minutes`, history paging, undo, photo proof, and the trail) · `TaskMissSweeperTest` 21 (one row per missed round, the anchor parked, the attribution order, and everything it leaves alone) · `TaskStatsServiceTest` 9 (the roster's zeros, a former member who worked, and the window) · `TaskCompletionSecurityTest` 8 · `TaskCompletionControllerSecurityTest` 8.

*upload* - `UploadServiceTest` 50 (signing per purpose, and attach's happy path, clear, replace, re-send and every refusal for each of the four, plus the batch read's narrowing, dedupe and omissions) · `UploadVisibilityTest` 18 (the read rule per purpose, that its audience costs one query for a hundred images, and that a picture of another household is never signed into a group read) · `ImageSignatureTest` 10 (each allowlisted type accepted only on its own magic number) · `UploadSweeperTest` 6 · `S3ObjectStorageTest` 17 (including the real signature a download carries: dated to its window's start, identical inside it, fresh past it, and a max-age that never outlives it) · `UploadSecurityTest` 3 · `UploadControllerSecurityTest` 33 (including the batch’s own bounds - an empty list, a blank uid among them and one over the cap) · `PhotoUrlsTest` 7 (that a page's pictures are signed only for the household the read was authorized for, and that rows with none ask the database nothing).

*platform* - `GlobalExceptionHandlerTest` 20 · `ApiErrorControllerTest` 4 · `RateLimitFilterTest` 23 (each tier, the keying a forged header cannot escape, and the nudge cooldown - the one tier keyed on part of a path) · `CaffeineBucketRegistryTest` 3 · `ClientIpResolverTest` 17 (every rung, and the untrusted header ignored) · `RequestContextTest` 12 · `PasswordPolicyValidatorTest` 19.

**The load-bearing guards.** These are the only thing standing between a plausible change and a silent regression, so read them before touching what they cover:

- `AuditTrackedFieldsTest` 11 - every field of every update request DTO sits in exactly one of values-shown, names-only or untracked. A new DTO field wired into an update **without** a tracking call audits as nothing at all, which no behavioural test sees.
- `LazyFetchContractTest` 14 - every finder feeding a DTO that reads non-id fields declares those paths in its `@EntityGraph`, and the finders that read ids only declare none. A declared path covers everything on the way to it, so `task.group` satisfies a requirement for `task`. A mocked repository never returns a proxy, so no service test can catch a missing path. The audit reads are absent deliberately: they fetch through a specification, which `AuditLogSpecsTest` guards.
- `StoredDocumentContractTest` 21 - every record stored in a jsonb column tolerates a key it cannot map, declares no derived accessor Jackson would write as a key of its own, round-trips through a mapper built the way Hibernate builds its own, and **matches `stored-document-shapes.json`**, a committed list of its component types. All by reflection over a registered list, because Hibernate builds its **own** mapper: neither Spring's leniency nor its naming configuration reaches a jsonb column, and the second rule was added after `isEmpty()` was found writing an `"empty"` key into every stored settings document. The fourth is the one the other three cannot be: they compare a record to itself, which a component whose type *changed* satisfies perfectly - V48 is what that blind spot cost.
- `AuthRequestLimitsTest` 7 - every string field on an auth request body has a length bound, by reflection over the package, so a new field cannot slip through unbounded.
- `PasswordPolicyContractTest` 11 - runs the validator against `password-policy-vectors.json`, the contract shared with the frontend; it fails the moment the two implementations drift.
- `UploadSecurityTest` 3 / `UploadVisibilityTest` 18 - the resolver refuses a half-built request only a direct call can present, `@PreAuthorize` running before `@Valid`, and an unknown uid without asking about its audience. The fail-closed rule nothing else reaches sits in the visibility component: an attached upload whose target reference is gone is readable by **nobody**.
- `AuditLogSpecsTest` 10 / `TaskBoardSpecsTest` 17 - that the actor fetch and the board's fetch-and-ordering reach the content query and **not** the count query, which Hibernate would reject.
- `AuditLogServiceTest` 28 - that the group read never reaches past the visibility component to the unnarrowed finder, and that a next cursor appears at the exactly-full page boundary a "was the page full" check gets wrong.
- `GroupServiceTest` 32 - that the group lookup never falls back to the unfiltered `findByUid`, which is what let a soft-deleted group stay editable.
- `UserServiceTest` 20 - that absent-means-clear does **not** apply to an administrative edit: a SUPER_ADMIN's name-only edit leaves the photo alone, and sending one at all is a 403.
- `TaskCompletionSecurityTest` 8 - that an entry **nobody** is attributed to is undoable by nobody; a missed round names nobody and must not read as everybody's.
- `GroupControllerSecurityTest` 34 / `UserControllerSecurityTest` 15 - the only places a parameter object's and a field bound's validation are provable end to end, and that `status=ALL` is not a way past the roster's gate.
- `UploadServiceTest` 50 - each refusal also asserts the bucket was **never asked**; an unstubbed bucket throws on its own and would let the test pass without the check it names.

Total: **1549 tests** across 113 test classes. Controller authorization is covered by `@WebMvcTest` security slices (no DB; caller injected per-request, method security behind a permissive filter chain — see `MethodSecuritySliceConfig`).

### What's NOT in the codebase yet

- No paging outside the two cursor-paged feeds (the audit trail, a chore’s history) and the page-numbered task board
- No sorting or search parameters outside `GET /api/groups/mine` and the task board
- No filtering elsewhere: `NotificationController`'s `?userId=` is gone, every endpoint scoping to the caller instead
- No `@OneToMany` collections on entities (all relationships are `@ManyToOne` only)
- No cascade operations in JPA (cascades are in SQL only, for `device` and `task_tag`)
- No `@SpringBootTest` integration tests yet (unit tests + `@WebMvcTest` security slices only)

## Gotchas

1. **`"user"` and `"group"` are reserved words** in PostgreSQL. Always quote them in raw SQL. JPA entities handle this via `@Table(name = "\"user\"")`.

2. **User creation has no REST endpoint.** The `UserController` has GET/PUT/DELETE but no POST. Users are created through the auth flow (`POST /api/auth/register` or Google OAuth).

3. **GroupMember is the actor, not User.** Tasks reference `GroupMember` for `created_by`, `assigned_to`, and `TaskCompletion.attributed_to`. Any authorization logic must resolve the current user to their GroupMember within the relevant group.

4. **TaskTag is in the `tag` package**, not `task`. It was placed there because it's the junction entity for the tag side of the many-to-many. It has its own repository (`TaskTagRepository`) but no controller/service — tag assignment is expected to go through the task or tag service.

5. **Render free tier constraints** — 512MB RAM, IPv4 only. The app needs `JAVA_TOOL_OPTIONS=-Xmx384m` and Supabase connection pooler (port 6543) with `?prepareThreshold=0` since the pooler doesn't support prepared statements.

6. **Timestamps are UTC but columns have no timezone.** All `TIMESTAMP` columns are `WITHOUT TIME ZONE`, so UTC is enforced by the application in two places, and both are needed:
   - **Service-set times** use the injected `Clock` bean (`ClockConfig`), pinned to UTC — `LocalDateTime.now(clock)`, never bare `LocalDateTime.now()`. Covers `GroupMember.date_joined`/`date_left`, `TaskCompletion.date_completed`, `Notification.read_at`, `Device.last_used`, `RefreshToken.expires_at`, `EmailVerification.expires_at`.
   - **Hibernate-managed times** (`@CreationTimestamp`/`@UpdateTimestamp`) do **not** go through that bean — on a `LocalDateTime` they read the **JVM default zone**. So `TaskleanApiApplication.main` calls `TimeZone.setDefault(UTC)` before `SpringApplication.run`. Covers `date_created`/`date_updated` on every `BaseEntity` entity (`User`, `Group`, `Task`, `Category`, `Tag`, `Device`) plus `AuditLog`, `Notification`, `TaskCompletion`, `TaskTag`, `RefreshToken` and `EmailVerification`.

   Without the JVM pin, a host in a non-UTC zone writes the second family in local time while the first stays UTC — two time regimes in one table, off by the host's offset. It was easy to miss because containers (Render, the Postgres image) default to UTC, so it only showed up on a developer machine. The frontend must convert UTC to local time for display.

7. **String-typed enums.** Every such column is `VARCHAR` + a CHECK constraint in SQL. On the Java side the roles (`UserRole`, `GroupRole`), the whole of `task` (`TaskStatus`, `TaskPriority`, `RecurrenceType`) and both of `upload`'s (`UploadStatus`, `UploadPurpose`) are `@Enumerated(EnumType.STRING)`; **`notification.type` is the only one left on a plain `String`**, worth converting when that phase lands: against a CHECK-constrained column a bad value is a **500 from Postgres** instead of a 400 from validation.

8. **`invite_code` generation** uses UUID substring (first 8 chars, uppercased) with a retry loop checking uniqueness. Collision probability is low but the approach isn't cryptographically strong.

9. **Flyway `baseline-on-migrate=true`** means if you point the app at an existing database without Flyway history, it will baseline at V1 and skip already-applied migrations. Safe for dev, be cautious in prod.

10. **`@Size` overwrites what `@NotBlank` put in the spec.** Adding `@Size(max = n)` to a field that already has `@NotBlank` replaces the generated `minLength: 1` with `minLength: 0`, because `@Size`'s own minimum defaults to 0 — the contract then says an empty string is fine while the code still rejects it. Pair the two: `@Size(min = 1, max = n)`. Nothing fails, which is why it is written down.

11. **`flyway.clean-disabled=false` in dev** means `Flyway.clean()` can wipe the entire schema. This is intentional for dev resets but must never leak to prod (prod config sets it to `true`).

12. **`upload` and its targets reference each other, which will block a hard delete.** `upload.user_id` points at `user` (V24, and it is `NOT NULL`) while `user.photo_uid` points back at `upload` (V31); the same pair exists for `group` (V24 + V25). Nothing hard-deletes any of these rows today - every delete here is `is_active = false`, and `UploadSweeper` only flips an upload's status - so the cycles are inert. A future super-admin hard delete has to break each cycle by nulling one side first, and **must not reach for `ON DELETE CASCADE` onto `upload`**: the upload row holds the `storage_key`, and it is the only record of the object in the bucket, so cascading the row away leaks the file with no way left to find it. `ON DELETE SET NULL` is the right semantic on the photo pointers; `upload.user_id` being `NOT NULL` needs its own answer (null the owner's photo pointers and sweep their uploads before deleting the account, rather than relying on the constraint).

13. **An upload's visibility rule must fail closed.** An image is exactly as visible as the thing it hangs on, so `UploadSecurity.visibleWhereItHangs` resolves that target - and every branch null-checks it before asking `GroupSecurity`, so an upload whose target reference is gone is readable by **nobody** rather than by anybody holding its uid. The uid is a UUID and not guessable, but it does appear in responses, so a dangling row that defaulted to "visible" would be a real leak. `UploadSecurityTest` pins this; keep the null check in front of every new branch.
