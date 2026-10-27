# Validation notes

## 2026-09-26 review

The following checks were run from this checkout with Android Studio JBR:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

Result: **passed**. The debug APK was assembled and Android lint completed. Kotlin emitted one warning: `SOFT_INPUT_ADJUST_RESIZE` is deprecated in `MainActivity.kt`.

## Verification still required

This result is deliberately narrower than release readiness. It does not prove:

- instrumentation tests completed on an emulator or physical device;
- USB, LAN, or TLS pairing with a running Taskitty desktop;
- end-to-end ordered offline replay against a real desktop workspace;
- release signing, Play bundle packaging, accessibility auditing, or battery/background behavior.

The Taskitty Go board tracks the outstanding work. In particular, the desktop/device integration tests already in progress must not be inferred from the build result above.

## 2026-10-04 source verification

The following focused source check was run with Android Studio JBR after the
queued desktop-delete and bounded clipboard-file attachment changes:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:compileDebugKotlin
```

Result: **passed**. This verifies Kotlin compilation for the current source,
including the paired-desktop delete outbox flow and clipboard-file UI. It does
not prove a physical phone can read a clipboard URI, complete a pinned TLS
pairing, upload to a running paired desktop, or render the refreshed attachment
on that desktop. Those require an explicit device-and-companion exercise.

## 2026-10-27 attachment placeholders (task 15)

Shared board payloads now carry attachment metadata only; the phone downloads
one attachment through the authenticated
`GET /v1/shared-workspaces/{id}/tasks/{task}/attachments/{attachment}` after
the user confirms, keeps image previews in memory, and saves files through the
system document picker.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
adb shell am instrument -w -e class net.urage.taskitty.android.AttachmentPlaceholderTest net.urage.taskitty.android.test/androidx.test.runner.AndroidJUnitRunner
```

Result: **passed** on the `Medium_Phone_API_36.1` emulator (cover placeholder,
attachment count, sheet rows, and no download without a shared connection).
Not yet verified: a confirmed download against the deployed shared service
(requires the server change to be deployed), image preview after download, and
saving through the document picker on a physical device.
