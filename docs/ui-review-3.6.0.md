# Tapwell 3.6.0 UI review

Tested on a Samsung S21 FE (dark theme, default font size) with a debug build re-signed with the release key. Screenshots stay in ignored local output.

## Sleep and meal breaks

- **No sleep diary and too little history:** the card explains that logging sleep or habits will enable suggestions.
- **Temporary sample data:** 7 diary nights (11:50 PM–7:40 AM) and two weeks of reminders due at 10 AM, 1 PM and 4 PM, with the 1 PM one always 20+ minutes late.
  - **Sleep:** "you usually slept 11:50 PM–7:40 AM, about 7 hr 50 min".
  - **Quiet hours:** offered 11:30 PM–7:45 AM against the default 10:30 PM–7:00 AM.
  - **Lunch break:** offered 1:00–2:00 PM at 100%.
- **Lunch:** **Turn on** opened the confirmation. Confirming saved the 1:00–2:00 PM lunch break, and the suggestion disappeared.
- **Quiet hours:** confirming saved 11:30 PM–7:45 AM, and Settings → Reminders → Quiet hours showed the new times.
- **With both applied:** the card read "Your quiet hours and meal breaks already fit your routine."
- **Fix after testing:** the meal confirmation's button now says **Turn on** when it enables a break.
- **Cleanup:** afterwards both preference files were byte-for-byte identical to their state before the test, including after a relaunch.

## Not yet tested

- The suggestions from real reminder delays and a real sleep diary (timing data only started with 3.5.0).
- The activity-based quiet-hours suggestion (no diary) on a phone; unit tests only.
- The dinner break on a phone; unit tests only.
- Light theme, large font and display sizes, and TalkBack.

## Meals, busy times and honest meal suggestions

Same phone and approach. Notifications are turned off for Tapwell on the S21 and weren't enabled for the test, so the meal notifications themselves weren't seen; their state changes were checked through the Meals card.

- **Meal breaks settings:** Lunch and Dinner switches, separate **Workdays · Mon–Fri** and **Days off · Sat, Sun** start and end times, **Ask when it's meal time**, **Water after a meal** (30 min selected) and **Not finished yet adds** (5 min). Saving stored the new keys.
- **Habits → Meals:** **Start dinner** at 7:55 PM showed the meal and the 9:25 PM check-in (1 hr 30 min default). With notifications off the card says so instead of claiming Tapwell asked.
- **Check-in:** with the check-in moved into the past, the card switched to "Still eating?" with **Not yet (+5 min)**, which moved it to 8:01 PM. **Finish dinner** logged 7:55–7:56 PM and showed "Water reminders resume at 8:26 PM, 30 minutes after your meal".
- **Insights, from six temporary logged lunches each on workdays and days off:** "usually eat 1:05–1:50 PM" (offer 1:00–2:00 PM workdays) and "2:20–3:10 PM" (offer 2:15–3:15 PM days off). **Turn on** saved the workday window only, and the days-off offer stayed. Text read "lunchs"; fixed to "lunches" after testing.
- **Reminder-delay suggestion (temporary 8 PM workday delays, dinner off):** the honest wording and **Turn on 8:00–9:00 PM**, **Not a meal** and **Pause as busy time**. **Pause as busy time** added "Busy time 8:00–9:00 PM · Mon–Fri", removed the suggestion and appeared in Settings → Reminders → Busy times, whose editor shows name, times and day chips. Its confirmation wording "until then" was changed to "until it ends".
- Afterwards both preference files were byte-for-byte identical to before the test, including after a relaunch.

### Meal notifications (after allowing notifications)

The user then asked to test the notifications, so Tapwell's notifications were allowed on the S21, and the user also allowed **Alarms & reminders**.

- With the Dinner break on at 8:16 PM, **Dinner time?** appeared with **Start dinner** and **Not today**. **Start dinner** replaced it with a silent ongoing **Dinner since 8:17 PM**, "Tapwell checks in at 9:47 PM", with **Finish dinner**.
- With the check-in moved about a minute ahead, the alarm posted **Finished dinner?** with **Yes, finished** and **Not yet (+5 min)**. Before exact alarms were allowed, Android held the inexact alarm for up to about 4 minutes, as it does for other reminders.
- **Not yet (+5 min)** brought back the ongoing notification with a check-in 5 minutes later and moved the alarm; the next question came from the alarm.
- An unanswered question, with its time moved back to leave about a minute, ended the meal from an exact alarm one second after it was due: logged as ended automatically, the Water wait set and both meal notifications removed. The test's artificial ask time was earlier than the start, and the stored end was clamped to a minute after the start, as intended.
- Preferences were restored byte-for-byte afterwards. Notifications and exact alarms were left allowed, as the user chose.

### Not yet tested

- A Water reminder actually held by the after-meal wait (Water reminders are off on the S21).
- **Not today** and **Not a meal** on a phone (unit tests only).
