# Tablet setup and recovery

## Before mounting

Keep the existing launcher installed. Test with a non-admin Home Assistant account, a known device unlock method and access to the tablet’s physical controls. Check that a device owner can recover the tablet if the network is down. Keep-awake and brightness affect View’s window only. The lowest slider position returns brightness to Android.

## Three independent choices

Confirm **Use Kiosk** to enter this mode. Declining or dismissing the prompt leaves the previous choice unchanged. Display mode changes do not change the Android Home app.

1. **Kiosk** hides the toolbar and system bars. Android can reveal them again. Back opens kiosk controls, including an explicit exit. Help and error pages cannot open external recovery links.
2. **Use View as Home app** enables a normally disabled Android Home entry and opens the system role request or launcher settings. Only Android can grant the role. A canceled request withdraws the entry when View is not Home. The ordinary app icon remains available. Repeated Home intents use the existing activity and reopen the saved address. No boot receiver, unlock automation or background launch service is installed.
3. **Managed lock task** requires a managed device and a device policy controller or enterprise management system. The administrator must allowlist the package and start a managed lock task under the appropriate policy. View does not provision a device owner or enter lock task. Neither default Home, immersive display nor user-exitable screen pinning enforces this policy. See [Android’s lock task documentation](https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode).

## Offline recovery

- Reveal system navigation, use **Back** and choose **Change Home app**. Pick the original launcher. Alternatively, use **Exit to phone mode**, select another Home app when prompted and return to View. Canceling while View remains Home keeps the kiosk active.
- If the role dialog is unavailable, View tries the system Home or default-app settings. When neither can open, a device already using View as Home offers an explicit removal action. Verify another launcher is installed before using it. On managed hardware, contact the administrator if policies prevent changes.
- From Android Settings, open **Apps → Default apps → Home app** to choose another launcher independently. Restore a working launcher before resetting or removing View.
- For a managed pilot, arrange authenticated administrator access outside the WebView, an offline recovery procedure, a tested controller policy rollback and an alternate launcher before locking down a device. Test power loss, network loss, expired login, certificate failure and a broken app update. Review system settings access and the unauthenticated Back menu before any deployment.

Home behavior after a restart, unlock or vendor power-management event depends on the tablet. A dashboard may need time to reconnect while networking starts. Use **Try again** without clearing data.
