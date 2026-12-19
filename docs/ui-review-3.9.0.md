# Tapwell 3.9.0 app blocking check

Installed the signed release APK with `-r` on a Samsung S21 FE (Android 16, One UI) over an unreleased 3.9.0 test build. Dark theme only. Usage access, Display over other apps and the one-time `WRITE_SECURE_SETTINGS` grant were given over ADB for the test and returned to their previous state afterwards; Tapwell's Accessibility service was left off as found. No Focus tag is paired on this phone, so no NFC unlock was tested and no lock rule was added or removed.

Checked on the phone:

- **Settings → Access → App blocking** opens the method dialog. Each method shows only what it is missing, and the dialog scrolls with Cancel and Save in view. The Access intro now says "Most of these open Android's own setting", since App blocking opens a Tapwell dialog.
- **Usage access, Accessibility off:** Instagram from the launcher showed the Focus gate within about 2.5 s; from Recents within about 0.7 s.
- **YouTube Shorts with Usage access:** the Shorts tab runs inside YouTube's `Shell$HomeActivity`, the same screen as the home feed, so this method can't block Shorts. The app says so on the method, the Access row and the Shorts lock row.
- **Accessibility only while a locked app is open:** Instagram turned Tapwell's service on and showed the gate in about 0.4 s. YouTube opened on the Shorts tab got the Shorts gate; Leave Shorts returned to the YouTube home feed, which stayed usable. The service turned off on the home screen. Another app's Accessibility service stayed enabled throughout.
- **Accessibility (always on):** choosing it with the grant turns the service on; Instagram was gated in about 0.3 s.
- **Fallback:** with Accessibility chosen and its service off, Usage access blocked apps, the Access row said so, and the ongoing notification moved to the "Focus lock fallback" channel. After an app update the fallback restarted by itself.
- **Recent app screens** lists the last screens with time, package and class name.

Bugs found and fixed before release: leaving the on-demand method switched the service off right after the user chose always-on Accessibility; the Access row could show a stale status for a moment after Android bound or dropped the service.

Not tested: Google Pay, Jio Finance and ICICI iMobile (not installed on the test phone); NFC unlock and session expiry with a real Focus tag; light theme, large fonts and TalkBack; the S24 Ultra. Shizuku is not part of this release. Screenshots stay in ignored local output because they show personal apps and content.
