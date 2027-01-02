## 0.3.0

- New `scheduleAtTimeOfDay()`: rings at a local time of day, once or every week on the chosen `weekdays`. The repeat runs natively, so it goes on when the app is never opened, and it keeps the local time when the time zone or daylight saving changes.
- New `AlarmNotificationSettings.ringDuration`: an alarm that nobody stops snoozes itself after this time and rings again until it is stopped. On iOS this works only while the app is running.
- New `AlarmNotificationSettings.snoozeDuration`: how long an alarm waits after its `ringDuration`, or when the snooze button of its notification is tapped. Previously always 10 minutes.
- New `NotificationResponse.isStop`, because the `actionId` of the stop button differs between Android and iOS.

### Android

- New `startPreview()` and `stopPreview()`: play the sound, volume and vibration of an alarm without an alarm or a notification.
- `VolumeSettings.volume` was applied to the system volume and to the player, so 0.5 sounded like 0.25. Now it only sets the system volume, rounded to the nearest step and at least the lowest one.
- An alarm with `VibrationSettings(enabled: false)` no longer vibrates once. The notification channel has a new id (`alarm_plus_ringing`) for this, so changes that a user made to the old one are lost.
- The phone's own alarm volume comes back even if the app is killed while an alarm rings.
- A clock change while the volume fades in no longer keeps the alarm quiet.
- `onDidReceiveBackgroundNotificationResponse` is called when Stop or Snooze is tapped in the notification. Previously it never was, because the plugin rejected its own negative callback handle.
- Stop and Snooze in the notification work even if the background isolate can't start, and before it does.
- Uses Flutter's built-in Kotlin, so Flutter no longer warns about the plugin.
- Alarms and snoozes use `AlarmManager.setAlarmClock` instead of `setExactAndAllowWhileIdle`, so Doze can't delay them. Android shows the next one in the status bar and on the lock screen.
- `triggerNow()` replaces a snooze or booking with the same id. Previously that one rang as well.
- `triggerNow()` reports an error when Android refuses to start the ringing, and the alarm no longer rings after the next reboot instead.
- Alarms are booked again when the app starts. Previously a force stop dropped them until the next reboot. An alarm whose time has already passed isn't rung late by this.
- Alarms are booked again when the exact-alarm permission is given back.
- An alarm that was ringing when the phone restarted, or when the app was updated or killed, no longer stays `triggered`. It becomes `error`, or `snoozed` if it has a `ringDuration`.
- One alarm that can't be booked after a reboot no longer stops the others from being booked.
- `getLaunchAlarm()` ignores an alarm that is scheduled for later.
- The `stopped` event is sent even if the alarm was deleted right after it was stopped.

### iOS

- iOS 26+: a repeating alarm keeps its weekly schedule when it is snoozed.
- iOS 26+: an alarm that the system stopped while the app wasn't running is reported as `stopped`.
- iOS 26+: an alarm that is ringing when the app starts is reported as `triggered` at once.
- iOS 26+: deleting or canceling an alarm while it is being scheduled removes it.
- iOS 15-25: `delete()` stops the alarm's sound.
- iOS 15-25: an alarm that was cut off because the app was closed is reported as `error`, not as `stopped`.
- iOS 15-25: an alarm that starts to ring while the app is in the background is reported as `triggered`, and its sound no longer starts twice in the foreground.
- iOS 15-25: an alarm is booked before its picture is downloaded, and the picture is added if it arrives in time. Previously a slow download could make the alarm miss its time, and an alarm that was canceled during the download still rang.
- iOS 15-25: an alarm on several weekdays shows no picture in its notification. Each weekday uses one of the 64 notifications that iOS allows per app.

## 0.2.1

- **Requires Flutter 3.44 / Dart 3.12 or newer.** The iOS Swift Package already needed it.

### Android

- Fixed a compile error (`Unresolved reference '_root_ide_package_'`) in 0.2.0.
- Stop and Snooze work at once. Previously they waited until the notification images were downloaded, which could take long on a slow connection. The notification now appears first and gets its images later.
- `stop()` marks the ringing alarm as `stopped` and sends the `stopped` event. Previously only the notification button did.
- When a second alarm starts ringing, the first one becomes `stopped`. Previously it stayed `triggered`.
- An alarm that is due at the moment another one is stopped or snoozed still rings.
- Stopping an alarm that was scheduled again under the same id while it was ringing keeps the new schedule after a reboot.
- A snoozed or retried alarm keeps its `AlarmNotificationSettings` (sound, title, volume, vibration, images). Previously they were lost when the alarm first rang, so it came back with the defaults.
- An alarm whose sound failed to start is retried after a reboot too, and stopping it cancels the retry. The media player and wake lock are released while it waits.
- Custom sounds and asset images load when the alarm rings in a process without a running Flutter engine.

### iOS

- iOS 26+: `snooze()` no longer sends a `stopped` event before `snoozed`, and `stop()` sends it once instead of twice.
- A changed sound asset, or one with the same file name in another folder, no longer plays the old sound.
- Notification categories registered by the host app are kept.

### Both

- `getLaunchAlarm()` no longer returns an alarm that was already stopped, snoozed or canceled.

## 0.2.0

### Breaking changes

- **iOS minimum deployment target is now 15.0** (was 13.0).
- **iOS 26+ schedules alarms through AlarmKit, with no local-notification fallback.**
  - Host apps must add `NSAlarmKitUsageDescription` to `Info.plist`. Without it the app cannot get AlarmKit authorization, so no alarms can be scheduled on iOS 26+.
  - `schedule()`, `snooze()` and `triggerNow()` throw a `PlatformException` with code `ERR_SCHEDULE_FAILED`, and emit an `error` event, unless AlarmKit authorization has been granted. Call `requestPermissions()` before scheduling.
  - `requestPermissions()` asks for AlarmKit authorization instead of notification authorization.
  - `getPermissionStatus()` reports AlarmKit authorization in `notificationsGranted`, always returns `false` for `criticalAlertsEligible`, and adds `platformMeta['alarmKitAuthorization']` (`authorized`, `denied`, `notDetermined`).
  - Only `title` and `soundAsset` from `AlarmNotificationSettings` are applied. `body`, the action button texts, the large icon and big picture fields, `vibrationSettings` and `volumeSettings` are ignored; the system owns the alert's sound and haptics.
  - The system alert offers Stop only. There is no Snooze action on the alert; `snooze()` still works when called from Dart.
  - `onDidReceiveNotificationResponse` and `onDidReceiveBackgroundNotificationResponse` are not called for AlarmKit alarms. Use the `events` stream (`triggered`, `stopped`), which delivers only while the app process is running.
  - `getLaunchAlarm()` returns an alarm only if the app observed it while it was still alerting.
- **The iOS Swift Package requires Flutter 3.44 or newer when Swift Package Manager is enabled.** `Package.swift` depends on the `FlutterFramework` package, which Flutter only generates from 3.44. Apps on older Flutter versions must keep Swift Package Manager disabled and use the CocoaPods podspec, which still works.

### Changes

- iOS: AlarmKit on iOS 26+ gives real system alarms, including the lock-screen alert. iOS 15-25 keep the existing `UNUserNotificationCenter` best-effort path with unchanged behavior.
- iOS: restructured the plugin from the single `ios/Classes/AlarmPlusPlugin.swift` file into a Swift Package under `ios/alarm_plus/Sources/alarm_plus/`, split into `Core/`, `Services/`, `Models/` and `Utils/`, adding Swift Package Manager support alongside the podspec.
- Android: `requestPermissions()` now opens the needed settings screens one at a time and completes only after the user returns from the last one, so the returned status and the `permissionChanged` event reflect what the user actually granted. Previously it opened every screen at once and completed immediately with the unchanged status. Without an attached activity it keeps the old behavior.
- iOS: results, events and notification responses are now always delivered to Flutter on the main thread. They were previously sent from background threads, which Flutter reports as a cause of data loss or crashes.
- Example: moved the example app to Flutter 3.47 (AGP 9.3.2, Gradle 9.5, Kotlin 2.3.20, compileSdk 37) and to `package:material_ui`. The plugin's Dart API and Android configuration are unchanged.

## 0.1.3
- Added Vibration and Volume customization:
  - New `VibrationSettings` model with presets: `strong`, `medium`, `light`, `heartbeat`, and support for custom vibration patterns.
  - New `VolumeSettings` model with support for:
    - Direct volume level (0.0 to 1.0).
    - Linear volume fading over a specific duration.
    - Custom volume fade steps using `VolumeFadeStep`.
    - `volumeEnforced` to prevent users from lowering volume during an alarm.
  - Android: Implemented volume control, fading, and vibration using `MediaPlayer` and `Vibrator`.
  - iOS: Implemented volume control, fading, and vibration using `AVAudioPlayer` and `AudioServices`.
- Updated example app with UI controls for vibration and volume settings.
- Updated README with vibration and volume usage examples.

## 0.1.2
- refactoring the pubspec to properly bind the home page and issue tracker.

## 0.1.1

- Added URL-based image support for notifications:
  - `AlarmNotificationSettings.largeIconUrl` and `bigPictureUrl` fields
  - Android: Coil library for efficient image loading from URLs
  - iOS: Synchronous download and caching for notification attachments
  - Fallback to asset-based images if URL loading fails
- Updated example app with "Schedule with URL" button demonstrating URL images
- Updated README with URL usage examples and platform notes

## 0.1.0

- Introduced production-oriented `alarm_plus` API:
  - `initialize`
  - `triggerNow`, `schedule`, `cancel`, `stop`, `snooze`, `getAll`
  - `delete`
  - `events`, `getLaunchAlarm`, `getPermissionStatus`, `requestPermissions`
- Added flutter_local_notifications-style notification response callbacks:
  - foreground callback via `onDidReceiveNotificationResponse`
  - background callback isolate via
    `onDidReceiveBackgroundNotificationResponse` with `@pragma('vm:entry-point')`
- Added notification-response data model (`NotificationResponse`,
  `NotificationResponseType`) and pending response delivery on app launch.
- Added `AlarmModel`, `AlarmEvent`, and `AlarmPermissionStatus` model layer.
- Implemented Android reliability path:
  - `AlarmManager.setExactAndAllowWhileIdle`
  - trigger receiver + action receiver + boot receiver
  - foreground ringing service with wake lock + looping audio
  - full-screen notification intent path
  - Room persistence and reboot/package/time-change rescheduling
- Implemented iOS best-effort notification path:
  - `UNUserNotificationCenter` scheduling
  - stop/snooze notification actions
  - persisted local alarm state + event emission
- Added example app covering schedule/trigger/snooze/stop/cancel/list/events/permissions.
- Added pub.dev-ready README with platform behavior and troubleshooting details.
