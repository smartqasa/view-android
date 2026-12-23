# Internal releases for View and View Kiosk

Open [View Play internal testing](https://github.com/smartqasa/view-android/actions/workflows/play-internal.yml)
on main. Only the repository owner can run it. The default **verify** operation
opens and discards an edit for each app to read the current internal versions.
It does not upload a bundle or commit any changes. Avoid concurrent Play edits
with this service account.

## Publish a signed bundle

1. Wait for the selected revision's Android checks. Build and sign the correct
   Play bundle locally. Keep the signing keystore and passwords off GitHub.
2. Prepare an **unpublished** GitHub release draft with the selected app's signed
   file. Use `com.smartqasa.view.aab` for View or `com.smartqasa.view.kiosk.aab`
   for Kiosk. Never publish the draft. Keep Managed APKs on the separate
   [Managed update channel](updates.md).
3. Provide the numeric draft release ID and the SHA-256 of the local file.
   Optional **verify** with both values checks the transfer before reading Play.
   Use one bundle per draft for this check.
4. Select **publish-view** or **publish-kiosk** and optionally provide English
   release notes. The workflow checks the file digest again, compares the upload
   and version with Play, validates the internal track edit, commits it and
   reads the track back. Check Play Console before retrying an uncertain commit.
   Confirm availability to testers separately. Remove the temporary draft.

## Access

Set the repository Actions variables `VIEW_PLAY_PROVIDER` and `VIEW_PLAY_ACCOUNT`
to the Workload Identity Federation provider resource and service account email.
Google must restrict the provider to the owner and repository IDs, the main ref,
the manual dispatch event and this exact workflow on main. The job requests a
ten-minute Play token. Store no Google private key in this repository.

Verification without a draft has read-only repository access. GitHub requires
push access to read unpublished releases. Only the job with both draft inputs
gets `contents: write`. It uses GET requests to fetch the draft and file and
does not save Git credentials in the checkout.

The Play account needs testing release and required read permissions for the two
apps only. The workflow only writes to the internal track and has no production
operation. Run the offline contract tests with
`python3 -m unittest discover -s publishing`.
