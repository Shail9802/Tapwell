# 3.7.0 UI review: Material 3 polish

Tested on a Samsung S21 FE (360 dp wide, font scale 0.9) with a debug build re-signed with the release key, mostly in dark theme. Screenshots stay in ignored local output. 90 unit tests passed (89 before the restore fix).

## What changed

- **App shell:** large collapsing top app bar with a subtitle on every tab, **Add habit** as an extended FAB, consistent 16 dp page margins.
- **Settings:** secondary tabs (Reminders, Tags, Access, App), grouped rows with a chevron and one line of state, **On**/**Off** status and a badge on Access.
- **Dialogs:** shared switch rows, outlined time fields that open a clock dial with a keyboard toggle, day chips and segmented choices. Confirm buttons name the result ("Scan tag to save", "Scan new tag").
- **Focus:** each locked app has a ⋮ menu for its daily limit and removal; a pending removal shows **Keep**. The setup card's button reads **Set up app blocking**.
- **Habits:** a settings icon button replaces "Configure". With reminders off the card says "Reminders off · log it any time" and logging still goes through the confirmed manual path.
- **Achievements:** the tile and the summary row fill with colour in proportion to progress instead of showing a thin progress line.
- **Tags:** paired tags line up with the dialog text. "Make a QR code tag", "Open Tapwell straight away" and "Replace lost tags" are tappable action rows under **Other options**, each with one line saying what it does.
- **Links became action rows:** every in-content text link is now a tappable row with a short description (About, Backup & restore, Water sync and its privacy screen, habit settings → More, NFC automation, Usage access, widget preview, QR tag wizard, Meals, Sleep and Insights suggestions). Related rows are joined into one grouped list. The reminder pop-up's "Scan QR code instead" and the Focus gate's "Start work break" are outlined buttons.
- **Sleep:** large bedtime and wake-up times with a smaller AM/PM, so "11:00 PM" is no longer cut off. Plan actions are in a ⋮ menu.
- **Activity:** Today/Last 7 days segmented control, Focus and Habits sections, correct singular/plural counts ("1 tag scan").

## Second pass: m3.material.io

Read the official Lists and Motion physics pages on m3.material.io in Chrome.

- **Motion:** every animation now uses shared spring tokens from the theme's motion scheme instead of mixed tweens and hand-tuned springs (see DESIGN.md). Motion was checked in the later screen recording (see Full S21 FE pass).
- **Consistency:** habit cards share one style and only a due habit is highlighted; the Focus card's main button spans the card like the others; Insights fills like Achievements; times always follow the Time format setting with "AM/PM" in capitals, and dates use one short and one long style everywhere (Activity log, Water history, charts, Sleep).
- **Device administration removed:** the Settings entry, dialog and device-admin component are gone. It wasn't active on the test phone. NFC automation is now a single row under App.

## Checked on the phone

Focus (top, scrolled, row menu, daily-limit dialog cancelled), Habits (top, scrolled, Achievements sheet), Sleep, Activity (top, scrolled), Settings: all four tabs, App scrolled, Colours & app icon, Quiet hours with the clock dial (cancelled), Water tags. Light theme: Habits and Water tags, then the phone was set back to dark.

Fixed during the review: the clipped "Reminders" tab label, misaligned tag rows, the cut-off bedtime, "Needs your OK" replaced by **Off**, and the habit card wrongly treating a reminders-off habit as done.

Checked against the Material 3 UI skill (skydashnet/material-design-3-ui-skill): one dominant action per area, destructive actions in the error colour that confirm, chips only for selection, status shown with icon and text rather than colour alone, 56 dp minimum targets. Its "every row is a card" anti-pattern led to grouping related action rows into one list. The Medium article on M3 couldn't be read (the site returned 403).

Large text: Habits, Sleep and Water tags at font scale 1.3 wrap without clipping; the phone was set back to 0.9 afterwards. After the link change: About, Backup & restore (top), Water tags, habit settings → More and Sleep were rechecked.

## Full S21 FE pass

Everything below was opened on the phone and cancelled. Nothing was logged and no health records were created.

- **Settings dialogs:** Water sync (scrolled), Backup & restore (scrolled), NFC automation, Colours & app icon, Quiet hours with the clock dial. NFC automation was rewritten during the pass: a coloured group label and the shared full-row switch replaced a custom heading and switch, and the routine steps are now a numbered list. It fits on one screen.
- **Focus:** row menu, daily-limit dialog, Work break dialog (scrolled).
- **Habits:** habit settings to the end of More, **Add habit** → New habit dialog, Achievements sheet, Water tags.
- **Reminder pop-up:** a test alert from habit settings posted the "Test reminder · Water" notification; tapping it opened the reminder screen ("Ready to scan", outlined **Scan QR code instead**, **Close**).
- **Sleep:** started bedtime (active state, Quiet 1 more hour / Cancel bedtime rows), opened the sleep plan and the Good morning check-in (its validation shows when bed and wake times match), cancelled both, then **Cancel bedtime**. The sleep preferences file was byte-identical afterwards.
- **Meals:** **Start dinner** showed the active meal with **Finish dinner** and **Cancel this meal**; cancelling returned the card to normal. The only lasting change was that today's dinner prompt marker was cleared, which can't prompt again today because dinner's window had passed.
- **Light theme:** Focus, Sleep, Activity, Settings → App, NFC automation, Habits/Meals/Achievements.
- **Display size:** 560 dpi (larger) on Habits, Settings, Water tags and Focus. "Reminders" was cut off; tab labels now shrink slightly instead. Reset to 480 afterwards.
- **Font scale:** 1.3 on Habits, Sleep and Water tags; restored to 0.9.
- **Accessibility tree:** every clickable element on all five tabs has a name and a 48 dp or larger target. **Add habit** had no name (the Expressive FAB doesn't expose its text); it now has an explicit one and still opens the New habit dialog.
- **Motion:** a screen recording of tab switches and expanding/collapsing today's log, checked frame by frame at 12 fps: tab changes take about 200 ms with a short fade and small slide, and expand/collapse settles in about 400 ms without bouncing.
- **Fixed during the pass:** Activity repeated "Allow Usage access" in both the text and the row; the row now carries the explanation.

Phone state afterwards: dark theme, display density 480, font scale 0.9, animation scale 1, and no temporary files left on the phone.

## Insights made visual

Activity → Insights replaced sentence-per-finding text with stat tiles that fill with colour, a pace pill, a stacked "how you log" bar with legend, and one short caption each. The card that's still collecting data shows two filling tiles (6/14 days tracked, 6/7 days logged on the test phone). The hour chart's axis labels were spread evenly, so "6 PM" sat where 11 PM belongs and the bars looked earlier than they were; each label now sits under its own hour.

The full card was checked on the phone using a temporary in-memory sample that wrote nothing to storage; that code was removed and the normal build reinstalled afterwards.

## Suggestions and log timing

- The reminder-interval suggestion shows "reminders now" beside "suggested" tiles. With reminders off it still appears and offers to turn them on at the suggested interval, after a confirmation. NFC habits need a paired tag first, the same rule as the habit's settings. The quiet-hours suggestion uses the same now/suggested tiles and a one-line reason. Checked on the phone with a temporary in-memory sample: the "Turn on Water reminders?" dialog opened and was cancelled.
- Each habit-log row now shows a pill with how early or late it was against the reminder (for example "10 min early", "11 min late", "On time"), and the line underneath names the reminder time. Logs made with reminders off, or before 3.5.0, have no reminder time, so they show no pill. Checked on the phone once storage was freed: an "Earlier version" log flagged early shows an "Early" pill; logs made with reminders off show none. The late/on-time pills are not yet seen on a real log, because Water reminders are off.

## Fixed: Water total could disagree with the log after a merge restore

On the test phone, the Water card showed 250 mL and Activity counted 1 log, while today's log listed 4 drinks (1 L). An earlier test session probably restored a backup on that phone. Merging combined both copies' log entries but kept only the larger of the two day counters.

Now, after a merge, each habit and day that gained log entries has its counters raised to match the combined logs. That covers today's Water total and the Activity counts for logged, early and tag-scan entries. Counters only go up, and restoring the same backup again changes nothing. `BackupTest` covers both cases. The test phone's existing mismatch stays as it is, because the fix runs only when a restore adds entries.

## Not tested

- The Focus gate screen and a real locked-app unlock: App blocking (Accessibility) isn't turned on for Tapwell on this phone, and turning it on is a permission change for you to make.
- A real NFC or QR scan and its confirmation prompt (needs a physical tag), and a habit card at the moment it becomes due.
- Full TalkBack navigation by ear (the accessibility tree was checked instead), and launcher widgets (unchanged in this pass).

## Release check

The signed 3.7.0 release APK (certificate SHA-256 `4be9a68c…a23b3`, APK Signature Scheme v3) installed over the earlier build on the S21 FE with `adb install -r`. It reports version 3.7.0 (42) and opens to the main screen.
