# Checkpoint — 20261228-191049

## Task
`alarm_plus` is the owner's Flutter plugin for alarms on Android (exact alarms, ringing service) and iOS (AlarmKit on iOS 26+, notifications before that). `../gps_alarm` uses it. Goal of this session: release 0.2.1, because 0.2.0 doesn't compile for Android with the current toolchain.

## Status
**Version 0.2.1 is released.** It is on pub.dev (published 2026-12-28 from commit `96222f1`, tag `0.2.1`), and `../gps_alarm` uses it. CI, publish and release validation runs passed. No work is open for 0.2.1.

## Done this session
- Compile error fixed: `_root_ide_package_` references removed from `AlarmPlusPlugin.kt`.
- Snoozed and retried alarms keep their `notificationSettings` (`AlarmJson.withNotificationSettings`).
- `getLaunchAlarm()` no longer returns stopped, snoozed or canceled alarms (Android and iOS).
- `AlarmRingingService.kt`: images load on `imageExecutor`, so Stop and Snooze are immediate; `stop()` from Dart marks the alarm stopped and sends the event; a second alarm marks the first as stopped; a failed sound start releases the player and wake lock; Stop cancels a pending retry; `stopSelf(startId)` keeps an alarm that is due while another is stopped.
- `AlarmScheduler.kt`: `isAwaitingTrigger()` makes a pending retry survive a reboot.
- iOS: `snooze()` and `stop()` each send exactly one event; changed sound files are replaced (`AssetResolver`); the host app's notification categories are kept (`NotificationService`).
- Housekeeping: `pubspec.yaml` and podspec at 0.2.1, minimum Flutter 3.44 / Dart 3.12, README install line, podspec links, formatting, CI format check can now fail, example layout fixed.
- `AGENTS.md` known issues 1, 4, 7-13, 15, 19 and 20 are done.
- `.gitignore` excludes `/.context-keeper/transcripts/`.
- Checked after the release: `lib`, `android/src/main` and `ios/alarm_plus/Sources` in the published package are identical to the tested code.

## In progress
- Nothing half-written.

## Next step
Fix known issue 21 for the next version: in `AlarmRingingService.kt`, fall back to the default alarm sound when a custom one can't be played. Suggested, not requested by the owner yet.

## Key files & where things live
- `android/src/main/kotlin/com/psb/alarm_plus/runtime/AlarmRingingService.kt` — ringing, stop, snooze, retry, notification
- `android/src/main/kotlin/com/psb/alarm_plus/core/AlarmScheduler.kt` — exact alarms, rescheduling after a reboot
- `ios/alarm_plus/Sources/alarm_plus/Core/AlarmManager.swift` — iOS scheduling, state and events
- `ios/alarm_plus/Sources/alarm_plus/Services/` — sound files, notifications, storage
- `android/src/test/kotlin/com/alarm/plus/alarm_plus/` — `AlarmJsonTest`, `AlarmSchedulerTest`
- `CHANGELOG.md` — the 0.2.1 entry; `AGENTS.md` — known issues

## Decisions & rationale
- Minimum Flutter is 3.44, not 3.50 as in the owner's earlier uncommitted edit: 3.44 is what the iOS Swift package needs, and 3.50 would shut out users for no reason.
- After a failed sound start the notification stays, so the user still sees the alarm and can stop it.
- A stopped alarm keeps its status if the app scheduled or canceled the same id while it was ringing; the `stopped` event is still sent.
- Left for later: 2, 3, 6 (change permission behaviour), 14 (event sink), 16, 17 (iOS 15-25, no simulator here), 18 (thread-safe iOS storage). 5 is an iOS limitation.

## Open questions / blockers
- **Pushing a version tag publishes to pub.dev automatically** (`.github/workflows/publish.yml`). Never push it without the owner's explicit go-ahead.
- This repo is public and the transcripts contain a Google Maps key and a private email: never commit `.context-keeper/transcripts/`.
- `release_validation.yml`: the changelog check can never fail, because `$TAG` is set in the step before it and is empty there. The workflow also runs beside `publish.yml`, so a failed validation doesn't stop a release.
- Known issue 21 (suggested next): a broken custom sound fails on every retry and the alarm stays silent; it should fall back to the default sound.
- Known issue 22: iOS 15-25, two alarms scheduled at the same moment can lose one's buttons.
- Not tested: iOS 15-25 (type-checked only) and Flutter versions other than 3.50.4.

## How to run / verify
```bash
flutter analyze --fatal-infos
flutter test
dart format . --output=none --set-exit-if-changed
dart pub publish --dry-run
cd example/android && ./gradlew :alarm_plus:testDebugUnitTest
```
Last results: analyzer clean, 11 Dart tests and 5 Kotlin tests pass, dry run has 0 warnings.

Testing notes:
- Device tests used a throwaway Dart entry point built with `flutter build apk --debug -t <file>` in `example/`, which drove `AlarmPlus` and logged events.
- Start the Android emulator with a visible window; the owner wants to watch.
- iOS simulator: the alarm permission prompt never appears. Call `requestPermissions()` once, then switch on Settings > Apps > Alarm Plus > Alarms.
- Reinstalling the iOS app drops its scheduled alarms.
