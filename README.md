# alarm_plus

`alarm_plus` is a Flutter alarm plugin focused on production reliability:

- Android: exact alarms + foreground ringing service + lock-screen/full-screen flow
- iOS: AlarmKit system alarms on iOS 26+ with notification-based best-effort fallback on iOS 15-25

It uses `MethodChannel` + `EventChannel` and does **not** depend on `flutter_local_notifications` internally.

## Features

- Unified Dart API:
  - `initialize`
  - `triggerNow`
  - `schedule`
  - `scheduleAtTimeOfDay`
  - `cancel`
  - `delete`
  - `stop`
  - `snooze`
  - `startPreview` / `stopPreview` (Android)
  - `getAll`
- Helper APIs:
  - `events` stream: `triggered | stopped | snoozed | error | permissionChanged`
  - `getLaunchAlarm()`
  - `getPermissionStatus()`
  - `requestPermissions()`
- Android Room persistence + reboot/package-replace reschedule.
- Android notification actions (`STOP`, `SNOOZE`) work via receivers/service.
- **Automatic snooze**: with `ringDuration`, an alarm that nobody stops snoozes itself and rings again, see [Automatic snooze](#automatic-snooze).
- **UI & Sound Customization** via `AlarmNotificationSettings`: title, body, button texts, icon, pictures and a sound from your Flutter assets. On iOS 26+ the system draws the alarm, so only `title`, `soundAsset`, `ringDuration` and `snoozeDuration` are used there. iOS 15-25 uses everything except `icon`.
- **URL-based Images**: Load notification large icons and big pictures from HTTP/HTTPS URLs on Android and iOS 15-25. A slow download never delays the alarm.
- **Vibration & Volume Customization**:
  - Android and iOS 15-25: set custom volume levels, fades, vibration presets, and continuous vibration.
  - iOS 26+: AlarmKit owns the alert sound and haptics; the system alarm experience intentionally does not apply app-level volume or vibration settings.

## Platform Behavior

| Capability                   | Android                                        | iOS                                                |
|------------------------------|------------------------------------------------|----------------------------------------------------|
| Exact alarm timing           | Yes (`AlarmManager.setAlarmClock`)             | Yes on iOS 26+ (AlarmKit); best-effort local notification on iOS 15-25 |
| Foreground ringing service   | Yes                                            | No; AlarmKit owns iOS 26+ alert playback           |
| Wake lock-managed playback   | Yes                                            | No                                                   |
| Full-screen/lock-screen path | Yes (full-screen intent + activity flags)      | System AlarmKit UI on iOS 26+                       |
| Reboot reschedule            | Yes                                            | N/A (notification requests survive per OS policy)  |

## Installation

Add dependency:

```yaml
dependencies:
  alarm_plus: ^0.3.0
```

### Android setup

`alarm_plus` manifest includes required permissions and components. Host apps should still verify policy and UX:

- `POST_NOTIFICATIONS` (Android 13+ runtime permission)
- `SCHEDULE_EXACT_ALARM` (Android 12+ exact alarm policy)
- `USE_FULL_SCREEN_INTENT` (Android 14+ capability gating)
- Battery optimization: some phones stop apps in the background, see [Phones that stop apps in the background](#phones-that-stop-apps-in-the-background)

To show your app over the lock screen, set these attributes on your activity in `AndroidManifest.xml`, as the example app does:

```xml
<activity
    android:name=".MainActivity"
    android:showWhenLocked="true"
    android:turnScreenOn="true">
```

### iOS setup

- iOS minimum target: `15.0`.
- On iOS 26+, request AlarmKit permission from app flow (`requestPermissions()`). AlarmKit requires Xcode 26+ and an iOS 26+ device or simulator.
- Add this required key to the host app's `Info.plist`:
  ```xml
  <key>NSAlarmKitUsageDescription</key>
  <string>This app schedules alarms that you create.</string>
  ```
- On iOS 15-25, request notification permission from app flow (`requestPermissions()`).
- **Required for background alarms on iOS 15-25:** Add the Audio Background Mode to your app's Xcode project (AlarmKit on iOS 26+ doesn't need it). This allows alarms to ring out loud even if the physical silent switch is engaged and the app is in the background.
  1. Open `ios/Runner.xcworkspace`.
  2. Go to the `Runner` target -> **Signing & Capabilities**.
  3. Add **Background Modes** and check **Audio, AirPlay, and Picture in Picture**. (This automatically adds `UIBackgroundModes: audio` to your `Info.plist`).

## Permissions

### Permission Status

Before scheduling alarms, check permission status:

```dart
final status = await AlarmPlus.getPermissionStatus();
print("Notifications: ${status.notificationsGranted}");
print("Exact Alarms (Android): ${status.exactAlarmsGranted}");
print("Full-Screen Intent (Android 14+): ${status.fullScreenIntentGranted}");
```

**Platform Differences**:

| Permission                | Android                                    | iOS                               |
|---------------------------|--------------------------------------------|-----------------------------------|
| `notificationsGranted`    | Post notification permission (Android 13+) | AlarmKit authorization on iOS 26+; notification authorization on iOS 15-25 |
| `exactAlarmsGranted`      | SCHEDULE_EXACT_ALARM permission            | Always `false` (not applicable)   |
| `fullScreenIntentGranted` | USE_FULL_SCREEN_INTENT (Android 14+)       | Always `false` (not applicable)   |

### Requesting Permissions

```dart
// Returns the new status, like getPermissionStatus()
final status = await AlarmPlus.requestPermissions();

if (!status.notificationsGranted ||
    (Platform.isAndroid && !status.exactAlarmsGranted)) {
  // Explain why the alarm can't ring without them
}
```

**On Android**: `requestPermissions()` opens the Settings screen of each missing permission, one after another, and returns when the user is back. Without the exact-alarm permission, `schedule()` throws a `PlatformException` with the code `ERR_PERMISSION_EXACT_ALARM_DENIED`.

**On iOS**: `requestPermissions()` requests AlarmKit authorization on iOS 26+ and notification authorization on iOS 15-25.

## Phones that stop apps in the background

Many Android phone makers save battery by stopping apps, and alarms then ring late or not at all. No plugin can switch that off; only the user can. Two settings matter:

1. **Android's battery exemption.** Your app can check it and ask for it with a dialog. Check it again whenever your app opens, because users can lose it later without noticing.
2. **The maker's own switch.** Your app can neither read it nor set it, and Android's dialog doesn't turn it on (seen on a realme phone with Android 14; no maker documents it). So tell the user where it is, and let them confirm that it's on.

| Phone | Setting to change |
|-------|-------------------|
| realme, OPPO, OnePlus | App info > Battery usage > "Allow background activity" |
| Xiaomi, Redmi, POCO | App info > "Autostart" on, "Battery saver" on "No restrictions" |
| Samsung, Android 12 and newer | Nothing more, the exemption is enough. Samsung then takes your app off "Never auto sleeping apps", so don't ask for both |
| Samsung, Android 11 and older | Settings > Battery > Background usage limits > "Never sleeping apps" ([how to open it](https://developer.samsung.com/mobile/app-management.html)) |
| vivo, iQOO | "Autostart" on, and Settings > Battery > "Background power consumption management" |
| Huawei, Honor | Settings > Battery > "App launch": manage manually, all three switches on |
| Infinix, TECNO, itel, Asus | "Auto-start" on |
| Google, Motorola, Nokia, Sony, Nothing | Nothing more, the exemption is enough |

The names differ between versions, and only a realme phone (Android 14) and a Samsung phone (Android 17) were checked. [dontkillmyapp.com](https://dontkillmyapp.com) has a page with pictures for most makers.

On realme, OPPO and OnePlus, ask for the switch first: turning it on sets the exemption as well, so your app can see that it worked.

This example leaves out Samsung phones with Android 11 and older. It uses [`permission_handler`](https://pub.dev/packages/permission_handler) and [`url_launcher`](https://pub.dev/packages/url_launcher). Add this to your `AndroidManifest.xml`:

```xml
<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />
```

```dart
import 'dart:io';

import 'package:alarm_plus/alarm_plus.dart';
import 'package:flutter/material.dart';
import 'package:permission_handler/permission_handler.dart';
import 'package:url_launcher/url_launcher.dart';

const _oppo = 'open Battery usage and switch on "Allow background activity".';
const _autoStart = 'switch on "Auto-start" for this app.';
const _directions = {
  'realme': _oppo,
  'oppo': _oppo,
  'oneplus': _oppo,
  'xiaomi': 'switch on "Autostart" and set "Battery saver" to "No restrictions".',
  'vivo': 'switch on "Autostart" and allow background power consumption.',
  'huawei': 'open "App launch" and manage this app manually.',
  'honor': 'open "App launch" and manage this app manually.',
  'infinix': _autoStart,
  'tecno': _autoStart,
  'itel': _autoStart,
  'asus': _autoStart,
};

Future<String> phoneMaker() async {
  final status = await AlarmPlus.getPermissionStatus();
  final name = '${status.platformMeta['manufacturer']}';
  return name.toLowerCase().split(' ').first;
}

/// Call it after the first alarm was scheduled, and from your settings.
Future<void> allowBackgroundUse(BuildContext context) async {
  if (!Platform.isAndroid) return;
  final maker = await phoneMaker();
  final directions = _directions[maker];
  if (directions != _oppo) {
    await Permission.ignoreBatteryOptimizations.request();
  }
  if (directions == null || !context.mounted) return;
  await showDialog<void>(
    context: context,
    builder: (context) => AlertDialog(
      title: const Text('Let your alarms ring on time'),
      content: Text('Your phone may stop this app. In its settings, $directions'),
      actions: [
        TextButton(
          onPressed: () => launchUrl(
            Uri.https('dontkillmyapp.com'),
            mode: LaunchMode.externalApplication,
          ),
          child: const Text('Help'),
        ),
        TextButton(
          onPressed: () {
            Navigator.pop(context);
            openAppSettings();
          },
          child: const Text('Open settings'),
        ),
      ],
    ),
  );
}

/// Call it when the app resumes, and show a warning if it returns true.
Future<bool> mayMissAlarms() async =>
    Platform.isAndroid &&
    !await Permission.ignoreBatteryOptimizations.isGranted;
```

Good to know:

- **Google Play** only accepts `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` if the core function of your app suffers without the exemption. Read the [policy](https://developer.android.com/training/monitoring-device-state/doze-standby#support_for_other_use_cases) first. Without that permission, send users to the list with `Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`.
- **With the exemption, Android allows exact alarms by itself** and may no longer list your app under "Alarms & reminders". That's normal; `exactAlarmsGranted` stays `true`.
- **After a force stop, Android rings nothing** until the app is opened again. `alarm_plus` then books the waiting alarms again; an alarm whose time has already passed is not rung late.
- Doze, Android's own battery saving, doesn't delay the alarms, because they use `setAlarmClock`.

## Usage

```dart
import 'package:alarm_plus/alarm_plus.dart';

@pragma('vm:entry-point')
void receiveBackgroundNotification(NotificationResponse notificationResponse) {
  // handle stop/snooze action in background isolate
}

Future<void> setup() async {
  await AlarmPlus.initialize(
    onDidReceiveNotificationResponse: (NotificationResponse response) {
      // open your custom alarm screen
    },
    onDidReceiveBackgroundNotificationResponse: receiveBackgroundNotification,
  );
  await AlarmPlus.requestPermissions();

  // Schedule alarm for local time (automatically converted to UTC internally)
  final alarmTime = DateTime.now().add(const Duration(minutes: 2));
  
  await AlarmPlus.schedule(
    id: 'wake_up',
    time: alarmTime,  // Use local time — plugin handles UTC conversion
    data: {'title': 'Morning alarm'},
    notificationSettings: const AlarmNotificationSettings(
      title: 'Wake Up!',
      body: 'Time to start your day.',
      stopButtonText: 'Dismiss',
      snoozeButtonText: 'Snooze',
      payload: 'custom_payload_data',
      soundAsset: 'assets/audio/alarm.mp3', // Remember to add to pubspec.yaml
      icon: 'ic_lock_idle_alarm', // Android drawable name
      largeIconUrl: 'https://example.com/icon.png', // URL for large icon
      bigPictureUrl: 'https://example.com/banner.jpg', // URL for big picture
      volumeSettings: VolumeSettings(
        volume: 0.8, // 80% volume
        fadeDuration: Duration(seconds: 10), // Fade in over 10s
        volumeEnforced: true, // Reset if user lowers volume
      ),
      vibrationSettings: VibrationSettings(
        enabled: true,
        preset: VibrationPreset.strong,
        continuous: true,
        // For custom patterns:
        // preset: VibrationPreset.custom,
        // customPattern: [0, 1000, 500, 1000], // [wait, vibrate, wait, vibrate]
      ),
    ),
  );
}
```

### Volume Fading with Custom Steps

For advanced volume control, use `VolumeFadeStep`:

```dart
      volumeSettings: VolumeSettings(
        fadeSteps: [
          VolumeFadeStep(volume: 0.1, at: Duration(seconds: 0)),
          VolumeFadeStep(volume: 0.5, at: Duration(seconds: 30)),
          VolumeFadeStep(volume: 1.0, at: Duration(minutes: 1)),
        ],
      ),
```

**Time Handling**: Always pass **local DateTime** to `schedule()`. The plugin automatically converts to UTC internally (`scheduledTimeUtcMs`). The `scheduledTimeLocalIso` field in AlarmModel is for UI display.

### Automatic snooze

```dart
await AlarmPlus.schedule(
  id: 'wake_up',
  time: alarmTime,
  notificationSettings: const AlarmNotificationSettings(
    title: 'Wake Up!',
    ringDuration: Duration(minutes: 5),
  ),
);
```

If nobody reacts for 5 minutes, the alarm snoozes for 10 minutes and rings again. This goes on until someone stops it. Without a `ringDuration` it rings until someone reacts. Set `snoozeDuration` for another pause; the snooze button in the notification uses it too.

- **Android**: the next ring is booked as soon as the alarm starts, so it also comes if the app is killed while it rings. Without the exact-alarm permission it can't be booked, and the alarm rings on. If a second alarm starts to ring, the first one snoozes.
- **iOS**: works only while the app is running. iOS has no way to end an alarm of an app that is suspended or closed, so there it rings until the user stops it.

Your app gets a `snoozed` event, for example to close its ring screen.

### Preview (Android)

```dart
final hasStarted = await AlarmPlus.startPreview(
  duration: const Duration(seconds: 10),
  notificationSettings: settings, // the ones of your alarm
);
await AlarmPlus.stopPreview(); // to end it earlier
```

Plays the sound, volume and vibration for a settings screen, without an alarm or a notification. It doesn't start while an alarm is ringing, and a real alarm ends it. Call `stopPreview()` when your app goes to the background.

### Alarm at a time of day

```dart
await AlarmPlus.scheduleAtTimeOfDay(
  id: 'gym',
  hour: 7,
  minute: 30,
  weekdays: {DateTime.monday, DateTime.friday}, // leave out to ring once
  notificationSettings: const AlarmNotificationSettings(title: 'Gym'),
);
```

The repeat is handled natively, so it goes on when the app is never opened. The alarm keeps its local time when the time zone or daylight saving changes. `stop()` and `snooze()` leave the repeat in place; `cancel()` and `delete()` end it.

### Trigger now

Rings at once and needs no exact-alarm permission. `data['id']` becomes the alarm's id; without it, the plugin makes one up.

```dart
await AlarmPlus.triggerNow(
  data: {'id': 'quick_alarm', 'source': 'debug'},
  notificationSettings: const AlarmNotificationSettings(
    title: 'Instant Alarm',
    body: 'Triggered immediately.',
  ),
);
```

### Listen for events

The `events` stream emits `AlarmEvent` objects with detailed metadata. Full event map structure:

```dart
final sub = AlarmPlus.events.listen((event) {
  event.type;             // "triggered" | "stopped" | "snoozed" | "error" | "permissionChanged"
  event.id;               // alarm ID (null for permissionChanged)
  event.alarm;            // full AlarmModel (null for permissionChanged)
  event.errorCode;        // for error type only
  event.errorMessage;     // for error type only
  event.meta;             // type-specific metadata (see below)
});
```

**Event Types & Metadata**:

- `triggered`: Alarm fired. `meta = {"driftMs": <ms delay from scheduled time>}` — use `driftMs` to monitor scheduling accuracy.
- `stopped`: User dismissed alarm. `meta = {}`
- `snoozed`: The user snoozed the alarm, or it snoozed itself after its `ringDuration`. `meta = {"minutes": <snooze duration>}`
- `error`: On Android, an alarm failed to ring. On iOS, scheduling failed. Contains `errorCode` and `errorMessage`.
- `permissionChanged`: Sent when `requestPermissions()` is done, not when the user changes a permission in Settings. `meta` is the new status on iOS and `{"before": <status>, "after": <status>}` on Android.

**Error Handling Example**:

If an alarm can't be scheduled, the call itself throws. Problems that come up later arrive as `error` events:

```dart
try {
  await AlarmPlus.schedule(id: 'wake_up', time: alarmTime);
} on PlatformException catch (error) {
  print("Not scheduled: ${error.code} - ${error.message}");
}

final sub = AlarmPlus.events.listen((event) {
  if (event.type == "error") {
    print("Alarm ${event.id} failed: ${event.errorCode} - ${event.errorMessage}");
    // Log, retry, or show user dialog
  }
});
```

### Inspect and control alarms

```dart
final alarms = await AlarmPlus.getAll();
await AlarmPlus.snooze('wake_up', 5);
await AlarmPlus.stop();
await AlarmPlus.cancel('wake_up');
await AlarmPlus.delete('wake_up');
```

### Background Notification Responses

**On Android**, when users tap stop/snooze on an alarm notification **while the app is in the background or killed**, the callback function runs in a **separate Dart isolate**. The buttons work without it. The snooze button waits for the alarm's `snoozeDuration`, or 10 minutes.

**On iOS 15-25** there is no background isolate: `onDidReceiveNotificationResponse` gets the response, after the next start if the app wasn't running. **On iOS 26+** neither callback is called, so listen to `events` instead.

```dart
@pragma('vm:entry-point')
void receiveBackgroundNotification(NotificationResponse notificationResponse) {
  // This runs in a SEPARATE isolate, not your main app isolate
  // Main app state (shared variables, singletons) is NOT accessible here
  // Only use this to log, update persistence, or call MethodChannel
  
  print(notificationResponse.isStop ? "Stop tapped" : "Snooze tapped");
}
```

**Key Constraints**:
- Do NOT rely on static variables or singletons from main app
- Do NOT modify UI
- Do use MethodChannel if you need data from main isolate
- Do use top-level functions only — lambda closures won't be compiled as background entry points
- Always include `@pragma('vm:entry-point')` above the function declaration

## `AlarmModel`

Represents the full state of a scheduled or triggered alarm.

**Fields**:

- `id` (String): Unique identifier for the alarm
- `scheduledTimeUtcMs` (int): Scheduled trigger time as milliseconds since epoch (UTC). Always in UTC; convert to local time for display.
- `scheduledTimeLocalIso` (String): ISO8601 local time string for UI display (e.g., "2026-05-18T07:30:00.000")
- `payloadJson` (String?): App-specific JSON data passed to callback
- `status` (String): Current state: `scheduled|triggered|snoozed|stopped|canceled|error`
- `createdAtMs`, `updatedAtMs` (int): Record creation/update timestamps
- `lastTriggeredAtMs` (int?): When the alarm actually fired (may differ from scheduled time)
- `lastDriftMs` (int?): **Drift tracking** — difference in milliseconds: `(lastTriggeredAtMs - scheduledTimeUtcMs)`. Use to monitor scheduler accuracy. Positive = late, negative = early.
- `retryCount` (int): Number of retry attempts (Android only). An alarm that fails to ring is tried again after 15 seconds and once more after 60 seconds.
- `nextRetryAtMs` (int?): Timestamp of next retry attempt (if applicable)
- `platformMeta` (Map): Platform-specific runtime metadata (e.g., Android notification ID, iOS notification request ID)

**Usage Example** (check drift):

```dart
for (final alarm in await AlarmPlus.getAll()) {
  final driftMs = alarm.lastDriftMs;
  if (driftMs != null) {
    print("${alarm.id} rang ${driftMs.abs()}ms ${driftMs < 0 ? 'early' : 'late'}");
  }
}
```

## Reliability Notes

Android path is reliability-first:

- exact alarm scheduling with `setAlarmClock`, which Doze doesn't delay
- receiver -> immediate foreground service handoff
- wake-lock-backed playback
- persisted alarm state transitions
- boot/package/time-change reschedule, and again when the app starts after a force stop
- trigger drift metrics persisted in model
- bounded retry metadata (`retryCount`, `nextRetryAtMs`)

iOS uses a versioned approach:

- **iOS 26+**: Native AlarmKit schedules the system-managed alarm UI, sound, and lifecycle. AlarmKit works through Focus and Silent mode without a Flutter dependency.
- **iOS 15-25**: Local notifications and the existing best-effort AVAudioPlayer path remain the fallback.
- The Dart `snooze()` API reschedules the current alarm. On iOS 26+ the system alarm only has a Stop button, so offer snooze in your app; no countdown widget extension is required.

## Troubleshooting

- If alarms are late or missing on some Android phones: see [Phones that stop apps in the background](#phones-that-stop-apps-in-the-background).
- If an Android alarm rings silently: check the alarm volume, and whether Do Not Disturb allows alarms.
- If scheduling fails on Android: check `getPermissionStatus().exactAlarmsGranted`.
- If full-screen doesn’t appear on Android 14+: check `fullScreenIntentGranted` and open settings via `requestPermissions()`. While the phone is unlocked and in use, Android shows a notification instead.
- If iOS 26+ alarms fail: verify `NSAlarmKitUsageDescription`, AlarmKit authorization (Settings > Apps > your app > Alarms) and Xcode 26+.
- If iOS 15-25 alarms do not alert: verify notification authorization and system notification settings.

## Example

`example/` includes a runnable app for:

- schedule
- trigger now
- snooze
- stop
- cancel
- permissions/status
- event stream logs
- launch-alarm handoff

---
### References and Learnings
#### 1) `alarm`
Source: [pub.dev/packages/alarm](https://pub.dev/packages/alarm)
#### 2) `flutter_local_notifications`
Source: [pub.dev/packages/flutter_local_notifications](https://pub.dev/packages/flutter_local_notifications)

---

* _Appreciate my work? Show some ❤️ and star the repo to support this package._

* For more information about the properties, look at the [API reference](https://pub.dev/documentation/alarm_plus/latest/).
