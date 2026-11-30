# RecorderApp settings screenshots

Android Build CI, PR APK and Manual APK build call the same emulator job after a successful APK build. The job checks the original artifact against the build job's SHA-256 and installs it unchanged on the Pixel 7 profile of the API 36 Google APIs emulator. The arm64 APK uses the emulator image's ARM compatibility. Installation fails the job if the image cannot run the exact input APK.

The script launches the installed app via Android's launcher intent, skips onboarding, and opens Settings through the recorder menu. It checks the visible app package, expected labels and tab-specific content before capturing. Scrolling gives overlapping phone-sized frames. The emulator uses a fresh, light-mode, English profile and denies IPv4 and IPv6 egress before app installation. No app-side fixture, account, key, recording, transcript, model download, or external service is used.

## Coverage inventory

| Area | Automated capture | Other meaningful states |
| --- | --- | --- |
| Audio | Scroll through language, battery guidance, encoder/quality, stereo, silence handling, call and location settings, device context, and Bluetooth. Open app-language picker and capture call/location permission explanations. | Android battery and runtime-permission prompts and enabled device-context/location variants depend on system state. |
| Files | Scroll through storage, filename format, external-file visibility, artist, export prefix and bulk export. Open the recording prefix, artist and export prefix editors. | Artist clear warning with a non-empty artist and the Android export file picker are outside the initial capture. |
| Transcribe | Scroll through device resources, local captions and speech-model list. Open model-download confirmation and dismiss before downloading. | Large-model warning, download progress, selected/downloaded/invalid model cards and delete confirmation need controlled model fixtures. |
| Cloud | Signed-out Drive account, upload and Wi-Fi options and destination. | Sign-in, consent, expired authorization and signed-in controls require a separate synthetic auth fixture. |
| AI | Scroll through recording defaults, connection, summary, transcription, live cloud, Slack, privacy, advanced settings and usage. Open advanced and usage disclosures. Capture recording-default and Live Cloud consent, key reuse, automatic summary/transcription consent, saved summary test confirmation, and Slack enable consent. | Test dialogs for a saved provider or Slack configuration need synthetic saved connection state. The default Slack switch's consent is conditional on a saved webhook. Configured-account and populated-usage variants need dedicated fixtures. |
| Settings overflow | Overflow menu and About dialog. | External project and author links stay unopened. |

The job treats missing expected UI, a missing APK, an APK hash mismatch, blocked installation and incomplete PNG writes as failures.

## Reviewing a run

The GitHub Actions summary lists the captures, source SHA, APK SHA-256 and emulator details. On an access-restricted repository, the job uploads the HTML gallery, a JSON manifest and the individual PNGs as one downloadable Actions artifact. Extract it and open `index.html` in a browser to review the responsive gallery. The artifact link downloads a ZIP.

RecorderApp is public. Run summaries and screenshots attached to public-repository Actions artifacts cannot be restricted to Richard or repository collaborators by requiring a GitHub login. Public runs therefore generate and validate screenshots on the runner and display only the capture inventory. Private inline review requires a separately authorized access-restricted GitHub destination.
