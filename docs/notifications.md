# Notifications in View, View Kiosk and View Managed

Use SmartQasa View 0.9.0 in Home Assistant and a View app with advanced notification
support. Register the device with SmartQasa View and enable **View settings →
Notifications → Home notifications**. Allow Android notifications. For local HTTP,
also approve access on your trusted network. Foreground-only local HTTP registration
supports ordinary text only.

In Home Assistant, open **Developer tools → Actions**. For a simple message, pick
**Notifications → Send message** and choose the device’s notify entity. For rich
alerts, search for the device name and pick **Send a notification to … via View**.
The action starts with `notify.view_`. Each action targets exactly one registered
device. Check its name again after renaming a device. Disabling the underlying
notify entity removes the action.

A direct connection to Home Assistant is required. If the app is offline, the action
fails and no alert is queued. If the advanced action says to update and reconnect,
the connected app has not advertised support. Existing text automations continue
working. View does not require a second Mobile App registration or a cloud push relay.

## Send a simple message

Select your own entity in place of `notify.office_tablet`. The message is always
literal text. Words such as `TTS` and `clear_notification` have no special meaning here.

```yaml
action: notify.send_message
target:
  entity_id: notify.office_tablet
data:
  title: Garage
  message: The garage door is open.
```

## Send an alert with a camera and buttons

Use your own View action, dashboard path and camera. In the visual editor, put the
inner options in the **Data** field. Sending the same tag to the same device replaces
the previous alert and invalidates its buttons.

```yaml
action: notify.view_office_tablet
data:
  title: Garage
  message: The garage door has been open for ten minutes.
  data:
    tag: garage_door
    group: doors
    channel: Security
    importance: high
    timeout: 900
    image: /api/camera_proxy/camera.garage
    clickAction: /lovelace/garage
    confirmation: true
    actions:
      - action: GARAGE_REMIND_LATER
        title: Remind me later
        authenticationRequired: true
      - action: URI
        title: View camera
        uri: /lovelace/garage
      - action: REPLY
        title: Reply
        textInputPlaceholder: Enter a message
```

A `URI` button opens a dashboard locally. Other buttons send a
`mobile_app_notification_action` event with the actual HA device ID, action,
optional tag and channel, and `reply_text` for a reply. Use `behavior: textInput`
on a named action if you need distinct reply IDs. For example, a Home Assistant
automation can start with the following trigger.

```yaml
triggers:
  - trigger: event
    event_type: mobile_app_notification_action
    event_data:
      device_id: replace_with_the_home_assistant_device_id
      action: GARAGE_REMIND_LATER
      tag: garage_door
```

Filter by device and action and check the current condition in the automation.
Use unique action IDs for concurrent requests. The app sends no executable
service calls. Only the first accepted reply or named button counts. A new alert
with the same tag, clearing, registration removal, integration restart, timeout
or 24 hours invalidates an outstanding response. Both the app and integration
limit stored receipts to 128 per device. Android 12 and newer support an unlock
prompt for protected buttons. On older versions, unlock before pressing a protected
button. Protected URI buttons are omitted on those versions.

## Clear an alert

```yaml
action: notify.view_office_tablet
data:
  message: clear_notification
  data:
    tag: garage_door
```

## Speak an announcement

Enable **Spoken announcements** on the device first. Anyone nearby can hear it
even with the screen locked. Speech uses Android’s selected engine and current
volume. The availability of offline speech depends on the installed voice.

```yaml
action: notify.view_office_tablet
data:
  message: TTS
  data:
    tts_text: The garage door is still open.
    media_stream: music_stream
```

To stop the current notification announcement and discard queued announcements
for this registration, send the following through the same device action.
It leaves Assist, music and other audio alone. Spoken announcements must be enabled.

```yaml
action: notify.view_office_tablet
data:
  message: command_stop_tts
```

## Timers, progress and icons

Use the same per-device action for the following options. Update both View
and its Home Assistant integration and reconnect the device first. Existing
basic notifications remain available while devices are being updated.

```yaml
action: notify.view_office_tablet
data:
  message: "<b>Garage</b><br>Closing soon"
  data:
    tag: garage_countdown
    chronometer: true
    when_relative: true
    when: 60
    timeout: 60
    notification_icon: mdi:garage-open
```

A positive relative time counts down. A negative value shows elapsed time.
Omit `when_relative` for a Unix timestamp in seconds. A timer alone does not
clear the alert or operate the door. Set a timeout or clear it by tag.

```yaml
action: notify.view_office_tablet
data:
  message: Washing
  data:
    tag: laundry
    progress: 35
    progress_max: 100
    alert_once: true
    notification_icon: mdi:washing-machine
```

Send the same tag with the latest reading. Use `progress_indeterminate: true`
when the duration is unknown. Send `progress: -1` to remove the bar.

The message supports bold, italics, underline, strike, paragraphs, line breaks
and simple color spans. Android controls the final appearance. Unsupported
markup stays literal. No links or images run from markup. Use a dashboard
action or an attachment for those.

## Supported options

| Field | Behavior |
| --- | --- |
| `tag`, `group` | A tag replaces a single alert. A group nests related alerts on Android. |
| `channel`, `importance` | Create a named channel with `min`, `low`, `default`, `high` or `max`. Android treats max as high. |
| `vibrationPattern`, `ledColor` | Set channel defaults on first use, subject to hardware support. Use comma-separated durations in milliseconds or a list of up to 16 numbers. |
| `sticky`, `persistent`, `alert_once` | Keep on tap, request an ongoing alert with a tag, or alert only on first posting. Android may still allow dismissal. |
| `ttl`, `timeout`, `priority` | Positive TTL limits age before posting. Timeout controls display duration in seconds. The direct socket delivers immediately for either `normal` or `high` priority. |
| `subject`, `color`, `visibility` | Short text, accent color and lock screen visibility. Defaults to `private`. Other choices are `secret` and `public`. |
| `clickAction`, `url`, `uri` | Relative Home Assistant dashboard paths on the approved home. No external URLs, app launches or arbitrary Android intents. |
| `image` | Home Assistant camera or image proxy, `/media/` or `/local/` on the active home. JPEG, PNG, WebP or first GIF frame, up to 10 MiB. The text remains if an image fails. |
| `notification_icon` | Status bar icon from the bundled Material Design Icons set. An unknown name uses the View icon. |
| `icon_url` | Large notification icon from a relative path on this home, subject to notification image permissions. Use the same locations as `image` and omit access tokens. An `image` takes precedence. |
| `actions` | Up to three buttons. Use `authenticationRequired: true` for sensitive actions. |
| `media_stream` | For TTS use `music_stream` (default) or `alarm_stream`. View never forces the volume for speech. |

Use **Notification channels and sounds** to review Android’s channel settings
when the tablet is unlocked. Android remembers the user’s choices. To remove a
custom channel send `message: remove_channel` with its `data.channel`. View keeps
the default, connection, tracking and Find my phone channels separate. Up to 48
custom channels can be active. Avoid generating a different channel per alert.

**Notification actions** and **Notification images** start enabled with home
notifications. Both can be disabled independently. Turning either off clears
outstanding rich alerts. Speech starts off and requires separate permission.

### Delivery feedback

Listen for `mobile_app_notification_received` when `confirmation: true` is set.
This confirms receipt by the app. The separate `smartqasa_view_notification_status`
event reports `posted`, `blocked`, `failed`, `cleared`, `channel_removed`,
`speech_requested` or `speech_stopped`. These events contain a device ID and optional tag and channel.
They do not prove a person saw the message or heard the announcement. Keep private
details out of tags, action IDs and channel names. HA may store reply text and
automation traces.

Use `mobile_app_notification_cleared` for Android dismissals such as swiping an
alert away or selecting Clear All. Filter by `device_id` and optionally `tag`
and `channel`. View sends those identifiers without the original message,
image or reply. Dismissal does not prove anyone read the alert. Opening,
remote clearing, replacing and timing out an alert do not send this event.
Only current rich alerts can report it, while connected and within the receipt
limits above. A dismissal consumes any outstanding buttons for that alert.

The per-device action uses a subset of the [Companion notification format](https://companion.home-assistant.io/docs/notifications/notifications-basic/).
Unsupported options are rejected. Keep device administration, alarm ringing and
location controls on their dedicated View entities.
