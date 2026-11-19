# CallPulse

CallPulse is a lightweight Android call statistics app for daily, weekly, and monthly call tracking.

CallPulse 是一款轻量的 Android 通话统计应用，支持日、周、月汇总以及周/月按天明细。

## Features

- Daily, weekly, and monthly call summaries
- Daily breakdown for the current week and month
- Incoming and outgoing call counts
- Configurable duplicate suppression window
- Optional short-number filtering
- Daily call target with notification reminder
- Light and dark theme support
- English and Chinese UI with automatic system-language selection
- First-launch onboarding guide, available again from the toolbar menu
- Optional daily 18:30 Feishu upload of the outgoing call count
- No background service unless the optional upload is enabled; no data upload by default

## Compatibility

- Android 8.0 (API 26) and above
- Target SDK 34
- Uses the standard Android Call Log provider
- Build-verified and checked on Xiaomi dark mode; other vendor devices use standard Android APIs but require device-specific validation

The app requires `READ_CALL_LOG` to read call history. Android 13 and above may also require `POST_NOTIFICATIONS` for target reminders. Vendor permission managers may require these permissions to be enabled manually.

The default UI is Chinese. When the device's preferred language is English, Android automatically loads the English resources. Other languages fall back to Chinese until a dedicated translation is added.

## Build

Requirements:

- JDK 17+
- Android SDK API 34
- Gradle 8.4 or Android Studio Hedgehog+

Build a debug APK:

```bash
./tools/gradle-8.4/bin/gradle :app:assembleDebug
```

On Windows:

```powershell
.\tools\gradle-8.4\bin\gradle.bat :app:assembleDebug
```

The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

The local `tools/` directory is optional and is intentionally excluded from version control. Use a locally installed JDK, Android SDK, and Gradle when those tools are not present.

## Version Management

Application versions are managed in the root `gradle.properties` file:

```properties
app.versionCode=4
app.versionName=1.3.0
```

Increment `app.versionCode` for every release and update `app.versionName` at the same time.

## Release Signing

Signing credentials are never stored in the repository. Provide these environment variables when building a release:

```text
RELEASE_STORE_PASSWORD
RELEASE_KEY_ALIAS
RELEASE_KEY_PASSWORD
```

The local keystore is ignored by Git and must be backed up securely outside the repository.

## Publishing an APK

Every release should publish a signed APK as a Gitee Release asset. Do not commit APK files to the source repository.

1. Update `app.versionCode` and `app.versionName` in the root `gradle.properties`.
2. Build the signed release APK:

```powershell
$env:RELEASE_STORE_PASSWORD = "your-keystore-password"
$env:RELEASE_KEY_ALIAS = "your-key-alias"
$env:RELEASE_KEY_PASSWORD = "your-key-password"
.\tools\gradle-8.4\bin\gradle.bat :app:assembleRelease
```

3. Verify the APK at `app/build/outputs/apk/release/app-release.apk` and confirm that its version matches `gradle.properties`.
4. Commit and push the source changes to `master`.
5. Create a Gitee Release for the same version and attach the APK. Use a stable filename such as `今日通话统计-v1.1.0-release.apk`.

The Gitee repository is [klsing/call-pulse](https://gitee.com/klsing/call-pulse). Release assets are uploaded through the Gitee web interface or an authenticated Gitee API/CLI; credentials must never be placed in scripts or committed files.

For a repeatable release, use the repository script. It updates the version, builds the signed APK, commits and tags the source, pushes both to Gitee, creates the Gitee Release, and uploads the APK:

```powershell
$env:GITEE_TOKEN = "your-gitee-access-token"
$env:RELEASE_STORE_PASSWORD = "your-keystore-password"
$env:RELEASE_KEY_ALIAS = "your-key-alias"
$env:RELEASE_KEY_PASSWORD = "your-key-password"
.\scripts\release.ps1 -VersionName 1.3.0 -VersionCode 4 -ReleaseNotes "Add optional Feishu daily upload"
```

Use `-SkipGitee -SkipPush` for a local release-build test. The script refuses to run with uncommitted changes or an existing version tag.

## Feishu Automation

The optional upload feature is documented in [`docs/feishu-automation.md`](docs/feishu-automation.md). It consists of:

- an opt-in setting in the Android app that reports the current day's outgoing count at 18:30;
- two delivery modes:
  - **Feishu group bot** (default): the app posts a text message to a custom group-bot webhook; the self-built app bot receives it through event subscription and the server writes the sheet;
  - **server API**: the app posts JSON directly to the companion server;
- a small FastAPI service in `server/` that writes the value to the matching person sheet and date row in the monthly Feishu wiki document;
- automatic monthly document discovery, so the December document created on November 25 is picked up when December starts.

The server credentials, report token, and admin token live in `server/.env`, which is ignored by Git. The Feishu app secret must never be embedded in the APK.

## Statistics Rules

- A week starts on Monday.
- A month starts on the first day of the month.
- Only incoming and outgoing calls are counted.
- When enabled, numbers with fewer than seven digits are excluded.
- Duplicate suppression uses the configured time window per call type and number.
- Weekly and monthly details include dates with zero calls.
- The default Chinese app name is `今日通话统计`; English system locales display `CallPulse`.

## Project Layout

```text
app/src/main/java/com/example/callcounter/
├── MainActivity.kt
├── data/model/
│   ├── CallDayStats.kt
│   ├── CallLogItem.kt
│   ├── CallStats.kt
│   └── PeriodStats.kt
└── util/
    ├── CallLogHelper.kt
    ├── NotificationHelper.kt
    └── PrefsHelper.kt
```

The optional Feishu companion service lives in `server/`:

```text
server/
├── app/
│   ├── main.py          # HTTP API and background sync loop
│   ├── feishu.py        # Feishu tenant token, wiki, sheets client
│   ├── resolver.py      # monthly document discovery
│   ├── layout.py        # person/date cell detection
│   ├── sync.py          # idempotent pending-report sync
│   ├── db.py            # SQLite queue
│   └── cli.py           # discover / inspect / sync commands
├── tests/
├── Dockerfile
├── docker-compose.yml
└── Caddyfile
```

## Privacy

CallPulse reads call history locally. The optional upload is disabled by default. When enabled, only the person name, date, outgoing count, incoming count, device identifier, and app version are sent to the server configured by the user; phone numbers and individual call records are not uploaded.

## Roadmap

- Home screen widget
- CSV/Excel export
- Custom blacklist
- Automated unit tests for date boundaries and deduplication rules
