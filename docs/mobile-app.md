# Connect View directly to Home Assistant

## Registration

Standard dashboards and **View settings** work without registration on a home without the View integration. Device features require **SmartQasa View 0.3.0 or later** in Home Assistant. Ask your administrator to install it and add **SmartQasa View** under **Settings → Devices & services**. A normal Home Assistant user can sign in on the tablet. There is no need for a separate administrator login on that device.

- For a new connection, sign in on your Home Assistant page. Name the device, review the status option and tap **Register and share status** or **Register device**. Finish the connection steps.
- If the device is already registered, sign back into the same home with the same Home Assistant account. View verifies the existing registration and keeps your settings, including switches you turned off. Signing out pauses remote access. Removing the registration ends it.
- If an earlier version already reset a setting, set it once on the device. On View Managed, **Software updates → Remote updates** lets Home Assistant request an update. **Automatic updates** is a separate choice.
- To register a device that only has a dashboard, open **View settings**, unlock with your PIN in Kiosk and choose **Settings → Register device**. Review the name and status choice.
- If setup cannot find the integration, check the version and that the integration is configured on this home. Try again once it is available. An interrupted enrollment may have created a row already. Retrying from the same installation uses the same key.

The new registration appears under **SmartQasa View** only. Home Assistant identifies each installation by its public key, so two tablets with the same name and account remain separate. A private key stays in Android Keystore for this installation and saved home. Each connection proves possession of the key over the authenticated Home Assistant WebSocket.

**Device info** can show the installed View version even when **Share with this home** is off. When the integration advertises `installed_app_version` in its v1 challenge, View includes the running build’s `app_version` on the existing authenticated open, for both subscription and report connections. This works after upgrades and rollbacks. It adds no connection or background task. The Android version is sent only during registration. Older integrations receive the original reconnect request.

The installed version sensor still depends on optional status reports. A home cannot learn about an offline update until the app connects again.

View leaves older Mobile App entries alone. Existing Mobile App scripts and blueprints do not control this client. Use the new View device's entities for any automations you want to migrate. Check those automations before manually retiring an old entry. Leave unrelated phones and Companion registrations in place.

To disconnect a device, remove its entry in the SmartQasa View integration. It will stay removed after a restart. **Register device** deliberately creates a fresh registration after removal, with fresh permissions. Removing a registration leaves the Home Assistant dashboard session intact. Revoke that session separately in Home Assistant to end dashboard access.

## Connections on a phone

Setup starts with the Android device name. You can edit it before registering. A local registration that discovers a Home Assistant Link offers Cloud by default. Under **Server settings** set **Home network**, **Internal connection URL** and **Home Assistant URL** for this registration. On the selected home network the internal URL opens the dashboard. Elsewhere View uses the external address. Use the Link or turn off **Use Home Assistant Cloud** and enter the HTTPS origin for the same home. An external address can also be entered from **Home network required** while away, or as the first address for a new installation. Use only a trusted address because View uses your existing sign-in there.

## Sensors and diagnostics

In personal **View**, open **Settings → Status and location → Phone sensors** after registering the phone. On SmartQasa View 0.5.0, choose among 145 individually selectable readings. Home Assistant lists them under Sensors and Diagnostic even before you start sharing. All optional choices start off. You can edit the list while **Share with this home** is off. Sharing resumes only when you turn it on.

| Group | Choices |
| --- | --- |
| Wi-Fi | Enabled, active connection, signal strength, frequency, link speed |
| Screen | Android brightness setting, adaptive brightness, timeout, auto-rotate |
| Sound | Media, alarm, notification, ringtone, call and system volumes, ringer mode, music active |
| Power | Battery state, charger type, battery temperature, power saver |

The table covers the original 21 readings. Version 0.5.0 also supports individual Android, connectivity, environment, apps, vehicle, activity and Health Connect sensors. Allow the relevant Android permission when selecting a sensor or leave it off. Other readings continue working independently. A source must supply data before a value appears. Health Connect needs records from an app or device. Geocoded location uses Android’s address provider and works independently of the GPS tracker. Public IP uses ipify. Notification and media sensors share counts or app identifiers, never message bodies or media titles.

View reads while open. For sensitive choices including health, vehicle and geocoded location, set up Home Assistant Link or another HTTPS address. The dashboard can still use local HTTP. A vehicle must support the Android Auto hardware interface and have an active View car session. Sleep estimates require Play services and sufficient observation. High accuracy describes View’s scheduled precise location fallback. The transmitter sensor reflects View’s own state. Neither sensor enables tracking or advertising.

Home Assistant shows the last shared values and their **Reported at** time. **Last check-in** shows the last phone status sample. The push connection can stay online without refreshing that time. Turning off a sensor or pausing sharing clears its reading when the withdrawal reaches the home. The home's history policy still applies. An older home continues to receive its usual status fields only.

Device status is optional. Review **Share device status with this home** at setup or change the sharing switch in View settings. While the dashboard is active, the app reports changes and refreshes status about every four minutes. This includes app version, battery and charging state where available, screen activity, display mode and last check-in. Enabled Kiosk features can add display and audio values, administration permissions and managed update progress. The server can retain unavailable entities so automations keep their IDs.

With sharing enabled, compatible homes can keep showing the last battery percentage while View is in the background or offline. It is a last reading, not a live measurement. A background notification connection withdraws interactive status without reading the battery. When the server offers `retain_battery`, the first such report marks that one reading for retention. Turning off sharing withdraws the reading as well, once the app can reach the home. Older clients or servers can still clear it on backgrounding.

Enable only the controls you need on the device. On SmartQasa View 0.3.2 the device page offers allowed actions automatically and respects Home Assistant entity settings. Use the configuration gear for controls on 0.3.1. Administration needs a fresh status report from an opted-in Kiosk and a visible, active app. Changing registrations clears local administration grants. Turning off status sharing withdraws current status and prevents new administration requests. Historical data follows the home's retention settings. Home notifications, Find my phone and location are independent choices.

## Location for automations

On View integration 0.6.0, start with **Settings → Status and location**. Location sharing is off until you choose it. Android asks separately for foreground and background access. For timely arrival and departure reports on personal View, allow precise location all the time and leave **Background Location**, **Location Zone** and **Single Accurate Location** on. View uses balanced updates, monitors Home Assistant zones and retries uncertain fixes. Battery restrictions, connectivity, GPS reception and Android scheduling can delay transitions.

**Zone Name Only** shares membership without coordinates or street addresses. View follows the home’s experimental improved zone detection setting. You can adjust the accuracy limits for each source, the minimum request interval and optional address synchronization. Turn on **Location history** under diagnostics for up to 48 hours of local events without coordinates. Turning it off clears the history.

**Automatic high accuracy** starts off. Choose zone or paired Bluetooth triggers and optionally require both. A positive zone range (default 300 m) runs high accuracy just outside the selected zone and releases it inside. A zero range keeps it on inside. Other triggers can keep it running.

**Live Tracking** is a separate timed session. Its duration defaults to 30 minutes and accepts 5–360 minutes in five-minute steps. To allow requests from Home Assistant, enable **Remote location controls** and allow notifications. Use the View device’s switch and duration number to start or stop a session. Ending a session releases only its own high accuracy request.

Kiosk and Managed displays skip phone geofences and automatic triggers. On an enrolled Managed device, **Device Recovery** separately allows remote fixes and timed tracking when routine sharing is off. Leave it off unless the device owner wants that access.

Updates prefer HTTPS. If only local HTTP is available, location can be sent unencrypted on a matching trusted network. With **On any network** and no HTTPS alternative, location sharing pauses. Unavailable routes and stale fixes are dropped. User permissions, the registration and the route are rechecked before sending. To stop, choose **Settings → Status and location → Location for automations → Do not share my location** and turn off **Device Recovery** if enabled. Home Assistant keeps any previous history according to its own settings.

## Assist

Compatible versions of Dash provide the microphone between **Media** and **More** in the bottom dock. View never draws a floating Assist button during loading, navigation or normal use. Older dashboards and pages without the dock shortcut get no replacement from View.

The [Home Assistant Assist action](https://www.home-assistant.io/dashboards/actions/) opens View’s native dialog through `assist/show` while View is in the foreground. Opening the dialog cannot send a prompt, grant permission or start recording, even if the action asks to listen immediately. In a browser, Home Assistant supplies its own dialog.

View sends typed questions over the authenticated [Assist WebSocket pipeline](https://contributors.home-assistant.io/core/internals/assist-pipelines/). It continues the conversation until the panel closes. A specific pipeline ID applies to that dialog. Dash uses the preferred pipeline. View also uses the server preference for `last_used` since it does not store pipeline history. Home Assistant enforces the signed-in user’s permissions.

**Tap to talk** requests microphone access in context. After the server indicates readiness, View sends 16 kHz mono PCM to that same server. Press **Stop listening** to end the input, or **Cancel** to stop the request. Recording stops on a speech endpoint, cancellation, closing, backgrounding or the 30-second recording limit. Cancelling cannot undo an action already taken by Home Assistant. Spoken requests display the transcription and reply. Configured speech output plays from the same home’s TTS proxy. No wake word, background recorder, external transcription service or Android assistant role is added.

## Notifications and controls

### Kiosk protection in View Managed

**Remote Kiosk protection** requires a separate local grant. See [tablet setup](tablets.md#allow-an-administrator-to-change-protection). The home must advertise `kiosk_protection` on the View 0.3.1 or later connection. View sends actual protection and effective permission in the complete status on the current subscribed socket. Only a fresh, one-time administrator command confirmed on that connection can request On or Off. The next status reports the Android result. A new socket must send its own status before a request can succeed. This feature never changes configuration, PIN, Home role or management enrollment.

### Optional Kiosk dashboard capture

This feature is available only in View Kiosk and View Managed. Capture starts selected with status sharing on a [new tablet registration](tablets.md#managed-tablet-permissions). Revoking capture cancels pending requests. On Phone, View reports capture as off and omits the switch. Use SmartQasa View integration 0.3.0 or later.

In **Remote administration**, enable **Capture screen shot** on this device. Older builds call it **Dashboard capture**. This requires device status reporting, which includes an on/off diagnostic named `dashboard_capture`. On 0.3.2 the device page shows the available capture action and image. In earlier integrations also enable them in the device configuration. With the signed-in Dash or Home Assistant dashboard visible, an administrator can press **Capture screen shot** (**Capture dashboard** in earlier integrations). Open **Last dashboard image** on the device page to see the result and check its timestamp. View displays a notice when sending the picture. No additional Android permission is needed.

The dashboard may show personal details and camera feeds. Prefer HTTPS. If you enable **Local HTTP access**, people on the trusted network could read or alter images or commands. The server keeps the last image in memory and people with access can save copies. Disable the feature on the device to stop new captures.

View accepts only a fresh confirmed SmartQasa View request with a successful single-use claim on the same registration and socket. A notification alone cannot request pixels. The reply is a single bounded JPEG (up to 1600 pixels on the long side and 512 KiB) or a decline. No file, polling, arbitrary destination, full-device screenshot or screen recording is involved. A sleeping, covered or background dashboard, PIN, settings, sign-in, unsupported page or interrupted connection can prevent a capture.

### Alerts

On 0.3.2, the signed subscription sends exactly two permission flags (`finder` and `reboot`) in `permissions` at open when the challenge advertises `device_permissions`. The same connection reports both flags on change and about every four minutes. The server expires them after seven minutes. This works with optional diagnostics and location turned off. The background service withdraws status and always sends reboot as false. Finder requires Android notification permission, an active service and a working alarm channel. Turning it off also stops an active ring.

Administration requires fresh Kiosk status. `view_remote_maintenance` allows restart and cache clearing. With Kiosk protection active, **Restart View** rebuilds the View screen and browser inside the protected task. Return to the dashboard before requesting a restart. Reboot has a separate local switch and requires Device Owner capability (the presence of `view_remote_updates` in status even when false, on Android 10+). Older servers receive no new fields. Their interface may still offer Finder when disabled or group reboot with maintenance. View checks each permission before acting. Upgrade the integration for independent reboot without maintenance.

Remote controls, notifications and Find my phone use the same registered device. Each has a separate local setting. The only incoming path is a confirmed event on the authenticated Home Assistant WebSocket for this registration. No notification payload is evaluated as code. No background status tracking, public listener, vendor relay or cloud push token is added.

Home notifications and Find my phone start selected on a new registration. Android notification permission is required. On HTTP-only homes, background alerts and Find my phone require **Local HTTP access** for the selected network. View Managed preselects it during first setup on that trusted network. This additional grant lets View use the same registered WebSocket for the features you enable, even without internet. It also covers existing feature choices for that home. HTTP exposes credentials and message contents to interception or alteration. Use **Notifications** for background access. Paired homes use HTTPS away from the chosen network.

Use `notify.send_message` for text. With integration 0.7.0 and an updated View app, use [Companion-style notifications](notifications.md) for buttons, replies, dashboard destinations, camera images, announcements and delivery events. The same action format works on all three products. Images and action buttons can be switched off. Spoken announcements require a separate local choice.

Android controls lock screen visibility. View defaults to private notifications and does not log message bodies. The persistent connection can use power and data. **Disconnect** on the status notification switches off home alerts and Find my phone. Foreground settings and maintenance permissions are separate.
