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
| TaskCompletion | `id_task_completion` | No | No | `is_active` | One scheduled instance of a task and what became of it (V32): `due_date`, `outcome` (`DONE`/`SKIPPED`/`MISSED`), a `minutes` snapshot and `completion_photo_uid`. `group_member_id` is nullable - it names who the instance is attributed to, and an unassigned task leaves nobody to name |
| Device | `id_device` | No | Yes | `is_active` | Per-device record: sign-in sessions + push tokens. `client_device_id` (stable id from `X-Device-Id`), `ip_address` (last seen, refreshed on token rotation — not the sign-in address), `user_agent`; push `device_token` nullable. `is_active=false` means the user removed it; `date_created` is the first-ever sighting, which survives a removal |
| Notification | `id_notification` | No | No | None | Has `is_read` + `read_at`; `type` is a free-form column, but the canonical values live in the `NotificationType` enum (`TASK_ASSIGNED`, `TASK_COMPLETED`, `TASK_REMINDER`, `MEMBER_JOINED`), which is also what `notification_settings` is keyed by |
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
- **A due date a caller sends is an `OffsetDateTime`**, converted to UTC at the boundary like the audit feed's bounds, while the response stays naive UTC. A naive inbound value would shift the due date by the caller's own offset and report nothing wrong. A recurring task without one is a **400**: `next_due_date` is the schedule's only anchor, and nothing later would supply it
- **Assignment ends with the membership**: `TaskAssignmentRelease` unassigns every `OPEN` task of a membership that ends, from both paths that end one (`GroupMemberService.deactivate`, which covers removal and leaving, and `MembershipClosure.end`). Left assigned, a chore reads as somebody's when that somebody has gone, and nobody else claims it. A `COMPLETED` or `ARCHIVED` task keeps its assignee - there it records who did the work, not who owes it. No audit entry of its own: the `MEMBER_REMOVED`/`MEMBER_LEFT` entry already says why. The group-delete cascade deliberately skips it, since no board will read that household again
- **Recurrence**: all of it lives in `RecurrenceSchedule` (`domain/task`) - `next` for one step on, `rollForward` for the first due date past a cutoff, `anchorFor` for the pattern to store. It takes a cutoff rather than a `Clock`, so it depends on nothing and every rule is provable without a mock. `RecurrenceType` is the enum behind the column's CHECK constraint
- **Recurrence pattern**: JSONB column, **server-set, never sent by a caller**. `next_due_date` is the single schedule anchor, so DAILY and WEEKLY need no pattern at all; MONTHLY stores `{"dayOfMonth": N}` taken from the first due date, so a February clamp cannot ratchet the schedule earlier for good. `CUSTOM` is unimplemented
- **Photo proof**: `requires_photo_proof` flag, set by the task's creator; the photo is an upload of ours in `TaskCompletion.completion_photo_uid` (V32), never a URL
- **Completion**: each instance is its own `TaskCompletion` row, so a recurring task accumulates history. `UNIQUE (task_id, due_date) WHERE is_active` is what stops one instance being recorded twice; a one-off task has no `due_date`, and nulls are distinct in Postgres, so that case is guarded by `status = COMPLETED` instead. The endpoints that write and read those rows are in *Recording a round of a chore*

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
- **The narrowing composes `Specification`s** (`TaskBoardSpecs` + `TaskBoardFilter`), exactly like the audit feed: nine optional filters are 2⁹ finders otherwise, and an absent filter must contribute no predicate rather than a typed `is null` test. The household scope is composed **onto**, never replaced.
- **`carryingTag` is an `exists` subquery, not a join.** A join returns a row per matching join row, which multiplies a task across the page and corrupts the total the page numbers are derived from.
- **The ordering lives in the specification, and the `Pageable` goes in unsorted.** `PRIORITY_HIGH_FIRST` cannot be named as a property: `TaskPriority` is `@Enumerated(STRING)`, so the column sorts HIGH, LOW, MEDIUM. It needs a `CASE` expression, and splitting the orderings across two places would leave two places to look. Undated chores sort last either way, via a leading `CASE WHEN next_due_date IS NULL` key - Postgres puts nulls last on ASC but first on DESC.
- **The fetch and the ordering are both skipped on the count query**, guarded on `query.getResultType()`. A fetch join there leaves the association with no owner in the selection and Hibernate rejects the statement outright; an `order by` on a count is wasted work. The content query carries all five joins, and the page's tags come from **one** batch query (`TaskTagRepository.findActiveByTasks`), skipped entirely when the page is empty - five statements for a page, whatever its size.
- **`overdue` is derived, never stored**, and defined once for both the filter and the response: a due date in the past *and* a status in `TaskStatus.OPEN`. A stored flag is wrong for every row between the due moment and the next write. In SQL the negative case has to spell the null out - `due IS NULL OR NOT (…)` - because comparing a null due date yields unknown and `NOT unknown` is still unknown, which dropped undated chores from **both** sides of their own filter.

A uid naming nobody, or somebody in another household, is an **empty board** rather than a 404, matching `AuditLogFilter`: a board is a filter, and a filter that matched nothing is not a missing resource. No migration was needed - `idx_task_group_status_due` on `(group_id, status, next_due_date)` came with V32 for this query.

<a id="recording-a-round-of-a-chore"></a>
### Writing off a round nobody did

A neglected chore used to sit on a stale anchor for ever: nothing recorded that its round had come
and gone, so its history had a hole and `next_due_date` stayed in the past. `TaskMissSweeper` closes
that hourly, in `UploadSweeper`'s shape - a work list of uids, then each chore **locked and committed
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
- **`isPast` compares by date**, exactly as `requireRoundIsDue` does. A chore is recordable for the
  whole of its due date, so comparing instants would write off one still due that evening. The two
  have to agree, or a round ends up neither recordable nor written off.
- **`tasks.sweep.graceDays` holds the write-off off**, and defaults to **0**: the miss is written
  the day after. It no longer decides how long a round stays *recordable* - the cadence does that,
  which is what decision 7 asked for and what a flat day count could not express.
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
invites the two sides to round differently. And the default window is **Monday to Monday in UTC**: a
naive default cannot know the caller's offset, so a household wanting its own local week sends the
range instead.

### Recording a round of a chore

Doing the work, and what the schedule does afterwards. A round is one `TaskCompletion` row -
`due_date` (which round), `outcome`, `minutes`, `date_completed` (when it was actually done) - and
`task.next_due_date` is the anchor it moves.

`POST /api/tasks/{uid}/complete` and `/skip` answer **201**; `/claim` and `PUT /{uid}/assignee` move
the assignee; `GET /{uid}/completions` reads the history; `GET` and `DELETE /api/task-completions/{id}`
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
  **date in the caller's own offset**, the stored value converted back through it first: a stored UTC
  date against a local one disagrees across midnight, so a chore due at a late local time - stored on
  the next UTC day - would have read as a move and been refused outright, which is the whole failure
  this looser rule exists to avoid.
- **The due-date rule is judged in the caller's own offset**, which is what the offset on the field
  is for: comparing in UTC would call the caller's own today yesterday for everybody west of it.
  Its own component for the same reason as `RecurrenceSchedule` - arithmetic over a date and the
  clock, so both write paths share one rule and it is provable without a mock.
- **The row is locked before anything is read off it** (`TaskRepository.findForUpdateByUid`, which is
  graph-free because `FOR UPDATE` cannot be applied to the nullable side of an outer join). The
  `exists` check on `(task_id, due_date)` is **not** the double-tap guard - behind the lock a second
  caller always reads an anchor the first already moved. It catches an anchor moved *back* onto a
  recorded round, which an admin editing `nextDueDate` is the way to do, and turns the unique index's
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
- **The history pages on `(date_completed, id_task_completion)`, not on the due date.** A keyset has to
  order by a column that **cannot be null**: comparing a null due date yields unknown, so every
  instance of an undated one-off was unreachable by any cursor - silently, with the page before it
  reporting no next page at all. The same three-valued-logic trap as `overdue` under *Reading the
  board*, and worth treating as a pattern rather than two bugs. V34 carries the composite.
- **Two finders, not one with a null guard.** An absent cursor must contribute no predicate, and
  Postgres refuses a bare `:param is null` outright (`could not determine data type of parameter $2`).
  The audit feed casts; here two typed queries are plainer than a cast.
- **The authorization resolver fetches the task** (`findWithTaskByIdTaskCompletion`). A resolver runs
  with no session open, and an entry's `task` is a lazy proxy, so `getTask().getGroup()` is a second hop
  that has to load the row. `TaskSecurity` gets away with the same line because its root is a loaded
  `Task`; a join row sits one level further out from the household.

### Notification types

The `type` column is a free-form VARCHAR(50) — no CHECK constraint in the migration. Types are application-defined (e.g., task assigned, task completed, member joined).

**Design decision**: Notifications reference `user_id` (not `group_member_id`) because some notifications — like group invites — happen before the user has a membership in that group. The `task_id` and `group_id` columns are denormalized for query performance (avoids joining through task → group).

### AuditLog design

Polymorphic audit trail using `entity_type` (VARCHAR) + `entity_id` (BIGINT). Not a JPA `@Inheritance` — just string-based type discrimination. Scoped to both a group and optionally a group member.

**Writing entries** — `AuditLogService.recordEvent(entityType, entityId, action, message, group)` is the single write path. It runs in the caller's transaction (an entry is persisted only if the operation commits) and resolves the actor and IP from the request context via the `AuditContext` helper. Actions are the `AuditAction` enum; entity types are `AuditEntityType` constants (both uppercase, e.g. `TASK`/`CREATE`). Pass a `null` group for group-less events (authentication/account), which the schema allows. Both write paths stamp a `uid` (V26) — the API addresses an entry by it like every other row, so it is generated here rather than defaulted in SQL.

**Actor attribution** — `actor_user_id` (nullable, V15) records the authenticated caller from the security context, so the actor is captured even for group-less events and when actor ≠ subject (e.g. one user deleting another's account). `group_member_id` still records the actor's membership/role context for group-scoped events. Public `/api/auth/**` routes have no authenticated caller, so `actor_user_id` is null there and the user is identified by `entity_id` instead.

**Reading entries** — the trail is other people's history, so there are exactly two scopes and both are authorized. `GET /api/audit-logs/groups/{groupUid}` is gated on **active membership** of that group (or a platform `ADMIN`, who reads across households); `GET /api/audit-logs/account` is self-scoped — the subject comes off the token, the path names nobody, so being signed in is the whole check. A caller outside the group, an unknown uid and a soft-deleted group all answer **403** identically, which is what keeps a household's existence and its roster from leaking; a platform `ADMIN` passes the gate and then gets the group's 404. There is deliberately no endpoint addressing an arbitrary `entityType`/`entityId` pair: the previous one answered `entityType=USER` for anybody, i.e. another person's sign-in history with IP addresses.

**Who sees which rows** — `AuditLogVisibility` picks the query. An admin of the group, or any platform role above `USER`, reads the whole trail; a plain member reads the entries **they are the actor of, plus every entry about an entity whose `CREATE` entry names them**. Being *assigned* a task is not creation and grants nothing. What a member created is read off the trail itself rather than off the entities, because only `task` carries a `created_by` column while a `CREATE` entry names the actor for every type — so the rule needs no schema change and holds for types added later.

**A round of a chore is filed on the chore** - `entity_type = TASK` and the task's id, for `COMPLETE`, `TASK_SKIPPED`, `TASK_MISSED` and `COMPLETION_UNDONE` alike. There is no `TASK_COMPLETION` entity type, and that is a consequence of the rule above rather than a naming choice: a round never gets a `CREATE` entry, so on its own id the correlation finds nothing and the entry is visible only to the member who recorded it - the chore's own author included, which makes "who did my chore" unanswerable for everybody but an admin. On the chore, every round rides the chore's own `CREATE` entry, the task's entity feed carries its whole life, and `AuditEntityRefs` resolves the ref to the task **uid** instead of a bare completion id. The cost is that one round can file three entries on one chore (the round, a claim, a hand-back), which is what actually happened.

**Which round an entry is about is carried as a field, not in its text** - `changedFields: [{field: "dueDate", to: "2026-11-24T09:00"}]` on all four, through `AuditChanges.value`, which records a value that moved from nothing (`set`/`setVisible` need a getter and a setter, `track` keeps nothing). The entry's own `dateCreated` cannot stand in for it: a chore is recordable early and late, an undo happens whenever somebody notices, and a sweep writes off four rounds in one second - so the two differ exactly when the distinction matters. The date is **not** also left in the message, so there is one source for it and a localized client renders its own sentence ("Bob missed 24/11 on Bins") instead of parsing English. A one-off has no round to name and passes **no** changes rather than an empty set, since an empty one writes no entry at all.

**Why this one is not declarative** — it is the project's one deliberate departure from *authorization lives in `@PreAuthorize`*. A `@PreAuthorize` expression is a single boolean evaluated once before the call: it can authorize one named thing (which is what `@uploadSecurity.mayRead(#uid)` does for one upload), but it cannot narrow a collection. Spring's `@PostFilter` can, and is the wrong tool here on three counts — it would have to load the whole household's trail to hand a member three rows, it costs a lookup per row for the *did I create this* test, and it is incompatible with the cursor paging this feed needs (the `LIMIT` lands in SQL, the discarding happens after, so a page comes back short with no way to tell whether more exist). The alternative that would keep it declarative is splitting the feed into an admin URL and a `/mine` URL; it was weighed and rejected because the narrowed query is identical either way — the split only relabels the filter as the endpoint's meaning — and it would make every audit screen in the frontend branch on the caller's role.

**Paging** — both scopes return `AuditLogPage {items, nextCursor, total}` rather than a bare list or Spring's `Page`, and page by **keyset** on `(date_created DESC, id_audit_log DESC)`: an offset would shift rows between one request and the next, and a trail grows at precisely the end an offset counts from. The row id rides along as the tiebreak because two entries written in the same instant would otherwise repeat or be skipped. `KeysetCursor` (in `common`, shared with a task's history) encodes that pair opaquely (Base64, so a client cannot read a row id off it or tamper with one) and refuses anything it did not issue with a 400 and `PAGE_CURSOR_INVALID` — decoding a corrupt cursor as "start again" would loop a retrying client over page one forever. The read asks for **one row more than the page holds**, so a `nextCursor` is handed out only when a further entry really exists rather than whenever a page came back full; the extra row is trimmed before the entity refs are resolved. `total` is a second query and always answered, and on the narrowed path it counts *what that member may read* — a total over the whole trail would promise pages that never arrive. `V27`'s composites are what keep this cheap: the ordering comes out of the index, so a page costs its own rows and nothing more (measured at 200k rows: an index scan, no sort node). The narrowed path is the dearer one, since Postgres builds the *what did I create* set as a hashed subplan — once per request, not per row — and no index covers `(group_id, action, actor_user_id)`; at household scale that is immaterial and deliberately left alone.

**Filtering** — a feed takes `entityType` (one kind of entity) and `entityRef` (one entity, named the way the API addresses it elsewhere), on the same `AuditLogQueryRequest` as the paging parameters. `entityRef` needs `entityType` beside it, because the same identifier means different rows per type, and an unknown `entityType` is a **400** rather than an empty feed: the set is closed, so it can only be a typo. A `entityRef` that resolves to nothing is the opposite — an **empty feed, not an error** — because the trail outlives what it describes, and the history of something already deleted is a fair thing to ask for. The inbound direction reuses `AuditEntityRefs`, which now resolves both ways: an id to the reference a response carries, and a reference back to the id the trail stores. Crucially a filter **narrows and can never widen**: it is composed onto the visibility predicate, so a plain member naming another member's task gets nothing back rather than reaching past the rule (checked live, and the reason the composition order is not an implementation detail).

**Filtering by actor** — `actorRef` keeps the entries one person acted on, named by the **user uid** the entry's own `actor` carries, so a feed round-trips into a filter with no second lookup. On a group trail it is a group admin's filter: a plain member may name only themselves, and anybody else is a **403**. That is a product decision rather than a security one - the filter composes with the member rule under `and`, so a member filtering by somebody else would see only rows already visible to them. The account scope allows any actor, because every row there is already that account's and each names its actor in the response, so the filter discloses nothing the page does not. **The rights are checked on the reference, before it is resolved**: deciding after the lookup would answer 403 for a real stranger and an empty feed for a uid that does not exist, which tells a member which uids are real. Both are a 403, verified live. The rights themselves come back from `AuditLogVisibility.inGroup` alongside the scope, as a `GroupTrail`, because both answers turn on the same group-role lookup and asking separately would run it twice per request.

**Filtering by date** — `dateFrom` and `dateTo` are **`OffsetDateTime`**, the only inbound timestamps in the API, and they are the one place it does not match what it returns: `dateCreated` goes out as naive UTC. The asymmetry is deliberate. Accepting a naive local time would silently shift the range by the caller's offset and report nothing wrong; requiring an offset turns that mistake into a 400 on the first request, and the FE has to handle the zone either way. The range is **half-open** (`dateFrom` inclusive, `dateTo` exclusive): an inclusive upper bound of `23:00:00` still excludes `23:00:00.4`, and two adjacent ranges would both claim the entry on the boundary. To cover a whole day the client names the start of the next one. `dateFrom` after `dateTo` is a 400; bounds that meet are legal and answer nothing.

**Filters and the cursor** — every filter is a plain predicate composed into the feed before the keyset predicate, so all three narrow one statement and paging stays stable however narrow the feed is: the sort key `(date_created, id_audit_log)` is unique regardless. A date range constrains the same column as the cursor, which is simply a narrower range and reads the index better, not worse. `total` deliberately counts the filtered feed without the cursor predicate, so it is the size of the feed rather than of what is left of it. The client must **re-send every filter with the cursor** - a cursor belongs to one filter, and replaying it under a different one returns a correct window of the new feed having silently skipped rows. V30 adds `(group_id, actor_user_id, date_created DESC, id_audit_log DESC)` so an actor-filtered feed resumes a page without sorting everything that actor ever did in the group; `entity_type` is not in it and is filtered after the scan, which one index per filter combination is not worth fixing.

**Why specifications** — the reads compose `Specification`s (`AuditLogSpecs`) rather than declaring a query per shape, and `AuditLogRepository` is therefore just `JpaRepository` + `JpaSpecificationExecutor`. A feed is a scope, a visibility rule, an optional filter and a cursor, and spelling out every combination of those as its own `@Query` is the growth this avoids — a new filter is a method on `AuditLogSpecs` plus a field on the request, with the service and the repository untouched. It also removed a real defect: an optional parameter in JPQL needs a typed `is null` test (`cast(:afterTs as LocalDateTime) is null`, since Postgres refuses a bare `? is null` as untyped) and an absent specification contributes no predicate at all. A task's history pays that cost the other way, with **two finders** instead of one guarded query - see *Recording a round of a chore*. Two consequences to keep in mind: the actor is fetched by `AuditLogSpecs.withActorFetched()` instead of an `@EntityGraph`, and that fetch **must not** be added to a count query — Hibernate rejects a fetch whose owner is not in the selection, which is why the specification checks the query's result type. `AuditLogSpecsTest` guards both, since `LazyFetchContractTest` can only see annotations. One more consequence worth keeping: everything the read path is built from (`AuditLogSpecs`, `AuditLogFilter`, `AuditLogVisibility`, `AuditEntityRefs`, `AuditContext`) is **package-private**, so the package offers callers the entity, the repository, the service and the two constant classes and nothing else — a helper here is an implementation detail, and a new one should stay one. And the entity is addressed by **string** inside a specification, so those paths are private constants rather than inline literals — a mistyped one compiles and fails only on the first query that walks it, which no amount of test mocking sees.

Two parameters is already enough to bind as an object rather than as loose `@RequestParam`s: a `@Max` on a bare parameter throws `ConstraintViolationException`, which has no handler and so answers **500** to what is plainly a 400. `AuditLogQueryRequest` is that object, and 2d's filter fields join it rather than arriving beside it.

**What a read returns** — `AuditLogResponse` is `{uid, action, actionMessage, entity: {type, ref, name}, actor, ipAddress, changedFields, dateCreated}`, with `ipAddress` populated only under the rule below and `changedFields` on a tracked update and on the four round events, as `[{field, from, to}]` where `from`/`to` are absent unless that field's value was safe to keep - a round names its `dueDate` with a `to` alone, having moved from nothing. No internal key appears in it: the entry is addressed by its own `uid`, and the stored `entity_id` is translated into the identifier the API addresses that entity by. `AuditEntityRefs` does the translating, **per page and per type** — one query for every `TASK` id in the page, one for every `GROUP` id, and since V38 one for `CATEGORY` and one for `TAG` as well, now that those carry a uid too. Every type the trail can hold is uid-addressed, so an `entityRef` is always a uid and a type this version does not know resolves to nothing rather than being parsed as an id. The lookup is still **by the id the trail stored**, so an entry written before V38 resolves to the uid its target was given. A per-row resolve would be a query per entry on the project's most-read feed. A target that no longer exists resolves to `ref: null` rather than failing — the trail is append-only and outlives what it describes; the `type` still stands, so an entry always says what kind of thing it was about.

**The entity's `name` comes off the same row** (`AuditEntityRef {ref, name}`), which is what makes an entry about a **deleted** chore or label renderable at all. The rows are loaded already - resolving the uid is what loads them - so the name is free: no extra query, no extra request, and nothing is stored on the entry itself. Without it a client had to look the target up by uid to label the row, and that lookup **404s** once the target is deleted, which is exactly the entry a reader most wants to understand. `name` is populated for `TASK`, `GROUP`, `CATEGORY` and `TAG` and **deliberately null for `GROUP_MEMBER` and `USER`**: the rule is *the trail publishes a name where the entry's own message already publishes it*. A chore's message reads `Task "Dishes" deleted`, so the name is already out; a membership's reads `Member removed from group` and an account's `Password changed`, naming nobody, so resolving a person here would disclose what the message chose to withhold - and `GroupMember` has no name of its own, only a lazy `user` the feed's non-transactional read could not walk anyway. A reader who may see people's names gets them from the roster and from the entry's `actor`.

One thing a client has to keep straight: **`entity.name` is the name now, `actionMessage` holds the name as it was.** After a rename the two differ, and that is correct - the message is the record of what happened, while `name` is what to put on anything the reader can click. `actor` is the `UserSummaryResponse`, so "Alice Johnson created task X" is renderable from one row; it is null on entries written by the public auth endpoints, where the security context has no caller. **`ipAddress` is shown only to the person it belongs to.** A group trail never carries one at all: it is read by every member, and a member's address is theirs rather than the household's. An account history carries one **per entry**, and only where the actor is the reader - because an account's own history also holds what somebody else did to it (a super-admin's `ROLE_CHANGED` or `ACCOUNT_DELETED` is recorded on the *target* user, with the admin's address), so a per-feed rule would hand the subject an administrator's IP. The split lives in two factories, `AuditLogResponse.from` (no address) and `withIpAddress`: the plain name is the safe one, so a third feed added later leaks nothing by default. Support reading addresses across the platform is a later admin surface, not a widening of these two.

Rendering a name is why the actor is fetched in the query rather than lazily — by `AuditLogSpecs.withActorFetched()` rather than an `@EntityGraph`, since there is no declared finder left to annotate; see *Why specifications*.

**What an update changed** — an `UPDATE` entry used to say only that something was edited: a rename, a description edit and a photo swap on one group were three identical rows, and `rotateInviteCode` records `UPDATE` on `GROUP` too, so a rotation was indistinguishable from a rename. `changed_fields` (V28, `JSONB`, nullable, no GIN index) names the fields the update touched, as `AuditChanges` collects them. **A value is withheld unless the call site discloses it** (V29 turned each element from a bare name into `{field, from, to}`). `set` records the name alone; `setVisible` keeps what the field moved between, and `track` never keeps anything. The default is the safe one for the same reason `ipAddress` is: the trail is append-only and a group's is read by every member, so a value kept here is kept forever and shown to everyone who can see the entry. **Disclose only a value that is already visible on the thing itself and means nothing out of context** - an enum, a flag, a number, a date, a presentational token. Never text a person wrote (`name`, `description`), never an image key, never a secret (`inviteCode` is tracked by name and must stay that way - its value is a join credential), and never an internal id: `assignedToUid` names the field only - a membership uid says nothing to a reader, and showing "assigned from Bob to Alice" needs the member resolved to a name, a later change and deliberately out of scope. Type is a hint, not the rule: `categoryUid` is a reference and withheld like the rest, while `priority`, `status` and `recurrenceType` are now real enums whose values a reader most wants. The old value has to be read before the setter overwrites it, so `AuditChanges.set(field, getter, setter, newValue)` does both in one call rather than leaving a tracked field that nobody set; `track(field, old, new)` is for an association, compared by id because two loads of one row are not the same object. Blank text and absent text compare equal, so a form posting an empty box over an empty column is not a change. **An update that changed nothing writes no entry at all** - the skip lives in `recordEvent`, not at the 8 call sites, so an empty `AuditChanges` means "nothing moved" while a null one means "not a tracked update" and always writes. Field names are the **DTO's**, not the column's (`nextDueDate`, `assignedToUid`), since the FE renders them. `AuditTrackedFieldsTest` is both the guard and the register: it reflects over each request DTO and fails until every field sits in exactly one of **values shown** / **names only** / **untracked**, so the question "which values does the trail persist" is answered by opening one file. It guards a silent failure - a new DTO field wired into an update without a tracking call audits as nothing at all - and a second one, a field quietly moved into the disclosing bucket. Two tracked fields have no DTO and so are not in it: both `role` changes take an enum, and `inviteCode` is rotated by an endpoint with no body.

**What's audited** — the mutating service methods call `recordEvent(...)`:
- Domain (group-scoped): `Task`, `Group`, `Category`, `Tag` CREATE/UPDATE/DELETE; `GroupMember` MEMBER_ADDED/ROLE_CHANGED/MEMBER_REMOVED/MEMBER_LEFT (leaving is its own action, distinct from being removed); a chore's rounds on the `Task` itself - COMPLETE, TASK_SKIPPED, TASK_MISSED, COMPLETION_UNDONE - plus TASK_CLAIMED, TASK_ASSIGNED and TASK_ARCHIVED, each its own action so a feed can tell them apart without reading the changed fields.
- Auth/account (group-less): REGISTER, LOGIN, LOGOUT, ACCOUNT_DELETED, user profile UPDATE, EMAIL_VERIFIED, PASSWORD_RESET, and LOGIN_FAILED on every credential rejection where the user is known. A login attempt for an **unknown email** is not audited — `entity_id` is `NOT NULL` and there is no user id to record (it stays a WARN in the ops log only). These run on anonymous endpoints, so they use `AuditLogService.recordAccountEvent(userId, …)`, which sets the actor to the subject (the security context has no caller) so `actor_user_id` is populated.

## Database design

### Schema conventions

- **Column naming**: `snake_case` throughout. PK is `id_<entity>`, FKs are `<referenced_entity>_id` or descriptive (`created_by`, `assigned_to`, `added_by`).
- **Types**: `BIGSERIAL` for PKs, `VARCHAR(N)` for bounded strings, `TEXT` for unbounded, `TIMESTAMP` for dates (no timezone in column — application enforces UTC via injected `Clock` bean), `BOOLEAN` for flags, `JSONB` for structured data.
- **Defaults**: `is_active DEFAULT TRUE`, `date_created DEFAULT NOW()`, `date_updated DEFAULT NOW()`, `is_read DEFAULT FALSE`.
- **Reserved words**: `user` and `group` are quoted as `"user"` and `"group"` everywhere — SQL, JPA `@Table`, and Spring Data queries.
- **Cascades**: `ON DELETE CASCADE` on `device → user`, `task_tag` FKs, `refresh_token → user`, `refresh_token → device`, `user_settings → user`, `notification_settings → user`, and all three two-factor tables → `user`. All other FKs have no cascade — application handles deletion logic.

### Indexes

Every FK column is indexed. Additional indexes on:
- `user`: `email`, `uid`, `google_sub`
- `group`: `uid`, `invite_code`
- `task`: `group_id`, `assigned_to`, `default_assignee`, `status`, `priority`, `uid`
- `notification`: `(user_id, is_read)` composite for unread queries
- `audit_log`: `(entity_type, entity_id)` composite, `date_created` for time-range queries, `actor_user_id` for by-user activity queries
- `refresh_token`: `token` (unique, for lookup by hashed value), `user_id` (for bulk revocation), `device_id` (per-device revocation + active-session lookup)
- `user_settings`: unique `user_id` (one row per user; the UNIQUE constraint backs every lookup, so no separate index)
- `notification_settings`: unique `(user_id, type)` (one row per user per type; leftmost-prefixed on `user_id`, so it also backs the per-user list)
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
| V21 | `notification_settings` (one row per user per notification type: `in_app`, `email`; unique `(user_id, type)`, cascade on user delete) | `user` |
| V22 | `user_two_factor` (one factor per user: `provider`, `factor_ref`, `secret_encrypted`, `digest`, `is_enabled`, `confirmed_at`, `last_used_step`), `two_factor_recovery_code` (hashed, single-use), `two_factor_challenge` (hashed opaque token, `expires_at`, `attempts`, `consumed_at`); all cascade on user delete | `user` |
| V23 | Adds `group_member.uid` + unique index (backfilled; no new table) | `group_member` |
| V24 | `upload` (one row per signed upload: `uid`, internal `storage_key`, `purpose`, `content_type`, `size_bytes`, `status`, `date_attached`; CHECK on both enums) | `user`, `group` |
| V25 | Replaces `group.photo_url` with `photo_uid` FK to `upload(uid)` — a group photo is an upload of ours, not a pasted URL (existing links discarded) | `group`, `upload` |
| V26 | Adds `audit_log.uid` (backfilled with `gen_random_uuid()`, then `NOT NULL` + unique) — the trail was the last readable table handing out its PK | `audit_log` |
| V27 | Swaps `idx_al_group_id` and `idx_al_entity` for the keyset composites `(group_id, date_created DESC, id_audit_log DESC)` and `(entity_type, entity_id, date_created DESC, id_audit_log DESC)` — each covers the index it replaces as a prefix | `audit_log` |
| V28 | Adds `audit_log.changed_fields` JSONB — an update entry names the fields it touched instead of saying only that something was edited | `audit_log` |
| V29 | Converts `changed_fields` from a list of names to objects, so a field whose value is safe to keep carries it too | `audit_log` |
| V30 | Adds `idx_al_group_actor_keyset` — a group trail narrowed to one actor still pages by keyset | `audit_log` |
| V31 | Adds `user.photo_uid` FK to `upload(uid)` — a profile picture can be an upload of ours. Only adds: `photo_url` stays as the Google fallback, and nothing is backfilled | `user`, `upload` |
| V32 | Widens `task_completion` into an instance record (`due_date`, `outcome`, `is_active`, `minutes`; `group_member_id` nullable; partial unique on `(task_id, due_date)`), and moves both task and completion photos onto `upload(uid)` | `task`, `task_completion`, `upload` |
| V33 | Replaces the plain `unique(group_id, name)` on both labels with a unique index on `(group_id, lower(name))` — a name is taken regardless of case, and (not being partial on `is_active`) stays taken after a delete | `category`, `tag` |
| V34 | Adds `idx_tc_task_completed` on `(task_id, date_completed DESC, id_task_completion DESC)` for the history keyset, and drops `idx_tc_task_id`, which it covers as a prefix | `task_completion` |
| V35 | Adds `task_id` (no FK) so a completion photo records which chore it was signed for, and drops `fk_upload_user` and `fk_upload_group` - an upload's target is provenance, not an association | `upload` |
| V37 | Adds `task.default_assignee` FK to `group_member` plus its index - whose chore it normally is, beside `assigned_to`, which is whose round it is now | `task` |
| V38 | Gives `category` and `tag` a `uid` - backfilled, then NOT NULL and unique, which is also the index every lookup needs - so a label is addressed like everything else a client holds on to | `category`, `tag` |
| V36 | Drops `NOT NULL` from `task.priority` - a chore nobody triaged is its own state, and the `CHECK` needs no change since `NULL IN (...)` is unknown rather than false | `task` |

Next available version: **V39**.

### Dev seed data

Dev-only seed data lives in `src/main/resources/db/seed/R__seed_data.sql` — a Flyway **repeatable migration** that runs after all versioned migrations. The dev profile adds `classpath:db/seed` to `spring.flyway.locations`; prod only has `classpath:db/migration`, so seed data never touches production.

The seed creates a realistic dataset: 3 users (alice@ Google-linked; bob@/charlie@ email+password, dev password `DevPass1!`), 2 groups, 5 group members (including a multi-group user), categories, tags, 8 tasks with varied statuses/priorities/recurrence, task-tag associations, completions (one with photo proof), notifications (read/unread mix), audit log entries, devices, and settings (only alice@ has saved user settings and two notification-settings rows — bob@/charlie@ exercise the lazy default path with no rows at all).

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
| `EMAIL_DELIVERY_FAILED` | register (503), when the mail provider refuses | tell them to try again shortly; nothing was created |

Rules for adding one:
- A code is never finer-grained than the message it accompanies. The five unusable-challenge cases share
  one code *and* one message on purpose, so a caller learns nothing about a token they don't hold.
- The generic login failure (unknown email / wrong password / OAuth-only) stays **uncoded** — a code there
  would be an account-enumeration oracle. `AuthServiceTest` asserts the thrown type carries no code.
- Codes that name account state (`EMAIL_NOT_VERIFIED`, `ACCOUNT_DEACTIVATED`) are only reachable *after*
  the caller proved ownership, which is why the login flow checks the password first.
- `EMAIL_DELIVERY_FAILED` is deliberately **not** returned by forgot-password or resend-verification,
  even though those also depend on an email. See **Email delivery policy**.

### How an email is composed

A template declares its content as a list of `EmailBlock`s (`common/email/html/`) - heading, paragraph,
note, button, code, data row - and `EmailLayout` renders that one list **twice**: as the HTML document
and as the plain-text part. Neither part is written by hand, so the two cannot drift; adding an email
means adding a template, and adding a kind of content means adding a block.

- **Both parts, always.** The message is multipart/alternative. The text part is the fallback for clients
  that will not render HTML, and an HTML-only message also scores worse with spam filters.
- **A button always carries its URL in full** underneath it, because a client may strip the button and a
  reader may not be able to tap it.
- **Blocks escape what they interpolate** (`EmailBlock.escape`). This matters: the sign-in alert prints a
  device name derived from the caller's own `User-Agent`, which would otherwise be markup injection into
  the message body. Plain text had no such hole, HTML does.
- **Tables and inline styles, px and hex.** Outlook on Windows renders with Word's engine - no flexbox,
  no grid, no CSS variables, no rem.
- **The logo is attached inline** (`src/main/resources/email/logo.png`, content id `logo`), not linked:
  an inline part renders without the reader allowing remote images, and there is no URL to keep alive.
  It is the light-blue mark on the slate header band, which stays slate in both schemes, so one asset
  covers both. `addInline` must be called **after** `setText` or the image silently detaches.
- **Dark mode is honoured where it can be.** `color-scheme`/`supported-color-schemes` plus a
  `prefers-color-scheme` block (the only styles that cannot be inline, since a media query needs a class)
  give a true dark scheme in Apple Mail and Outlook. **Gmail ignores it on every platform** and
  force-inverts instead, which is why the light palette avoids pure white and the brand band is solid.

### Email delivery policy

`EmailTemplates` (`common/email/`) holds every email the app sends as an `EmailContent` record - subject,
both body parts and a `Delivery` (`common/email/Delivery.java`) that decides what happens when the
provider refuses. `EmailService.send(to, content)` is the **only** way out to the mail provider and
applies that policy, so the failure behaviour of a flow is a property of its template, not of its caller:
a service picks a template, it cannot pick what a refusal means.

- **`ADVISORY`** — caught, logged at WARN (subject only, never the body: bodies carry codes, links and
  device details), never rethrown. Correct whenever the operation has already happened: a sign-in alert,
  a password-changed notice, a 2FA change. *A refused sign-in alert used to 500 the whole login, because
  `createRefreshToken` is `@Transactional` and the throw rolled the device row back with it.*
- **`ESSENTIAL`** — caught, logged, rethrown as `EmailDeliveryException` → **503** with
  `EMAIL_DELIVERY_FAILED`. Used by registration: the account is unusable until the code arrives, and
  because `register` is `@Transactional` the failure discards the half-made user so the caller can simply
  register again.

**The choice is not "how important is this email".** It is *does this endpoint have a branch that sends
nothing* — because if it does, an error on the sending branch tells the caller which branch ran:

| Flow | Policy | Why |
|---|---|---|
| `register` | ESSENTIAL | **Both** branches email (verification code, or the "account already exists" notice to the real owner), so an outage fails both identically and leaks nothing |
| `forgot-password` | ADVISORY | Unknown or deactivated addresses are a silent no-op, so a 503 for a real one would be an account-existence oracle. The user simply gets no email — accepted deliberately |
| `resend-verification` | ADVISORY | Same shape: a no-op for unknown or already-verified addresses |
| `verify-email`, `google` | ADVISORY | The welcome email. Both senders are `@Transactional`, so an essential failure would roll back the verification or the account creation itself - a mail outage would stop people finishing sign-up |
| everything else | ADVISORY | The operation already committed |

This is why the registration-attempt notice is ESSENTIAL although it creates nothing: it exists to avoid
revealing account existence, so it has to fail in step with the branch it is hiding.

Not covered: latency. Advisory sends are still synchronous, so a slow provider adds up to the 5s SMTP
timeout to the request. `@Async` would fix that but introduces send-before-commit and send-after-rollback
problems, so it is deliberately a separate change.

### Generated contract

The authoritative contract is **`docs/openapi.json`**, generated by springdoc (3.x, the line that tracks Spring Boot 4.x) from the controllers, DTOs and Bean Validation annotations. The catalog below is a human orientation summary, not the contract — when the two disagree, the spec is right.

- **Live spec** at `/v3/api-docs`, **Swagger UI** at `/swagger-ui.html`. Both are generated from the running context, so they always match the code. Both are **disabled in prod** (`springdoc.api-docs.enabled=false`) — the endpoint map is not something to publish.
- **The committed file keeps itself current**: `OpenApiSpecExporter` (dev profile only) rewrites `docs/openapi.json` on startup whenever the generated spec differs, and leaves it alone otherwise. Output is key-sorted and pretty-printed so diffs are readable and don't churn, and `servers` is pinned to a relative `/` so the file doesn't depend on which port the app ran on.
- **Descriptions come from Javadoc**, not annotations: therapi retains it at runtime, so a method's Javadoc becomes the operation summary/description, `@param` documents path parameters and `@return` the response. Improving a comment improves the spec; there is no second copy to maintain.
- **Auth is modelled, authorization is not.** A global bearer-JWT requirement marks every endpoint as needing a token, and the public auth endpoints opt out with an empty `@SecurityRequirements`. springdoc does not read `@PreAuthorize`, so **which role** an endpoint needs is not in the spec — a client cannot predict a 403 and must handle it at runtime.
- **Shared error responses** (`400`/`401`/`403`/`429`/`500`) are attached by rule in `OpenApiConfig` rather than annotated per operation: `400` only where an operation takes a body or parameters, `403` only where it is not public. `404` and `409` are left per-operation on purpose — any automatic rule would be wrong somewhere (`POST /api/groups/join` returns 404 with no path variable; a list endpoint with one never does).
- **What the spec cannot say**: semantics. "Rejoining does not restore an admin role", "unknown and soft-deleted invite codes return the same error" — that knowledge lives in this document. The spec is authoritative on shapes, this file on behaviour.

### Endpoint catalog

| Resource | Base path | Identifier | CRUD | Notes |
|---|---|---|---|---|
| User | `/api/users` | `/{uid}` | GET `/me`, GET, GET all, PUT, DELETE, PUT `/{uid}/role` | No POST — creation via auth flow; `/me` is the caller's own profile (no identifier, resolved from the JWT); role change and DELETE are SUPER_ADMIN-only (users deactivate their own account via `/api/account/deactivate`); DELETE soft-deletes, releases the photo, ends the account's group memberships and revokes every session, and answers 404 for an account already closed - see **Closing an account**. `PUT /{uid}` is the subject themselves or a SUPER_ADMIN, and takes the name parts plus a `photoUid` **only the subject may send**. A read answers with `photoUid` *or* `photoUrl`, never both — see **Setting a profile photo** |
| Account | `/api/account` | — | POST `/change-password`, POST `/set-password`, GET + POST + DELETE `/connected-accounts`, POST `/deactivate`, GET `/2fa`, POST `/2fa/setup`, POST `/2fa/enable`, POST `/2fa/disable`, POST `/2fa/recovery-codes` | Self-scoped account security — caller from the JWT. Change/set password rotate sessions (revoke all, keep current device, return new tokens); `/connected-accounts` lists + links/unlinks Google (link requires the Google email match the account email; unlink blocked without a password — lockout guard); `/deactivate` soft-deletes + revokes all sessions; `/2fa*` enrolls and manages the authenticator second factor (not yet enforced at sign-in). Change/set password and deactivate additionally require a current second-factor code while two-factor is on |
| Group | `/api/groups` | `/{uid}` | Full CRUD, GET `/mine`, POST `/join`, POST `/{uid}/invite-code` | POST generates uid + invite code, and makes the creator GROUP_ADMIN. `/mine` lists the caller's own groups with their `myRole`, narrowed and ordered by optional query parameters (`q`, repeatable `role`, `sort` - see **Filtering a list endpoint**); `/join` redeems an invite code; `/{uid}/invite-code` rotates the code (GROUP_ADMIN); `GET /{uid}/members` is the group's own member collection (any member or platform ADMIN), served here because the members are part of the group resource while an individual membership is managed through `/api/group-members`. It takes `status` (`ACTIVE` by default, or `FORMER`/`ALL`) - see **Reading a group's former members**. `GET /{uid}/task-stats` is the household's share - who did how much over a window, see **Reading the share**. `GET /{uid}/categories` and `GET /{uid}/tags` are served here for the same reason - a household's labels are part of the group resource, so the household names itself in the **path** and only a real filter (`q` on tags) stays in the query string. Both are **members only**, deliberately unlike the roster: a platform ADMIN is refused, matching the item endpoints. Both also take `status` (`ACTIVE` by default, or `DELETED`/`ALL`), and `GET /{uid}/task-names?q=` is the chore picker that goes with them - see **Reading what was deleted**. Every group response carries `memberCount`, and PUT also attaches the group's photo by upload uid (see **Attaching an uploaded image**), while POST refuses one; `GET /{uid}` carries the caller's own `myRole` too (not just `/mine`) — a group opened by uid can tell admin from member without inferring it from `inviteCode` |
| Task | `/api/tasks` | `/{uid}` | POST, GET one, PUT, POST `/{uid}/archive`, DELETE, POST `/{uid}/complete`, POST `/{uid}/skip`, POST `/{uid}/claim`, PUT `/{uid}/assignee`, GET `/{uid}/completions`; the household's board is GET `/api/groups/{uid}/tasks` | The board is the group's sub-resource, served by `GroupController` and open to any member: page-numbered (`?page=&size=`, 20 by default, 100 at most) and answering `TaskBoardPage`, with nine optional filters and five orderings - see *Reading the board*. A task belongs to a household and is addressed by **its own uid**. POST takes `groupUid` in the body and needs membership of it; the **author comes from the JWT**, never the request. GET one is any member of the task's household; PUT, archive and DELETE are the **author or that household's admin** (`@taskSecurity`), so no platform role reaches a chore from outside the home. The request carries no `status` - archiving is its own endpoint, and completing is `POST /{uid}/complete`, which only the assignee may call (an unassigned one-off is claimed in the same call, while a repeating chore is handed back to its `defaultAssigneeUid` instead) and which refuses a round that is not due yet - see **Recording a round of a chore**. An assignee (by membership uid) or category from another household answers **404**, not 403, so the response never confirms the uid exists somewhere. `tagNames` carries the task's labels as a member types them, up to `FieldLimits.TASK_TAGS`, and the response carries them back as `tags` - see **Tagging a task**. No list endpoint yet: the board ships with its filter, and `GET /api/groups/{uid}/task-names?q=` is a name list rather than a list of chores - see **Reading what was deleted** |
| Category | `/api/categories` | `/{uid}` | POST, GET one, PUT, DELETE | A household's filing system. Reading one is any member (`@categorySecurity.canView`), writing is its **group admin** (`canManage`). POST takes `groupUid` in the body, which an edit cannot change. DELETE answers **409 naming the count** while any live task is still filed under it — see **Naming a category or a tag**. The **list is not here**: a household's categories are `GET /api/groups/{uid}/categories`, since the group identifies the collection rather than filtering one, and it takes `status` to reach the deleted ones. Addressed by `uid` (V38), like everything else a client holds on to, and the response carries `isActive` and names its household by `groupUid` |
| Tag | `/api/tags` | `/{uid}` | POST, GET one, PUT, DELETE | A loose label, and the one resource with a **per-field** write rule. **Any member may create one and set its color**; renaming or deleting one changes every task carrying it, so those are the group admin's. PUT is therefore admitted on membership and the rename refused by `TagService` - see **Who may rename a tag**. DELETE has no usage check, unlike a category: the `task_tag` rows stay and the label simply stops being shown. The list is the typeahead, at `GET /api/groups/{uid}/tags?q=`, with `q` matched case-insensitively anywhere in the name and `status` reaching the deleted ones; the response carries `isActive` |
| GroupMember | `/api/group-members` | `/{memberUid}` | POST, GET one, PATCH `/{memberUid}/role`, DELETE `/{memberUid}` | A membership is addressed by **its own uid**, never an internal id. The group is read off the membership, so each `@PreAuthorize` resolves the membership's group and then the caller's role in it (`canViewMember`/`canManageMember`) — a membership in a group the caller is not in is **403**, like the group itself. The response carries a `UserSummaryResponse` (uid, name, last name, and `photoUid` *or* `photoUrl`), so a roster renders from one call; `addedBy`/`removedBy` are the same shape. POST takes `groupUid` in the body and is **SUPER_ADMIN only** (platform tooling: a household admin invites by sharing the invite code, the only route that asks the joiner's consent). DELETE is both removal and leaving — the service compares the caller to the membership's user and records `MEMBER_LEFT` instead of `MEMBER_REMOVED`, so one endpoint still yields two distinct events |
| Device | `/api/devices` | `/{id}` | GET (list mine), POST (register push token), PATCH (rename), POST `/{id}/logout`, DELETE `/{id}`, DELETE (all mine) | Self-scoped — caller resolved from the JWT, no `userId` param. GET returns the caller's devices with `activeSession`/`currentDevice` flags; `/{id}/logout` revokes that device's session; DELETE `/{id}` removes the device (+revokes). Collection DELETE removes **every** device and revokes every session, the caller's own included — it ends the calling session, so the client must redirect to sign-in |
| UserSettings | `/api/user-settings` | — | GET (own), PUT (own) | Self-scoped, no identifier in the path — caller from the JWT. `theme` (LIGHT/DARK/SYSTEM) + `locale` (EN/DE/SL). The row is created lazily on the first PUT; a GET for a user with none returns the defaults without writing. Two first-time PUTs racing is safe — the one losing the `unique(user_id)` insert retries in a fresh transaction and updates the winner's row |
| NotificationSettings | `/api/notification-settings` | `/{type}` | GET (own matrix), PUT (own, one type), PUT `/batch` | Self-scoped, no user identifier in the path — caller from the JWT; the only path variable is the notification type. GET always returns one entry per `NotificationType` (`TASK_ASSIGNED`/`TASK_COMPLETED`/`TASK_REMINDER`/`MEMBER_JOINED`), merging the defaults for types with no row, so a client never needs to know them. PUT replaces one type's channels and creates the row lazily; a racing first write retries like `user-settings`. PUT `/batch` applies several entries in one transaction (type in the body, omitted types untouched, duplicate types → 400) and returns the whole matrix read back after the writes — the literal `/batch` outranks the `/{type}` template, so it is not parsed as a type. These are **preferences only** — nothing reads them yet, the delivery pipeline is a later phase |
| TaskCompletion | `/api/task-completions` | — | POST, GET by task, GET by member | GET requires `?taskId=`; `/member/{id}` |
| Notification | `/api/notifications` | — | GET, GET unread, count, PATCH read | All GETs require `?userId=`; PATCH `/{id}/read` |
| Upload | `/api/uploads` | `/{uid}` | POST, GET one | Signed URLs for images; the bytes go browser-to-bucket and never pass through the API. POST records a `PENDING` upload and returns a 5-minute signed PUT — the content type and exact length are **part of the signature**, so the bucket itself refuses anything else. Who may ask depends on the purpose (`@uploadSecurity.mayCreate`): a `GROUP_PHOTO` needs that group's admin and a `USER_PHOTO` is the subject's own, so a signature is never handed to someone who could not use the result. GET returns a short-lived signed read URL rather than a redirect, so the envelope still applies and the frontend can hold one for its lifetime; a pending upload is readable only by whoever asked for it, an attached one by whoever may see the thing it hangs on — see **Who may read an uploaded image** |
| AuditLog | `/api/audit-logs` | — | GET `/groups/{groupUid}`, GET `/account` | Two scopes, nothing else: one household's trail, and the caller's own account history (self-scoped, no identifier in the path). The group scope admits **any** active member and narrows per row — an admin reads all of it, a plain member their own actions plus the history of what they created. A non-member, an unknown uid and a soft-deleted group all answer 403 alike, so neither existence nor membership leaks. Both scopes are cursor-paged (`?cursor=&limit=`, 20 by default, 100 at most) and return a page, not a bare list, and both take the same filters (`?entityType=&entityRef=&actorRef=&dateFrom=&dateTo=`), with `actorRef` on a group trail reserved to a group admin unless a member names themselves — see *AuditLog design* |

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

Entities with a `uid` field (User, Group, Task, GroupMember, Upload, Category, Tag) use `/{uid}` as the path variable. All other entities use `/{id}` (the Long PK). This is intentional — UIDs are opaque external identifiers, while internal PKs belong to subordinate entities that are never referenced outside the API. The rule covers **query parameters and response bodies too**, not just paths: `?groupId=<pk>` on the old member endpoints was what forced `GroupResponse`, `MyGroupResponse`, `GroupMemberResponse` and `UserResponse` to publish their internal ids, and all five were fixed together. A subordinate entity a client has to address gets a uid rather than having its PK exposed — which is why `group_member` gained one (V23), and `category` and `tag` later gained theirs (V38).

**Why the labels were rotated (V38).** They had been written down as a deliberate exception - addressed by `id`, with the household named by `groupUid` - and the exception did not hold up. A `TagResponse` is embedded in **every** task's response, so the most-read endpoint in the product handed a primary key to the frontend on every row, and `TaskResponse.categoryId`, `TaskUpdateRequest.categoryId` and the board's `categoryId`/`tagId` filters carried the same key in and out. A label is not a subordinate row a client never names: it is a thing the frontend holds, bookmarks, filters by and sends back. The rotation is the whole surface at once - 6 paths, both responses' own identifier, 4 task-side fields, both authorization resolvers and the trail's references - because a half-rotated identifier is worse than either end of it. What stays on a `Long` id is what a client really does address once and forget: a chore's history entry, a device, a notification.

**URI shape.** Two rules keep the surface predictable:
- **No path deeper than `collection/item/collection`.** `GET /api/groups/{uid}/members` is the limit; `/api/groups/{uid}/members/{memberUid}` is not. An item of a sub-collection is addressed at its own top-level collection instead.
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

- **Every controller owns one URI prefix.** `GroupMemberController` is `/api/group-members`, not a second controller mapped under `/api/groups`. The one place a resource appears under another is a *collection* that genuinely belongs to the parent, and it is served by the parent's controller — `GET /api/groups/{uid}/members` lives on `GroupController`.
The cost is that an item-level endpoint has no parent id in the path, so authorization resolves the parent from the item (`@groupSecurity.canManageMember(#memberUid)` loads the membership, reads its group, then checks the caller's role there) — one extra lookup, in exchange for URIs that stay flat as the domain grows.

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
- Library: jjwt 0.12.6

**Stateless authentication**: the token carries everything needed to authenticate *and* authorize a request (identity + platform role), so `JwtAuthenticationFilter` builds an `AuthPrincipal` (record: `userId`, `uid`, `email`, `role`) straight from the claims with **no database load per request**. The trade-off is *bounded staleness*: a role change or account deactivation only takes effect at the next token **refresh**, so `RefreshTokenService.refresh` re-checks `is_active` (revokes all tokens + denies if deactivated) and re-reads the role into the new access token. The access-token TTL (15 min in prod) is that staleness window. Instant revocation would need a store-backed blocklist (e.g. Redis) — deliberately deferred.

**Why the token carries the internal PK.** The `userId` claim is an internal primary key, and everywhere else those are kept out of the API surface — so this is a decision, not an oversight. It is acceptable because the access token never reaches an untrusted holder: the web client is a BFF that seals both tokens inside an **encrypted** (JWE) httpOnly cookie, so the browser holds ciphertext it cannot read and only our own server opens it. The claim is what keeps `JwtAuthenticationFilter` free of a database load — without it `AuthPrincipal` could carry only the uid, and every service resolving an actor would need a `findByUid`, one query per request on paths that currently do none.
**The condition that reverses this:** a client that holds the access token directly — a native mobile app, or a browser SPA without the BFF — can read the claim, and then it should come out (resolving uid → id behind an immutable cache, since that mapping can never go stale). Until then the exposure is bounded, and note what makes it harmless: **no endpoint accepts a client-supplied user PK**, so learning one buys nothing. `/api/notifications?userId=` is the exception and the reason it is a priority fix, not a cosmetic one.

**Refresh token (opaque)**:
- 32-byte cryptographically random value (via `SecureRandom`), Base64url-encoded
- Stored in DB **SHA-256 hashed** (not plaintext) — raw token only sent to client
- Expiration: **14 days** (configurable via `jwt.refresh-expiration` in ms)
- **Single-use with rotation**: each refresh revokes the old token and issues a new pair
- Logout revokes **all** refresh tokens for the user
- Scheduled cleanup (`@Scheduled`, every 6 hours) purges expired and revoked tokens from DB (the other scheduled jobs: the password-reset token purge, the hourly two-factor challenge purge, and `UploadSweeper`)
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
- **Tiers** (`ratelimit.*` in `RateLimitProperties`, overridable per env): auth 10/min, register 5/hour, refresh 20/min, forgot-password 5/hour, reset-password 10/min, two-factor verify 10/min, api 120/min per user + 300/min per IP, join 10/hour per user, upload 20/hour per user. The upload tier is additive and sits on the exact path `/api/uploads`, so asking for signatures is quotaed while reading images back stays on the api tiers — one screen reads many. The two-factor tier is keyed by IP and caps code guessing across fresh challenges; the 5-attempt cap only covers one challenge.
- **The join tier is additive, not alternative.** `POST /api/groups/join` is authenticated, so it passes the per-user and per-IP api buckets *and* its own tighter `join` bucket. Every other tier replaces the default; this one stacks, so a guessable 8-character invite code keeps the general api protections as well.
- **Client IP** comes from `ClientIpResolver`, not `getRemoteAddr()`. Behind Cloudflare the socket address is an edge node shared by unrelated users and rotating per connection, so keying on it made one abuser's quota everybody's: a single attacker could exhaust the 10/min `auth` tier for every user at once. The resolver yields the end user's address for our own frontend's traffic and the caller's own address for anyone else — see **Client IP resolution**.
- **Rejection:** 429 with a `Retry-After` header and the JSON `ApiResponse` envelope (written directly — filters run before Spring MVC). Skips `/actuator/**` and `/error`; disable entirely with `ratelimit.enabled=false`.
- **Deferred (seams, not built):** a Redis-backed store (only if >1 instance) and a Cloudflare edge layer (volumetric DDoS shield). Per-account buckets on login and forgot-password are the natural next control, since an attacker can rotate IPs but not the victim's email.

### Client IP resolution

`common/web/ClientIpResolver` is the single place the end user's IP is determined, for two consumers with different needs: attribution (the audit trail, new-sign-in emails) wants *who acted*; `RateLimitFilter` wants a key *the caller cannot choose*. It returns both the address and whether it came from a trusted hop.

Browsers never reach the API directly — the Next.js BFF calls it server-to-server — and Render fronts both services with Cloudflare. So `getRemoteAddr()` (with `server.forward-headers-strategy=native`, which resolves the *immediate* caller) is a Cloudflare edge address, never the user. The BFF therefore reads `CF-Connecting-IP` off the browser's request and forwards it as `X-Device-Ip`.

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

**Email registration**: validate input (`@Email`, `@ValidPassword` password — see *Password policy*, `@NotBlank` name/lastName) → look up the email. **If it already exists**: send the owner an "account already exists" email and return the same neutral response (no create, no 409) — so the caller can't tell the address is taken (enumeration-safe). **If new**: hash password (BCrypt) → create User with random UID → generate & send a 6-digit verification code (5-min expiry). Either way the response is `AuthResponse.registrationPending(email)` — just the email + a neutral message, no JWT/uid/name. The verification email carries a prefilled link `${APP_BASE_URL}/verify-email?email=&code=` (the link only lands on the FE page — nothing verifies on GET, so a mail scanner's prefetch can't spend the single-use code) plus the raw code as a fallback.

**Email verification**: find user by email, filter out already-verified → find matching non-expired code → mark user `is_email_verified=true` → delete all user's codes → send the welcome email (see *Welcome email*) → generate JWT → return `AuthResponse`. All failure cases (unknown email, already verified, wrong/expired code) return same generic "Invalid email or code" error to prevent email enumeration.

**Resend verification**: find user by email, filter out already-verified → if found and unverified, generate & send new code. Always returns 200 with generic message regardless of email state (enumeration-safe).

**Forgot password**: find user by email → unknown or deactivated is a silent no-op; a Google-only account (no password) gets a "you use Google" email; a password account gets a single-use reset token (256-bit random, stored SHA-256-hashed via `SecureTokens`, 15-min expiry, prior tokens invalidated) emailed as `${APP_BASE_URL}/reset-password?token=`. Always returns the same neutral 200 (enumeration-safe). Rate-limited per IP (email-bomb protection).

**Reset password**: look up the token by its hash (must be unused and unexpired) → set the new password (`@ValidPassword`) → mark the email verified (mailbox control is proven) → mark the token used → **revoke all refresh tokens** (kills every session) → email a "password changed" notice → audit `PASSWORD_RESET`. No JWT is issued; the user signs in again. Invalid/used/expired tokens return a generic error.

**Email login**: find user by email (401 generic if not found) → **verify the password first** (401 generic "Invalid email or password" if wrong, or if the account is OAuth-only with no hash) → *only after a correct password* surface account state: `is_active` (401 "deactivated", code `ACCOUNT_DEACTIVATED`) then `is_email_verified` (401 `EmailNotVerifiedException`, whose envelope carries `code: "EMAIL_NOT_VERIFIED"` so clients branch on the code, not the message) → generate access JWT + refresh token → return `AuthResponse`. Checking the password before revealing any state keeps a wrong guess indistinguishable from an unknown email (anti-enumeration); the verify-prompt still reaches a legitimate user who proved ownership. An account that has **both** a password and a linked `google_sub` can sign in with either method (the old "different sign-in option" block was removed).

**Token refresh**: hash incoming refresh token (SHA-256) → look up non-revoked match in DB → check expiry (revoke + 401 if expired) → check `is_active` (revoke **all** user tokens + 401 if deactivated) → revoke old token → generate new access JWT (carrying the user's current role) + new refresh token → return `AuthResponse`. Unknown/revoked tokens return 401. This is the point where a deactivation or role change made mid-session takes effect.

**Logout (per-device)**: hash incoming refresh token → look up non-revoked match → revoke every refresh token on **that token's device** (a legacy token with no device revokes only itself). Invalid token returns 401. **Logout everywhere** (`/api/auth/logout-all`) is the same lookup but revokes every token for the user — the explicit "sign out all sessions" action from settings.

**Sessions & devices**: a sign-in is modelled as a `device` row plus its live refresh token. On login/verify/Google, `DeviceService.resolveLoginDevice` finds-or-creates the user's device by the `X-Device-Id` header (parsing the user-agent into a "Chrome on Windows"-style name via `UserAgentParser`, recording IP); the refresh token is bound to it, and rotation reissues on the same device so identity survives. Rotation also calls `DeviceService.recordActivity`, the single writer of device activity: it advances `last_used` and refreshes `ip_address` when the hop is trusted, so an address cannot sit on a network the user has left while the timestamp keeps moving. Both writes live in one method precisely so they cannot drift apart again. The address is therefore at most one access-token lifetime of *activity* stale — an idle session does not rotate, and so reports neither new time nor new place. A first sign-in on an unseen `(user, device)` emails a new-sign-in alert (keyed on device/UA, not IP, to avoid mobile-IP noise). It is **not** suppressed for a brand-new account, even though that means three emails in the first minute (code, welcome, alert): "the user has no other active devices" is also true right after `DELETE /api/devices`, so suppressing on device state would go quiet exactly when someone wipes their sessions over a suspected compromise - and would undo `isNew = device == null || returning`, which exists to alert on a removed device coming back.

**Removal is final, and a return counts as new.** `deleteMyDevice` soft-deletes (`is_active=false`) and revokes the device's tokens, but the login lookup is by `(user_id, client_device_id)` and deliberately ignores `is_active`, because that pair is unique — a removed device has to reuse its row rather than get a second one. So `resolveLoginDevice` treats a row it finds inactive as **newly seen**: `isNew` is true, which is the only input `createRefreshToken` reads, so the return alerts and audits exactly like a first sighting. It also resets `device_name` from the user-agent, since a device the user deliberately removed should not come back wearing the name they gave it; a rename still survives an ordinary re-login. `date_created` is left alone — `@CreationTimestamp` only writes on insert — so the column means first-ever sighting rather than "added on". Note `logoutMyDevice` does *not* deactivate: revoking a session leaves a known device known, so a re-login after it is correctly quiet.

**Client-supplied headers are bounded at the `RequestContext` boundary**, each to its column, so an oversized header cannot fail an insert: `X-Device-User-Agent` is **truncated** to 512 (the browser and OS tokens sit at the front, so a clipped value still names the device), while `X-Device-Id` over 255 is **rejected** outright — it is an identity key and half of a unique index, so clipping it would fold two distinct devices onto one row; the login then simply has no device. `X-Device-Ip` is validated separately (see **Client IP resolution**). A login carrying no device id simply has no device (degraded, no alert) — the Next.js BFF forwards `X-Device-Id` (a stable per-browser id it keeps), `X-Device-User-Agent` (the real browser UA; the transport `User-Agent` on the server→backend hop is the BFF's), `X-Device-Ip` (the browser's address, read from `CF-Connecting-IP`) and `X-Internal-Hop` (the shared secret that makes the IP trustworthy — see **Client IP resolution**) on login/google/verify/refresh. The caller manages their devices via the self-scoped `/api/devices` endpoints (list with session state, rename, per-device logout, remove, remove all).

**Two-factor at sign-in**: when the account has a confirmed factor, the password and Google paths stop short of issuing tokens — `TwoFactorChallengeService.challengeIfEnabled` deletes any earlier pending challenge, stores a new one (opaque 256-bit token, SHA-256 hashed, 5-minute TTL) and returns `{twoFactorRequired: true, challengeToken}` with no tokens, no profile fields and **no `LOGIN` audit entry** (nobody is signed in yet). `POST /api/auth/2fa/verify` then rejects an unknown, expired, spent or out-of-attempts challenge with one generic message, re-checks `is_active` (the account may have been deactivated since the password step), re-reads the factor (two-factor turned off meanwhile invalidates the challenge), and spends the code through `TwoFactorService.consumeCode`. A wrong code increments `attempts` (cap 5), audits `LOGIN_FAILED` and 401s; success consumes the challenge, issues the access + refresh pair (which creates the device row and any new-sign-in alert), audits `LOGIN`, and — if a recovery code was used — emails the owner. The challenge is deliberately not a JWT: `JwtAuthenticationFilter` accepts any validly-signed token and defaults a missing role claim to `USER`, so a purpose-scoped JWT would authenticate as a full session. `verify` is not `@Transactional` (so the attempt counter and `LOGIN_FAILED` survive the throw), which is why the challenge lookup fetches its user via `@EntityGraph`. Token refresh is **not** gated — it is already past the factor.

**Google sign-in**: the client runs Google Sign-In itself and posts the resulting **ID token** plus the raw per-login nonce secret `N` to `POST /api/auth/google` → `GoogleIdTokenVerifier` validates signature (JWKS), issuer, expiry, and audience (`google.client-id`) → verify the OIDC **nonce**: the token's `nonce` claim must equal `lowercaseHex(SHA-256(N))`, binding the token to this login (anti-replay, OIDC §3.2.2.1/§16.11); mismatch or missing → 401 generic → require `email_verified` (401 otherwise) → resolve the account: (1) match `google_sub` → log in; (2) match email → **link** Google to the existing password account and mark it verified; (3) no match → **provision** a new already-verified, password-less account and welcome it (see *Welcome email*) → generate access JWT + refresh token → return `AuthResponse`. Deactivated accounts are rejected (401) with a `LOGIN_FAILED` audit entry; success writes `LOGIN` (returning/linked) or `REGISTER` (new). The backend needs only the client id (the token audience); no client secret is used for verification.

**Welcome email**: sent from exactly the two places a registration completes - `verifyEmail` (a password sign-up entering its code) and `createGoogleUser` (a first Google sign-in). Both send just before the token issue, so the welcome arrives ahead of the new-sign-in alert `createRefreshToken` triggers. It is deliberately **not** keyed on the address becoming verified, which would also fire when Google linking or a password reset flips `is_email_verified` on an account that already existed - neither creates an account, and the reset already sends its own notice. The two senders are mutually exclusive (a Google account is created verified, so it can never reach `verifyEmail`, which filters on unverified), so one welcome per account falls out of where the calls live rather than out of a flag someone has to remember to check. The accepted cost: an account that registers with a password, never enters its code, then signs in with Google is never welcomed.

**Account settings (password, connected accounts, deactivation)**: self-service security actions on `/api/account`, all resolving the caller from the JWT. **Every action here that replaces or removes a credential - change password, set password, deactivate - also requires a current second-factor code while two-factor is on**, through the shared `TwoFactorService.requireSecondFactorIfEnabled`, which is a no-op for an account without one (an unconfirmed enrollment included, or a user mid-setup could not change their own password). It is checked *after* the password, so a wrong password never reveals whether two-factor is on, and *before* any write. This closes the case where a stolen session plus a known password was enough: without it an attacker could change the password, and `rotateCurrentSession` would leave them holding the only live session. The emailed `/api/auth/reset-password` is deliberately **not** covered - it has no session and no current password, so it needs its own design (see *Forgot password*). **Change password**: verify the current password (409 if the account has none — set instead; 401 if wrong) → set new (`@ValidPassword`) → **revoke every session, then reissue the current device** a fresh access + refresh pair (so this device stays signed in while others must re-authenticate) → "password changed" email → audit `PASSWORD_CHANGED`. **Set password** (Google-only account, no hash): same rotation + tokens → "password added" email → audit `PASSWORD_SET`. **Connected accounts**: `GET` returns `{passwordSet, googleLinked}`; **link** verifies a Google ID token (`GoogleOAuthService.verifyLinkToken`, mutating nothing) then refuses if a Google account is already linked, the Google-verified email differs from the account email, or the Google subject already belongs to another user — else sets `google_sub`, emails, audits `GOOGLE_LINKED`; **unlink** clears `google_sub` but is refused when no password is set (lockout guard), emails, audits `GOOGLE_UNLINKED`. **Deactivate**: a password account re-authenticates with its password (401 if missing/wrong), a Google-only account is confirmed by the session alone → set `is_active=false` → revoke all sessions → "account deactivated" email → audit `ACCOUNT_DELETED`. Self-service deactivation lives here (not the SUPER_ADMIN-only `DELETE /api/users/{uid}`), but the two must close the same things: `UserService.deleteUser` also releases the photo, ends the account's group memberships and **revokes every session**, since an account left holding live refresh tokens is only deleted until the next refresh and one left in its households still reads as a current member. See **Closing an account**. It does not re-authenticate - the caller is not the subject - and it reads the account through the filtered finder, so deleting twice is a 404 rather than a second `ACCOUNT_DELETED` on the trail.

**Two-factor (enrollment)**: authenticator-app TOTP on `/api/account/2fa`, caller from the JWT. **Setup**: re-authenticate (password required when the account has one; a Google-only account is confirmed by the session alone, as with deactivation) → refuse if two-factor is already on (409) → `TwoFactorProvider.enroll` → store the secret **encrypted and unconfirmed** (`is_enabled=false`) and return `{secret, otpauthUri}`. Re-running setup replaces an abandoned attempt, so nothing stale survives. **Enable**: verify a code against the pending secret (401 if wrong; no recovery codes exist until this step succeeds) → `is_enabled=true`, `confirmed_at`, and `last_used_step` set to the confirming code's step so it can't be replayed later → issue 10 recovery codes (stored SHA-256, returned once) → revoke all sessions and reissue this device → "two-factor is on" email → audit `TWO_FACTOR_ENABLED`. **Disable**: password + a current authenticator *or* recovery code → delete the factor row and all codes (credential tables have no `is_active`, and keeping a dead secret at rest would be worse) → rotate sessions → email → audit `TWO_FACTOR_DISABLED`. **Regenerate recovery codes**: same confirmation, replaces the whole set, leaves sessions alone → email → audit `RECOVERY_CODES_REGENERATED`. All code checking goes through `TwoFactorService.consumeCode`, which spends what it accepts (`requireSecondFactorIfEnabled` is the second public entry point onto it, for callers outside this package that must not know how a factor is stored): an authenticator code at or below `last_used_step` is rejected as a replay, and a recovery code is marked used and audited `TWO_FACTOR_RECOVERY_USED`. Recovery codes are 10 x 8 characters from a no-look-alike alphabet, shown as `abcd-efgh` but hashed separator-free and lowercase, so any formatting the user types matches. A wrong code answers **401**, like a wrong current password on `/change-password` — a client must not read it as an expired session.

**Staging/prod checklist** (the common  traps — all config, not code):
- `GOOGLE_CLIENT_ID` on the backend **exactly matches** the Client ID the frontend's button uses (a mismatch fails on token audience).
- The frontend's deployed origin is listed under **Authorized JavaScript origins** on that OAuth client.
- Consent screen is **published**, or the tester's account is whitelisted.
- Verify a token's `aud`/`email_verified` out-of-band with `https://oauth2.googleapis.com/tokeninfo?id_token=<token>` when debugging.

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

**A task** is authorized through its household by the `@taskSecurity` bean, which resolves the group behind the task and then asks `@groupSecurity` about it. `canView` is membership; `canEdit` (edit, archive, delete) is **the author or a group admin** - a household needs somebody able to tidy up after a member who lost interest in a chore they created. Authorship is compared as membership ids via `GroupSecurity.callersMembershipId`, because a resolver runs before the call with no session open: an id off a lazy association is served by the proxy, while a hop to the user behind it would throw. Its lookup stays **unfiltered**, so a soft-deleted task resolves here and the service answers 404 while an outsider still gets 403 - collapsing the two would tell a stranger which uids exist.

**A category and a tag** are authorized by `@categorySecurity` and `@tagSecurity`, the same shape as `@taskSecurity` but resolving the household from a row addressed by **id** rather than a uid. Both expose `canView` (membership) and `canManage` (group admin), and the pair differ in who may write: a category is the household's filing system, so a group admin owns every field of it, while a tag is a member's label - **any member adds one and may set its colour**, and only renaming or deleting it needs the admin. That last split is per field of the body, so `canView` gates the tag's PUT and `TagService` refuses the rename itself (see **Who may rename a tag**). Both lookups stay unfiltered for the usual reason - a deleted label resolves here so the service answers 404 while an outsider still gets 403. Neither admits a platform ADMIN, and neither does the group endpoint listing them.

**Uploaded images** are authorized through whatever they belong to, never on their own, by the `@uploadSecurity` bean. `mayCreate` switches on the purpose — a group photo needs that group's admin, because changing a household's picture is a group-admin act and signing for one must not be easier than doing it; a `USER_PHOTO` must name the caller's **own** uid, since nobody uploads a picture onto somebody else's profile whatever their group role. `mayRead` is split by state: while an upload is `PENDING` it is not attached to anything, so group membership cannot stand in for ownership and only the requester may read it; once `ATTACHED` it follows the thing it hangs on. An unknown uid resolves to nothing and so fails the check — a uid is not a capability.

<a id="who-may-read-an-uploaded-image"></a>
**Who may read an uploaded image** — both switches over `UploadPurpose` are **exhaustive with no `default`**, so a new purpose does not compile until somebody states who may ask for one and who may read one. That is deliberate: inheriting another purpose's audience is exactly the mistake worth refusing to allow.

An attached `GROUP_PHOTO` follows its group, through the `group_id` the row carries. An attached `USER_PHOTO` has **no group at all** - it hangs on a person - so the group rule cannot apply to it and would deny every read, its owner's included. It is readable by its owner, or by anyone sharing an active group with its owner (`@groupSecurity.sharesAnyGroupWith`, one count query over the membership join). That audience is the one the feature needs: an avatar renders on rosters, member pickers and the audit trail, so owner-only would break those, while any-authenticated-caller would hand a person's face to accounts in none of their households. Verified live at 403 for a reader who shares nothing, and 200 once a shared membership is active again.

**An upload's target must exist and be active.** `UploadService.requireTarget` switches on the same purpose and resolves a different entity for each - a group through `findByUidAndIsActiveTrue`, a user through the same filtered finder on `UserRepository` - so a deactivated account stops being a nameable target and answers 404. That check is not what bounds a deactivated user's access, though: `JwtAuthenticationFilter` is stateless by design, so the access token they already hold keeps working until it expires (`jwt.expiration`, 15 minutes in prod) and only refresh re-reads `is_active`. Verified live by signing with a token held across the deactivation: 201, then 404, then 201 once the account was active again.
- **GROUP_ADMIN**: edit group, invite/remove members, change roles, rotate the invite code, manage categories and tags.
- **GROUP_MEMBER**: create/edit/delete own tasks, complete tasks, view group content, leave the group.
- The **creator of a group becomes its first `GROUP_ADMIN`** automatically (`GroupService.createGroup`).
- **Last-admin protection**: a group must keep ≥1 active `GROUP_ADMIN` — demoting or removing the last one is rejected with 409 (`BusinessRuleException`).
- **The invite code is admin-only.** Inviting is a `GROUP_ADMIN` power, so the code is returned only to an admin of that group: `GroupResponse.from(group)` omits it and `GroupResponse.withInviteCode(group)` includes it, making the exposure an explicit decision at each call site. A plain member gets `inviteCode: null` from `GET /api/groups/{uid}` and `GET /api/groups/mine`; the platform-admin listing `GET /api/groups` omits it too, since support staff have no reason to hold join codes.
- **Joining is self-service and audited.** `POST /api/groups/join` needs only authentication — holding a valid code *is* the authorization. It writes a `MEMBER_ADDED` audit entry, refuses a second join with 409, and returns the same 404 for an unknown code as for a soft-deleted group's code, so a redeemer cannot probe for codes that once existed. A user who previously left has their existing membership **reactivated** (the unique `(user_id, group_id)` constraint allows only one row) and comes back as a `GROUP_MEMBER` — rejoining never restores an admin role held before leaving, since a public code must not grant `GROUP_ADMIN`.
- **Rotation is the only revocation.** `POST /api/groups/{uid}/invite-code` issues a new code and invalidates the old one. It is immediate and total: outstanding legitimate invites die alongside a leaked code, because one code serves every invite. Per-invite expiring tokens would fix that properly and remain deferred.
- *Enforced on the group, group-member and audit-log endpoints; task/category/tag endpoints get their group-scoped checks as those features are fleshed out.*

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
| `MAIL_HOST` | required outside dev (dev defaults to `localhost`) | SMTP host — the Mailpit container in dev, a hosted sandbox on staging |
| `MAIL_PORT` | required outside dev (dev defaults to `1025`) | SMTP port |
| `MAIL_USERNAME` | required outside dev (dev defaults to empty) | SMTP username |
| `MAIL_PASSWORD` | required outside dev (dev defaults to empty) | SMTP password |
| `MAIL_FROM` | optional (defaults to `noreply@tasklean.app`) | Sender on outgoing mail; a real-delivery provider only accepts a verified address |
| `MAIL_SMTP_AUTH` | optional (base defaults true, dev false) | Whether to authenticate; off in dev because Mailpit speaks plain SMTP |
| `MAIL_SMTP_STARTTLS` | optional (base defaults true, dev false) | Whether to upgrade the connection with STARTTLS |
| `S3_ENDPOINT` | required outside dev (dev defaults to the LocalStack container) | S3-compatible endpoint — `https://<account-id>.r2.cloudflarestorage.com` for Cloudflare R2 |
| `S3_BUCKET` | required outside dev (dev defaults to `tasklean-dev`) | Bucket holding uploaded images; one per environment |
| `S3_ACCESS_KEY` | required outside dev (dev defaults to LocalStack's `test`) | Bucket access key id, scoped to that one bucket |
| `S3_SECRET_KEY` | required outside dev (dev defaults to LocalStack's `test`) | Bucket secret key |
| `S3_REGION` | optional (base defaults `auto`, dev `us-east-1`) | R2 ignores it but the SDK demands a value; LocalStack wants a real one |
| `S3_PATH_STYLE` | optional (base defaults false, dev true) | Address the bucket as `endpoint/bucket/key`; LocalStack needs it, R2 serves either shape |
| `S3_UPLOAD_TTL` / `S3_DOWNLOAD_TTL` | optional (default `5m` / `15m`) | How long a signed upload / download URL lives. A signed URL is a credential, so short |
| `SPRING_PROFILES_ACTIVE` | base | Profile selector (defaults to `dev`) |

All secrets are loaded from `.env` at the project root via `spring.config.import=optional:file:.env[.properties]` in `application.properties`. No external library needed — Spring Boot 4.1 reads `.env` natively as a properties source. The `.env` file is gitignored — create it locally from `.env.example`. On Render (prod), these are set as environment variables directly.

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

**Mail in dev goes to Mailpit**, the local SMTP catcher: everything the app sends is captured and nothing leaves the machine, so there is no account and no quota. Read it at **http://localhost:8025**; it keeps the last 500 messages **in memory only**, so a restart empties the inbox. The dev profile defaults `MAIL_HOST`/`MAIL_PORT` to `localhost:1025` with auth and STARTTLS off, so a fresh clone sends mail with no configuration — but a `MAIL_HOST` left set in `.env` wins over that default, and a *blank* one overrides it with an empty string rather than falling back. Outside dev the four `MAIL_*` values are required and point at a hosted sandbox (see **Configuration strategy**); swapping provider is env-only and touches no code.

**The image bucket in dev is LocalStack**, and `docker/localstack/init-bucket.sh` creates the bucket and applies its CORS rules on every start, so a fresh clone uploads with no configuration and no console step. Production is **Cloudflare R2**, told apart from the local one by `storage.*` env vars alone — see `docs/bucket-setup.md` for the token, the CORS policy and the rule that the bucket must stay private. **LocalStack is MinIO's replacement because MinIO's community images now require registry credentials**, which would break clone-and-run; it is an emulator rather than an enforcer, so two differences matter. Its signature validation is off by default and would accept an upload whose size or content type differs from the one we signed for, which is why Compose sets `S3_SKIP_SIGNATURE_VALIDATION: 0` (with it set, an oversize PUT answers 403 exactly as R2 does). And it enforces no bucket policy, so an unsigned GET succeeds locally while R2 refuses it — local dev therefore cannot prove the privacy property, and the API never treats the bucket's own refusal as the only guard.

### Production

- **Backend hosting**: Render (staging + production as separate services)
- **Database**: Supabase-hosted PostgreSQL (transaction pooler on port 6543, `?prepareThreshold=0`)
- **Frontend hosting**: Vercel (for the Next.js app, when built)
- **Image storage**: Cloudflare R2, private, one bucket per environment (LocalStack locally) — group photos today, task and completion photos next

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
    // flat fields, no nested objects — FK references are Long IDs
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

`LazyFetchContractTest` asserts the paths each DTO-feeding finder declares, and that the authorization finder declares none. **The board is the one read it cannot see**: its page comes from a `Specification`, so the fetches live in `TaskBoardSpecs.withResponseFetched` and `TaskBoardSpecsTest` is their register instead. It exists because no mocked-repository test can catch this: a mock returns a fully built object, never a proxy. The real guard is the flag being off in dev, where a missing path is an immediate 500.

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

Tests live in `src/test/java`, mirroring the main source structure. No Spring context is loaded for unit tests — they're fast and isolated.

**Approach:**
- `@ExtendWith(MockitoExtension.class)` + `@Mock` + `@InjectMocks` for service tests
- Direct instantiation for classes with no Spring dependencies (e.g., `JwtService`)
- `MockHttpServletRequest` / `MockHttpServletResponse` for filter tests
- AssertJ for assertions (`assertThat`), Mockito for mocking

**Naming convention:** `methodName_scenario_expectedResult`

**What gets tested:**
- Business rules and edge cases in services (auth flows, validation logic)
- Security boundaries (filter behavior with valid/invalid/missing tokens)
- Pure logic (token generation, validation, claim extraction)
- Error paths (what exceptions are thrown and when)

**What does NOT get unit tested:**
- Getters/setters, builders, or Lombok-generated code
- Framework wiring (Spring context loading, bean registration)
- Repository queries (these would be integration tests with a real DB)
- Controller routing/serialization beyond authorization (the `@WebMvcTest` slices assert `@PreAuthorize` wiring and route precedence, not payload shaping)

**Current test coverage:**

| Class | Tests | Covers |
|-------|-------|--------|
| `JwtServiceTest` | 11 | Token generation, validation (valid/tampered/expired/wrong secret), claim extraction incl. role (and USER default) |
| `AuthServiceTest` | 14 | Register (new success, existing email → neutral + owner email, password hashing, UID generation); Login (success, linked account Option B, wrong password, wrong password hides unverified, missing email, deactivated, OAuth-only → generic, unverified → `EmailNotVerifiedException`, two-factor enabled → challenge instead of tokens); error codes (deactivated carries `ACCOUNT_DEACTIVATED`, a wrong password carries none — enumeration guard) |
| `EmailTemplatesTest` | 22 | Verification link (param names, URL-encoded email, trailing-slash safe); password-reset link carries the token; Google-only reset notice (no link); new-sign-in notice (device + IP, IP omitted when blank); the welcome greeting and its link into the app; the copy of every notification template; **delivery policy** - the registration-attempt notice is essential, the reset link is advisory despite being the deliverable, every other notification is advisory, and the verification template obeys whichever policy its caller passes |
| `EmailServiceTest` | 6 | Transport only: recipient/subject/configured sender land on the message; it is assembled as HTML with a plain-text alternative; the logo is attached inline and the asset is on the classpath; an advisory refusal is swallowed; an essential one rethrows as `EmailDeliveryException` |
| `EmailBlockTest` | 7 | A client-supplied value is escaped in HTML and left alone in text; a URL's `&` is escaped; a button renders the pill **and** the URL in full; every block renders both parts |
| `EmailLayoutTest` | 4 | The shell wraps the blocks (doctype through `</html>`); both schemes declared and the dark overrides marked important; the logo referenced as `cid:`; the text part joins the blocks with no markup |
| `GoogleOAuthServiceTest` | 19 | New-user provisioning (and its welcome email); returning Google user (two-factor enabled returns a challenge and withholds tokens); link password account; invalid token; verifier failure; unverified Google email; nonce mismatch; nonce missing in token; deactivated account; linking sends no welcome; `verifyLinkToken` (valid returns subject+email without touching users, unverified email throws, nonce mismatch throws); an oversized Google profile is clipped to its columns, and the name fallbacks (blank given name, no name at all) are clipped too; a blank surname is stored empty and a missing picture stays null |
| `AccountServiceTest` | 26 | changePassword (success rotates + returns new tokens, wrong current pwd throws, Google-only throws); setPassword (success, already-has-pwd throws); getConnections; linkGoogle (success, already-linked, email mismatch, sub owned by another); unlinkGoogle (success, not-linked, no-password lockout); deactivate (password account ok/wrong/missing, Google-only no password needed, the photo is released so the object is collected, the memberships are ended with the subject as the caller, and a wrong password leaves them alone); the second factor on all three (the submitted code is spent, a rejected code changes nothing, and a wrong password is not even checked against it) |
| `AccountControllerSecurityTest` | 4 | `@WebMvcTest` slice — connected-accounts/change-password/deactivate require authentication (anonymous denied), authenticated caller OK |
| `JwtAuthenticationFilterTest` | 6 | Valid token sets an `AuthPrincipal` + `ROLE_` authority from claims (no DB); no/non-Bearer/invalid token passes through anonymously; auth endpoints skipped |
| `VerificationServiceTest` | 8 | createAndSend (code generation + email); verifyEmail (valid code, invalid code, already verified, unknown email — all enumeration-safe); resendVerification (unverified sends, already verified silent, unknown email silent) |
| `RefreshTokenServiceTest` | 14 | createRefreshToken (no-device hashed storage, new device binds + alerts owner, known device no alert); refresh (valid rotation, keeps device + delegates the touch to `recordActivity`, deactivated revoke-all+throw, expired revoke+throw, revoked throw, unknown throw); logout (per-device revoke, legacy no-device revokes one, invalid throws); logoutAll (revokes all + audits, invalid throws) |
| `AuditLogControllerSecurityTest` | 9 | Both scopes are authorized: the group scope denies an outsider, an unknown uid and a member who has left, and allows a plain member, a `GROUP_ADMIN` and a platform ADMIN from outside; the account scope denies an anonymous caller and allows any signed-in one |
| `AuditLogServiceTest` | 28 | An entry carries its entity's reference **and name**, and one whose target is gone carries neither while still saying what type it was. `record` write path — group present (actor/member/IP stamped), null group (group+member unset), null group skips membership lookup, `uid` generated; `recordAccountEvent` stamps the subject as actor and generates a `uid`; reads — an entry carries the entity ref and actor summary, a missing actor and a vanished target map to null, a whole page resolves its refs in one call, the group read resolves its group through the `isActive` finder (so an unknown or deleted one is a 404) and never reaches past the visibility component to the unnarrowed finder, and the account read is keyed on the `USER` entity; paging — a next cursor only when a row exists beyond the page (including the exactly-full boundary, which a "was the page full" check gets wrong), the cursor decoded and passed through, a null limit falling back to the default, the total reported beside the page, and the trimmed probe row never reaching the ref lookup; the service composes only what the visibility rule and the filter agreed on, adding no predicate of its own, and the total is counted without the cursor predicate; IP visibility - a group trail omits the address even on the caller's own entry, an account history carries it on their own action but not on one another user or no actor took; changed fields - an update names only the fields that moved, one that moved nothing writes no entry at all, and an event with nothing tracked leaves the list unset rather than empty |
| `AuditLogVisibilityTest` | 8 | Which predicate a trail read carries, by applying the specification to a recording criteria builder: an admin's read is the group alone with no subquery at all, a plain member's adds the correlated `CREATE` test *and* keeps the group predicate, and a platform ADMIN or SUPER_ADMIN never consults the group role. Also the filter rights that ride along: an admin may name any actor, a member only themselves, and both answers cost one group lookup |
| `AuditLogSpecsTest` | 10 | Each predicate's shape: the member rule correlates a subquery scoped to the same group and to `CREATE`, the group scope carries no subquery, the cursor ties the row id to the timestamp, one entity matches on both type and id, the actor predicate matches on the acting user, a date bound includes its start and stops short of its end, and the actor fetch is added to a row query but **not** to a count query, which Hibernate would reject |
| `AuditLogFilterTest` | 20 | What a caller may ask: nothing and blank parameters leave the scope alone, a type narrows by type, a type and a ref resolve through `AuditEntityRefs` to the stored id, a ref naming nothing narrows to an empty feed, and a ref without a type or an unknown type are refused before any lookup. Actor — a uid resolves to the acting user, one naming nobody empties the feed, a member may name themselves, and naming anybody else is refused **before** the lookup so a 403 cannot be told from a missing uid. Dates — each bound applies alone, both form a half-open range, an offset is converted to UTC before comparing, a reversed pair is refused, and bounds that meet are allowed |
| `KeysetCursorTest` | 6 | The opaque cursor shared by the audit feed and a task's history (`common`, extracted from `AuditLogCursor` once a second feed needed it): a round trip returns the same position, the encoding hides the sort key it carries, no cursor means the newest entry, and a cursor that is not Base64, is tampered with, or is missing its row id is refused rather than read as the first page |
| `AuditEntityRefsTest` | 10 | Outbound — one type asks for every id in one query; mixed types query each type once and leave the rest untouched; a chore, a household, a category and a tag each carry **their name beside the reference**, the labels' looked up by the id the trail stored; a membership and an account entry carry a reference and **name nobody**, which is the rule that the trail publishes a name only where its message already does; a target that is gone is absent rather than an error; an empty page queries nothing. Inbound — a uid names the stored id, for a label as for a task, while a type this version does not know and a reference naming nothing are both empty |
| `AuditChangesTest` | 15 | The change collector: a different value is named and applied, the same value is applied but named nothing, blank text against absent text is not a change either way while real text over absent is, `track` compares association ids without applying, `value` keeps a standalone fact with nothing it moved from, order follows the update, and the field list answers an immutable copy. Disclosure — `setVisible` keeps both values, `set` keeps neither, an empty old value leaves `from` absent rather than the text `"null"`, a non-text value is stringified |
| `AuditTrackedFieldsTest` | 11 | The register of what the trail keeps: every field of each update request DTO - and of the two a round is recorded from, where everything is untracked because a round is an event rather than a field-by-field edit - sits in exactly one of values-shown, names-only or untracked. Guards a silent failure no behavioural test sees: a new DTO field wired into an update without a tracking call audits as nothing at all |
| `PasswordResetServiceTest` | 7 | requestReset (password account issues token + email, unknown/deactivated no-op, Google-only sends info email); resetPassword (valid sets password + revokes sessions + marks used, unknown/used token throws, expired throws) |
| `SecretCipherTest` | 9 | Round-trip; the same secret encrypts to different ciphertexts (fresh IV); output never contains the plaintext; tampered ciphertext, a value encrypted under another key, a malformed value and one shorter than the IV all rejected; a key of the wrong length or not Base64 fails construction rather than first use |
| `LocalTotpProviderTest` | 23 | All six RFC 6238 Appendix B vectors through the adapter (proves step size, digit count, SHA-1 and start time are wired as authenticator apps expect); ±1-step skew accepted and ±2 rejected; the matched step reported is the code's own step, so replay stays detectable; whitespace-separated codes accepted; malformed codes, nulls, a non-Base32 credential and another secret's code all rejected without throwing; enroll produces a 32-char Base32 secret + labelled `otpauth://` URI, differs every time, and round-trips through verify |
| `TwoFactorServiceTest` | 30 | getStatus (none / pending / enabled with remaining codes); startSetup (stores an encrypted unconfirmed secret, Google-only needs no password, wrong/missing password rejected, already-enabled refused, abandoned setup replaced, inactive account refused); enable (turns on + 10 codes + new tokens, codes stored hashed only, wrong code leaves it pending, no pending setup, already on); disable (authenticator code, recovery code, wrong password, invalid code, not enabled); regenerateRecoveryCodes (replaces the set, keeps sessions, not enabled); consumeCode (fresh step recorded, replayed step rejected, spent recovery code, any code formatting matches, blank code never reaches the provider); requireSecondFactorIfEnabled (no factor and an unconfirmed setup both pass through, enabled with a wrong code throws) |
| `TwoFactorControllerSecurityTest` | 7 | `@WebMvcTest` slice — all five `/api/account/2fa` endpoints deny anonymous callers (a body is sent so the request reaches authorization), authenticated caller resolved from the token, missing code rejected by validation |
| `TwoFactorChallengeServiceTest` | 13 | challengeIfEnabled (no factor / pending-only → no challenge, enabled → hashed token + expiry + zero attempts, previous challenge dropped first, nothing about the account disclosed); verify (authenticator and recovery code complete the sign-in, recovery also emails the owner, wrong code counts the attempt and audits `LOGIN_FAILED`, attempts exhausted consumes the challenge without checking the code, expired / unknown / factor-removed / deactivated all refused with no tokens); scheduled purge |
| `AuditContextTest` | 11 | `currentUserId` from `AuthPrincipal` (authenticated / anonymous / non-principal); `currentUser` reference (authenticated / anonymous); `currentActor` (member / non-member / no auth / null group); IP delegated to `RequestContext` (resolved or none) |
| `ClientIpResolverTest` | 17 | Trusted hop returns the forwarded IP (incl. IPv6) and a rotated secret still counts; **an untrusted caller's `X-Device-Ip` is ignored** — absent, wrong and unconfigured secret alike; a hostname, a comma-joined list and an over-45-character value all fall through; Cloudflare rung and socket fallback; a guessable secret fails at construction; `throttleKey` narrows IPv6 to /64, leaves IPv4 and IPv4-mapped literals alone |
| `RequestContextTest` | 12 | `clientIp` returns the forwarded user IP on a trusted hop, ignores it otherwise, and is null with no bound request; `trustedClientIp` returns it only on a trusted hop (null for a resolvable-but-untrusted caller, null unbound); `userAgent` prefers `X-Device-User-Agent` over the transport header and truncates an over-long one to 512; `deviceId` present/absent, and rejected rather than clipped when over 255 |
| `UploadSecurityTest` | 5 | The half-built request only a direct call can present: a missing purpose or target is denied without the group ever being asked, since `@PreAuthorize` runs before `@Valid`. Plus the fail-closed rule, which no behavioural test reaches: an attached upload whose target reference is gone is readable by **nobody**, for a household photo and for proof alike, with the group never consulted - and an upload that does not exist is refused rather than throwing |
| `AccountSecurityTest` | 4 | `isSelf` — matching uid / different uid / anonymous / non-principal |
| `UploadServiceTest` | 46 | createUpload (the row is `PENDING` and its key is derived from the uid the API publishes, one opaque identifier rather than two; the signature is for the exact type and size asked for; jpeg and webp get their own extensions; the response reports the TTL; an unknown group is not found and nothing is signed; a `USER_PHOTO` records no group and its own key prefix without touching the group repository, and an unknown or deactivated target is not found); downloadUrl (signs the stored key, unknown uid not found); attachGroupPhoto — the happy path stamps `ATTACHED` + `date_attached`, clearing and replacing both supersede the old row, re-sending the current photo touches nothing, and each refusal is its own case: unknown uid, someone else's upload (checked before the bucket is even asked), an upload for another group, one already spent, an object that never arrived, a different size, a different type, and bytes that are not the declared image; attachUserPhoto — the same shape for an avatar (attach, clear, replace, re-send), plus the refusals that are its own: a group photo offered as an avatar, an upload aimed at somebody else's account, someone else's upload, one already spent, and bytes that are not the declared image. Each refusal also asserts the bucket was **never asked**, since an unstubbed one throws on its own and would let the test pass without the check it names; releaseUserPhoto supersedes the current photo. The two chore purposes: a task photo attached, cleared, replaced and re-sent, refused when signed for another household; proof attached only when signed for **that chore** - another chore in the same household is refused, which is the whole point of recording the id - refused when it is somebody else's or already spent, and released on an undo; and signing records what each purpose is scoped to, a completion photo carrying **both** its chore and its household |
| `ImageSignatureTest` | 10 | Each allowlisted type is accepted only on its own magic number: PNG bytes called a JPEG, a RIFF container that is WAV rather than WebP, script bytes called a PNG, a type outside the allowlist, nothing read at all and a prefix shorter than the signature are all refused |
| `UploadSweeperTest` | 6 | Deletes the object **before** marking the row; the cutoffs come from the two grace periods and the page size from `sweep-batch`; nothing collectable leaves the bucket untouched; one unreachable object still lets the rest be collected, and its own row keeps its status for the next run |
| `DueDateRuleTest` | 13 | Create: yesterday refused, earlier today allowed (the date comparison, not the instant), tomorrow allowed, no due date at all allowed, and the caller's own today allowed while UTC has already moved on. Edit: the date the chore already had allowed, that same day at another hour allowed, a different past date refused, a past one moved forward allowed, and a past one on a chore that had none refused. Across midnight, where the stored UTC date and the caller's differ: a late local due date sent back from west of UTC allowed, an after-midnight one from east of it allowed, and a genuinely earlier local day still refused |
| `TaskMissSweeperTest` | 21 | The trail: one `TASK_MISSED` entry per round written off, filed on the chore, each naming its own round, and none at all for a round that was already recorded. Writing off: a passed round recorded as `MISSED` with no minutes, attributed to whoever was on the hook and to nobody when unassigned, the anchor rolled past it, one row per neglected day, and the per-task cap leaving the rest for later runs. Keeping it recordable: a weekly round written off but **keeping its anchor** until the successor arrives, the anchor rolling on once it has, and a one-off and a `CUSTOM` rule written off without ever being asked for a next round, and the miss attributed to the outgoing assignee **before** the chore is handed back to its owner - or left open when it has none. What it leaves alone: a round due today (the date comparison, not the instant), one still inside the grace, a chore recorded between the work list and the lock, an anchor sitting on a round already recorded, a chore that vanished, and an empty work list reading nothing further. Plus one chore failing without stopping the rest |
| `UploadControllerSecurityTest` | 28 | `@WebMvcTest` slice with both security beans real — POST allows the target group's admin and SUPER_ADMIN, denies a plain member of that group, a caller outside it and a platform ADMIN (read-only); a `USER_PHOTO` is allowed for the caller's own uid and refused for anybody else's, **including to an admin of a group they share**; an SVG, an oversize body and a missing target are 400 before any signature exists; GET allows a member of the upload's group, a platform ADMIN and the requester of a still-pending upload, and denies a caller outside the group, someone else's pending upload and an unknown uid; an attached avatar is readable by its owner and by someone sharing an active group, and refused to a reader who shares none. The chore purposes: a task photo may be signed by any member of the household and refused outside it, proof only by a member of that chore's household and refused for a chore that does not exist; and both are readable by that household and refused to an outsider |
| `GroupSecurityTest` | 19 | `isAdminOfGroup`/`isMemberOfGroup` (active admin / plain member / inactive / not-a-member / anonymous); `isAdmin`/`isMember` by uid (incl. group-not-found); by membership uid — `canManageMember` (caller admin of that group / only a plain member), `canViewMember` (shares the group / unknown membership / caller outside that group), `isSelfMember` (own / someone else's / anonymous); `sharesAnyGroupWith` (a common active group / none / an anonymous caller, which asks the repository nothing) |
| `GroupServiceTest` | 32 | createGroup (creator → GROUP_ADMIN); get/getAll/update/delete + not-found (and that the lookup never falls back to the unfiltered `findByUid`, which is what let a deleted group stay editable; delete ends every membership, releases the photo and clears `photo_uid`); getGroupByUid invite-code visibility (admin vs plain member); getMyGroups (role mapping, soft-deleted group skipped, invite-code visibility, the filter it is handed narrows the list, and `MEMBERS_DESC` orders by counts that landed before the sort); joinByInviteCode (new member, case-insensitive code, unknown code, soft-deleted group, already a member, rejoin reactivates the same row without restoring admin); rotateInviteCode (replaces code + audits, not-found) |
| `MyGroupFilterTest` | 17 | The caller-visible behaviour of the group list filter, with no mocks: each of the five orderings, name as every tiebreak, and a name compare that ignores case **and** accents (the frontend's `sensitivity: "base"`); a missing date or member count sorts last; an absent *and* a null sort both fall back to name; the search is trimmed, matches name or description case-insensitively, and deliberately does **not** match across the two fields; one role narrows, both roles and an empty list do not; the caller's own list is left in its order |
| `MembershipClosureTest` | 11 | closeFor — no memberships does nothing; the subject's own closure ends each membership as `MEMBER_LEFT` with the row attributed to itself, an admin's closure audits `MEMBER_REMOVED` and points at the admin's membership of that group, and an admin from outside it leaves the column null; succession — a household that keeps an admin promotes nobody, one that loses its last promotes the **longest-standing** survivor (newer members untouched) and audits `ROLE_CHANGED` with the role shown, an emptied household is handed to `deleteGroup`, an already-deleted one is not repaired at all, several households are each repaired, and every departure is written **before** the first heir is looked for (pinned with `InOrder`) |
| `GroupMemberServiceTest` | 34 | Lookups by uid (unknown membership / unknown group, the latter before any member query runs; the single-member read goes through the finder that fetches the users, not the one the authorization checks share); the member list carries the user summary rather than ids, with a member's own upload published as a uid in place of Google's URL; addMember (success with a generated uid / duplicate / unknown group / unknown user); role change with last-admin protection (blocked when last, allowed with another admin, promote); attribution (`added_by`/`removed_by` point at the acting membership, stay null when the caller has no membership of the group, and are self-attributed when leaving); an inactive membership refuses a role change and a second removal but is still readable; deactivateAllForGroup (ends every active membership with `date_left`, is not stopped by the last-admin guard, audits one event per member, does nothing for an empty group); removeMember — **the caller decides the event**: someone else's membership audits `MEMBER_REMOVED`, the caller's own audits `MEMBER_LEFT`, plus last-admin blocked, admin removed when another remains, unknown uid → not found; roster — `status` picks the finder per case (active, former, everyone), and an unknown group throws before any of them run, including for `ALL`, since a deleted group's memberships are all inactive |
| `GroupMemberControllerSecurityTest` | 13 | `@WebMvcTest` slice — each expression resolves the membership's group and then the caller's role in it: read allows a member of that group or a platform ADMIN and denies a caller outside it; POST is SUPER_ADMIN only (a group admin and a platform ADMIN are both denied); role change needs the group's admin or SUPER_ADMIN (platform ADMIN denied); DELETE allows the group's admin, allows a **plain member deleting their own** membership (leaving, via `isSelfMember`), and denies a plain member deleting someone else's or a caller outside the group |
| `UserServiceTest` | 20 | updateUserRole (+ audit / unknown); get/getAll/update/delete + not-found; a profile edit names only the fields the request carried and never a `photoUrl`; the subject's own edit attaches a photo uid and tracks it by name, and sending none clears it; a SUPER_ADMIN sending one gets **403** and nothing is saved, while their name-only edit **leaves the photo alone** — the absent-means-clear rule must not apply to an administrative edit; deleting an account releases its photo; a read publishes our upload's uid over Google's URL, and that URL when there is no upload; deleting revokes every session and ends the memberships with the acting admin's id, not the subject's, and a closed account is neither deletable nor editable again (both 404, proven against the *unfiltered* finder returning the row) |
| `UserSettingsServiceTest` | 6 | getMySettings (existing row, no row returns defaults without writing); updateMySettings (creates the row on first write, updates an existing row in place without re-resolving the user, a lost unique-constraint race retries in a fresh transaction and updates the winner's row, unknown user → not found) |
| `UserSettingsControllerSecurityTest` | 6 | `@WebMvcTest` slice — GET/PUT require authentication (anonymous denied); the acted-on user comes only from the token, and id fields smuggled into the body (`userId`/`idUserSettings`/`user`) are ignored |
| `NotificationSettingsServiceTest` | 11 | getMySettings (no rows returns every type at the defaults without writing, saved rows merged over the defaults, types always in declaration order); updateMySetting (creates the row for the caller + type on first write, updates an existing row in place without re-resolving the user, a lost unique-constraint race retries in a fresh transaction and updates the winner's row, unknown user → not found); updateMySettings batch (applies every entry and returns the whole matrix, mixes create + update in a single transaction, a lost race retries the whole batch, unknown user → not found) |
| `NotificationSettingsControllerSecurityTest` | 13 | `@WebMvcTest` slice — GET/PUT/PUT-batch require authentication (anonymous denied); the caller comes only from the token; an unknown `{type}`, a missing channel field, an empty batch, a batch entry missing a channel and duplicate types in a batch are all 400; `/batch` routes to the batch handler rather than being read as a type; id fields smuggled into the body are ignored |
| `CategoryServiceTest` | 20 | get and list (incl. a deleted category and a deleted household as 404), and the list per `status` - the live ones by default and when the parameter arrives empty, the deleted ones alone, or every row for the activity trail's picker; create - a new name inserted, the name normalised before it is checked or stored, a name in use refused, and **a name held by a deleted category reviving that row** with its id, its uid and the new colour, while a new one is inserted carrying a uid of its own; update - a new name applied, its own name allowed, another's refused without saving, and a deleted one's refused too; delete - inactive when unused, **409 naming the count when tasks still use it**, 404 when already gone |
| `TagServiceTest` | 22 | The same rules as categories where they are shared, the `status` reads included - normalisation, the duplicate refusal, the revive, the rename checks, 404 on a deleted tag - plus the typeahead (an absent search becoming the whole list through one query, a search trimmed first) and a delete with **no usage check**, which is what separates a label from a classification. Also the per-field write rule: a plain member sets a colour, is refused a rename and refused a change of case alone, the household admin renames, and an admin who has left is refused |
| `TagResolverTest` | 8 | Turning typed names into rows: nothing for no names, an existing tag reused without a write and **with the household's own spelling**, a new name created with its audit entry, an untidy name normalised before it is matched, three spellings of one label resolving once, a deleted name **reviving the original row**, and the result ordered by name |
| `CategorySecurityTest` | 7 | `canView` (member / outsider / unknown, which asks the group nothing / a deleted category still resolving / no uid at all); `canManage` (plain member refused, household admin allowed) |
| `TagSecurityTest` | 7 | The same set, asserting the one difference that matters: `canManage` is admin-only even though creating a tag is not |
| `CategoryControllerSecurityTest` | 9 | The `@PreAuthorize` wiring with both resolvers real: create/update/delete admit only the household admin and refuse a plain member and a platform SUPER_ADMIN from outside; reads admit any member and refuse an outsider |
| `TagControllerSecurityTest` | 8 | Same, with the split proven: a plain member **creates** a tag and is admitted to the PUT (the rename inside it is `TagService`'s to refuse), while the delete and an outsider's PUT are refused |
| `LabelNamesTest` | 5 | Surrounding space trimmed, runs inside collapsed, tabs and newlines counted as space, case left alone, null kept |
| `RecurrenceScheduleTest` | 17 | When a recurring task is next due, with no mocks: a day and a week on; a weekly step keeping its weekday; the time of day preserved; a monthly step keeping its day, clamping into a short month, and **returning to the anchor day after that clamp**; leap February; a missing anchor falling back to the due date's day; an anchor beyond any month clamped into it; custom refused; roll-forward taking one step, skipping ten days of neglect to the next real due date, counting from the due date rather than the cutoff, and crossing several missed months; the stored anchor |
| `TaskServiceTest` | 67 | get (incl. a deleted task as 404); the chore-name list behind the activity picker - live and deleted chores named alike, the cap applied to every call, an absent search asking for the whole list, and a deleted household 404 before any read; create - attributed to the caller and not the request, started `TODO`, the monthly anchor and no pattern for a daily one, a recurring task without a due date refused, a one-off without one allowed, a chore left unprioritised rather than defaulted, the due date stored as UTC, a due date that has already gone by refused, and an assignee or category from another household (or one who has left) as not-found; update - every tracked field named, only the safe values disclosed, a refused reference leaving the task **untouched and unsaved**, the anchor re-derived, and an omitted assignee handing the task back, a due date moved into the past refused while an overdue chore keeping its own goes through, and a finished one-off given a cadence reopened to `TODO` with its completion timestamp cleared while a rename of one leaves it done. Standing ownership: an owner named on create taking the first round while a cover keeps it, an owner arriving on an open round filling it, the same owner sent again leaving a deliberately empty round empty, and an owner from another household refused before anything moves; archive - retired while the row stays active, and no second entry when already archived; delete - inactive + the entry. Tags: carried on the read, attached on create, and on update only the difference written - one row inserted with no delete, one deleted with no insert, the same set in another order writing nothing at all, an absent field taking them all off, and the change named without saying which. Board: the page totals carried through, every tag loaded in one query and none at all for an empty page, a deleted household as 404 before any read, and `overdue` true only for a chore both late and still open. Photos: the reference picture attached **before the insert**, so a create still saves once, and released when the chore is deleted |
| `TaskBoardSpecsTest` | 17 | Each predicate's shape, against a recording criteria builder: the scope skips deleted rows, the tag match is a subquery and not a join and ignores a deleted tag, overdue carries the status half and its negative spells the null out, the name match is case-insensitive, and the two query-dependent ones behave - the fetch covers the household, both memberships **and the category the response names by uid**, the fetch and the ordering apply to the content query and neither reaches the count query, undated chores sort last on a descending board, priority ranks the enum rather than the stored string and spells LOW out so an unset one sorts after it, and every ordering ends on the row id |
| `TaskBoardFilterTest` | 18 | What a caller may ask of a board: nothing asked keeps `TaskStatus.OPEN`, as does naming no state; a named state replaces it; an assignee resolves to a membership id, while one from another household or naming nobody narrows to an empty board; the pool needs no lookup; an assignee **and** the pool is refused; a blank assignee, label or search counts as none asked - a uid arrives as text, where an empty `Long` bound to null and filtered nothing; an absent `overdue` adds no predicate and a present one compares against the injected clock; and the page carries the defaults and no sort of its own |
| `TaskSecurityTest` | 9 | `canView` (member / outsider / unknown task, which asks the group nothing / a soft-deleted task still resolving, so the service can answer 404); `canEdit` (the author / a group admin, without even consulting authorship / another member / an outsider / unknown task) |
| `TaskControllerSecurityTest` | 28 | The `@PreAuthorize` wiring with `TaskSecurity` and `GroupSecurity` real: create needs membership of the household named in the body and is refused to a platform SUPER_ADMIN outside it; read needs membership; update, archive and delete admit the author or that household's admin and refuse another member |
| `TaskAssignmentReleaseTest` | 5 | An open task handed back to the pool; only `TODO`/`IN_PROGRESS` asked for, so a finished task keeps its assignee; standing ownership cleared on **every** task, archived ones included, since an owner records nobody's work; nothing assigned saves nothing; several released in one go |
| `TaskCompletionServiceTest` | 47 | Recording a round: the assignee's own chore recorded, an unassigned one claimed in the same call, somebody else's refused, a caller from another household or one who has left refused, a deleted task as 404, and the row read **locked**. The guards: archived, a round already **done or skipped** as a 409 rather than a constraint violation while one written off as **missed** is reused rather than refused - by a completion and by a skip alike, an undated one-off refused on its status, a round **not due yet recorded against that round** while a second one ahead is refused and allowed again once the first has passed, and a **skip** of a round still ahead refused while one due later the same day is allowed - the date comparison, not the instant. Afterwards: a recurring chore rolls forward from the **due date** and stays open, a one-off is finished, and the round that was due is recorded apart from the moment it was done. `minutes`: the estimate snapshotted, a reported value kept, neither left unknown, and a skip storing none. History: a cursor only when a row exists beyond the page, none on the last, a cursor resuming after its position through the dedicated finder, and the key being **when the round was recorded** rather than when it was due. Undo: the newest entry puts the schedule back where it was, an older one refused, the task locked before the newest is even looked up, and an undone entry a 404, with the proof behind it released. Proof: a chore that demands one refuses a `DONE` without it and records it when sent, while a **skip of the same chore is allowed** with none. Who holds it next: an unassigned repeating chore **not** claimed by whoever did it, a cover handed back to the owner with the entry that says so, the owner doing their own chore recording nothing, and undo restoring the owner rather than the doer, with the entry that says so. The trail: a completion, a skip and an undo each naming the round they are about as a field, and an undated one-off still recorded - passing no changes rather than an empty set, which would write no entry at all |
| `TaskCompletionSecurityTest` | 8 | One entry's rights: reading it needs membership of its household (an outsider and an unknown entry refused rather than throwing); undoing it belongs to whoever it is attributed to, or the household's admin without owning it, while another member's entry, a caller with no membership, and an entry **nobody** is attributed to are all refused - a missed round names nobody and must not read as everybody's |
| `TaskStatsServiceTest` | 9 | The share: a member who did nothing listed at zero rather than dropped, busiest first with the rows totalled, a former member listed when they did work in the window so the rows still sum, and never asked for at all when the aggregate has no leftovers. The window: the current UTC week by default, a caller's offset applied before it is queried, one bound leaving the other end open, an empty window refused, and a deleted household 404 before anything is counted |
| `TaskCompletionControllerSecurityTest` | 8 | The `@PreAuthorize` wiring with `TaskCompletionSecurity` and `GroupSecurity` real: a plain member may read any entry of their household (a household's history is its own business, as its trail is) while an outsider and a platform SUPER_ADMIN from outside are refused; the undo admits its own member and the household admin, and refuses another member's entry, an unattributed one and one that does not exist |
| `DeviceServiceTest` | 18 | registerDevice (success / duplicate token / user missing); resolveLoginDevice (no device id, unseen creates + flags new, known updates but keeps user-renamed name, known device on an untrusted hop keeps its stored IP rather than taking infrastructure's, a removed device signing in again is flagged new + reactivated + renamed from its UA); deleteAllMyDevices (every device deactivated and saved + every session revoked by user, revokes even with no devices to remove, never revokes per-device); recordActivity (trusted hop updates IP + last-used and saves, untrusted keeps the IP but still advances last-used); listMyDevices (active-session + current-device flags); logout/delete/rename my device (owner-scoped; non-owned → not found) |
| `UserAgentParserTest` | 5 | Parses Chrome/Windows, Safari/iPhone (mobile, iOS before macOS), Edge-before-Chrome, Firefox/Linux, null → "Unknown device" |
| `DeviceControllerSecurityTest` | 6 | `@WebMvcTest` slice — list/logout/remove-all require authentication (anonymous denied), authenticated caller OK |
| `UserControllerSecurityTest` | 15 | `@WebMvcTest` slice — list=ADMIN (USER 403 / ADMIN / SUPER_ADMIN via hierarchy), get self vs other, `/me` for any authenticated caller (also guarding route precedence over `/{uid}`), profile update self / SUPER_ADMIN vs another user and a platform ADMIN (403 each) plus a 400 on an over-long name — the only place the name bounds are provable end to end, role change SUPER_ADMIN-only (ADMIN 403), delete SUPER_ADMIN-only (self 403), 403 envelope |
| `GroupControllerSecurityTest` | 34 | The chore-name list is members-only, refused to a non-member because it reaches deleted chores, and an unknown label `status` is a 400 rather than a 500. The share is members-only like the board and the labels, refused to a non-member and to a platform ADMIN outside the household, and a naive date with no offset is a 400. `@WebMvcTest` slice — getGroup member/platform-admin vs non-member 403; updateGroup group-admin vs plain-member 403 (via `@groupSecurity`); `/mine` and `/join` open to any authenticated caller (also guarding `/mine` route precedence over `/{uid}`), and `/mine` answers 400 to an over-long search or an unknown sort - the only place the parameter object's validation is provable end to end; invite-code rotation group-admin only (plain member and platform ADMIN 403); roster — a non-member asking `status=ALL` is still 403, so the parameter is not a way past the gate, and an unknown `status` is a 400; the household's label collections admit a member and refuse a non-member, with a platform ADMIN **also** refused - the deliberate asymmetry with the roster above; the board admits a member and refuses a non-member and a platform ADMIN alike, and answers 400 to an absurd page size or an unknown sort |
| `S3ObjectStorageTest` | 10 | The signature carries the exact content type and length (the bucket-side cap depends on it) and the configured bucket, key and TTL; a ranged read asks for `bytes=0-11` for 12 bytes; a missing object is empty from both `head` and `readPrefix`, while a failed read throws rather than passing for "never uploaded"; `delete` targets the configured bucket |
| `ApiErrorControllerTest` | 4 | `/error` renders JSON per status (404/405/403/500) |
| `GlobalExceptionHandlerTest` | 21 | Every handler maps to the right status + message (404/409/401/403/400/405/500/503 + validation join); a coded `AuthFailureException` returns 401 with that code, unverified email with `EMAIL_NOT_VERIFIED`; a refused write returns a generic 400 that does not echo the driver's message (which quotes the value), with or without a SQL cause to read a state off; an `InvalidRequestException` returns 400 with its code, or with the field absent when it has none; a field error raised because the value would not convert reports a generic message rather than Spring's, which names the target class and its package |
| `CaffeineBucketRegistryTest` | 3 | Same key → same bucket; distinct keys; bucket enforces tier capacity |
| `RateLimitFilterTest` | 16 | Within-limit passes; over-limit → 429 + `Retry-After`; per-user and per-IP trips; the two-factor-verify tier trips without touching the auth tier and does not apply to other auth endpoints; the additive join tier trips while the api tiers still have room, and does not apply to other endpoints; `shouldNotFilter` (disabled/actuator/error/api-docs/swagger/normal); keying — a forged `X-Device-Ip` without the hop secret does not escape the bucket, two users on a trusted hop get separate buckets, and one user rotating inside an IPv6 /64 shares one |
| `AuthRequestLimitsTest` | 7 | Every string field on an auth request body has a length bound (reflection over the package, so a new field cannot slip through); a name or email over its column is rejected, an email at exactly the maximum is accepted, and a password longer than the policy still logs in |
| `PasswordPolicyValidatorTest` | 19 | Length bounds, each missing-class message/grammar, space-as-special, and the guessable variants (common/leet/tail/repeated/sequential); plus the `isValid` message wiring |
| `PasswordPolicyContractTest` | 11 | Runs the validator against the shared FE/BE contract vectors (`password-policy-vectors.json`) |
| `LazyFetchContractTest` | 10 | Every finder feeding a DTO that reads non-id fields declares those paths in its `@EntityGraph` - every status a label list can be asked for included, since all three feed the same response - and the finders that read ids or own columns only declare none: the authorization lookups for a membership, a task and a label, and the chore-name search, whose response names nothing but the chore. The audit reads are not here: they fetch through a specification, which `AuditLogSpecsTest` guards instead |

`AuthServiceTest` also asserts the audit security boundary: `LOGIN_FAILED` on every login rejection where the user is known, `LOGIN`/`REGISTER` on success, and no entry for an unknown email.

Total: **1200 tests** across 82 test classes. Controller authorization is covered by `@WebMvcTest` security slices (no DB; caller injected per-request, method security behind a permissive filter chain — see `MethodSecuritySliceConfig`).

### What's NOT in the codebase yet

- No offset or cursor paging outside the audit feeds and the task board
- No sorting or search parameters outside `GET /api/groups/mine` and the task board
- No filtering elsewhere beyond `?groupId=` / `?userId=` / `?taskId=`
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

7. **String-typed enums.** Every such column is `VARCHAR` + a CHECK constraint in SQL. On the Java side the roles (`UserRole`, `GroupRole`) and now the whole of `task` (`TaskStatus`, `TaskPriority`, `RecurrenceType`) are `@Enumerated(EnumType.STRING)`; `notification.type` and `upload.status` are still plain `String`. Worth converting the rest as each domain lands: against a CHECK-constrained column a bad value is a **500 from Postgres** instead of a 400 from validation.

8. **`invite_code` generation** uses UUID substring (first 8 chars, uppercased) with a retry loop checking uniqueness. Collision probability is low but the approach isn't cryptographically strong.

9. **Flyway `baseline-on-migrate=true`** means if you point the app at an existing database without Flyway history, it will baseline at V1 and skip already-applied migrations. Safe for dev, be cautious in prod.

10. **`@Size` overwrites what `@NotBlank` put in the spec.** Adding `@Size(max = n)` to a field that already has `@NotBlank` replaces the generated `minLength: 1` with `minLength: 0`, because `@Size`'s own minimum defaults to 0 — the contract then says an empty string is fine while the code still rejects it. Pair the two: `@Size(min = 1, max = n)`. Nothing fails, which is why it is written down.

11. **`flyway.clean-disabled=false` in dev** means `Flyway.clean()` can wipe the entire schema. This is intentional for dev resets but must never leak to prod (prod config sets it to `true`).

12. **`upload` and its targets reference each other, which will block a hard delete.** `upload.user_id` points at `user` (V24, and it is `NOT NULL`) while `user.photo_uid` points back at `upload` (V31); the same pair exists for `group` (V24 + V25). Nothing hard-deletes any of these rows today - every delete here is `is_active = false`, and `UploadSweeper` only flips an upload's status - so the cycles are inert. A future super-admin hard delete has to break each cycle by nulling one side first, and **must not reach for `ON DELETE CASCADE` onto `upload`**: the upload row holds the `storage_key`, and it is the only record of the object in the bucket, so cascading the row away leaks the file with no way left to find it. `ON DELETE SET NULL` is the right semantic on the photo pointers; `upload.user_id` being `NOT NULL` needs its own answer (null the owner's photo pointers and sweep their uploads before deleting the account, rather than relying on the constraint).

13. **An upload's visibility rule must fail closed.** An image is exactly as visible as the thing it hangs on, so `UploadSecurity.visibleWhereItHangs` resolves that target - and every branch null-checks it before asking `GroupSecurity`, so an upload whose target reference is gone is readable by **nobody** rather than by anybody holding its uid. The uid is a UUID and not guessable, but it does appear in responses, so a dangling row that defaulted to "visible" would be a real leak. `UploadSecurityTest` pins this; keep the null check in front of every new branch.
