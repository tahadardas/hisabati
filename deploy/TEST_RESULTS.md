# HESABATI V4 Test & Build Results (`TEST_RESULTS.md`)

## Summary
- **Command**: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug "-Duser.language=en" "-Duser.country=US" --no-daemon`
- **Unit & Robolectric Tests**: `47` completed, `0` failed, `0` errors, `0` skipped (`100%` pass)
- **Android Lint (`:app:lintDebug`)**: `0` Errors, `85` Warnings
- **APK Build (`:app:assembleDebug`)**: Succeeded (`deploy/HESABATI-debug.apk`, `45,844,973` bytes)
- **16KB ELF Page Alignment (`llvm-objdump -p`)**:
  - `lib/arm64-v8a/libandroidx.graphics.path.so`: `align 2**14` (16KB)
  - `lib/arm64-v8a/libdatastore_shared_counter.so`: `align 2**14` (16KB)
  - `lib/arm64-v8a/libsqlcipher.so`: `align 2**14` (16KB)
- **Android Instrumentation Tests (`connectedDebugAndroidTest`)**: `BLOCKED` / Not Run (`adb devices` returned no attached device or running emulator).

## Test Suites Breakdown
| Suite | Tests | Failures | Errors | Skipped | Time |
|---|---:|---:|---:|---:|---:|
| `com.example.AccountingEngineMandatoryTests` | 11 | 0 | 0 | 0 | 0.638s |
| `com.example.DebtLegalProofEngineTest` | 4 | 0 | 0 | 0 | 0.084s |
| `com.example.ExampleRobolectricTest` | 1 | 0 | 0 | 0 | 7.159s |
| `com.example.ExampleUnitTest` | 1 | 0 | 0 | 0 | 0.001s |
| `com.example.HesabatiRepositoryRobolectricTest` | 6 | 0 | 0 | 0 | 15.073s |
| `com.example.HesabatiSurgicalMaintenanceV2Test` | 6 | 0 | 0 | 0 | 9.383s |
| `com.example.HesabatiV4HardeningValidationTest` | 10 | 0 | 0 | 0 | 10.195s |
| `com.example.MultiCurrencyWalletEnforcementTest` | 5 | 0 | 0 | 0 | 0.003s |
| `com.example.SmartInputLearningAndDraftTest` | 3 | 0 | 0 | 0 | 0.026s |
| **Total** | **47** | **0** | **0** | **0** | **42.562s** |
