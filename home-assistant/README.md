# Control View devices from Home Assistant

View registers with Home Assistant’s built-in [Mobile App integration](https://www.home-assistant.io/integrations/mobile_app/). Registration and [status entities](../docs/mobile-app.md) work independently of these examples. The optional scripts use Mobile App device actions. The dashboard examples create cards. They do not install another integration or create native button entities.

## Enable on the device

1. Give View a distinctive device name. HTTPS works directly. For local HTTP, open **Notifications → Local HTTP access** or, in Kiosk, **Remote administration → Local HTTP access**. If asked, choose **Connection security → Most secure**, confirm the home network and tap **Next**. Check the address and network before approving. This is one permission for unencrypted transport of the features you enable on this home. Other people on that network could read credentials or change commands. Link and internet are optional for local delivery.
2. Open **View settings → Remote administration** for device controls or **Notifications** for messages. Enable only the features needed. Anyone who can notify this device from the home may be able to use them. Review Home Assistant accounts, scripts and automations first. On shared tablets, [protect local controls](../docs/tablets.md).
3. Return to the dashboard. View uses the registered device’s [authenticated Mobile App channel](https://contributors.home-assistant.io/companion/mobile-app-api/notifications/). Settings and maintenance commands require the connected dashboard in the foreground with no dialog open. A network change, app switch, sleep, settings screen or lost session can interrupt delivery. No port on the phone accepts incoming commands.

Remote administration is Kiosk-only. Leaving Kiosk turns off remote volume (including general Companion volume commands), display, maintenance, managed updates and [dashboard capture](../docs/mobile-app.md#optional-kiosk-dashboard-capture). Enable them individually if you return. Phone keeps local volume, notifications, Find my phone and optional status and location sharing. The finder permission only allows its specific alarm behavior.

**Remote volume**, **Remote display**, **Remote maintenance**, **Home notifications** and **Find my phone** start off. Each has its own permission. Home Assistant cannot grant itself access, change the PIN, request permissions, enable the camera, replace wallpaper or change the mode, launcher, managed policy or server.

## Update View

Enable **View updates → Remote updates** separately on each managed Kiosk. Import the [tablet update blueprint](view-updates.yaml) to check for updates, change channels, schedule automatic updates or install a new version. For one action across a group, import [Update all tablets](view-fleet.yaml) and select only the update scripts. See the [rollout guide](../docs/updates.md) and [dashboard example](update-buttons.yaml).

## Change device settings

In **Settings → Automations & scenes → Blueprints → Import blueprint**, paste the URL of [View device controls](https://github.com/smartqasa/view-android/blob/main/home-assistant/view-settings.yaml). Create one script per View device. Select its registered name, checking that this is View if the same phone also runs Companion. Choose the script's **Control** and optionally **Level or minutes** fields. For dashboard buttons, use [device-controls.yaml](device-controls.yaml) and replace `script.view_tablet` with your script ID.

| Setting | Required option | Level and behavior |
| --- | --- | --- |
| `media`, `alarm` | Remote volume | Whole percentages from 0 to 100. Affect Android apps on the current audio output. |
| `notification`, `ring`, `system`, `call`, `dtmf`, `accessibility`, `assistant` | Remote volume | Same range. Some channels are unavailable, linked or restricted. Accessibility speech requires local service approval. |
| `brightness` | Remote display in Kiosk | 1–100 percent, or 0 to follow Android. Persists in View only. |
| `screen_on`, `screen_off`, `screensaver` | Remote display in Kiosk | Show the dashboard, cover it with a dim black screen or show the clock. Tap to return. Android stays awake while covered. This cannot unlock or power-cycle a screen. |
| `saver_minutes` | Remote display in Kiosk | 0 disables the timer. Other valid delays are 1, 2, 5, 10, 15, 30 and 60 minutes. |
| `awake_on`, `awake_off` | Remote display in Kiosk | Keep the dashboard awake or follow Android sleep settings. |
| `recovery_on`, `recovery_off` | Remote display in Kiosk | Enable or disable browser retries and stall detection. Managed restart recovery remains local. |
| `find_phone`, `stop_ring` | Find my phone | Start or stop the alarm described below. |

Example automation actions for one kiosk

```yaml
actions:
  - action: script.view_tablet
    data: {setting: media, level: 40}
  - action: script.view_tablet
    data: {setting: alarm, level: 80}
  - action: script.view_tablet
    data: {setting: brightness, level: 60}
```

If **Share device status with this home** is enabled, check the device's [matching sensors](../docs/mobile-app.md#diagnostic-entities) and last check-in. Android rounds levels to supported hardware steps and can deny changes. For compatible [Companion volume commands](https://companion.home-assistant.io/docs/notifications/notification-commands/), `command_volume_level` accepts an integer step with `media_stream: music_stream` or `alarm_stream`. This uses Android steps, while the settings script uses percentages.

## Text notifications and Find my phone

Allow Android notifications when View asks. Either feature can use a visible connection service over HTTPS or approved local HTTP. Under **Notifications**, use the background Wi-Fi option to open **Permissions → Location**, enable precise location and select **Allow all the time** if you want background delivery over home Wi-Fi. Keep Android location services on. This lets View compare the Wi-Fi name locally. Sharing coordinates with Home Assistant is a separate choice. If the name is hidden or different the local connection pauses. Without local approval, an HTTP-only home can send ordinary text while the dashboard is open.

Use **Disconnect** on the service notification to turn both features off. Reopen View after Android stops the process. Battery restrictions, loss of connectivity, force-stop or an expired login can interrupt delivery. There is no external push relay or offline queue.

Send a plain title and message through the Mobile App notification action for the selected View device. Replace the example action with the notify action listed for your device.

```yaml
actions:
  - action: notify.mobile_app_your_view
    data:
      title: Front door
      message: The door has been open for five minutes.
```

**Find my phone requests maximum alarm volume and leaves it there.** Keep the device away from your ears. Send the message `view_find_phone` or use the finder button. View requests a repeating Android alarm notification for up to 30 seconds. Use **Stop ringing** in Android or send `view_stop_ring`. Ring requests have a 35-second cooldown. The alarm tone, Android channel settings, Do Not Disturb and hardware limits determine what is audible. There is no spoken message or location tracking.

With finder enabled, View recognizes a [Companion alarm notification](https://companion.home-assistant.io/docs/notifications/critical-notifications/) with `data.channel: alarm_stream` as a finder request. The preceding high-priority, zero-TTL `command_volume_level` request for `alarm_stream` at 100 is supported for existing two-step locator automations. Other rich notification actions and general Companion commands are unsupported.

## Add the three maintenance controls

1. In Home Assistant, open **Settings → Automations & scenes → Blueprints → Import blueprint**. Use [the View script blueprint](https://github.com/smartqasa/view-android/blob/main/home-assistant/view-maintenance.yaml). Alternatively, save that YAML in your Home Assistant `blueprints/script/smartqasa/` directory.
2. Create a script from the blueprint and select the **View** device by name. The selector also lists other Mobile App devices. Verify the app and device identity. Make one script for each View device.
3. Add a manual dashboard card with [dashboard-buttons.yaml](dashboard-buttons.yaml). Replace all three instances of `script.view_hall` with that script’s entity ID. Each button asks for confirmation.

| Command | Effect |
| --- | --- |
| `restart` | Relaunches View’s Android task and opens its saved home with settings and session intact. Unavailable during managed lockdown. |
| `clear_cache` | Clears WebView’s memory and disk resource cache and reloads. Leaves cookies, site storage, login and settings intact. Android shares this cache across WebViews in this app. |
| `reboot` | Requests an Android device reboot. It does not restart Home Assistant. View must already be an active, authorized Android device owner. Ordinary devices report unsupported. |

Android can refuse the [official reboot request](https://developer.android.com/reference/android/app/admin/DevicePolicyManager#reboot(android.content.ComponentName)), including during a call. [Device Owner enrollment](../docs/provisioning.md) is a separate local installer operation. Home Assistant cannot grant ownership. A new check-in alone cannot prove a reboot occurred.

## Call directly

After creating the script, call it from an automation with a supported command.

```yaml
actions:
  - action: script.view_hall
    data:
      command: clear_cache
```

For a direct Mobile App device action without the script, use [automation.yaml](automation.yaml). Replace its placeholder with the selected View device’s Home Assistant registry ID. The action takes a new request ID and timestamp for every run. Never include an access token or webhook credential in dashboard YAML.

## Delivery and failure

The scripts send `view_maintenance` with an allowlisted command, a distinct 8–80 character request ID and a UTC epoch timestamp. Keep clocks synchronized. View rejects extra fields, repeated IDs and requests more than 60 seconds old or over 10 seconds ahead. Cooldowns are two seconds per setting or channel, ten seconds between maintenance requests and five minutes between reboot requests. View records accepted IDs before dispatch to survive a restart.

The WebSocket receipt means delivery. It does not verify execution. Rejected payloads do nothing. An offline action can fail in Home Assistant. View’s local **Remote maintenance** screen displays the last accepted request and outcome. **Requested** means the platform accepted the request. **Cleared** means the cache clear and reload were invoked. Neither confirms a successful reload or a completed reboot. **Busy**, **unsupported**, **denied** and **failed** indicate the request did not proceed normally. Check the dashboard and a fresh check-in before assuming the device is back.

## Offline verification

Run `python3 home-assistant/check_examples.py` with PyYAML and Jinja2. It renders all settings, checks invalid inputs, device targets and dashboard examples. Android tests simulate the subscription, device-specific confirmation, malformed and repeated deliveries, notifications, cooldowns and unavailable administrator status. These checks do not import YAML into a live home or perform a reboot.
