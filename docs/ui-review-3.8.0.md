# 3.8.0 UI review: busy today, meals and sleep wake-up

Tested on a Samsung S21 FE (360 dp wide, font scale 0.9, dark theme) with the release-signed build. Screenshots stay in ignored local output. 93 unit tests passed.

## What changed

- **Busy today:** busy times last one day. An outlined "Reminder setting · all habits" panel on Habits lists today's meetings or classes and opens a dialog to add, change or remove them. New entries start at the current quarter hour. The list clears at midnight. Weekly busy times from 3.6.0 are dropped, and the Settings → Reminders row and the Insights **Pause as busy time** action are removed.
- **Meals:** only the meal for the time of day is offered: lunch 10 AM–4 PM, dinner from 4 PM, and nothing overnight. A meal's button doesn't come back once it's logged that day. "Start … instead" is gone.
- **Sleep:** a bedtime before 6 AM belongs to the previous day's night. While a bedtime is running, the first Water log after its quiet time and quiet hours ends the night at that log's time. A "Good morning" card then asks how rested you feel. Until you rate it, the night shows "Not rated" and doesn't count as well rested.
- **Widget:** tapping an NFC habit's tile opens that habit on Habits, scrolled into view, with no scan prompt. Manual habits still confirm.
- **QR scanning:** **Scan QR code** shows in scan prompts and on the reminder screen only when the habit has a QR code (Tapwell code) tag paired, or while pairing a new tag.

## Checked on the phone

- **Habits:** the Busy today panel. Added a busy time, saw it marked "now", changed it, removed it and saved. None was left behind.
- **Meals:** at 11:54 PM only **Start dinner** showed. At 12:36 AM no start button showed.
- **Sleep:** the tab's new text, and the empty diary.
- **Widget:** tapping the Water widget on the home screen opened Habits on the Water card with no scanner.
- **Scan tag:** with only an NFC Water tag paired, the dialog had no QR button.
- **Settings → Reminders:** shows only Quiet hours and Meal breaks under "When reminders pause".

## Not tested on the phone

- **QR button with a QR tag:** the button appearing when a QR code tag is paired. No QR tag is paired on the test phone, and none was added.

- **Water wake-up:** ending a night with a real Water log the next morning. Unit tests cover the night naming and every wake-up rule.
- **"Good morning" card:** no night has ended this way on the test phone yet.
- **Already-logged meals:** no lunch or dinner was logged on the test phone, so the hidden button after logging was checked in code only.
- **Privacy page:** the text change wasn't opened in a browser.
