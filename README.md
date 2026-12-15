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
- Optional multi-slot daily upload of the outgoing call count (configurable times and work window)
- No background service unless the optional upload is enabled; no data upload by default

## Compatibility

- Android 8.0 (API 26) and above
- Target SDK 34
- Uses the standard Android Call Log provider
- Build-verified and checked on Xiaomi dark mode; other vendor devices use standard Android APIs but require device-specific validation

The app requires `READ_CALL_LOG` to read call history. Android 13 and above also asks for `POST_NOTIFICATIONS` so the daily target reminder works; if notifications stay disabled, reaching the target opens the system notification settings. If call log permission is permanently denied, the app opens the app settings page instead of asking again. Vendor permission managers may require these permissions to be enabled manually.

The default UI is Chinese. When the device's preferred language is English, Android automatically loads the English resources. Other languages fall back to Chinese until a dedicated translation is added.

## Build

Requirements:

- JDK 17+
- Android SDK API 34
- Gradle 8.4 or Android Studio Hedgehog+

Build a debug APK:

```bash
./gradlew :app:assembleDebug
```

On Windows:

```powershell
.\gradlew.bat :app:assembleDebug
```

The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

The wrapper downloads Gradle 8.4 on first use from the Tencent Cloud mirror (`mirrors.cloud.tencent.com`) configured in `gradle/wrapper/gradle-wrapper.properties`, which is reachable from mainland China. To use the official distribution instead, replace `distributionUrl` with `https://services.gradle.org/distributions/gradle-8.4-bin.zip`. If the machine cannot use the wrapper at all, a local Gradle 8.4 or the optional `tools/` directory works too:

```powershell
.\tools\gradle-8.4\bin\gradle.bat :app:assembleDebug
```

The local `tools/` directory is optional and is intentionally excluded from version control. Use a locally installed JDK, Android SDK, and Gradle when those tools are not present.

## Testing

Unit tests cover the statistics rules (filtering, deduplication, week/month boundaries), the repository period calculation, and the ViewModel state/event flow.

```bash
./gradlew :app:testDebugUnitTest
```

The report is written to `app/build/reports/tests/testDebugUnitTest/index.html`.

Server tests (FastAPI companion service):

```bash
cd server
python -m unittest discover -s tests -t . -v
```

Code style and static analysis:

```bash
./gradlew :app:ktlintCheck :app:lintDebug
```

CI runs unit tests, ktlint, lint, and a debug build for every push and pull request:

- `.workflow/android-ci.yml` — Gitee Go pipeline (enable it in the repository's Pipeline page first; it installs the Android SDK on the build image)
- `.github/workflows/android-ci.yml` — GitHub Actions, for a GitHub mirror of the repository

Dependency versions live in `gradle/libs.versions.toml`. Release builds enable R8 and resource shrinking; keep rules are in `app/proguard-rules.pro`.

> On Windows, if the checkout path contains non-ASCII characters, Gradle 8.4's test worker may fail with `ClassNotFoundException`. Map the drive to an ASCII path first, for example `subst X: "E:\代码块"`, then run Gradle from `X:\call-pulse`.

Manual device checks are listed in [docs/manual-test-checklist.md](docs/manual-test-checklist.md).

## Version Management

Application versions are managed in the root `gradle.properties` file:

```properties
app.versionCode=7
app.versionName=1.4.2
```

Increment `app.versionCode` for every release and update `app.versionName` at the same time.

## Release Signing

Signing credentials are never stored in the repository. Provide these environment variables when building a release:

```text
GITEE_TOKEN
RELEASE_STORE_PASSWORD
RELEASE_KEY_ALIAS
RELEASE_KEY_PASSWORD
```

To avoid putting secrets in shell history or chat, run the helper script and enter the values at the prompts:

```powershell
.\scripts\set-release-env.ps1
```

It writes them as user-level environment variables, so restart the terminal (and OpenCode) afterwards.

The local keystore is ignored by Git and must be backed up securely outside the repository. It belongs at `app/keystore/release.keystore`.

## Publishing an APK

Every release should publish a signed APK as a Gitee Release asset. Do not commit APK files to the source repository.

1. Update `app.versionCode` and `app.versionName` in the root `gradle.properties`.
2. Build the signed release APK:

```powershell
$env:RELEASE_STORE_PASSWORD = "your-keystore-password"
$env:RELEASE_KEY_ALIAS = "your-key-alias"
$env:RELEASE_KEY_PASSWORD = "your-key-password"
.\gradlew.bat :app:assembleRelease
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
.\scripts\release.ps1 -VersionName 1.4.2 -VersionCode 7 -ReleaseNotes "Add multi-slot reporting and team upload"
```

Use `-SkipGitee -SkipPush` for a local release-build test. The script refuses to run with uncommitted changes or an existing version tag.

## Reporting Modes

The app supports two delivery modes, chosen in settings:

- **Server API (default)** — posts JSON to a SaaS endpoint you configure:
  `POST {serverUrl}/api/v1/reports` with `Authorization: Bearer <token>`.
  No Feishu credentials, no companion service. Each store configures its own
  server address and token; the APK ships with no built-in URL or token.
- **Feishu group bot (optional / legacy)** — posts a text message to a custom
  group-bot webhook. Kept for stores that only want a message in their own
  group; it is a notification channel, not a data store.

### Configurable schedule

Both time-of-day and the statistics window are configurable per device,
because the same APK is delivered to different stores:

- `reportTimes` — comma-separated slots, e.g. `10:30,18:30` (up to 6).
  Each slot gets its own exact alarm; slots outside the work window are dropped.
- `workStart` / `workEnd` — default `09:30` / `18:30`.
- `onlyWorkHours` — when on (default), only calls inside the work window are
  counted; turn it off to count the whole day and merely report at the slots.

The reported count is the **cumulative total up to that slot**, not per-slot
increments. The server takes the maximum across slots instead of summing, so
two slots never double the number.

> Xiaomi devices block `SCHEDULE_EXACT_ALARM` by default. Without granting it,
> alarms fall back to inexact delivery, which can drift by minutes.

## Feishu Automation

The optional upload feature is documented in [`docs/feishu-automation.md`](docs/feishu-automation.md). It consists of:

- an opt-in setting in the Android app that reports the current day's outgoing count at configurable slots (default `10:30,18:30`);
- two delivery modes:
  - **server API (default)**: the app posts JSON directly to the companion server;
  - **Feishu group bot**: the app posts a text message to a custom group-bot webhook; the self-built app bot receives it through event subscription and the server writes the sheet;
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

The app follows a small MVVM layering; see [docs/architecture.md](docs/architecture.md) for the dependency rules and extension guide.

```text
app/src/main/java/com/example/callcounter/
├── CallPulseApp.kt               # Application + dependency container
├── MainActivity.kt               # view layer: render state, permissions, notifications
├── di/AppContainer.kt
├── domain/                       # pure rules, no Android dependencies
│   ├── CallLogProcessor.kt
│   ├── CallLogRules.kt
│   ├── ReportConfig.kt           # upload-form normalization + validation
│   ├── ReportSlots.kt            # configurable reporting slots
│   ├── StatsPeriods.kt
│   └── StatsViewMode.kt
├── data/
│   ├── model/
│   ├── prefs/                    # settings abstraction
│   ├── repo/                     # StatsRepository
│   └── source/                   # CallLog provider query
├── net/ReportClient.kt           # server API / webhook client
├── work/                         # ReportScheduler + ReportWorker
├── receiver/                     # boot / alarm receivers
├── ui/main/
│   ├── MainUiState.kt
│   ├── MainUiEvent.kt
│   └── MainViewModel.kt
└── util/
    ├── NotificationHelper.kt
    └── PrefsHelper.kt
app/src/test/java/com/example/callcounter/   # JVM unit tests
```

The optional companion service lives in `server/` (FastAPI + SQLite):

```text
server/
├── app/
│   ├── main.py          # HTTP API and background sync loop
│   ├── bot_events.py    # Feishu bot event parsing
│   ├── config.py        # runtime settings from .env
│   ├── models.py        # request models
│   ├── feishu.py        # Feishu tenant token, wiki, sheets client
│   ├── resolver.py      # monthly document discovery
│   ├── layout.py        # person/date cell detection
│   ├── sync.py          # idempotent pending-report sync
│   ├── db.py            # SQLite queue
│   └── cli.py           # discover / inspect / sync commands
├── tests/               # python -m unittest discover -s tests -t . -v
├── Dockerfile
├── docker-compose.yml
└── Caddyfile
```

Historical design prototypes and the unfinished team-upload attempt are frozen
under `archive/`; do not treat them as current implementation or development targets.

## Privacy

CallPulse reads call history locally. The optional upload is disabled by default. When enabled, only the person name, date, outgoing count, incoming count, device identifier, and app version are sent to the server configured by the user; phone numbers and individual call records are not uploaded.

## Roadmap

- Home screen widget
- CSV/Excel export
- Custom blacklist
- Instrumented UI tests for permission and rotation flows
