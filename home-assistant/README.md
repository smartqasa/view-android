# Remote maintenance for one View device

View registers with Home Assistant’s built-in [Mobile App integration](https://www.home-assistant.io/integrations/mobile_app/). The registration and [status entities](../docs/mobile-app.md) do not require these examples. The optional script and dashboard cards provide three convenient controls. They do not install an integration or create native button entities.

## Enable on the device

1. Give the device a distinctive name when connecting View. Use a trusted **HTTPS** connection, including a Home Assistant Link address. Local HTTP can be used for the dashboard but cannot receive maintenance commands.
2. Open **View settings → Remote maintenance** in Phone, or **Back → Remote maintenance** in Kiosk. Review who can send notifications to the device. Confirm **Allow maintenance** only for a trusted installation.
3. Return to the dashboard. View subscribes to the registered device’s [authenticated Mobile App channel](https://contributors.home-assistant.io/companion/mobile-app-api/notifications/) while the dashboard is open. No port on the phone accepts incoming commands. There is no background push service or offline queue. A network change, app switch, sleep, settings screen or lost session can interrupt delivery. Reconnecting while visible retries the channel.

To opt out, choose **Turn off maintenance**. Changing the Android Home app is unrelated. This is a user-exitable preview, so anyone with physical access to its controls can reach this setting.

## Add the three controls

1. In Home Assistant, open **Settings → Automations & scenes → Blueprints → Import blueprint**. Use [the View script blueprint](https://github.com/smartqasa/view-android/blob/main/home-assistant/view-maintenance.yaml). Alternatively, save that YAML in your Home Assistant `blueprints/script/smartqasa/` directory.
2. Create a script from the blueprint and select the **View** device by name. The selector also lists other Mobile App devices. Verify the app and device identity. Make one script for each View device.
3. Add a manual dashboard card with [dashboard-buttons.yaml](dashboard-buttons.yaml). Replace all three instances of `script.view_hall` with that script’s entity ID. Each button asks for confirmation.

| Command | Effect |
| --- | --- |
| `restart` | Relaunches View’s Android task and opens its saved home with settings and session intact. |
| `clear_cache` | Clears WebView’s memory and disk resource cache and reloads. Leaves cookies, site storage, login and settings intact. Android shares this cache across WebViews in this app. |
| `reboot` | Requests an Android device reboot. It does not restart Home Assistant. View must already be an active, authorized Android device owner. Ordinary devices report unsupported. |

View declares a permission-protected device admin receiver. It never enrolls itself, elevates privileges or tries another reboot mechanism. Android can refuse the [official reboot request](https://developer.android.com/reference/android/app/admin/DevicePolicyManager#reboot(android.content.ComponentName)), including during a call. Only an administrator working with a managed test device should evaluate this feature.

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

View allows only the three exact commands with message `view_maintenance`, a distinct 8–80 character request ID and a UTC epoch timestamp in seconds. Keep clocks synchronized. Requests more than 60 seconds old, more than 10 seconds ahead, recently seen or within the 10-second cooldown are ignored. Reboot attempts have an additional five-minute cooldown. View records accepted IDs before dispatch to survive a restart.

The WebSocket receipt means delivery. It does not verify execution. Rejected payloads do nothing. An offline action can fail in Home Assistant. View’s local **Remote maintenance** screen displays the last accepted request and outcome. **Requested** means the platform accepted the request. **Cleared** means the cache clear and reload were invoked. Neither confirms a successful reload or a completed reboot. **Busy**, **unsupported**, **denied** and **failed** indicate the request did not proceed normally. Check the dashboard and a fresh check-in before assuming the device is back.

## Offline verification

Run `python3 home-assistant/check_examples.py` with PyYAML. The test checks the device binding, command payloads, button confirmations and script references. Android tests simulate the subscription, device-specific confirmation, malformed and repeated deliveries, cooldowns and unavailable administrator status. These checks do not import YAML into a live home or perform a reboot.
