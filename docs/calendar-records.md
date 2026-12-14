# Calendar records file format (`sanchari-records`)

The Calendar page shows user-owned records on the date they occur. Phase 1
implements diary notes; maintenance, revenue and payment (EMI) records will use
the same storage and file format. Records are stored only on the device in the
app-private `UserRecords.db`, excluded from backups and device transfer. They
are never uploaded. Users move them between devices with Export/Import records
in the Calendar overflow menu.

Files are intended to be created and consumed by the app, not authored by AI
tools. This specification is developer documentation; the Calendar menu has no
format guide or copyable prompt.

## File envelope

A UTF-8 JSON object of at most 5 MB. A byte-order mark is allowed.

```json
{
  "format": "sanchari-records",
  "formatVersion": 2,
  "exportedAt": "2026-03-01T08:00:00.000Z",
  "app": { "versionCode": 42 },
  "subjects": [],
  "records": []
}
```

| Field | Rules |
| --- | --- |
| `format` | Required; exactly `sanchari-records`. |
| `formatVersion` | Required integer. Version 2 is exported; versions 1 and 2 can be imported. Newer versions are rejected. |
| `exportedAt` | Optional timestamp, informational. |
| `app` | Optional, informational; written on export. |
| `subjects` | Optional list of up to 500 subjects. |
| `records` | Optional list of up to 20,000 records. |

Other top-level keys are ignored.

Timestamps are ISO-8601 with `Z` or a numeric offset, for example
`2026-03-01T08:00:00Z` or `2026-03-01T13:30:00+05:30`. Seconds and fractions
are optional. The app writes UTC with milliseconds.

## Subjects

Subjects are things records can be about. In phase 1 the only kind is
`vehicle`, created from the diary editor's Vehicle field.

| Field | Rules |
| --- | --- |
| `id` | Letters, digits, `.`, `_`, `:` and `-`, up to 64 characters. Optional; see generated IDs. |
| `kind` | Required, lower-case identifier such as `vehicle`. |
| `label` | Required, up to 100 characters (for example, a registration number). |
| `serviceId` | Optional timetable `BusService.serviceId`. |
| `updatedAt` | Timestamp used for merging. Missing means oldest possible. |
| `deleted` | Optional boolean tombstone. |

## Records

| Field | Rules |
| --- | --- |
| `id` | As for subjects. Optional; see generated IDs. |
| `type` | Required, lower-case identifier: `diary`, `diary_template`, `maintenance`, `revenue`, `payment`, or a future type. |
| `date` | Required `yyyy-MM-dd`, years 1900 to 2999. |
| `time` | Optional 24-hour `HH:mm`. Missing means all day. |
| `title` | Up to 200 characters. |
| `notes` | Up to 10,000 characters. |
| `tags` | Up to 20 text tags, each up to 40 characters. |
| `subjectId` | Optional subject ID. Unknown IDs are kept but not shown. |
| `recurrence` | Optional; see below. |
| `reminder` | Optional `{ "minutesBefore": 0..525600, "time": "HH:mm" }`. Uses the note's time, or its separate reminder time for an all-day note. |
| `color` | Optional palette index 0..7: blue, green, purple, orange, teal, pink, indigo, brown. |
| `templateId` / `templateDate` | Optional pair identifying the source template and the original occurrence date. Retained even if a daily entry is moved or deleted. |
| `data` | Optional object of up to 20,000 characters, specific to the type. |
| `createdAt` | Optional timestamp; defaults to `updatedAt`. |
| `updatedAt` | Timestamp used for merging. Missing means oldest possible. |
| `deleted` | Optional boolean tombstone. |

Unknown keys on records and subjects are preserved and exported again, so an
older app version does not destroy fields written by a newer one. Records of an
unknown type appear as read-only calendar entries.

### Recurrence

```json
{ "freq": "monthly", "interval": 1, "until": "2027-03-05", "count": 12 }
```

- `freq` is required: `daily`, `weekly`, `monthly` or `yearly`.
- `interval` is 1 to 999 (default 1).
- `until` (on or after `date`) and `count` (1 to 10,000, including the first
  occurrence) are optional.
- Monthly and yearly repeats are computed from the original date. If a day
  does not exist in a month, the last day of that month is used, without drift:
  31 January repeats on 28/29 February and then on 31 March.
- New repeats are saved as `diary_template` records with a **required** inclusive
  `until` date. Each occurrence becomes an independent `diary` snapshot, with no
  recurrence, its own stable ID and a `templateId` / `templateDate` pair.
- Templates do not themselves appear as calendar events or generate alarms.
  The Templates button opens their editor. Saving a template creates only
  previously missing dates: existing edited notes and deletion tombstones are
  never overwritten. Shortening a range does not delete already-created notes;
  deleting the template leaves those notes intact. These rules are stated in
  the template editor.
- Removing or editing a day affects that day alone. Version-1 recurring diary
  notes remain readable: the editor writes an independent occurrence override.
  Its original date is suppressed even when that override is moved or deleted.
- Import/export includes templates, daily entries and tombstones. Import does
  not regenerate entries from templates, preventing resurrection of removals.
- Template generation is atomic and bounded by the existing 20,000-record and
  5 MB export limits; an oversized range is rejected, never truncated.
- New notes/templates choose the least-used palette colour; users can select
  another colour. Daily snapshots inherit their template's colour and can change
  it independently. Colours are theme-aware; the eight-colour palette is reused
  when exhausted. The calendar shows up to three distinct-colour dots per date;
  the day list identifies each entry's colour by name as well as its stripe.

### Local reminders

- Remind me is ticked for new notes/templates. It uses the note's time; an
  all-day note requires a separate reminder time unless the user unticks it.
  Existing notes retain their reminder setting. Imported lead-minute offsets
  are preserved and displayed in the editor.
- Android notification permission (13+) and Alarms & reminders special access
  (12+) are requested when saving an enabled reminder. A denial does not
  silently save an inactive alarm: the user can grant access, cancel, or
  explicitly save without reminders. Calendar warns if access is later blocked
  or an imported reminder has no usable time.
- A private, high-importance notification with the channel's sound appears in
  the notification panel. It is not a full-screen alarm. Android channel,
  Do Not Disturb, battery and device restrictions still apply. The lock-screen
  public version contains no note contents.
- One exact wakeup covers the earliest due timestamp, delivering all notes at
  that instant and scheduling the next wakeup. If Android delays a wakeup,
  notes that became due while waiting are also delivered. Alarms reload stored records
  before delivery; edits/deletions and imports reconcile the schedule.
- Boot, app replacement, clock/timezone changes and app/Calendar opening
  reconstruct future alarms from local data. Times use the device timezone;
  a DST gap normalizes to the next valid time, and an ambiguous time fires once.
  Past reminders missed while the device was off are not replayed.
- Database access runs on IO under the same mutex as editors. Alarm intents
  contain only a trigger timestamp, not note text. No records are uploaded or
  logged.

### Reserved `data` shapes (later phases)

These shapes are planned but not yet implemented. Money is an integer
`amountMinor` in the currency's minor unit (paise for INR) to avoid rounding errors.

- **maintenance:** `{ "kind": "oil_change", "odometerKm": 120500, "cost": { "amountMinor": 450000, "currency": "INR" }, "vendor": "...", "nextDueDate": "yyyy-MM-dd", "nextDueKm": 125500 }`
- **revenue:** `{ "amountMinor": 1250000, "currency": "INR", "trips": 6 }`
- **payment / EMI:** `{ "amountMinor": 3500000, "currency": "INR", "payee": "...", "loanRef": "..." }`, usually with a monthly recurrence.

## Import and merge rules

- Validation is strict. Any invalid entry rejects the whole file, so nothing is
  half-imported, and the error names the entry.
- A preview shows the numbers of new, updated, deleted and unchanged entries and
  of new and updated vehicles before anything is written.
- Entries are matched by `id`. An incoming entry is written only when it is not
  stored locally or its `updatedAt` is strictly later. Equal timestamps keep the
  local copy.
- A `deleted: true` entry is a tombstone. It removes the local entry when newer,
  and it is kept and exported so deletions also reach other devices.
- Deleting in the app writes a tombstone and clears its title, notes, tags,
  data and reminder.
- A missing `id` is generated from a SHA-256 hash of the entry's content
  (`r-…` for records, `s-…` for subjects). Re-importing the same hand-written
  file is therefore idempotent. Identical generated IDs within one file are
  merged; a repeated explicit ID is an error.
- Importing does not touch the timetable, community data, drafts, pending
  uploads or Seat Management data.

## Example (fictional)

```json
{
  "format": "sanchari-records",
  "formatVersion": 2,
  "subjects": [
    { "id": "bus-1", "kind": "vehicle", "label": "KL 00 X 0000", "updatedAt": "2026-03-01T08:00:00Z" }
  ],
  "records": [
    {
      "id": "note-1",
      "type": "diary",
      "date": "2026-03-01",
      "time": "07:30",
      "title": "Morning trip",
      "notes": "Fictional example note.",
      "tags": ["trip"],
      "subjectId": "bus-1",
      "updatedAt": "2026-03-01T08:00:00Z"
    },
    {
      "id": "emi-1",
      "type": "payment",
      "date": "2026-03-05",
      "title": "Vehicle loan EMI",
      "recurrence": { "freq": "monthly", "count": 36 },
      "reminder": { "minutesBefore": 1440, "time": "09:00" },
      "data": { "amountMinor": 3500000, "currency": "INR", "payee": "Example Bank" },
      "subjectId": "bus-1",
      "updatedAt": "2026-03-01T08:00:00Z"
    }
  ]
}
```

Exported files contain private notes. Share them only with people you trust.
