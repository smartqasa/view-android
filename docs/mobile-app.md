# View and Home Assistant Mobile App

View uses the [built-in Mobile App API](https://contributors.home-assistant.io/companion/mobile-app-api/setup/). No custom integration, extra account or push server is required.

## Registration

After Home Assistant verifies the login, choose a recognizable device name and tap **Next**. View calls the registration endpoint automatically using app ID `com.smartqasa.view`, an installation-specific random ID for the server origin, and the name, platform, app version, manufacturer and model. Android version and View version appear together in the software metadata. Home Assistant may create a device tracker as part of registration. View does not send location updates.

The same installation and origin reuse the ID when registration is retried. Returning to the dashboard, changing display mode, updating the APK in place or switching between addresses during automatic routing does not repeat registration. A fresh install, clearing data or separately setting up a different origin can create another device. Use the saved automatic route when possible. Remove obsolete entries through Home Assistant.

If Mobile App is unavailable or registration fails, retry or continue without registration. Dashboard access and Assist still use the verified session. Device reporting, Link discovery from the registration response and maintenance require registration. Reconnect through settings once Mobile App is available.

## Diagnostic entities

**Share device status with this home** is selected by default during naming. Uncheck it there or turn it off and save in View settings. Existing entities keep their last value when updates stop.

| Entity | Type | Value |
| --- | --- | --- |
| Battery level | Sensor | Charge percentage when available |
| Charging | Binary sensor | Android charging state when available |
| Screen interactive | Binary sensor | Android’s interactive state |
| Display mode | Sensor | Phone or Kiosk |
| Last check-in | Sensor | Time of the report in UTC |

View checks the [enabled states](https://contributors.home-assistant.io/companion/mobile-app-api/sensors/) before a report. It registers missing entities with stable IDs and sends one batch for enabled sensors. It samples while the dashboard is active, about every 15 seconds, reports changes and sends a check-in after about five minutes without changes. Connection failures retry while in the foreground. Backgrounding or screen lock can stop reporting before an off transition is observed. Last check-in helps identify stale readings.

Only these diagnostic values go in sensor updates. Wi-Fi names, URLs, conversation text, audio and coordinates are excluded. Android permissions for microphone, location and contacts are unnecessary for reporting.

## Assist

Compatible Dash versions place the microphone in the bottom dock. A `smartqasa-assist-dock` window event with a Boolean detail tells View when that control is present. View hides its floating shortcut while the dock provides one and restores it on departure. Older dashboards retain the floating shortcut.

The [Home Assistant Assist action](https://www.home-assistant.io/dashboards/actions/) opens View’s native dialog through `assist/show` while View is in the foreground. Opening the dialog cannot send a prompt, grant permission or start recording, even if the action asks to listen immediately. In a browser, Home Assistant supplies its own dialog.

View sends typed questions over the authenticated [Assist WebSocket pipeline](https://contributors.home-assistant.io/core/internals/assist-pipelines/). It continues the conversation until the panel closes. A specific pipeline ID applies to that dialog. Dash uses the preferred pipeline. View also uses the server preference for `last_used` since it does not store pipeline history. Home Assistant enforces the signed-in user’s permissions.

**Tap to talk** requests microphone access in context. After the server indicates readiness, View sends 16 kHz mono PCM to that same server. Press **Stop listening** to end the input, or **Cancel** to stop the request. Recording stops on a speech endpoint, cancellation, closing, backgrounding or the 30-second recording limit. Cancelling cannot undo an action already taken by Home Assistant. Spoken requests display the transcription and reply. Configured speech output plays from the same home’s TTS proxy. No wake word, background recorder, external transcription service or Android assistant role is added.

For [maintenance controls](../home-assistant/README.md), use the same registered device. They are independent of diagnostic consent and are off by default.
