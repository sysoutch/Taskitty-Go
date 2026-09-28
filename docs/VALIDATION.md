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
