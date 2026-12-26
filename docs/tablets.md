# Set up a dedicated display

Install **View Kiosk** from Google Play, or enroll a tablet with **[View Managed](provisioning.md)**. Use a separate, non-admin Home Assistant account on a shared screen. A standard Play installation supports the dedicated layout, Portal motion wake and PIN without enrollment. Only View Managed can enforce Android restrictions. Neither the launcher choice nor the protection switch changes the installed product.

If View needs device-owner privileges for remote reboot or managed-device recovery, read the [QR enrollment guide](provisioning.md) before initial Android setup. Existing tablets may already have an owner.

## Managed tablet permissions

On first registration, review the choices for the named home. Clear any selection before continuing or change it later in **View settings**. The settings PIN protects tablet settings. Registration by itself does not take a picture, ring the device, install an app or lock the tablet.

| Where to look | Starts selected on | What the setting allows |
| --- | --- | --- |
| Notifications → Home notifications | All three apps | Receive messages, including on the lock screen if Android allows it. |
| Notifications → Find my phone | All three apps | Ring at maximum alarm volume or stop ringing. Requires notification permission and an audible Android alarm channel. |
| Remote administration → Remote display and Remote volume | Both tablet apps | Adjust brightness, keep awake, blank the display and control available volume channels. |
| Remote administration → Remote maintenance | Both tablet apps | Restart View or clear its browser cache. |
| Remote administration → Capture screen shot | Both tablet apps with status sharing | An administrator can request an image of the visible dashboard, including private details and camera views. |
| Remote administration → Remote Kiosk protection | Managed Device Owner with status sharing | An administrator can change protection after a PIN is set. The tablet starts unlocked. |
| Remote administration → Reboot Android | Managed Device Owner on Android 10+ | Restart the tablet independently of maintenance and updates. A local unlock may be needed afterward. |
| Apps → Remote app management | Managed Device Owner on Android 12+ | Home administrators can install, update, list and remove eligible apps and their data without a prompt on the tablet. |
| Remote administration → Local HTTP access | New Managed Device Owner on the selected trusted local HTTP network | Enabled controls, alerts and captures can use unencrypted HTTP. Check the address and network before saving. |
| Software updates → Remote updates | Managed Device Owner on Android 10+ | Check and install signed View releases, choose a channel and change the overnight schedule. |
| Software updates → Automatic updates | Managed Device Owner on Android 10+ | Install signed View updates overnight from Stable. This also works with dashboard-only setup and when you decline remote access. |

**Local HTTP access** starts selected only when the tablet can access the selected trusted network and the home has a local HTTP address. Check the address and network on **Access from this home**. Save to apply the selected features together. If you clear local access, or the network changes before you save, HTTP-only controls wait for local access. Choosing **Continue without remote access** skips these grants and keeps your automatic update choice. You can cancel individual choices while waiting. Ordinary messages can appear while the dashboard is open. Location sharing and the Android Home app remain separate choices. [See delivery details](mobile-app.md#alerts).

**If a dashboard is missing.** On an enrolled View Managed tablet showing a missing page (HTTP 404 or 410), you can still use **Restart View** from Home Assistant. The tablet must be awake and unlocked with the error screen visible. Keep device status sharing and Remote maintenance enabled. View reconnects to the same Home Assistant server and confirms a fresh status report before accepting a restart. It declines other device commands during recovery, even if Home Assistant still shows **Clear cache**.

Restart View reopens the saved dashboard without changing settings or rebooting Android. A saved path of `/` follows the Home Assistant default. If a custom address has been removed, update **Server settings → Dashboard path** on the tablet.

Updates, reconnections, home changes and re-registration do not reapply the initial selections. Beta.9 and beta.10 saved untouched and deliberately disabled switches identically, so Off stays off. Existing maintenance permission on those builds included reboot on managed devices. The first upgrade preserves that choice, then the switches work independently.

## Change the tablet’s server addresses

On a registered View Kiosk or View Managed tablet, swipe left from the right edge, unlock settings and open **Settings → Server settings**. You can edit addresses while Kiosk protection stays on. Choose **Home network** and enter the full **Internal connection URL**, such as `http://192.168.1.30:8123`. Leave the dashboard path out of both addresses.

In **Home Assistant URL**, use **Use Home Assistant Cloud** for Home Assistant Link or turn it off to type your own HTTPS address. Select **Use remote access everywhere** if you also want the external address at home. If the tablet shows **Home network required** while away, tap **Home Assistant URL** and unlock settings with your PIN.

Only use addresses for this same Home Assistant server. View keeps the registration, sign-in, dashboard path, PIN and startup choices. After changing an address or network, check **Remote administration** and **Apps**. Access tied to the old address, including local HTTP approval when the internal address changes, may need to be enabled again.

## Returning to Portal after a restart

If Portal was open and the saved dashboard path is `/`, View Kiosk and View Managed reopen Portal when they reconnect. Signed-in tablets also check for a temporary Overview page while Home Assistant loads Portal. When Portal is the intended dashboard, View returns to it once the panel is available. Choosing another page cancels that return. This leaves saved dashboard paths and account preferences unchanged.

## View settings

Swipe left from the right edge to open **View settings**. On older Android devices, start halfway down the right edge. Drag right from the left-side Area handle to open the Area drawer in Portal. You can also choose **View settings** on the Home Assistant sidebar. An administrator can also use **Settings → Companion app**. If the site hides the sidebar, check **More → View settings** in Portal or press the Android **Back** button on tablets using button navigation. Use the native settings button while offline. Wake a sleeping display first.

Choose **Settings** to open the full list, **Reload Dashboard** to refresh the current page, **Play Store** to open Google Play, or **Exit** to leave View. The drawer footer shows the version and the current device IP when available. Back returns from a category to the list, then to the drawer. Swipe it right, tap outside it or press Back to close it. The next kiosk session requires a fresh unlock. A focused kiosk settings page closes after five minutes of inactivity.

Choose **Permissions** in the unlocked drawer or under **Settings → System**. Tap **Microphone** for voice alone, or **Request all permissions** to review the missing Android prompts. Approve or decline each prompt. View skips granted permissions and unsupported hardware. Background location, sharing with Home Assistant and remote administration remain separate choices.

If Android skips a prompt, tap **Open app permissions**, then choose **Permissions** on View’s Android App info screen. A protected Managed tablet temporarily leaves Lock Task for this step. Stay with the tablet and return to View to restore protection. The drawer closes when you leave View. You do not need to toggle Kiosk protection or reselect your Home app.

**Play Store** opens the installed Google Play Store app directly. If Google Play is missing or disabled, View keeps the drawer open. On Android 10, turn off **Kiosk protection** before opening Play Store. On Android 11 and newer, protected View Managed tablets use the normal app return timer.

Choose **Display and sound** for volume, brightness, keep-awake and motion wake. **Status and location** controls status reports and location sharing. Open **Kiosk protection** for Android restrictions, the PIN, startup, Home app and device ownership. Choose **Remote administration** for Home Assistant controls or **Software updates** for the [managed tablet updater](updates.md). Remote features have [separate permissions and Home Assistant setup](../home-assistant/README.md).

On View Kiosk and View Managed, choose **Android settings** directly below **Play Store** in the unlocked drawer. It works offline and uses the same local access as Play Store. On Android 10, View Managed hides the shortcut while Kiosk protection is on. On Android 11 and newer, View Managed keeps Kiosk protection on and applies the normal app return timer. Personal View keeps its existing shortcut under **Settings → System**.

| Feature | What it does | Limits and defaults |
| --- | --- | --- |
| Full screen | Hides the system bars in Kiosk. | System navigation can reappear. |
| Keep screen awake | Prevents Android sleep while the dashboard is visible. | On by default in Kiosk. Turning it off uses Android's timeout. |
| Brightness | Drag to preview 1–100%. Choose **Apply** to keep it or **Cancel** to restore the previous level. | **Use system** follows Android. The slider starts at the current dashboard level or an estimate from Android. This affects only View. The Home Assistant slider uses 0 for System and 1–100 for an override. An unlocked View settings page also accepts brightness, volume, keep awake, browser recovery and automatic update changes. Close any open prompt first. |
| Android wallpaper | Choose **Wallpaper picture** under **Display**, then **SmartQasa wallpaper** to apply it to the Android home screen, lock screen or both. | Choose the target and confirm. Restore a previous wallpaper in Android. |
| Wake on motion | Signals movement to the active Portal screensaver. | **Use front camera** is the suggested choice. Requires your consent and Android camera permission. Choose **Tap only** to decline. To change your choice later, open **Settings → Display and sound**. |
| Blank display | Covers View with black at 1% requested brightness. Tap or request **Dashboard** to return. With matching View and Portal releases, **Dashboard** also wakes an active Portal screensaver, even with motion detection off. Older releases only remove View’s black cover. | Keeps Android awake. Blanking stops motion detection. It cannot power down hardware, unlock Android or wake a sleeping device. |
| Volume adjustments | Open the volume sliders under Display and sound. On personal View, open Sound directly. | Changes affect all apps using the same output. Android can link, round, limit or deny levels. Assistant volume is read-only on supported devices. |
| Home notifications and Find my phone | Receive text alerts or a short alarm on a connected device. | Separate choices with Android notification permission. See [Managed defaults](#managed-tablet-permissions). For background delivery, use HTTPS or [approve local HTTP](../home-assistant/README.md#notifications-and-find-my-phone) on a trusted network. |
| [Software updates](updates.md) | Install signed Stable or Beta releases locally, overnight or from Home Assistant. | Android 10+ Device Owner kiosk. The overnight schedule starts selected on a new setup. |
| Browser recovery | Replaces a crashed or unresponsive Kiosk browser. Connection retries work independently of this setting. | On for new tablets. A stalled probe times out after 60 seconds. On API 29+ View can request renderer termination. |
| Start on boot | Opens View after the tablet starts and Android unlocks. | On for new Device Owner tablets. Upgrades keep the previous recovery choice. Other tablets use Android’s Home app selection. |
| Restart recovery | Allows View Managed to reopen after a package update or foreground crash. | Starts on for new Device Owner tablets. Change it under Kiosk protection. Crash attempts use an inexact alarm and a ten-minute cooldown. Android may delay or prevent relaunch. |

In **View Kiosk** and **View Managed**, open **More → This Device** in Portal to set Screen brightness for each phase. Suite Pro also offers a separate Screensaver level for each phase. Use HTTPS or connect over local HTTP on your selected trusted home network. These controls work without remote display access, camera access or device registration. Personal View omits them.

Use the **Media**, **Notifications**, **Alarms** and **System Sounds** controls on the same page to adjust or mute the current Android volume. These levels apply across all phases and affect other apps on this device. Android may link channels, round to the nearest step or block changes during Do Not Disturb. The controls use the same trusted connection as brightness and work with Remote volume off.

Portal Clock timers and alarms use Android’s **Alarms** volume while the signed-in dashboard is open, including during its screensaver. The volume in Clock adjusts the sound within that limit. Muting Alarms or turning it down affects other alarms on this device too. Keep View open for Portal Clock to sound.

Changing brightness in View or Home Assistant overrides the current phase until the phase or its brightness changes. Waking the dashboard restores that level. When you leave Portal, View uses its saved brightness. With status sharing and remote display enabled, Home Assistant reports the dashboard level even while the screen is blank or showing a screensaver.

In Suite Pro, set the screensaver delay and content in the Portal layout editor. Portal starts the screensaver and consumes the first tap to wake the dashboard. Leave **Keep screen awake** on so Android does not sleep first. After upgrading, View ignores any old local screensaver delay and picture. Without a compatible version of Portal, including during an outage, there is no automatic screensaver.

View Kiosk and View Managed show **Low battery** once when Android reports a low, unplugged battery. On devices without a low-battery flag, the fallback is 15% or less. Tap **Dismiss** or connect power. The alert clears automatically after about a minute and can appear again after recovery or another unplug. It also works offline and over the screensaver. It waits through setup, PIN entry and intentional blanking. No notification permission, account registration or diagnostic sharing is required.

In compatible Portal versions, the battery icon in **Top Bar** shows the percentage when unplugged. Hiding that icon leaves the native low-battery warning on. The active signed-in Portal page can read the local percentage and power connection over HTTPS or on your selected trusted local network. This display works with **Share with this home** off. It does not create a Home Assistant sensor. Personal View does not provide this tablet display.

When Home Assistant stops responding, View shows its own offline screen on both Phone and Kiosk. It checks the selected home and the dashboard’s connection. Local operation does not need public internet access, notifications or device reports. Temporary failures retry after 10 seconds, increasing to five minutes. **Retry now** starts an immediate attempt. **View settings** keeps its usual access checks. Login, URL, network trust, permission and certificate errors have separate instructions. Reconnection leaves registration and permissions unchanged.

Enable **Wake on motion** on the tablet and in Portal. Start with **Normal** sensitivity in Portal. Try **Low** if the screen wakes too easily or **High** if smaller movements go unnoticed. The timer and tap to wake work even with motion off.

View checks the front camera only while the signed-in Portal screensaver is visible and requesting motion. It discards each frame after local analysis. Movement triggers a local `smartqasa-view-motion-v1` event on the page. View sends no images, audio or motion reports to Home Assistant. Leaving the screensaver or pausing View stops analysis.

## Sound choices

Open **Settings → Sound** in personal View or **Settings → Display and sound → Volume adjustments** on a tablet to see all adjustable channels together. The sliders work like the Music panel. Drag from anywhere on the bar and release to apply the new level. Tap the bar to reveal **−** and **+** for single Android steps. Tap the speaker to mute or unmute where Android allows it. Tap **Done** to close the sliders.

Use **Media** for web audio and spoken Assist replies in Home Assistant. Use **Alarms** for the phone finder and for Portal Clock in compatible View Kiosk and Managed sessions. Depending on the device, the popup also includes notifications, ringtone, voice calls, system sounds and dial pad tones. Android may link several sliders or limit them during Do Not Disturb. Android reserves changes to its separate Assistant channel for apps with system audio routing privileges, so View omits that slider.

Open Android Accessibility settings directly on a phone or choose **Set up accessibility speech** in the tablet volume panel. Enabling the [audio service](https://developer.android.com/guide/topics/ui/accessibility/views/service) can separate spoken feedback from media system-wide and adds the **Accessibility speech** slider on supported devices. View requests no accessibility events, window content, key interception or gestures. Disable it in Android settings when no longer needed. Android can restrict this option on sideloaded apps.

## Other apps on the tablet

Tap an installed app’s dashboard shortcut to open it directly. View, View Kiosk and View Managed resolve the shortcut on each tap. An app installed from Home Assistant is ready to open the same way. The installation itself leaves Portal on screen. Removing a shortcut leaves the app and its data in Android. App links need HTTPS or the selected home network on local HTTP. Over HTTP, View checks the connection again and reloads the saved page after leaving the app. To return to Portal, set **Server settings → Dashboard path** to `/smartqasa-portal` before turning on Kiosk protection.

On a protected View Managed tablet running Android 11 or newer, choosing an app temporarily extends Android’s lock-task list to that one app alongside View. The selected app controls its own interface. Verify it is suitable for a shared tablet. Back usually returns to View. If it doesn’t, turn the screen off and on. While the app is open, a foreground service listens for display-off and enforces **Return to View after**. Choose 15, 30, 60, 120 or 240 minutes. The default is 60 minutes even during active use. The temporary entry is also removed on return or restart. System policy changes made independently are preserved.

### Manage packages in View Managed

Local installation needs Android 12 or later and Device Owner enrollment. Use **Apps → Use a web link** or **Choose a file**. Android’s Files screen cannot open under full Kiosk protection. Use a web link there. A quick selection in Android’s local document picker returns to that single installation without reopening the settings drawer. The same five-minute settings timeout applies. Locking the screen or switching away invalidates the pending selection. Review the signing certificate, APK digest, package and version before pressing **Install**.

Once Android confirms a local installation, tap **Open** to start the app or **Done** to close the result. Apps without a launcher show only **Done**.

Only grant access to a home you trust. **Apps → Remote app management** lets its administrators install, update, list and remove eligible apps. It starts selected for a new eligible Managed registration and applies only to this home. It does not require optional device status, general notifications or Remote updates. Recheck it after changing homes, credentials, PIN or connection settings. Turn it off to withdraw access. An operation already accepted by Android can finish.

For HTTPS, use SmartQasa View 0.4.0 or later. For trusted local HTTP, use 0.4.1 or later and a compatible View Managed build. If local access was skipped during setup, open **Server settings → Connection security → Only on my home network**, confirm the home network and turn on **Local HTTP access**. Check **Apps → Remote app management**. A pending first-setup selection for an HTTP-only home takes effect with local access. If it was already enabled for HTTPS only, switch it off and back on to include this network. Return to the dashboard.

The tablet and integration sign local app requests and responses. View remembers the home’s public key on the first successful signed exchange. That first connection must be trustworthy. A changed key blocks local management even after switching the permission off and on. Have an administrator verify the home and restore its original key or register a new device identity after a legitimate key replacement. HTTP is unencrypted. Someone on the network could read app details, steal login credentials or change what an administrator sees. Prefer HTTPS on shared networks.

1. In Home Assistant, open the same home as an administrator over HTTPS or on the trusted local network. Keep the dashboard open on the tablet. There is no tablet prompt for each operation.
2. In **View apps**, select one tablet and enter the direct public HTTPS link to a signed .apk. Choose **Install** once. The tablet checks the file and repeats those checks against the exact package, version, certificate, SHA-256 and size before handing it to Android. A new request is needed if bytes change. Wait for the confirmed result. The app does not open automatically.
3. To remove an app, request eligible apps for the selected device. This short-lived list includes ordinary user-installed apps from other sources where eligible. Check the selected name and version. **Uninstall from tablet** deletes that app and its local data. Signing, version and device checks are repeated immediately before uninstall. The list expires after two minutes or on disconnect.

Use a single signed release APK up to 200 MiB. Credential-bearing links, private network downloads, query strings on input, downgrades, replacement by a different signer, split APKs, debug/test packages, system and protected apps, and the View family are blocked. Supported redirects stay on the same host or go from GitHub to its release-asset host. Android can also refuse an operation. No install or uninstall is attempted through a notification, app link or ordinary dashboard command. The managed Software updates channel remains separate. Both Play apps rely on Google Play and contain no package manager for installing or uninstalling other apps.

## Protect the controls

1. Open **View settings** before handing over the tablet. If no PIN exists, confirm the Android screen lock when configured, enter the same 4–10 digits twice, and privately save the 16-digit recovery code. Confirm you saved it, then enter the PIN to unlock settings. Without a screen lock, anyone holding the tablet can complete first setup. There is no default PIN. In **Kiosk protection**, changing the PIN replaces the recovery code. Removing the PIN closes settings and requires fresh setup on the next visit. To recover access, enter the recovery code without spaces in the PIN prompt. Five failed attempts impose a 30-second pause, increasing to five minutes after ten. View stores local verifiers protected by Android Keystore.
2. In View Kiosk, the first dashboard offers to open Android’s Home app chooser unless View is already Home. You can skip this and use **View settings → Settings → Kiosk protection → Start on boot** later. Keep the original launcher installed. An enrolled View Managed tablet can start on boot independently of the Home app.
3. On View Managed, unlock **View settings** once, open **Settings → Kiosk protection** and confirm the switch. **Use View as Home when locking** starts on. When you enable protection here, View checks [Android lock task](https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode) before setting and verifying the [Home app](https://developer.android.com/work/dpc/dedicated-devices/cookbook#home). Turn that option off first to keep your current launcher. If Android cannot confirm Home, protection stays on and View displays a warning. Existing protected sessions and remote commands leave Home unchanged. Check **On**, test both top corners, Home and Recents, and keep an independent recovery method.
4. View must already be the Device Owner on Android 9 or newer. Other allowed apps are temporarily excluded. View disables notification shade, Quick Settings and Android navigation during the session. Screen pinning and externally controlled sessions do not qualify. On restart or update, View rechecks its own protection when the Kiosk dashboard resumes. Use **Start on boot** for automatic launch after a reboot.

## Allow an administrator to change protection

On a managed tablet with a PIN and status sharing, open **View settings → Settings → Remote administration → Remote Kiosk protection**. Keep this permission on only for a trusted home. Close settings and return to the dashboard before using the Home Assistant switch. On a local HTTP network, first complete **Connection security → Only on my home network** and allow local delivery. HTTP traffic is unencrypted. Use SmartQasa View 0.3.1 or later in Home Assistant. An administrator can then use **Kiosk Mode** for that device. It changes only the protection switch. The home must receive a fresh report on the connected tablet session to know whether protection actually changed. It never receives the PIN.

Turning off remote permission, losing the network or removing the registration cannot release an existing Android restriction. The PIN and recovery code remain usable offline. To allow a different home to change protection, review permission again. A pinned screen or a lock held by someone else cannot be adopted by View.

If an older View installation started a permitted session and recorded it, **End previous session** allows a local PIN exit even after an upgrade to an edition without device administration. If Android reports a lock without a matching View record, View cannot safely claim that session. Ask the device administrator to release it. Keep the app and data intact.

## Return to the normal launcher offline

- For a temporary exit, open **View settings**, enter the PIN if prompted and choose **Exit** in the drawer. This pauses View Managed’s own Kiosk protection until View reopens. If View is the default Home app, it opens another installed launcher for this visit or opens Android’s Home settings. Your sign-in, PIN and default Home app stay in place. Pressing Home may reopen View.
- To leave protection off after View reopens, turn off **Kiosk protection** before exiting.
- Swipe left from the right edge to open **View settings**. When protected, you can also tap the top-left corner five times. Unlock with your PIN or recovery code, turn **Kiosk protection** off and confirm. The previous lock task policy returns. Home, dashboard and PIN stay the same. Closing the drawer, leaving View or five minutes of inactivity ends the unlocked session, including open confirmations. An outside administrator must release externally managed sessions.
- With protection off, use **Change Home app** to choose a different launcher. If View set a managed Home preference, confirm its release first. Android may immediately restore the previous launcher. To stop automatic startup as well, turn off **Start on boot**. Turn off **Use View as Home when locking** if you want to keep another launcher next time you enable protection.
- If the role dialog is unavailable, View tries Android Home or default-app settings. If neither can open, View offers to withdraw the Home entry. Verify another launcher is installed first. You can also use **Android Settings → Apps → Default apps → Home app**.
- Keep access to the tablet's physical controls and a recovery method outside View. If both PIN and recovery code are lost, there is no remote PIN reset. Consult the administrator before clearing data or removing a launcher. Test offline access, power loss, expired sessions and broken updates on spare hardware before mounting a device.
