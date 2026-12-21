# View and Home Assistant Mobile App

View uses the [built-in Mobile App API](https://contributors.home-assistant.io/companion/mobile-app-api/setup/). No custom integration, extra account or push server is required.

## Registration

After Home Assistant verifies the login, choose a recognizable device name. Tap **Register and share status**, or uncheck reporting and tap **Register device**. View sends app ID `com.smartqasa.view`, an installation-specific random ID for the server origin, and the name, platform, app version, manufacturer and model. Android version and View version appear together in the software metadata. Home Assistant may create a device tracker as part of registration. Sending location updates requires a separate opt-in.

The same installation and origin reuse the ID when registration is retried. Returning to the dashboard, changing display mode, updating the APK in place or switching between addresses during automatic routing does not repeat registration. A fresh install, clearing data or separately setting up a different origin can create another device. Use the saved automatic route when possible. Remove obsolete entries through Home Assistant.

New connections require successful Mobile App registration. If the integration is unavailable, enable it on the server and sign in again. If registration fails, retry or go back. View keeps the previous configuration until setup completes. Older profiles without registration can still open and renew their existing session. Connecting a new address requires registration. Signing in identifies the Home Assistant user, and registration identifies this installation. Home Assistant still determines the user’s permissions.

## Diagnostic entities

**Share device status with this home** is selected by default for a new home. Uncheck it while naming the device or turn off **Share with this home** under **View settings → Dashboard settings** on a phone. This stops new reports without removing registration. Select **What does View share?** for details. View keeps the existing choice for the same home. Existing entities keep their last value when updates stop.

| Entity | Type | Value |
| --- | --- | --- |
| Battery level | Sensor | Charge percentage when available |
| Charging | Binary sensor | Android charging state when available |
| Screen interactive | Binary sensor | Android’s interactive state |
| Display mode | Sensor | Phone or Kiosk |
| Last check-in | Sensor | Time of the report in UTC |
| Dashboard capture | Binary sensor | `dashboard_capture` is on only for an opted-in Kiosk |
| View remote maintenance | Binary sensor | `view_remote_maintenance` is on only for an opted-in Kiosk |
| Volume per available channel | Sensor | Android percentage when Kiosk Remote volume is also on |
| View brightness | Sensor | Kiosk window percentage, 0 follows Android |
| Keep awake | Binary sensor | Kiosk keep-awake setting |
| Screensaver delay | Sensor | Idle minutes, 0 turns the timer off |
| Browser recovery | Binary sensor | Automatic retry and renderer recovery setting |
| Display state | Sensor | Dashboard, Screensaver or Blank |
| View installed version | Sensor | Running View version on a reporting device |
| View latest version, View update channel, View update status | Sensors | Latest known release, Stable or Beta, and most recent update activity on a managed Kiosk |
| View update available, View automatic updates, View remote updates | Binary sensors | A newer version was found, overnight checks enabled, and remote updates allowed on a managed Kiosk |

The five display diagnostics require **Kiosk** and **Remote display**. All diagnostics require status sharing. The interactive sensor reports Android's state, so it can remain on when View displays a black screen. Use the installed version sensor to check an in-place upgrade. Registration metadata can retain the original version. Only consider the update availability reading after a successful check.

View checks the [enabled states](https://contributors.home-assistant.io/companion/mobile-app-api/sensors/) before a report. It registers missing entities with stable IDs and sends one batch for enabled sensors. It samples while the dashboard is active, about every 15 seconds or every three seconds with remote or automatic updates enabled. It reports changes and sends a check-in after about five minutes without changes. Connection failures retry while in the foreground. Backgrounding or screen lock can stop reporting before an off transition is observed. Last check-in helps identify stale readings.

Only these diagnostic values go in sensor updates. Wi-Fi names, URLs, conversation text, audio and coordinates are excluded. Android permissions for microphone, location and contacts are unnecessary for reporting.

## Location for automations

The separate location choice starts off. If you opt in, View sends [update_location](https://contributors.home-assistant.io/companion/mobile-app-api/sending-data/#update_location) with latitude, longitude and accuracy to your registration. Android determines the precision. View asks separately about background access on supported versions. The device can sample at dashboard start and periodically while open. With background access, Android schedules a separate job at roughly 15-minute intervals and can delay it. This is periodic reporting, without instant zone crossing events or stored location history in View.

Updates prefer HTTPS. If only local HTTP is available, location can be sent unencrypted on a matching trusted network. With **Less secure** and no HTTPS alternative, location sharing pauses. Unavailable routes and stale fixes are dropped. User permissions, the registration and the route are rechecked before sending. To stop, choose **Device settings → Location for automations → Do not share my location**. Home Assistant keeps any previous history according to its own settings.

## Assist

Compatible versions of Dash provide the microphone between **Media** and **More** in the bottom dock. View never draws a floating Assist button during loading, navigation or normal use. Older dashboards and pages without the dock shortcut get no replacement from View.

The [Home Assistant Assist action](https://www.home-assistant.io/dashboards/actions/) opens View’s native dialog through `assist/show` while View is in the foreground. Opening the dialog cannot send a prompt, grant permission or start recording, even if the action asks to listen immediately. In a browser, Home Assistant supplies its own dialog.

View sends typed questions over the authenticated [Assist WebSocket pipeline](https://contributors.home-assistant.io/core/internals/assist-pipelines/). It continues the conversation until the panel closes. A specific pipeline ID applies to that dialog. Dash uses the preferred pipeline. View also uses the server preference for `last_used` since it does not store pipeline history. Home Assistant enforces the signed-in user’s permissions.

**Tap to talk** requests microphone access in context. After the server indicates readiness, View sends 16 kHz mono PCM to that same server. Press **Stop listening** to end the input, or **Cancel** to stop the request. Recording stops on a speech endpoint, cancellation, closing, backgrounding or the 30-second recording limit. Cancelling cannot undo an action already taken by Home Assistant. Spoken requests display the transcription and reply. Configured speech output plays from the same home’s TTS proxy. No wake word, background recorder, external transcription service or Android assistant role is added.

## Notifications and controls

### Optional Kiosk dashboard capture

This feature is available only in Kiosk mode and starts off. Leaving Kiosk revokes permission and cancels pending captures. Returning to Kiosk requires a new opt-in. On Phone, View reports capture as off and omits the switch. Use SmartQasa View integration 0.2.1 or later.

In **Remote administration**, enable **Dashboard capture** on this device. This requires device status reporting, which includes an on/off diagnostic named `dashboard_capture`. In a compatible SmartQasa View integration, configure this device to expose the capture button and last image. An administrator can press **Capture dashboard** while the authenticated dashboard is visible. View displays a notice when sending the picture. No additional Android permission is needed.

The dashboard may show personal details and camera feeds. Prefer HTTPS. If you enable **Local HTTP access**, people on the trusted network could read or alter images or commands. The server keeps the last image in memory and people with access can save copies. Disable the feature on the device to stop new captures.

View accepts only a fresh confirmed Mobile App request with a successful single-use claim on the same registration and socket. A notification alone cannot request pixels. The reply is a single bounded JPEG (up to 1600 pixels on the long side and 512 KiB) or a decline. No file, polling, arbitrary destination, full-device screenshot or screen recording is involved. A sleeping, covered or background dashboard, PIN, settings, sign-in, unsupported page or interrupted connection can prevent a capture.

### Alerts

[Remote controls, notifications and Find my phone](../home-assistant/README.md) use the same registered device. Each has a separate local opt-in. The only incoming path is a confirmed event on the authenticated Home Assistant Mobile App WebSocket for this registration. No notification payload is evaluated as code. No background status tracking, public listener, vendor relay or cloud push token is added.

After the dashboard first loads, the notification sheet can enable ordinary messages. With only HTTP they stay in the foreground until you approve **Local HTTP access** for the selected network. This additional grant lets View use the same registered WebSocket for the features you enable, even without internet. It also covers existing feature choices for that home. HTTP exposes credentials and message contents to interception or alteration. Use [Notifications](../home-assistant/README.md#text-notifications-and-find-my-phone) for background access. Paired homes use HTTPS by default and away from the chosen network.

Home notifications show the title and message as text. Notification actions, custom destinations, images, TTS and most Companion-specific commands are outside this implementation. Android controls lock screen visibility. View uses private notification visibility and does not log message bodies. The persistent connection can use power and data. **Disconnect** on the status notification switches off both alert options. Foreground settings and maintenance permissions are separate.
