# CallPulse

CallPulse is a lightweight Android call statistics app for daily, weekly, and monthly call tracking.

CallPulse 是一款轻量的 Android 通话统计应用，支持日、周、月汇总以及周/月按天明细。

## Features

- Today's outgoing/incoming call summary on the main screen
- Secondary local stats page with weekly/monthly summaries and daily breakdown
- Fixed statistics rules: filter numbers under 7 digits, 5-minute duplicate suppression
- Material 3 Expressive-inspired visual style (tonal cards, pill buttons, slot timeline)
- Light and dark theme support
- English and Chinese UI with automatic system-language selection
- First-launch / app-update setup guide: enter only a work phone number to bind the SaaS account
- Automatic upload of **today's** call count at 11:00 / 15:00 / 18:00 (no historical backfill)
- WorkManager primary schedule + optional exact-alarm acceleration + boot/update self-healing
- No persistent foreground service; no call numbers or call details are uploaded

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

For builds that talk to the companion SaaS, provide the base URL and the app-scoped API key (`activity:call_write`) through environment variables (never commit them):

```powershell
$env:SAAS_BASE_URL = "https://your-saas.example.com"
$env:SAAS_API_KEY = "pk_..."
```

The Android integration uses `POST /api/v1/callpulse/bind` and `POST /api/v1/callpulse/reports` on the companion SaaS repo (`aunties-ordering-saas-wt-license`). The old Feishu companion server in `server/` remains for legacy deployments.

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
app.versionCode=12
app.versionName=1.8.1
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
$env:SAAS_BASE_URL = "https://your-saas.example.com"
$env:SAAS_API_KEY = "pk_..."
.\scripts\release.ps1 -VersionName 1.5.0 -VersionCode 8 -ReleaseNotes "Phone-only binding and today-only 3-slot upload"
```

Use `-SkipGitee -SkipPush` for a local release-build test. The script refuses to run with uncommitted changes or an existing version tag.

## SaaS Integration (Phone-only setup)

The default flow from 1.5.0 integrates with the 配单 SaaS (`aunties-ordering-saas-wt-license`):

1. On first install or after an app update, the setup guide opens automatically.
2. The user enters **only a work phone number**; the app calls `POST /api/v1/callpulse/bind` and receives the account, store name and upload config (default slots `11:00,15:00,18:00`, work window `09:30–18:30`).
3. `POST /api/v1/callpulse/reports` accepts **today's data only**; non-today dates are rejected with `400 DATE_NOT_TODAY`.
4. Reported counts are cumulative totals per slot; the SaaS keeps per-slot history and uses the maximum value across slots (never sums them).
5. The SaaS writes to `daily_activity_reports`, visible under 运营概览 → 今日数据.

The app shows no server/token/mode/slot/work-window settings to users. `SAAS_BASE_URL` and `SAAS_API_KEY` are injected at build time via environment variables and must not be committed. The old Feishu group-bot / companion server path in `docs/feishu-automation.md` is legacy compatibility only.

### Scheduling & automation

- WorkManager periodic work per slot (24h, network constraint, exponential backoff) is the primary engine.
- When exact-alarm permission is already granted, an `AlarmManager.setExactAndAllowWhileIdle` alarm accelerates timing; otherwise it degrades to `setAndAllowWhileIdle` without blocking setup.
- Boot, app update, time and timezone changes reschedule automatically. Returning to the app catches up today's latest missing slot only.
- Local pending records are today-only; cross-day retries are discarded. Xiaomi devices benefit from autostart / no battery restriction guidance in the setup page.

## Feishu Automation (Legacy)

The legacy Feishu companion server and group-bot instructions are documented in [`docs/feishu-automation.md`](docs/feishu-automation.md). They remain in `server/` for older deployments; new installations use the SaaS flow above.

## Statistics Rules

- A week starts on Monday.
- A month starts on the first day of the month.
- Only incoming and outgoing calls are counted.
- Numbers with fewer than seven digits are excluded.
- Duplicate suppression uses a fixed 5-minute window per call type and number.
- Weekly and monthly details include dates with zero calls and are shown in the secondary Local Stats page.
- The default Chinese app name is `今日通话统计`; English system locales display `CallPulse`.

## Project Layout

The app follows a small MVVM layering; see [docs/architecture.md](docs/architecture.md) for the dependency rules and extension guide.

```text
app/src/main/java/com/example/callcounter/
├── CallPulseApp.kt               # Application + dependency container
├── MainActivity.kt               # today view + upload status + slot timeline
├── LocalStatsActivity.kt         # secondary local weekly/monthly stats page
├── SetupGuideActivity.kt         # install/update guide: phone binding + permissions
├── di/AppContainer.kt
├── domain/                       # pure rules, no Android dependencies
│   ├── CallLogProcessor.kt
│   ├── CallLogRules.kt
│   ├── ReportConfig.kt           # phone/upload validation helpers
│   ├── ReportSlots.kt            # reporting slots (default 11:00/15:00/18:00)
│   ├── SetupGuidePolicy.kt       # install/update guide decision + phone validation
│   ├── TodayOnlyPolicy.kt        # today-only upload and missing-slot catch-up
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

CallPulse reads call history locally. Upload is optional and off until the user binds a phone number. Only the bound work phone number, date, outgoing/incoming cumulative counts, slot label, device identifier and app version are sent; called/calling phone numbers and individual call records are never uploaded, and historical dates are never sent.

## Roadmap

- Home screen widget
- CSV/Excel export
- Custom blacklist
- Instrumented UI tests for permission and rotation flows
