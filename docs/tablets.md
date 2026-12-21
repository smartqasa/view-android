# Set up a dedicated display

Install **View Kiosk** from Google Play, or enroll a tablet with **[View Managed](provisioning.md)**. Use a separate, non-admin Home Assistant account on a shared screen. A standard Play installation supports the dedicated layout, screensaver and PIN without enrollment. Only View Managed can enforce Android restrictions. Neither the launcher choice nor the protection switch changes the installed product.

If View needs device-owner privileges for remote reboot or managed-device recovery, read the [QR enrollment guide](provisioning.md) before initial Android setup. Existing tablets may already have an owner.

## Managed tablet permissions

On a newly provisioned **View Managed** tablet, review the five choices for the first registered home. Clear individual choices or decline all before saving. Registration alone never takes a picture, rings or restarts a device. To change access later, open **View settings** and enter the kiosk PIN.

| Where to look | What this home can do |
| --- | --- |
| Software updates → Remote updates | Check and install signed releases, select a channel and change the overnight schedule on a supported Android 12+ Device Owner. Automatic installs start off. |
| Remote administration → Remote maintenance | Restart View or clear its browser cache. |
| Remote administration → Reboot Android | Restart the whole tablet, even with maintenance and updates off. A local unlock may be necessary afterward. |
| Remote administration → Dashboard capture | An administrator can request the visible dashboard, including private details and camera views. Requires status sharing. Settings, PIN entry and the background are excluded. |
| Notifications → Find my phone | Ring at maximum alarm volume or stop ringing. Requires Android notifications and an audible alarm channel. Home notifications and location sharing can stay off. |

The options start selected only where supported. Review the named home carefully. On an HTTP-only home the selections wait for separate **Local HTTP access** approval on the selected network. You can cancel individual selections while waiting. A network change invalidates that approval. With SmartQasa View 0.3.2, device administration needs fresh status while View is active. Finder works independently. [See compatibility and delivery details](mobile-app.md#alerts).

Updating a configured tablet, reconnecting, switching homes or registering again does not apply the initial defaults. Beta.9 and beta.10 saved untouched and deliberately disabled switches identically, so Off stays off. Their existing maintenance permission included reboot on managed devices. The first upgrade preserves that choice, then the switches work independently. To add a feature, enable it on the tablet. View and View Kiosk from Google Play retain their existing defaults.

## Device settings

Choose **View settings** on the Home Assistant sidebar. An administrator can also use **Settings → Companion app**. If the site hides the sidebar, check **More → View settings** in Dash or press Android **Back** on the tablet. Use the native settings button while offline. Wake a sleeping display first.

Select a category in the right drawer to open its full-screen settings. Back returns to the drawer. Swipe it right, tap outside it or press Back to close it. The next kiosk session requires a fresh unlock. A focused kiosk settings page closes after five minutes of inactivity.

Choose **Device settings** for volume, brightness, keep-awake, location and device ownership, **Screensaver** for the idle timer, image and motion wake, and **Kiosk protection** for Android restrictions, the PIN and Home app. Choose **Remote administration** for Home Assistant controls or **Software updates** for the [managed tablet updater](updates.md). Remote features have [separate permissions and Home Assistant setup](../home-assistant/README.md).

| Feature | What it does | Limits and defaults |
| --- | --- | --- |
| Full screen | Hides the system bars in Kiosk. | System navigation can reappear. |
| Keep screen awake | Prevents Android sleep while the dashboard is visible. | On by default in Kiosk. Turning it off uses Android's timeout. |
| Brightness | Drag to preview 1–100%. Choose **Apply** to keep it or **Cancel** to restore the previous level. | **Use system** follows Android. The slider starts at the saved level or an estimate from Android. This affects only View. |
| Screensaver | Shows the Dash clock when available after five idle minutes. Choose Off or 1, 2, 5, 10, 15, 30 or 60 minutes. Tap to return. | Keep the display awake so Android does not sleep first. The local clock works without Dash or a connection. |
| Picture and wallpaper | Pick a picture or choose **Dash** to remove it. A chosen picture takes priority. | View saves a resized local copy. Applying a picture or the built-in design to Android wallpaper requires confirmation. To undo, choose your previous wallpaper in Android. |
| Wake on motion | Offered by default when entering Kiosk. Only a visible screensaver can use the front camera. | Requires your consent and Android camera permission. Choose **Tap only** to decline. To enable later, use **Screensaver**. |
| Blank display | Covers View with black at 1% requested brightness. Tap or request **Show dashboard** to return. | Keeps Android awake. It cannot power down hardware, unlock Android or wake a sleeping device. Motion runs only on the clock screensaver. |
| Sound | Adjust Android output levels in Phone or Kiosk. | Manual changes affect all apps using the same output. Android can link, round, limit or deny levels. |
| Home notifications and Find my phone | Receive text alerts or a short alarm on a connected device. | Separate choices with Android notification permission. See [Managed defaults](#managed-tablet-permissions). For background delivery, use HTTPS or [approve local HTTP](../home-assistant/README.md#text-notifications-and-find-my-phone) on a trusted network. |
| [Software updates](updates.md) | Install signed Stable or Beta releases locally, overnight or from Home Assistant. | Android 12+ Device Owner kiosk. The overnight schedule stays off until enabled separately. |
| Browser recovery | Replaces a crashed or unresponsive Kiosk browser. Connection retries work independently of this setting. | Off by default. A stalled probe times out after 60 seconds. On API 29+ View can request renderer termination. |
| Restart recovery | Allows View to reopen after a restart, package update or foreground crash. | Separate local opt-in under Kiosk protection, available only if View is the device owner. Crash attempts use an inexact alarm and a ten-minute cooldown. Android may delay or prevent relaunch. |

The five-minute default applies when there is no saved delay. An existing Off or custom delay, picture or motion choice is preserved. An upgraded tablet with no recorded motion choice still needs camera approval in **Screensaver**. If you never changed the previous default of Off, View has no saved value and starts using five minutes.

View Kiosk and View Managed show **Low battery** once when Android reports a low, unplugged battery. On devices without a low-battery flag, the fallback is 15% or less. Tap **Dismiss** or connect power. The alert clears automatically after about a minute and can appear again after recovery or another unplug. It also works offline and over the screensaver. It waits through setup, PIN entry and intentional blanking. No notification permission, account registration or diagnostic sharing is required.

In compatible Dash versions, the battery icon in **Top Bar** shows the percentage when unplugged. Hiding that icon leaves the native low-battery warning on. The active signed-in Dash page can read the local percentage and power connection over HTTPS or on your selected trusted local network. This display works with **Share with this home** off. It does not create a Home Assistant sensor. Personal View does not provide this tablet display.

Compatible Pro Dash homes show the clock, available weather and dedication in the signed-in dashboard. View uses the page’s local `smartqasaDashSaverV1` interface to request visibility and check the result. No separate screensaver page, public data files or external weather service are required. Until the page is ready, on other dashboards or during an outage, View uses the local clock. The native cover consumes the entire wake gesture. The next touch controls the dashboard. A blank display stays black until woken.

When Home Assistant stops responding, View shows its own offline screen on both Phone and Kiosk. It checks the selected home and the dashboard’s connection. Local operation does not need public internet access, notifications or device reports. Temporary failures retry after 10 seconds, increasing to five minutes. **Retry now** starts an immediate attempt. **View settings** keeps its usual access checks. Login, URL, network trust, permission and certificate errors have separate instructions. Reconnection leaves registration and permissions unchanged.

Motion detection samples changes in small grids of brightness values. Frames are closed after local analysis. No image, audio or motion stream goes to Home Assistant. Leaving the screensaver or pausing View stops analysis. A camera in use, low light or a revoked permission can prevent detection. Tap to wake always remains available.

## Sound choices

Use **Media** for dashboard sounds and spoken Assist replies. Use **Alarms** for the phone finder. These are usually the only channels a dedicated tablet needs. Neither needs Accessibility access.

**More channels** lists notifications, ringtone, system sounds, voice calls, dial pad tones, accessibility speech and Assistant. Use these only if you rely on the corresponding Android feature. Some tablets lack telephony or combine several channels. The Assistant stream requires API 37+ and device support. It is separate from View's Assist playback.

Only **Accessibility speech** offers to open Android Accessibility settings. Enabling the [audio service](https://developer.android.com/guide/topics/ui/accessibility/views/service) can separate spoken feedback from media system-wide. View requests no accessibility events, window content, key interception or gestures. Disable it in Android settings when no longer needed. Android can restrict this option on sideloaded apps.

## Other apps on the tablet

Open **View settings → Apps → Add app** and select a trusted launcher. This saves that particular activity and its signing certificate for this installation and home. **My apps** lets you open it, copy the exact link into a dashboard or remove it from the list. Removing a shortcut leaves the app and its data in Android. Personal View supports the same links without tablet settings or a PIN. App links need HTTPS or the selected home network on local HTTP. Over HTTP, View checks the connection again and reloads the saved page after leaving the app. To return to Dash, set **Dashboard settings → Dashboard path** to `/smartqasa-dash` before turning on Kiosk protection.

On a protected View Managed tablet running Android 11 or newer, choosing an app temporarily extends Android’s lock-task list to that one app alongside View. The selected app controls its own interface. Verify it is suitable for a shared tablet. Back usually returns to View. If it doesn’t, turn the screen off and on. While the app is open, a foreground service listens for display-off and enforces **Return to View after**. Choose 15, 30, 60, 120 or 240 minutes. The default is 60 minutes even during active use. The temporary entry is also removed on return or restart. System policy changes made independently are preserved.

### Manage packages in View Managed

Local installation needs Android 12 or later and Device Owner enrollment. Use **Apps → Use a web link** or **Choose a file**. Android’s Files screen cannot open under full Kiosk protection. Use a web link there. A quick selection in Android’s local document picker returns to that single installation without reopening the settings drawer. The same five-minute settings timeout applies. Locking the screen or switching away invalidates the pending selection. Review the signing certificate, APK digest, package and version before pressing **Install**.

Only grant access to a home you trust. **Apps → Remote app management** lets its administrators install, update, list and remove eligible apps. It starts off and applies to this registration on this home. It does not require optional device status, general notifications or Remote updates. Recheck it after changing homes, credentials, PIN or connection settings. Turn it off to withdraw access. An operation already accepted by Android can finish.

For HTTPS, use SmartQasa View 0.4.0 or later. For trusted local HTTP, use 0.4.1 or later and a compatible View Managed build. On the tablet, open **Remote administration → Connection security → Most secure**, confirm the home network and turn on **Local HTTP access**. Then turn on **Apps → Remote app management**. If it was already enabled for HTTPS, switch it off and back on to include this network. Return to the dashboard.

The tablet and integration sign local app requests and responses. View remembers the home’s public key on the first successful signed exchange. That first connection must be trustworthy. A changed key blocks local management even after switching the permission off and on. Have an administrator verify the home and restore its original key or register a new device identity after a legitimate key replacement. HTTP is unencrypted. Someone on the network could read app details, steal login credentials or change what an administrator sees. Prefer HTTPS on shared networks.

1. In Home Assistant, open the same home as an administrator over HTTPS or on the trusted local network. Keep the dashboard open on the tablet. There is no tablet prompt for each operation.
2. In **View apps**, select one tablet and enter the direct public HTTPS link to a signed .apk. Choose **Install** once. The tablet checks the file and repeats those checks against the exact package, version, certificate, SHA-256 and size before handing it to Android. A new request is needed if bytes change. Wait for the confirmed result. The app does not open automatically.
3. To remove an app, request eligible apps for the selected device. This short-lived list includes ordinary user-installed apps from other sources where eligible. Check the selected name and version. **Uninstall from tablet** deletes that app and its local data. Signing, version and device checks are repeated immediately before uninstall. The list expires after two minutes or on disconnect.

Use a single signed release APK up to 200 MiB. Credential-bearing links, private network downloads, query strings on input, downgrades, replacement by a different signer, split APKs, debug/test packages, system and protected apps, and the View family are blocked. Supported redirects stay on the same host or go from GitHub to its release-asset host. Android can also refuse an operation. No install or uninstall is attempted through a notification, app link or ordinary dashboard command. The managed Software updates channel remains separate. Both Play apps rely on Google Play and contain no package manager for installing or uninstalling other apps.

## Protect the controls

1. Open **View settings** before handing over the tablet. If no PIN exists, confirm the Android screen lock when configured, enter the same 4–10 digits twice, and privately save the 16-digit recovery code. Confirm you saved it, then enter the PIN to unlock settings. Without a screen lock, anyone holding the tablet can complete first setup. There is no default PIN. In **Kiosk protection**, changing the PIN replaces the recovery code. Removing the PIN closes settings and requires fresh setup on the next visit. To recover access, enter the recovery code without spaces in the PIN prompt. Five failed attempts impose a 30-second pause, increasing to five minutes after ten. View stores local verifiers protected by Android Keystore.
2. In **View settings → Kiosk protection**, you can choose **Use View Kiosk as Home app** or **Use View Managed as Home app** and confirm in Android. Repeated Home requests reopen the saved dashboard in the existing activity. Android normally starts the selected launcher after unlock. Keep the original launcher installed. Installing either app or setting a PIN leaves the launcher unchanged.
3. Open **Kiosk protection**. The PIN secures View settings. Turning on the switch separately restricts the tablet to View using [Android lock task](https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode). Confirm the warning, enter the PIN and verify **On** before handing over the tablet. Test both top corners, Home and Recents. Keep an independent recovery method.
4. View must already be the Device Owner on Android 9 or newer. Other allowed apps are temporarily excluded. View disables notification shade, Quick Settings and Android navigation during the session. Screen pinning and externally controlled sessions do not qualify. On restart or update, View rechecks its own protection when the Kiosk dashboard resumes. Use the optional Home role or restart recovery for automatic launch.

## Allow an administrator to change protection

On a managed tablet with a PIN and status sharing, open **View settings → Remote administration → Remote Kiosk protection**. Review and confirm this permission only for a trusted home. On a local HTTP network, first complete **Connection security → Most secure** and allow local delivery. HTTP traffic is unencrypted. Use SmartQasa View 0.3.1 or later in Home Assistant. An administrator can then use **Kiosk Mode** for that device. It changes only the protection switch. The home must receive a fresh report on the connected tablet session to know whether protection actually changed. It never receives the PIN.

Turning off remote permission, losing the network or removing the registration cannot release an existing Android restriction. The PIN and recovery code remain usable offline. To allow a different home to change protection, review permission again. A pinned screen or a lock held by someone else cannot be adopted by View.

If an older View installation started a permitted session and recorded it, **End previous session** allows a local PIN exit even after an upgrade to an edition without device administration. If Android reports a lock without a matching View record, View cannot safely claim that session. Ask the device administrator to release it. Keep the app and data intact.

## Return to the normal launcher offline

- Open **View settings** or press Android **Back**. When protected, you can also tap the top-left corner five times. Enter the PIN or recovery code, turn **Kiosk protection** off, confirm and authenticate again. This restores the previous policy and keeps the dashboard and PIN. An outside administrator must release externally managed sessions.
- Choose **Change Home app** and pick the previous launcher. This leaves the display configured as Kiosk.
- If the role dialog is unavailable, View tries Android Home or default-app settings. If neither can open, View offers to withdraw the Home entry. Verify another launcher is installed first. You can also use **Android Settings → Apps → Default apps → Home app**.
- Keep access to the tablet's physical controls and a recovery method outside View. If both PIN and recovery code are lost, there is no remote PIN reset. Consult the administrator before clearing data or removing a launcher. Test offline access, power loss, expired sessions and broken updates on spare hardware before mounting a device.
