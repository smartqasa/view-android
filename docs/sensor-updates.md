# Sensor updates in View, View Kiosk and View Managed

Use a registered device with SmartQasa View 0.8.0 in Home Assistant.
In **View settings → Settings → Status and location**, turn on **Share with
this home**. Personal View also has **Phone sensors**, where you can select
individual readings. Optional phone sensors start off.

## Choose when to report

| Sensor update frequency | On battery | Charging | Default on |
| --- | --- | --- | --- |
| Normal | 15 minutes | 15 minutes | View |
| Fast While Charging | 15 minutes | 1 minute | View Kiosk and View Managed |
| Fast Always | 1 minute | 1 minute | No product |

These are targets while connected, following the [Android Companion sensor intervals](https://companion.home-assistant.io/docs/core/sensors/).
Fast Always uses more battery. Battery, charging and screen changes can cause
earlier reports. On phones, selected Wi-Fi, connectivity, power saver and
Bluetooth sensors can also trigger a report. View combines bursts of events.

Choose **Background sensor updates** on the device if you want new readings
with the screen off or while another app is open. This permission starts off.
Status sharing must stay on. You can use this feature without home alerts,
Find my phone or location tracking.

Allow Android notifications to keep a direct connection open for faster
updates and requests. Without a live connection, the app can still use an
Android scheduled job when a network is available. Android may delay checks
beyond 15 minutes, particularly during sleep, power saving or after a reboot.
Reopen View to restore the live connection. **Disconnect** on its notification
turns off background sensor updates.

Use HTTPS or a Home Assistant Link for sensitive phone sensors. A local HTTP
connection needs explicit local approval and a matching home network. Android
may require background location permission to identify trusted Wi-Fi. This
does not require sending coordinates to Home Assistant.

## Use the View integration

Open **Settings → Devices & services → SmartQasa View** and select the device.
After its first report, use the standard entities in automations.

| Entity | Purpose |
| --- | --- |
| Sensor update frequency | Change the same setting shown on the device. |
| Update sensors now | Ask the connected device for a fresh sample. |
| Last sensor update | See when View last sent a sensor sample. |
| Last update trigger | See why it ran, such as a manual request or a charging change. |

The first two controls require a live connection and sharing. HTTP-only
homes also require approval for **Local HTTP access**. While the app
is in the background they also require the local background choice. A remote
request cannot enable sharing, select more sensors or grant Android permissions.
The controls do not queue offline requests.

For example, substitute the entity for your own device.

```yaml
action: select.select_option
target:
  entity_id: select.office_tablet_sensor_update_frequency
data:
  option: Fast While Charging
```

```yaml
action: button.press
target:
  entity_id: button.office_tablet_update_sensors_now
```

## Check freshness

**Last check-in** also includes ordinary device status reports. The dashboard
still sends those about every four minutes to keep device controls available.
**Last sensor update** advances on a new sensor batch. Check **Reported at**
on each reading too. By default Home Assistant can keep the time a value
changed, even if later samples had the same value.

All three apps can report battery level, charging and screen activity in the
background. Personal View can also sample up to 85 of the 145 optional phone
readings, depending on permissions, hardware and connection. Examples include
volume, storage, Wi-Fi and power saver. The other 60 need a foreground session.
They include Health Connect, physical sensor listeners, activity, vehicle data,
public IP, geocoding and usage history. A separate location setting can still
synchronize an address with a location update. The sensor job never requests a
location fix.

A background batch leaves unsampled readings at their previous times. It
cannot authorize maintenance, change screen settings or start the microphone.
Turning off status sharing pauses updates. Home Assistant withdraws the
current readings when View can reach it. Existing history follows the home's
retention policy.
