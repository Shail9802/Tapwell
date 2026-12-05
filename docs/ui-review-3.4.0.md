# Tapwell 3.3.0–3.4.0 UI review

Tested on a Samsung S21 FE (dark theme, default font size) with debug builds re-signed with the release key. 3.3.0 was also installed from the published release on the maintainer's S24 Ultra, where it kept existing data and worked as expected. Screenshots stay in ignored local output because they show account and habit details.

## Backup & restore (3.3.0)

- **Settings → App → Backup & restore:** the dialog renders signed out and signed in, with Drive and file sections. "Last Drive backup" now reads "just now" instead of "0 minutes ago".
- **Drive:** sign-in through Google's account picker, **Back up now**, **Restore** listing two backups (newest first, with age and size), opening one and a Merge restore that reported "Nothing needed to change". Stored data was byte-for-byte identical before and after.
- **File:** **Save to file** to Downloads and **Restore file** through the system picker.
  - **Merge with a deliberate tag conflict:** step 2 offered Combine / This phone / Backup on one line, and Combine kept this phone's tag name.
  - **Replace:** returned the phone to its original state, which also removed the test data.

## QR code tags (3.3.0)

- **Creator:** all three steps, plus **Save image** to Pictures/Tapwell.
- **Real scan:** Google's code scanner read the generated code from a PC screen and paired it.
- **Pairing prompt:** shows **Scan QR code**.

## Streaks, badges and share cards (3.4.0)

- **Habits:** shows the Achievements summary row. The S21's existing logs produced a 7-day Water streak and 6 badges. The Water card shows the streak line with **Share**.
- **Achievements sheet:** stat tiles, per-habit streaks and the badge grid with earned dates and locked progress.
- **Share cards:** both the streak and badge cards open Android's share sheet. The cards were pulled from the app cache and inspected. The first streak card's footer overlapped the stats line; content is now measured and centred above the footer.
- **Celebration dialog:** checked by temporarily flagging an already-earned badge as new; no habit was logged. **Nice!** restored the stored record exactly.
- **Daily goal reached:** checked the same way, by temporarily flagging today's Water goal. The dialog showed the goal and streak, and **Share** produced the "Daily goal reached" card. Because the flag was set by hand on test data, the amount read 250 mL of 1 L; in use, the flag is set only once the total reaches the goal. Afterwards the record matched its previous state.

## Not yet tested

- Light theme, large font and display sizes, and TalkBack.
- The goal and badge celebrations after a real completion in the confirmation prompt and in the reminder pop-up.
- The streak suffix in completion toasts after a real log.
- QR scanning from the reminder pop-up and Focus lock screen.
- A phone without NFC hardware.
- The website change at desktop and mobile widths.

The public screenshot gallery was not updated; its images still show 3.1.x.
