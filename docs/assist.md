# Assist in View, View Kiosk and View Managed

Open **View settings → Settings → Assist** while signed in. Unlock the settings drawer with the kiosk PIN on a shared display. These choices apply to the current home on this device.

| Setting | What it does | Default |
| --- | --- | --- |
| Preferred assistant | Choose one of the voice assistants from this Home Assistant server. A dashboard action naming a specific assistant overrides the choice for that conversation. | Home Assistant default |
| Open Assist with | Choose **Tap to talk** or **Keyboard**. You can switch while talking to Assist. | Tap to talk |
| Spoken replies | Play speech for voice questions when the selected assistant supports it. Typed requests stay silent. | On |
| Use this device’s area | Give Assist the registered device’s Home Assistant area as context. | On in View Kiosk and View Managed, off in personal View |

The assistant list is loaded when you open **Preferred assistant**. If the server is unavailable, you can still return to **Home Assistant default**. If you delete or rename the selected assistant in Home Assistant, reopen the list and update the selection. View never changes the server’s default assistant.

## Start a conversation

In a compatible SmartQasa Portal, tap the dock microphone once and speak when you see **Listening**. Android asks for microphone access the first time. Tap to stop or let speech detection finish. The selected Home Assistant pipeline transcribes your words. Portal handles the request and can ask View to speak the answer when **Spoken replies** is on.

When Portal supports follow-ups, wait for **Listening** to return after the answer. View waits for playback to finish and for Android to confirm that the microphone is recording before showing the cue. You have eight seconds to begin speaking. Silence ends the conversation quietly. If Home Assistant detects speech within the window, you have up to 15 seconds total for that follow-up. One tap allows up to five follow-ups within three minutes. Close the voice window, leave Portal or lock the screen to end the conversation at any time.

In View Kiosk and View Managed, open the speaker in the Portal voice window to adjust **Media volume**. The slider follows the tablet’s volume buttons and controls other media on the same output, including a speaker dock. Opening it leaves the volume unchanged. Personal View keeps a separate **Voice volume** for Portal answers. In both cases, muting leaves the written reply visible.

While Portal is waiting for a follow-up, holding the volume slider pauses the microphone and countdown. Release the slider and wait for **Listening for more** to return. You have a fresh eight seconds to speak. Adjusting the volume leaves spoken replies and questions already in progress alone. The three-minute conversation limit still applies.

View uses the same Home Assistant connection for transcription and speech synthesis within each Portal request. It can begin playing a reply while the audio is arriving. In a compatible Portal, the written answer appears when playback starts or after 600 milliseconds, whichever comes first. A failure to play speech leaves the written result available.

View sends audio directly to the configured Home Assistant server. Portal receives the transcript, assistant ID, spoken reply preference and, when **Use this device’s area** is enabled and available, the Home Assistant device ID.

An **Assist** action on an ordinary Home Assistant dashboard opens the View Assist dialog. In personal View you can also press and hold the View icon on a supported Android launcher and choose **Assist**. This shortcut requires an unlocked, signed-in device. It opens the dialog without sending a question or turning on the microphone. **Open Assist with** controls the initial input in this dialog.

- Choose **Tap to talk** to start recording. Android asks for microphone access the first time. Use **Stop listening** when you finish, or let speech detection end the recording. View stops after 30 seconds at most.
- Choose **Use keyboard** to type a request and press **Send**. Typing works with microphone permission denied.
- Answer a follow-up in the same dialog to keep the conversation context. Tap again to speak. Assist never starts the microphone for a follow-up on its own.
- Choose **New conversation** to clear the dialog and begin again. **Cancel** stops the current request or playback. **Close** ends the conversation on this device.

View sends requests to the signed-in home. Your chosen Home Assistant pipeline may use cloud services. View keeps the conversation in memory while the dialog is open. Closing the dialog does not delete any server-side history.

## Let a wall tablet know its room

Assign the tablet to its room under **Settings → Devices & services → SmartQasa View** in Home Assistant. Enable **Use this device’s area** in View. Try asking “Turn on the lights here” with a Home Assistant assistant that supports area-based commands.

This feature uses the device ID supplied by an active connection to the updated SmartQasa View integration. A local HTTP connection also requires approval for **Local HTTP access**. Area context requires no GPS. A signed-in dashboard can still use Assist without registration or when device context is unavailable. Include the room in your question in that case.

[Home Assistant Assist pipelines](https://contributors.home-assistant.io/core/internals/assist-pipelines/) describe how Home Assistant handles voice and text requests.
