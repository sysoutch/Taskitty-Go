# Taskitty Android

> **Status: alpha.** See [CONTRIBUTING.md](CONTRIBUTING.md) and
> [SECURITY.md](SECURITY.md).

A native Android companion with Taskitty Rust's yellow, orange, and blue themes. Browse tasks, capture ideas offline, edit details, and review changes before syncing with a desktop workspace.

## A familiar workspace

| Yellow | Orange | Blue |
| --- | --- | --- |
| ![Yellow board](docs/screenshots/evidence/yellow-board.png) | ![Orange board](docs/screenshots/evidence/orange-board.png) | ![Blue board](docs/screenshots/evidence/blue-board.png) |

| Today | Task details | Sync |
| --- | --- | --- |
| ![Today view with the tasks that are due](docs/screenshots/evidence/today.png) | ![Task details with title, list, description and due date](docs/screenshots/evidence/task-editor.png) | ![Sync screen with an empty outbox](docs/screenshots/evidence/sync-empty.png) |

These are Android emulator screenshots, not design mockups. Example tasks are created only by the instrumentation tests; a new installation starts with an empty Personal board.

The palettes come directly from `taskitty-rust/frontend/style/scss/base/_foundation.scss`:

| Android choice | Desktop theme | Shell | Rail | List surface | Action accent |
| --- | --- | --- | --- | --- | --- |
| Yellow | `taskitty` | `#F7E94D` | `#FDF8DC` | `#FCF4C0` | `#F97316` |
| Orange | `taskitty-orange` | `#F6A13C` | `#FDF3E0` | `#FCF0D2` | `#1678F9` |
| Blue | `taskitty2` | `#4DCFF7` | `#DCFBFD` | `#D2F3FC` | `#F97316` |

White cards and warm dark text are shared across the themes. The desktop cat asset is reused. Appearance is saved across restarts. Darker accent variants are used for small text contrast.

## Using the app

- **Boards:** choose a saved board, filter by list or completion, search titles/descriptions/tags, and open a task. Shared mode identifies the current workspace by its human-readable service name; its UUID stays internal to the connection. Shared task cards and details show descriptions, workflow state, due dates, tags, comment counts, and up to four bounded image previews. The entire board scrolls so controls do not trap the task list on short screens.
- **Personal:** a device-local board with To do, In progress, and Done lists. Create/edit/move/complete/delete tasks and set due dates without a server. Moving a local task and marking it complete are separate explicit actions. Personal tasks are not automatically uploaded.
- **Today:** due and overdue unfinished tasks across all saved boards.
- **Sync:** use revision-aware pulls for shared workspaces (unchanged revisions keep the on-device board cache) and send ordered pending changes. View readable errors, retry after review, or discard queued changes.
- **Settings:** choose Yellow, Orange, or Blue; configure the desktop address, bearer token, and explicit registered workspace path. The desktop picker retains nested workspace groups and puts favorite workspaces first with a star.
  On a trusted Wi-Fi, Scan finds opt-in desktop companion endpoints and Pair this phone exchanges the one-time desktop code for a device token; Load workspaces then presents the registered workspaces as a picker.
- **Shared online workspace:** in Settings, enter the HTTPS shared-service URL and sign in with account email and password. Choose whether to remember neither, the email, or the email and password. The service token and any remembered sign-in details are stored with Android Keystore encryption; the token is never entered or displayed in this dialog. After sign-in, choose a shared workspace and tap **Use shared workspace**. Sign out to remove the stored token; remembered sign-in details remain for the next login. Android keeps that workspace's service name for the Boards and Settings views while its UUID is used only for API requests. Android checks the shared revision before downloading boards, so an unchanged workspace is not fetched again. New shared tasks are queued title-only, and existing title, description, due date, and completion edits are revision-checked field patches. Disjoint concurrent fields merge automatically; for a same-field clash, Sync shows the original, local, and shared values and lets the person choose a value for each conflicting field before retrying against the latest revision. Shared moves, deletes, comments, tags, checklists, and attachments remain follow-up work.

**Automation:** Settings → Cline task worker controls the paired desktop worker over the **Encrypted TLS** companion transport; Plain LAN connections cannot use worker controls. It can save the project directory, provider, model, interval, and auto-approval choice; start a specific Taskitty task by ID or the next eligible task; and refresh status. Cline executes in the desktop API process, so that server must stay running. Save settings before starting a task. The project must have `taskitty.json` pointing to the selected desktop workspace.

The task editor supports title, description, due date, completion, and an explicit **Delete from desktop** action for synced desktop tasks. The deletion is first queued locally and requires a confirmation; shared online workspaces deliberately do not offer it yet because their API lacks equivalent revision-aware deletion. For an existing synced desktop task, **Attach clipboard file** accepts a foreground clipboard file URI (including clipboard screenshots), reads no more than 20 MiB, gives the uploaded object a generated safe filename, and uploads directly to the paired desktop. It is deliberately unavailable offline and in shared mode: attachment bytes are never persisted in the outbox. Unsaved drafts survive activity recreation, and dismissing an edited draft asks whether to keep editing. Lists and details on desktop boards remain available after restarting offline.

## Desktop connection

The desktop's loopback API binds to `127.0.0.1:38473`; a normal phone cannot access it through the PC's Wi-Fi address. For a phone, use Taskitty Rust's separate opt-in paired-device companion listener on port `38474`, with its own device token and (for TLS) the fingerprint shown in desktop settings. Never expose the loopback API by changing its bind address.

For USB development:

```powershell
adb reverse tcp:38473 tcp:38473
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Start the API from Taskitty Rust's Settings. In Android Connection settings, enter `http://127.0.0.1:38473`, the exact database path registered on that desktop, and the API token. For the Android emulator, `http://10.0.2.2:38473` can reach the host's loopback server. The debug build accepts HTTP only for these development hosts in its settings validation. Use HTTPS for a configured remote endpoint; do not expose the stock HTTP API directly to the network.

Tokens are encrypted using Android Keystore and excluded from backup/device transfer. Legacy plaintext tokens are migrated on startup. Local tasks and queued changes are also excluded from backup: uninstalling the app removes them. Changing desktop/workspace is blocked while changes remain queued.

### Companion transports on this phone (task 200)

The desktop companion endpoint offers two transports, both usable from this stock build:

- **Plain LAN** (`http://<desktop>:38474`): cleartext HTTP for a trusted network. The manifest permits it because LAN addresses are dynamic and cannot be enumerated in a domain config, but the connection core independently accepts plaintext only for literal RFC1918 IPv4 addresses on port `38474`; arbitrary hosts, paths, and ports require HTTPS.
- **Encrypted TLS** (`https://<desktop>:38474`): the desktop displays a per-machine SHA-256 certificate fingerprint (including for a user-supplied certificate). Copy that value into the Android connection sheet before pairing. The app pins only that companion certificate and continues to use system trust roots for shared services; it never requires installing a desktop certificate as a device-wide CA.

Pins are captured explicitly during pairing because every desktop mints its own certificate and users may rotate it. If the desktop certificate changes, re-enter the new fingerprint and pair again; a mismatch fails closed.

## Offline and sync behavior

Task/cache changes and the outbox are committed as one local document. Sync is explicitly triggered and runs outside the UI thread; overlapping syncs and edits during replay are prevented. Each successful operation is acknowledged locally before the next is sent. A process interrupted during a send recovers that operation into **Needs review**.

A lost response does not trigger automatic mutation retries. A creation might already exist on the desktop: the Sync screen asks the user to check before retrying. Editing an existing desktop task checks its cached editable fields against the current server version and stops on detected conflicting changes. This is a best-effort conflict check, not an atomic server revision check; the desktop can still change between read and write. Reliable deduplication and atomic conflict resolution require future desktop API idempotency and revision-fencing support.

Desktop task creation currently sends the title only, matching the existing API. Add description, completion, and due date after that creation is synced. Existing desktop tasks can be deleted through the ordered outbox after an explicit confirmation. A failed or interrupted delete is retained in **Needs review** rather than retried automatically, since the desktop may already have applied it. Desktop list moves, comment editing, full tag/checklist administration, automatic background sync, wireless pairing discovery, and full desktop feature parity are not implemented.

## Build and verification

Requires JDK 17+, Android SDK 35, and the Gradle wrapper included here. Android Studio's bundled JBR works. Set `sdk.dir` in your untracked `local.properties` or provide `ANDROID_HOME`.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:assembleDebug :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.

To create the release variant:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:assembleRelease
```

With a configured local signing key, this creates the distributable APK
`app/build/outputs/apk/release/app-release.apk`. The release task fails before
packaging if the local signing configuration is absent, rather than producing
an accidentally unsigned artifact.

### Local production signing

The release signing key and `keystore.properties` are intentionally ignored by
Git. Generate the key once, keep an encrypted off-device backup of both the
`.jks` file and its passwords, then place the local configuration at the
project root. A signed release build produces
`app/build/outputs/apk/release/app-release.apk`; build an AAB with
`./gradlew.bat :app:bundleRelease` for Google Play.

### GitHub APK releases

The Android APK release workflow builds signed universal, arm64-v8a,
armeabi-v7a, x86, and x86_64 APKs and verifies their signatures. The
universal APK is the recommended download; the architecture-specific APKs
currently contain the same Kotlin app and may not be substantially smaller.
The Rust sync-core experiment is not bundled in any of them.

Configure these repository Actions secrets using the **same release key** used
for existing installations:

- `ANDROID_KEYSTORE_BASE64`: the complete release keystore encoded as base64.
- `ANDROID_KEYSTORE_PASSWORD`: its store password.
- `ANDROID_KEY_ALIAS`: its signing-key alias.
- `ANDROID_KEY_PASSWORD`: the signing-key password.

Never commit the keystore or passwords. A manually dispatched workflow makes
the signed APKs and SHA-256 checksums available as an Actions artifact. Pushing
a tag matching the app's `versionName` (for example `v0.2.0`) also creates a
GitHub release with those files. Increment `versionCode` and `versionName`
before each new version. The ABI APKs share a version code and are intended for
direct download, not for uploading as multiple APKs to Google Play; use an AAB
for Play distribution.

Instrumentation tests run on a dedicated emulator and reset **that installation's** preferences. They cover local creation/editing, draft restoration, search, theme persistence, Today, connection UI, cached desktop reads, outbox acknowledgement, uncertain-delivery review, conflicting edits, small screens, larger fonts, and landscape editing. MockWebServer uses isolated fixture boards: the tests do not alter your real desktop workspace. See [validation notes](docs/VALIDATION.md) for actual executed results and their limits.

## Source map

- `Design.kt`: exact desktop palette tokens, native components, scalable line icons.
- `MainActivity.kt`: native board, Today, Sync, Settings, task and connection sheets.
- `WorkspaceModel.kt`: retained UI state, local tasks, cached boards, and outbox replay.
- `QueueStore.kt`: atomic document persistence and encrypted credentials.
- `TaskittyApi.kt`: authenticated transport with explicit workspace and no implicit mutation retry.
- `CompanionTest.kt`: Android interaction and isolated network integration tests.

`sync-core/` remains a standalone Rust protocol experiment. It is **not linked into this APK**; Android UI and the implemented queue logic are Kotlin. Production release signing, physical-device verification, broader accessibility auditing, and the desktop pairing/sync API extension remain separate release work.
