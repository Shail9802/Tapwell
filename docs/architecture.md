# Tapwell architecture and service-layer guide

Read [AGENTS.md](../AGENTS.md) first. This document is part of the shared development instructions and describes the current source layout and data contracts. Recheck the implementation when changing behavior.

```mermaid
flowchart TD
    Inputs["Screens · NFC · widgets · reminder confirmation"] --> App["Existing app orchestration"]
    App --> Store["Store + domain rules"]
    Store --> Local["App-private settings, progress and activity"]
    Store --> Reminders["Reminder reconciliation"]
    Store --> Widgets["Widget refresh"]
    Store --> Water["Confirmed Water event journal"]
    Water --> Export["Opt-in water export job"]
    Export --> Health["One selected health destination"]
    Local --> Allowlist["Backup key allowlist"]
    Allowlist --> Backup["Explicit backup & restore"]
    Backup <--> Drive["User's private Drive appDataFolder"]
    Backup <--> File["User-chosen backup file"]
```

The diagram shows logical data flow, not a promise that every low-level store write directly invokes all side effects. Callers use the existing orchestration to reconcile reminders and refresh UI/widgets. Active timers, unlock/removal deadlines, identity, widget selections and water-export state never pass through the backup allowlist.

## Source map

All Kotlin paths below are relative to `app/src/main/java/app/tapwell/` unless noted.

| Area | Main files | Responsibility |
| --- | --- | --- |
| App shell and scan orchestration | `Activities.kt` | `TapActivity`, `MainActivity`, Focus gate, scanner lifecycle and app-level operations |
| Screens and dialogs | `Dashboard.kt`, `ConfigDialogs.kt`, `UiSection.kt` | Destinations, configuration, reusable card/label alignment |
| Theme and motion | `Theme.kt`, `Expressive.kt`, `Appearance.kt` | Dynamic colors, Material Expressive shapes/motion, icon variants |
| Domain rules | `Rules.kt` | Habits/tags, completion, deadlines, work windows, quiet hours and reminder-cycle decisions |
| Local persistence | `Store.kt` | App-private preference-backed state, habit logging, activity counts and export journal updates |
| Focus enforcement | `FocusPolicy.kt`, `FocusBlocking.kt`, `FocusService.kt`, `FocusWatcher.kt`, `FocusBlockerUi.kt`, `FocusUsage.kt` | Shared gate decision; per-device choice of Accessibility, Accessibility only while a locked app is open (service toggled through `WRITE_SECURE_SETTINGS`) or Usage access (whole apps only), with Usage access as fallback; the Accessibility service is limited to the locked packages; Android usage totals and daily caps |
| NFC | `NfcReading.kt`, `ManageTags.kt`, `HabitTagRecovery.kt`, `HabitTapActivity.kt` | Physical/NDEF reading, passive scans, pairing, recovery and explicit confirmation |
| Reminders | `Reminders.kt`, `ReminderActivity.kt`, `ReminderAlerts.kt`, `ReminderSoundProvider.kt` | Alarm reconciliation, notification lifecycle, scan pop-up, vibration and chime |
| Work access | `WorkLocation.kt` | User-initiated location checks and break eligibility |
| Units/time | `Units.kt`, `Timing.kt` | Country/unit preferences, canonical quantity conversion and clock/duration inputs |
| Sleep | `SleepPlan.kt`, `SleepRoutine.kt` | Local diary, bounded suggestion algorithm, bedtime session and morning check-in |
| Activity charts | `ActivityChart.kt`, `FocusUsageCharts.kt` | Habit/Focus counts, Android usage charts, daily limits |
| Widgets | `TapwellWidgets.kt`, `WidgetLayout.kt`, `WidgetActivities.kt` | RemoteViews, responsive grids, selection, logging and water motion |
| Google identity | `GoogleSignIn.kt`, `GoogleTokenVerifier.kt`, `GoogleAccountDialog.kt` | Credential Manager sign-in, token validation and account UI |
| Backup and restore | `Backup.kt`, `SetupSync.kt` (`BackupCenter`), `DriveSetup.kt`, `BackupDialogs.kt` | Backup allowlist/format/validation, restore planning, Drive authorization and backup files, step-by-step restore UI. `PortableSetup.kt`/`SetupMerge.kt` remain only for legacy sync state cleanup and tests |
| QR tags | `QrTags.kt`, `QrTagWizard.kt` | Google code scanner, QR image generation/saving, three-step QR tag creation |
| Water journal/export | `WaterEvents.kt`, `WaterHealth.kt`, `WaterHealthDialog.kt`, `SamsungWater.kt` | Confirmed drink events, opt-in destination, retry/idempotency and privacy controls |
| Platform integrations | `SystemReminders.kt`, `NfcAutomation.kt` | External reminder drafts, Samsung routines and managed-device NFC control |
| Driving pause | `Driving.kt`, `DrivingUi.kt`, `drivingTrigger` in `Rules.kt` | Car Bluetooth (ACL broadcasts) and in-vehicle activity transitions set a local drive start; reconcile holds all but long-drive Water checkpoints and suppresses pop-ups |
| Samsung implementation variants | `app/src/samsung/.../SamsungWaterApi.kt`, `app/src/noSamsung/.../SamsungWaterApi.kt` | Licensed implementation or default no-SDK stub |
| Android entry points/resources | `app/src/main/AndroidManifest.xml`, `app/src/main/res/` | Permissions, activities, receivers, services, widgets, icons and XML layouts |
| Tests | `app/src/test/java/app/tapwell/` | Pure rule, identity, merge, unit, recovery, sleep and water-event tests |

## Service layer, storage and data flow

There is no developer-operated user database, REST API, Firebase dependency or authentication server. Do not invent one to implement a local feature. Keep network, SDK and persistence work out of composable rendering and off the main thread.

Normal habit completion flows from a reminder, widget or explicit habit confirmation into `Store.logHabit`, domain completion rules and the local preference transaction. Water also appends a `WaterEvent` with the serving volume at that moment. Reconcile reminders, clear the pending alert when appropriate and refresh widgets through the existing orchestration. If export is enabled, schedule the existing export job. Do not create separate accounting paths for widgets, NFC and manual logging.

`Store` publishes revisions for UI updates. Backups use explicit key patterns in `Backup.kt` (`backupPart`), split into Tags, Settings and History; adding a preference does not automatically include it. Decide and document whether each new key is backed up, add validation in `decodeBackup` and cover restore behavior in `BackupTest`. Nothing uploads, downloads or applies without a user action. Maintain backward decoding/defaults for existing installations and legacy minute-based durations.

| Data | Location and portability |
| --- | --- |
| Focus list, paired tags, habit settings, chime, wallpaper-color preference, work rules/coordinates, quiet hours, meal times, units, daily caps, sleep preferences | Local; included in explicit backups (Tags/Settings) |
| Habit logs, today's progress, activity counts, water-event journal, sleep diary | Local; included in explicit backups (History). Merge restores combine logs/events by id and take per-count maxima; today's progress is restored only from a same-day backup and never summed. After a merge, each habit/day that gained log entries has its counters raised to at least what its combined logs hold (Activity logged/early/tag-scan counts, and today's Water total from the logged millilitres), so the card and Activity agree with the log list. Counters are only raised, never lowered |
| Insights summary (`habit_days`) | Local; one compact record per habit per day (hourly counts, water, goal minute, due-time offsets, sources, gaps), updated only inside `Store.logHabit` and kept 400 days; first built from kept logs. Habit log entries carry the optional due time (`due`). Insights are deterministic statistics in `Insights.kt`; no model. Included in backups (History); merge keeps, per day, the copy with more logs. Each day also keeps `dh`/`lh`: reminder-timed logs by due hour and those 20+ min late, skipping dues inside an active quiet-hours or meal pause. `RoutineSuggestions.kt` derives quiet-hours suggestions (sleep diary first, then first/last log hours) and lunch/dinner breaks from these. Interval, quiet-hours and meal-break suggestions change settings only after confirmation |
| Meals (`meal_log`, `meal_active`, `meal_water_until`) | Local. `meal_log` (400 days, History backups, merged by id) records start/end of logged meals; `meal_active` (never backed up) pauses all reminders until its check-in, then 15 minutes for an answer before auto-finishing at the ask time. Finishing sets `meal_water_until` (Water-only delay). `MealAlerts` posts the meal-time, ongoing and "Finished?" notifications on channel `meal_times` and keeps one alarm (`MEAL_TICK`); it runs at the end of every `Reminders.reconcile`. `ReminderSnooze` has a weekday mask and an `except` day: meal breaks have workday (`snooze_*`) and day-off (`snooze_*_off_*`) windows from `work_days`, and a meal logged today removes today's break for it. `busy_pauses` and `meal_*` options are Settings backups |
| Streaks and badges (`habit_progress`) | Local; updated only inside `Store.logHabit` from confirmed completions; first built from kept logs (no celebration). Included in backups (History); merge takes maxima, the later streak and the earliest badge time, and restored badges and goals are never celebrated again. A daily goal is flagged for one celebration on the completion that first meets it; flags from earlier days are dropped. Share cards are drawn into `cache/shared/` and exposed only through the non-exported `FileProvider` with a per-share read grant |
| Reminder timers other than today's due time, active unlock/removal deadlines | Device-local; never backed up |
| Widget choices, Android permissions/admin status, Google profile, launcher alias | Device-local; never backed up |
| Active sleep session | Separate local sleep storage; never backed up or exported |
| Water export queue/consent/destination | Device-local; never backed up. Restored water events are marked not pending |
| Identity | Bound to the signed-in Google account/project; Drive calls verify the Drive account matches; never log raw tokens |

Use app-private storage and existing helpers. Do not enable Android backup indiscriminately: the application currently sets `allowBackup=false`. New persistence formats need validation, limits, migration/default behavior and tests for malformed/older input. Preserve deadline behavior based on wall time, elapsed time and boot identity; do not reduce lock enforcement to an easily shifted wall clock.

### Google identity and Drive

- Credential Manager supplies Google identity. Preserve RSA signature, issuer, audience, nonce, expiry/issued-at and verified-email checks in `GoogleTokenVerifier`. Decoding a JWT is not verification.
- Drive access is separately authorized for the same signed-in account. Keep account/project matching and sign-out cancellation checks.
- Drive stores explicit `tapwell-backup-<created>.json` files (format `tapwell-backup`, version 1) in the user's `appDataFolder`; the newest 10 are kept. Files from the pre-3.3.0 automatic sync (`tapwell-setup-*`) are ignored, and 3.3.0 cancels the old sync jobs and clears local replica state on launch.
- `decodeBackup` drops keys outside the allowlist and rejects wrong types or out-of-range values; never apply an unvalidated key. Restore plans are pure (`planRestore`) and tested; `BackupCenter.restore` writes the plan and then reconciles reminders and widgets. Sign-out retains restored local settings; it is not data erasure.
- Public OAuth client IDs/project IDs are not secrets. Client secrets, refresh/access tokens, private keys and keystores must never enter source, screenshots or logs. Independent package/signing identities need matching OAuth registrations; official APK users do not create clients.
- Preserve bounded network responses, timeouts, disabled redirects for credential-bearing requests and useful consent/error states. Drive denial or network loss must not prevent local Focus/habit use. Restores never remove Focus apps.

### Water integrations

- Only a genuinely confirmed Water serving creates a hydration event. Pairing, previews, test reminders, Stand and custom habits never do.
- Preserve the event's stable ID, original timestamp, time-zone offset, canonical millilitres and destination. Retries must be idempotent. Do not infer old drink events from a daily total or replay records into a different destination.
- One active destination at a time. Require disconnect before switching; disconnect cancels pending export intent but does not erase already delivered external records.
- Default Health Connect access is hydration write only. Its exports do not guarantee Samsung Health imports them. Keep the installed-version explanation honest.
- Direct Samsung support is gated by a separately supplied licensed SDK and exact package/certificate partner approval. Do not set `tapwellSamsungApproved=true` based on an application having been submitted or an old conversation. Check actual approval before public distribution.
- `tapwellSamsungSdk` selects the Samsung source set; normal OSS builds select the stub and remain independent of the proprietary AAR. Never commit the AAR, partner access codes, downloaded agreements containing private information or local development artifacts.
- Event retention currently preserves pending entries and recent history; pruning occurs on new logging, not an exact scheduled purge. Local journal deletion, disconnect, sign-out and external-record deletion have different effects. Keep disclosures and privacy operations in sync with code.
