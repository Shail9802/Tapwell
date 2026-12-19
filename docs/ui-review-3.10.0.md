# Tapwell 3.10.0 driving pause check

Installed the signed release APK with `-r` over 3.9.0 on a Samsung S21 FE (dark theme). Settings → Reminders shows **While driving** under Quiet hours and Meal breaks. Its dialog opens with the switch off. Turning the switch on shows motion detection (Physical activity), Choose your cars (Nearby devices) and the long-drive Water interval (default 1 hour). Save stays disabled until a detection source is chosen. Cancel left the setting off. The 3.9.0 App blocking row and the rest of Settings still open without errors.

Not tested: an actual drive, in-vehicle motion detection, a car Bluetooth connection, permission prompts (no permission was granted for this check), reminders held during a drive, light theme, large fonts and TalkBack. The driving rules (`drivingSince`, `drivingTrigger`) are covered by `DrivingTest`.
