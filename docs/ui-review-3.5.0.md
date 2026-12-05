# Tapwell 3.5.0 UI review

Tested on a Samsung S21 FE (dark theme, default font size) with a debug build re-signed with the release key. Screenshots stay in ignored local output because they show account and habit details.

## Log timing

- **Activity log and Habits → Today's log:** a log due at 2:03 pm and made at 2:13 pm reads "NFC (Kitchen) · 10 min late (due 2:03 pm)" in both places. Entries from earlier versions keep their plain "Early" mark or show no timing.
- The timed entry was added to stored data temporarily for the check; no habit was logged.

## Insights

- **Real S21 history (6 days):** the Water card shows "Keep logging… So far: 6 days, 6 logged" with a progress bar.
- **Four weeks of temporary sample data:** Your rhythm (two busiest windows with shares and the 24-bar hour chart), Best days (20 of 28 days, weekdays 100%, weekends 0%, Saturday hardest), Pace (usual goal time and "a little behind"), Timing (8 min after it's due, 70% within 10 minutes) and How you log (NFC 70%, Widget 29%). Each figure was checked by hand against the sample.
- Afterwards the stored data was byte-for-byte identical to its state before the test.

## Backup & restore of insights

- **Drive:** **Back up now**, then three of the phone's insights days were removed. A Merge restore of that backup reported "Added 3 days of insights history", and the insights record matched the original exactly with no other stored values changed.
- The restore dialog's History line and the Backup & restore intro both mention insights.

## Not yet tested

- The interval **Suggestion** and its confirmation dialog on a phone (Water reminders are off on the S21; covered by unit tests only).
- Replace restore and file restore of insights on a phone (unit tests only).
- Light theme, large font and display sizes, and TalkBack on the Insights card.
- Timing shown on a log made from a real reminder after this release.
- The website change at desktop and mobile widths.
