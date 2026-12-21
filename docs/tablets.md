# Set up a dedicated display

Choose **Kiosk** and confirm **Use Kiosk**. Declining keeps your previous choice. Use a separate, non-admin Home Assistant account for a shared screen. Both display modes share the same signed-in session. View's PIN protects local controls. Home Assistant still determines what the dashboard user can do.

If View needs device-owner privileges for remote reboot or managed-device recovery, read the [QR enrollment guide](provisioning.md) before initial Android setup. Existing tablets may already have an owner.

## Device settings

Swipe left from the middle of the right edge of the dashboard. On Android with gesture navigation, the rest of that edge remains available for Back. You can also tap the Phone toolbar settings icon or press Android **Back** in Kiosk mode. Enter the kiosk PIN if configured. Settings are available offline. Back takes you up one level. A kiosk settings page closes after one minute of inactivity.

The full-screen list groups settings by task. Choose **Device settings** for sound, location and device ownership, **Display and power** for brightness and keep-awake, **Screensaver** for the idle timer, image and motion wake, and **Kiosk mode** for the PIN, managed lockdown and Home app. Choose **Remote administration** for Home Assistant controls or **View updates** for the [managed tablet updater](updates.md). Remote features have [separate permissions and Home Assistant setup](../home-assistant/README.md).

| Feature | What it does | Limits and defaults |
| --- | --- | --- |
| Full screen | Hides the toolbar and system bars in Kiosk. | System navigation can reappear. |
| Keep screen awake | Prevents Android sleep while the dashboard is visible. | On by default in Kiosk. Turning it off uses Android's timeout. |
| Brightness | Sets View's window brightness from 1 to 100%. | Zero restores Android brightness. Other apps keep their settings. |
| Screensaver | Shows a clock and SmartQasa design after 1, 2, 5, 10, 15, 30 or 60 idle minutes. Tap to return. | Off by default. Keep the screen awake so Android does not sleep first. |
| Picture and wallpaper | Pick one image through Android's picker or restore the SmartQasa design. Apply the picture to Android Home, lock screen or both after confirmation. | View saves a resized local copy. Replacing system wallpaper takes effect outside View. To undo, choose your previous wallpaper in Android. |
| Wake on motion | Detects movement with the front camera during the visible screensaver. | Off by default. Enabling it sets a five-minute timer if none was set. Requires camera permission and a working front camera. |
| Blank display | Covers View with black at 1% requested brightness. Tap or request **Show dashboard** to return. | Keeps Android awake. It cannot power down hardware, unlock Android or wake a sleeping device. Motion runs only on the clock screensaver. |
| Sound | Adjust Android output levels in Phone or Kiosk. | Manual changes affect all apps using the same output. Android can link, round, limit or deny levels. |
| Home notifications and Find my phone | Receive text alerts or a short alarm on a connected device. | Separate opt-ins. Require a secure connection directly or via Home Assistant Link, notifications and a visible connection service. |
| [View updates](updates.md) | Install signed Stable or Beta releases locally, overnight or from Home Assistant. | Android 12+ Device Owner kiosk. Overnight and remote installs each require separate consent. |
| Automatic recovery | Retries temporary network, server or WebView failures after 10 seconds with backoff to five minutes. Watches the browser for an unresponsive renderer. | Off by default. A stalled probe times out after 60 seconds. On API 29+ View can request renderer termination. Login, trust and certificate errors need your attention. |
| Restart recovery | Allows View to reopen after a restart, package update or foreground crash. | Separate local opt-in under Kiosk protection, available only if View is the device owner. Crash attempts use an inexact alarm and a ten-minute cooldown. Android may delay or prevent relaunch. |

Motion detection samples changes in small grids of brightness values. Frames are closed after local analysis. No image, audio or motion stream goes to Home Assistant. Leaving the screensaver or pausing View stops analysis. A camera in use, low light or a revoked permission can prevent detection. Tap to wake always remains available.

## Sound choices

Use **Media** for dashboard sounds and spoken Assist replies. Use **Alarms** for the phone finder. These are usually the only channels a dedicated tablet needs. Neither needs Accessibility access.

**More channels** lists notifications, ringtone, system sounds, voice calls, dial pad tones, accessibility speech and Assistant. Use these only if you rely on the corresponding Android feature. Some tablets lack telephony or combine several channels. The Assistant stream requires API 37+ and device support. It is separate from View's Assist playback.

Only **Accessibility speech** offers to open Android Accessibility settings. Enabling the [audio service](https://developer.android.com/guide/topics/ui/accessibility/views/service) can separate spoken feedback from media system-wide. View requests no accessibility events, window content, key interception or gestures. Disable it in Android settings when no longer needed. Android can restrict this option on sideloaded apps.

## Protect the controls

1. Go to **View settings → Kiosk mode → Set a PIN**. Choose 4–10 digits, confirm and privately save the 16-digit recovery code before activating it. Enter the code without spaces in the PIN prompt if needed. Changing the PIN replaces the code. Five failed attempts impose a 30-second pause, increasing to five minutes after ten. View stores local verifiers protected by Android Keystore.
2. **View settings → Kiosk mode → Use View as Home app** is optional. Confirm in Android. Repeated Home requests reopen the saved dashboard in the existing activity. Android normally starts the selected launcher after unlock. Keep the original launcher installed. Installing View, enabling Kiosk or setting a PIN leaves the launcher unchanged.
3. **Managed lockdown** uses [Android lock task](https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode) only after PIN setup, a local warning and PIN verification. An administrator must already have allowed View, or View must already be provisioned as the device owner and able to allow its package. View never enrolls itself. Only managed lock task restricts access to other apps. Test the administrator's independent rollback and the offline PIN recovery path first.
4. **Manage allowed apps** requires View to be the device owner, an active PIN and lockdown stopped. Review launchable apps, then confirm by PIN. Changes affect lock-task policy. View retains its own package and entries outside the list. It never installs, hides or uninstalls applications.

## Return to the normal launcher offline

- Swipe left from the middle of the right edge or use Android **Back**. During managed lockdown you can also tap the top-left corner five times. Enter your PIN or recovery code. Choose **Kiosk mode → Stop lockdown** before leaving a session that View started. If an administrator started the session, ask them to release it.
- Choose **Change Home app** and pick the previous launcher. **Exit to phone mode** also guides you through this. Canceling while View remains Home keeps Kiosk active.
- If the role dialog is unavailable, View tries Android Home or default-app settings. If neither can open, View offers to withdraw the Home entry. Verify another launcher is installed first. You can also use **Android Settings → Apps → Default apps → Home app**.
- Keep access to the tablet's physical controls and a recovery method outside View. If both PIN and recovery code are lost, there is no remote PIN reset. Consult the administrator before clearing data or removing a launcher. Test offline access, power loss, expired sessions and broken updates on spare hardware before mounting a device.
