# Update managed View tablets

View 0.1.0-beta.2 introduces in-place updates for Android 12+ tablets enrolled with View as [Device Owner](provisioning.md) and configured as Kiosk. For an enrolled tablet running beta 1, install the newer signed APK over the existing app once. Leave View installed and keep its data. The QR is for initial enrollment only.

## Prepare one tablet

1. Connect View to Home Assistant and register the tablet with a unique name. Enable **Share device status with this home** to see version and progress sensors.
2. Open **Back → Device settings → View updates**. Use the Kiosk PIN when prompted.
3. Select **Stable** for routine use. **Beta** follows the newest approved build across both channels. It can receive previews. Returning to Stable waits for a newer stable build. The app never downgrades. A channel with no published version shows **No release**.
4. Use **Check for updates** to see the installed build, latest release and status. **Update View** checks again and asks for confirmation before starting a local update.
5. To manage updates from Home Assistant, opt into **Remote updates** on this tablet. This grants anyone with the ability to send the relevant Mobile App commands permission to choose either channel, enable or disable overnight installs and request an immediate update. Limit access to trusted administrators. The regular Remote maintenance switch does not authorize updates. Home Assistant cannot grant itself access.
6. **Automatic updates** is a separate opt-in. View requests installation between 2 and 5 AM in tablet time. The first eligible check that finds no update or verifies a download consumes that night's attempt. Android can defer background jobs. A missed window waits for a later night. A manual request can install at any hour. Turning off Remote updates leaves the overnight setting unchanged. Switching to Phone turns both permissions off.

With either option enabled View checks for new releases periodically while open, typically every six hours. The automatic option also requests a persistent hourly network job from Android. Force-stop, sleep restrictions, power loss or lack of connectivity may delay checks. Use a test tablet on Beta before approving a release for other tablets.

## Use a local dashboard and secure commands

Already registered using an external HTTPS address with a separate approved Home Assistant Link? On your saved home Wi-Fi, open **Back → Connection security → Find this home’s local address** in Kiosk mode. Follow the [local address lookup steps](../README.md#find-a-registered-homes-local-address) to switch without leaving Kiosk mode or repeating registration.

Use a trusted local address during setup. For HTTP, choose **Most secure** after device registration. When Home Assistant offers its Link address, verify it and choose **Use local at home and remote away**. Select the trusted Wi-Fi, Ethernet or VPN network. With Wi-Fi, allow the Android access needed to identify the network. If you prefer **Less secure**, choose **Use Link for alerts and controls** to keep remote commands on HTTPS while the local HTTP address is allowed on any network. If you previously selected local only and the Link address is no longer saved, reconnect through setup to approve it.

On that network the dashboard and Assist keep the local route. An HTTP dashboard leaves local traffic, including login data, exposed to anyone able to monitor or modify that network. The Mobile App command and notification connection uses the approved HTTPS Link address when the dashboard uses HTTP. If the dashboard already uses HTTPS, View uses that secure route. No inbound port or customer router changes are required. Link remote access must be active on that home.

An internet outage can leave a reachable local dashboard working while Link requests and GitHub downloads are unavailable. View retries its secure subscription. Send missed commands again after reconnection. There is no queue that silently installs a missed manual update later. An HTTPS dashboard on the LAN can also receive commands locally.

## Set up the Home Assistant controls

Use **Settings → Automations & scenes → Blueprints → Import blueprint**. No custom integration is needed.

1. Import [View tablet updates](https://github.com/smartqasa/view-android/blob/main/home-assistant/view-updates.yaml). Make one script for each registered View tablet. Name them clearly, such as *Hall View updates* and *Kitchen View updates*.
2. Run a script and pick **Check for updates**, **Update View now**, **Use Stable**, **Use Beta**, **Enable overnight updates** or **Disable overnight updates**. Allow a check to finish after switching channels.
3. For a group, import [Update all tablets](https://github.com/smartqasa/view-android/blob/main/home-assistant/view-fleet.yaml). Select only the View update scripts created in step 1. Running the group calls them three seconds apart and preserves each tablet's selected channel. It continues after a failed dispatch. It does not wait for each installation to complete.
4. Optionally use [dashboard controls](../home-assistant/update-buttons.yaml). Replace example script and sensor IDs with the ones in your home. The installed version sensor reflects the running build. The software version on the original registration can be older.

The tablet needs an active secure Mobile App connection with View in front and no settings dialog open. Requests expire after a minute. A script returning successfully indicates dispatch only. Check **View installed version**, **View update status** and **Last check-in** on each device. A completed replacement reopens the saved Kiosk dashboard. Fast downloads may finish between sensor reports. Recheck an offline tablet individually.

Example action for one script

```yaml
action: script.view_hall_updates
data:
  command: update_view
```

## Verification and recovery

The [release index](../updates/channels.json) contains version, increasing Android version code, byte size and SHA-256 for each channel. View constructs a tagged GitHub URL for this repository. It accepts a single HTTPS redirect to this repository's release assets, checks length and checksum, and compares the APK package name, version and signing certificate with the release record and installed app. A Home Assistant command cannot supply a URL, APK or hash.

Android's [PackageInstaller](https://developer.android.com/work/dpc/dedicated-devices/cookbook) performs the replacement. If Android requests interaction, View stops and records an error. The status changes to installed only after the running package matches the expected build. A failure leaves the previous installation available. Check the network, available storage, owner status and channel before retrying. If recovery is necessary, use a newer signed build from the same signing key. Preserve tablet data and follow the [offline recovery guide](tablets.md).

For maintainers, publish a signed tagged APK and checksum first. Verify both anonymously. Only then advance the corresponding channel in a separate reviewed commit. Keep the other channel untouched. Use a strictly increasing version code across both channels and a new tag for each APK. Never replace the bytes behind a published QR. The initial Stable entry remains empty until the first approved stable release.
