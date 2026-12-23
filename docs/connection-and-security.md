# Connection, NFC and app lock

Start in **View settings → Settings**. View, View Kiosk and View Managed offer connection diagnostics and NFC after registration. Use SmartQasa View 0.8.0 in Home Assistant for the new device diagnostics and tag scans. The phone lock is a local choice in personal View.

## Connection and diagnostics

**Test connection** checks the current network, approved server address, sign-in and device registration. It opens a separate signed session without sending sensor readings. This test can succeed even if Android has paused the background connection.

Choose **Persistent connection** to control the background connection.

| Setting | When to use it |
| --- | --- |
| **Automatic** (default) | Let View connect when an enabled feature needs it. |
| **Always** | Keep the connection open on approved networks. Expect greater battery and data use. |
| **Home Wi-Fi only** | Keep the connection on the saved, trusted Wi-Fi. If View cannot identify the network it waits. For background Wi-Fi recognition, enable location services and allow precise location all the time. |
| **Screen on only** | Connect in the background while Android reports that the device is interactive. |
| **Never** | Close the background connection. Open View to receive commands and notifications. |

**Allow connection commands** starts off for each registration. Enable it to let an administrator or a Home Assistant automation change the background mode with [a notification command](notifications.md#use-android-notification-commands). Automatic remains a local choice.

These settings leave individual permissions and status sharing unchanged. The dashboard, scheduled sensor jobs and location reporting have their own network rules. For a local HTTP home, review **Local HTTP access** before allowing a persistent connection. Android can restrict background operation in any mode. Use the links in diagnostics to check notifications, permissions and battery settings.

**Recent activity** lists the latest 100 connection, connection test, sensor delivery and notification results from the past 48 hours. **Save diagnostic log** opens the Android file picker. The file contains the app version, UTC times, categories and results. **Clear diagnostic history** clears local activity and connection statistics. Saved files and separately enabled location history are independent.

### Check delivery from Home Assistant

On the registered device page, with status sharing enabled, check the connection method, background restriction and last connection error. **Connection reliability** uses the last 20 completed connection attempts, or fewer on a new installation. It measures successful connections, so a device can have a high score and still be offline now.

With notifications enabled on the device and in Android, press **Test notification**. **Last successful notification** advances when Android confirms posting a message during the current session. It does not indicate whether anyone read it. Diagnostics expire on disconnect, withdrawal of sharing or seven minutes without reports.

## NFC tags

Open **NFC tags** on a registered device with NFC hardware and NFC enabled. On a protected display, unlock settings first. Each action waits up to a minute. Leaving View cancels the reader.

1. Choose **Write a tag**. Keep the generated ID or enter an existing Home Assistant tag ID. Keep the tag in place until View confirms the write. Formatting and replacing existing data require confirmation. Writing does not run an automation.
2. Choose **Scan a tag** and hold the device near the tag. This sends one scan to the registered home. If the result is unconfirmed, check Home Assistant before scanning again. View never automatically resends a scan.
3. In Home Assistant, select the tag as the trigger of an automation. The standard `tag_scanned` event identifies the scanning View device. Test with a harmless action first.

View writes a single NDEF URI record using the [Home Assistant tag format](https://companion.home-assistant.io/docs/integrations/universal-links/#nfc-tags--qr-codes). IDs may contain 1–128 characters. Avoid leading or trailing whitespace, control characters and URL separators. A readable tag can be copied. Keep secrets out of IDs and require a separate authorization step for sensitive actions.

## App lock on personal View

Open **App lock → Require authentication**. Set up a secure Android screen lock first. Android 11 and later can use a strong biometric or device credentials. On older supported versions, use the Android PIN, pattern or password. Android also verifies changes to the lock and delay.

The lock starts off. When enabled, it defaults to locking immediately after leaving View. Choose a 1, 5 or 15 minute delay, or use **Lock View now**. Screen-off and a cold start always require authentication. Dashboard screenshots and recents previews are protected. An Assist shortcut, a settings shortcut or tapping a notification still goes through the lock.

Notification actions and authorized background features keep working independently. Kiosk and Managed use their existing settings PIN so a shared display can recover unattended.
