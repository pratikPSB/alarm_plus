import Foundation
import Flutter
import SwiftUI

#if canImport(AlarmKit)
import ActivityKit
import AlarmKit
#endif

final class PluginAlarmManager: NotificationServiceDelegate {
    private let store: AlarmStore
    private let notificationService: NotificationService
    private let audioService: AudioService
    private let assetResolver: AssetResolver
    private var ringTimers: [String: Timer] = [:]

    var eventSink: FlutterEventSink?
    var methodChannel: FlutterMethodChannel?

#if canImport(AlarmKit)
    private var alarmKitTask: Task<Void, Never>?
#endif

    init(registrar: FlutterPluginRegistrar) {
        store = AlarmStore()
        assetResolver = AssetResolver(registrar: registrar)
        audioService = AudioService(assetResolver: assetResolver)
        notificationService = NotificationService(assetResolver: assetResolver)
        notificationService.delegate = self

#if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            startAlarmKitUpdates()
        }
#endif
    }

    deinit {
#if canImport(AlarmKit)
        alarmKitTask?.cancel()
#endif
    }

    // MARK: - API handlers

    func triggerNow(
        data: [String: Any],
        settings: [String: Any]?,
        result: @escaping FlutterResult
    ) {
        // AlarmKit rejects a fire date in the past. One second remains effectively
        // immediate while giving the system time to register the alarm.
        let fireDate = Date().addingTimeInterval(1)
        let id = (data["id"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            ?? "trigger_\(UUID().uuidString)"
        let record = makeRecord(
            id: id,
            scheduledTimeUtcMs: millis(from: fireDate),
            payloadJson: jsonString(data),
            settings: settings
        )

        schedule(record: record, fireDate: fireDate, result: result)
    }

    func schedule(args: [String: Any], result: @escaping FlutterResult) {
        guard
            let id = args["id"] as? String,
            !id.isEmpty,
            let timeUtcMs = args["timeUtcMs"] as? NSNumber
        else {
            result(FlutterError(code: "ERR_INVALID_ARGS", message: "Missing id/time", details: nil))
            return
        }

        let scheduledTimeUtcMs = timeUtcMs.int64Value
        let record = makeRecord(
            id: id,
            scheduledTimeUtcMs: scheduledTimeUtcMs,
            scheduledTimeLocalIso: args["timeLocalIso"] as? String,
            payloadJson: jsonString(args["data"] as? [String: Any] ?? [:]),
            settings: args["notificationSettings"] as? [String: Any]
        )
        let fireDate = Date(timeIntervalSince1970: TimeInterval(scheduledTimeUtcMs) / 1000)

        schedule(record: record, fireDate: fireDate, result: result)
    }

    func scheduleAtTimeOfDay(args: [String: Any], result: @escaping FlutterResult) {
        guard
            let id = args["id"] as? String,
            !id.isEmpty,
            let timeOfDay = AlarmTimeOfDay(map: args),
            let fireDate = timeOfDay.nextFireDate()
        else {
            result(FlutterError(code: "ERR_INVALID_ARGS", message: "Missing or invalid id/hour/minute/weekdays", details: nil))
            return
        }

        let record = makeRecord(
            id: id,
            scheduledTimeUtcMs: millis(from: fireDate),
            payloadJson: jsonString(args["data"] as? [String: Any] ?? [:]),
            settings: args["notificationSettings"] as? [String: Any],
            timeOfDay: timeOfDay
        )
        schedule(record: record, fireDate: fireDate, result: result)
    }

    func cancel(id: String, result: @escaping FlutterResult) {
        let record = store.getRecord(for: id)

#if canImport(AlarmKit)
        if #available(iOS 26.0, *), let record {
            cancelInAlarmKit(record)
        }
#endif

        audioService.cancelAudioTimer(id: id)
        notificationService.cancelNotification(for: id)
        if var record {
            record.status = "canceled"
            record.updatedAtMs = currentTimeMillis()
            store.upsertRecord(record)
        }
        result(nil)
    }

    func delete(id: String, result: @escaping FlutterResult) {
        let record = store.getRecord(for: id)

#if canImport(AlarmKit)
        if #available(iOS 26.0, *), let record {
            cancelInAlarmKit(record)
        }
#endif

        audioService.cancelAudioTimer(id: id)
        audioService.stopRinging(id: id)
        notificationService.cancelNotification(for: id)
        store.deleteRecord(for: id)
        result(nil)
    }

    func stop(result: @escaping FlutterResult) {
        var allRecords = store.loadAll()
        let ringingRecords = allRecords.values.filter { $0.status == "triggered" }

        for var record in ringingRecords {
            let id = record.id
            record.status = "stopped"
            record.updatedAtMs = currentTimeMillis()
            allRecords[id] = withNextOccurrence(record)
            store.clearLaunchAlarmId(id)
            emitEvent(AlarmEvent(type: "stopped", id: id, alarm: record))
        }

        store.saveAll(allRecords)
#if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            ringingRecords.forEach(stopInAlarmKit)
        }
#endif
        audioService.stopRinging()
        notificationService.removeAllDelivered()
        if !usesAlarmKit {
            for record in ringingRecords {
                audioService.cancelAudioTimer(id: record.id)
                notificationService.cancelSnooze(for: record.id)
            }
            ringingRecords
                .compactMap { allRecords[$0.id] }
                .filter { $0.status == "scheduled" }
                .forEach(scheduleAudioTimer)
        }
        result(nil)
    }

    func snooze(id: String, minutes: Int, result: @escaping FlutterResult) {
        guard var record = store.getRecord(for: id) else {
            result(FlutterError(code: "ERR_ALARM_NOT_FOUND", message: "Alarm not found", details: nil))
            return
        }

        store.clearLaunchAlarmId(id)
        let snoozeMinutes = max(minutes, 1)
        let nextTime = currentTimeMillis() + Int64(snoozeMinutes) * 60_000
        record.scheduledTimeUtcMs = nextTime
        record.scheduledTimeLocalIso = isoFromMillis(nextTime)
        record.status = "snoozed"
        record.updatedAtMs = currentTimeMillis()
        record.platformMeta["snoozeMinutes"] = snoozeMinutes
        let fireDate = Date(timeIntervalSince1970: TimeInterval(nextTime) / 1000)
        store.upsertRecord(record)

#if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            Task { [weak self] in
                guard let self else { return }
                self.stopInAlarmKit(record)

                do {
                    let scheduledRecord = try await self.snoozeWithAlarmKit(
                        record: record,
                        fireDate: fireDate
                    )
                    self.audioService.stopRinging()
                    self.emitEvent(
                        AlarmEvent(
                            type: "snoozed",
                            id: id,
                            alarm: scheduledRecord,
                            meta: ["minutes": snoozeMinutes]
                        )
                    )
                    result(nil)
                } catch {
                    self.reportScheduleFailure(record: record, error: error, result: result)
                }
            }
            return
        }
#endif

        notificationService.scheduleNotification(record: record, fireDate: fireDate) { [weak self] error in
            if let error {
                self?.reportLegacyScheduleFailure(record: record, error: error)
            }
        }
        audioService.stopRinging()
        scheduleAudioTimer(for: record)
        emitEvent(AlarmEvent(type: "snoozed", id: id, alarm: record, meta: ["minutes": snoozeMinutes]))
        result(nil)
    }

    func getAll(result: @escaping FlutterResult) {
#if canImport(AlarmKit)
        if #available(iOS 26.0, *), let alarms = try? AlarmKit.AlarmManager.shared.alarms {
            alarms.forEach(syncAlarmKitState)
            markFinishedAlarms(in: alarms)
        }
#endif
        if !usesAlarmKit {
            for var record in store.loadAll().values
            where record.status == "triggered" && !audioService.isRinging(id: record.id) {
                record.status = "error"
                store.upsertRecord(withNextOccurrence(record))
            }
        }

        let nowMs = currentTimeMillis()
        let records = store.loadAll().values
            .map { record in
                let isOutdated = ["scheduled", "snoozed"].contains(record.status)
                    && record.scheduledTimeUtcMs < nowMs
                return (isOutdated ? withNextOccurrence(record) : record).toMap()
            }
            .sorted {
                ($0["scheduledTimeUtcMs"] as? Int64 ?? 0)
                    < ($1["scheduledTimeUtcMs"] as? Int64 ?? 0)
            }
        result(records)
    }

    func getLaunchAlarm(result: @escaping FlutterResult) {
        guard let id = store.getLaunchAlarmId() else {
            result(nil)
            return
        }
        let record = store.getRecord(for: id)

#if canImport(AlarmKit)
        if #available(iOS 26.0, *),
           let record,
           let alarmID = alarmKitID(for: record),
           alertingAlarmKitIDs(for: record).isEmpty {
            markAlarmKitStopped(alarmID: alarmID)
            result(nil)
            return
        }
#endif

        result(record?.toMap())
    }

    func getPermissionStatus(result: @escaping FlutterResult) {
#if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            result(alarmKitPermissionStatus().toMap())
            return
        }
#endif

        notificationService.getPermissionStatus { status in
            result(status.toMap())
        }
    }

    func requestPermissions(result: @escaping FlutterResult) {
#if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            Task { [weak self] in
                guard let self else { return }
                do {
                    _ = try await AlarmKit.AlarmManager.shared.requestAuthorization()
                    let status = self.alarmKitPermissionStatus()
                    self.emitEvent(AlarmEvent(type: "permissionChanged", meta: status.toMap()))
                    result(status.toMap())
                } catch {
                    result(
                        FlutterError(
                            code: "ERR_PERMISSION_REQUEST_FAILED",
                            message: error.localizedDescription,
                            details: nil
                        )
                    )
                }
            }
            return
        }
#endif

        notificationService.requestPermissions { [weak self] status in
            self?.emitEvent(AlarmEvent(type: "permissionChanged", meta: status.toMap()))
            result(status.toMap())
        }
    }

    func getLastNotificationResponse(result: @escaping FlutterResult) {
        result(store.getPendingNotificationResponse())
    }

    // MARK: - NotificationServiceDelegate

    func onAlarmTriggered(id: String) {
        guard var record = store.getRecord(for: id), record.status != "canceled" else { return }
        // Both the notification and the audio timer report the alarm.
        if record.status == "triggered" && audioService.isRinging(id: id) { return }
        if let otherId = audioService.ringingId, otherId != id,
           store.getRecord(for: otherId)?.ringDuration != nil {
            finishUnanswered(id: otherId)
        }
        let now = currentTimeMillis()
        let drift = now - record.scheduledTimeUtcMs

        record.status = "triggered"
        record.updatedAtMs = now
        record.lastTriggeredAtMs = now
        record.lastDriftMs = drift
        store.upsertRecord(record)
        emitEvent(AlarmEvent(type: "triggered", id: id, alarm: record, meta: ["driftMs": drift]))

        audioService.startRinging(record: record)
        limitRinging(record)
    }

    func onNotificationResponse(alarmId: String, actionId: String?, payload: String?, type: Int) {
        store.setLaunchAlarmId(alarmId)

        let responseMap: [String: Any] = [
            "notificationId": alarmId.hashValue,
            "alarmId": alarmId,
            "actionId": actionId ?? "",
            "payload": payload ?? "",
            "notificationResponseType": type,
            "data": ["alarmId": alarmId]
        ]
        store.setPendingNotificationResponse(responseMap)
        runOnMain { [weak self] in
            self?.methodChannel?.invokeMethod("didReceiveNotificationResponse", arguments: responseMap)
        }

        if actionId == AlarmConstants.actionStopId {
            stop(result: { _ in })
        } else if actionId == AlarmConstants.actionSnoozeId {
            let minutes = store.getRecord(for: alarmId)?.snoozeMinutes
            snooze(id: alarmId, minutes: minutes ?? AlarmConstants.defaultSnoozeMinutes, result: { _ in })
        }
    }

    // MARK: - Shared scheduling

    private func makeRecord(
        id: String,
        scheduledTimeUtcMs: Int64,
        scheduledTimeLocalIso: String? = nil,
        payloadJson: String?,
        settings: [String: Any]?,
        timeOfDay: AlarmTimeOfDay? = nil
    ) -> AlarmRecord {
        let existing = store.getRecord(for: id)
        var platformMeta: [String: Any] = [:]
        if let alarmKitID = existing?.platformMeta["alarmKitId"] {
            platformMeta["alarmKitId"] = alarmKitID
        }
        if let settings {
            platformMeta["notificationSettings"] = settings
        }
        if let timeOfDay {
            platformMeta[AlarmTimeOfDay.metaKey] = timeOfDay.toMap()
        }

        return AlarmRecord(
            id: id,
            scheduledTimeUtcMs: scheduledTimeUtcMs,
            scheduledTimeLocalIso: scheduledTimeLocalIso ?? isoFromMillis(scheduledTimeUtcMs),
            payloadJson: payloadJson,
            status: "scheduled",
            createdAtMs: existing?.createdAtMs ?? currentTimeMillis(),
            platformMeta: platformMeta
        )
    }

    private func schedule(record: AlarmRecord, fireDate: Date, result: @escaping FlutterResult) {
#if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            Task { [weak self] in
                guard let self else { return }
                do {
                    try await self.scheduleWithAlarmKit(
                        record: record,
                        schedule: self.alarmKitSchedule(for: record, fireDate: fireDate)
                    )
                    result(nil)
                } catch {
                    self.reportScheduleFailure(record: record, error: error, result: result)
                }
            }
            return
        }
#endif

        audioService.cancelAudioTimer(id: record.id)
        notificationService.cancelNotification(for: record.id)
        store.upsertRecord(record)
        notificationService.scheduleNotification(
            record: record,
            fireDate: fireDate,
            timeOfDay: AlarmTimeOfDay(record: record)
        ) { [weak self] error in
            if let error {
                self?.reportLegacyScheduleFailure(record: record, error: error)
            }
        }
        scheduleAudioTimer(for: record)
        result(nil)
    }

    private func scheduleAudioTimer(for record: AlarmRecord) {
        let fireDate = Date(timeIntervalSince1970: TimeInterval(record.scheduledTimeUtcMs) / 1000)
        audioService.scheduleAudioTimer(id: record.id, fireDate: fireDate) { [weak self] in
            self?.onAlarmTriggered(id: record.id)
        }
    }

    private func limitRinging(_ record: AlarmRecord) {
        runOnMain { [weak self] in
            guard let self else { return }
            self.ringTimers.removeValue(forKey: record.id)?.invalidate()
            guard let duration = record.ringDuration else { return }
            self.ringTimers[record.id] = Timer.scheduledTimer(
                withTimeInterval: duration,
                repeats: false
            ) { [weak self] _ in
                self?.ringTimers.removeValue(forKey: record.id)
                self?.finishUnanswered(id: record.id)
            }
        }
    }

    private func finishUnanswered(id: String) {
        guard isRinging(id: id) else { return }
        // The app may have scheduled or canceled the same id again while it was ringing.
        if let record = store.getRecord(for: id), record.status == "triggered" {
            snooze(id: id, minutes: record.snoozeMinutes, result: { _ in })
        } else {
            audioService.stopRinging(id: id)
        }
    }

    private func isRinging(id: String) -> Bool {
#if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            guard
                let record = store.getRecord(for: id),
                let alarms = try? AlarmKit.AlarmManager.shared.alarms
            else { return false }
            let alarmIDs = alarmKitIDs(for: record)
            return alarms.contains { $0.state == .alerting && alarmIDs.contains($0.id) }
        }
#endif
        return audioService.isRinging(id: id)
    }

    private func withNextOccurrence(_ record: AlarmRecord) -> AlarmRecord {
        guard
            let timeOfDay = AlarmTimeOfDay(record: record),
            timeOfDay.repeats,
            let fireDate = timeOfDay.nextFireDate()
        else { return record }
        var record = record
        record.status = "scheduled"
        record.scheduledTimeUtcMs = millis(from: fireDate)
        record.scheduledTimeLocalIso = isoFromMillis(record.scheduledTimeUtcMs)
        return record
    }

    private func reportScheduleFailure(
        record: AlarmRecord,
        error: Error,
        result: @escaping FlutterResult
    ) {
        var errorRecord = record
        errorRecord.status = "error"
        errorRecord.updatedAtMs = currentTimeMillis()
        store.upsertRecord(errorRecord)
        emitEvent(
            AlarmEvent(
                type: "error",
                id: record.id,
                alarm: errorRecord,
                errorCode: "ERR_SCHEDULE_FAILED",
                errorMessage: error.localizedDescription
            )
        )
        result(
            FlutterError(
                code: "ERR_SCHEDULE_FAILED",
                message: error.localizedDescription,
                details: nil
            )
        )
    }

    private func reportLegacyScheduleFailure(record: AlarmRecord, error: Error) {
        var errorRecord = record
        errorRecord.status = "error"
        errorRecord.updatedAtMs = currentTimeMillis()
        store.upsertRecord(errorRecord)
        emitEvent(
            AlarmEvent(
                type: "error",
                id: record.id,
                alarm: errorRecord,
                errorCode: "ERR_SCHEDULE_FAILED",
                errorMessage: error.localizedDescription
            )
        )
    }

    // MARK: - AlarmKit (iOS 26+)

#if canImport(AlarmKit)
    @available(iOS 26.0, *)
    private func alarmKitSchedule(for record: AlarmRecord, fireDate: Date) -> AlarmKit.Alarm.Schedule {
        guard let timeOfDay = AlarmTimeOfDay(record: record) else { return .fixed(fireDate) }
        let weekdays: [Locale.Weekday] = [
            .monday, .tuesday, .wednesday, .thursday, .friday, .saturday, .sunday
        ]
        return .relative(
            .init(
                time: .init(hour: timeOfDay.hour, minute: timeOfDay.minute),
                repeats: timeOfDay.repeats ? .weekly(timeOfDay.weekdays.map { weekdays[$0 - 1] }) : .never
            )
        )
    }

    @available(iOS 26.0, *)
    @discardableResult
    private func scheduleWithAlarmKit(
        record: AlarmRecord,
        schedule: AlarmKit.Alarm.Schedule
    ) async throws -> AlarmRecord {
        try requireAlarmKitAuthorization()
        var record = record
        let alarmID = alarmKitID(for: record) ?? UUID()
        record.platformMeta["alarmKitId"] = alarmID.uuidString

        // Replacing an alarm ID must first remove its prior system schedule.
        if let stored = store.getRecord(for: record.id) {
            cancelInAlarmKit(stored)
        }
        store.upsertRecord(record)
        try await addToAlarmKit(id: alarmID, record: record, schedule: schedule)
        notificationService.cancelNotification(for: record.id)
        return record
    }

    @available(iOS 26.0, *)
    private func snoozeWithAlarmKit(record: AlarmRecord, fireDate: Date) async throws -> AlarmRecord {
        guard AlarmTimeOfDay(record: record)?.repeats == true else {
            return try await scheduleWithAlarmKit(record: record, schedule: .fixed(fireDate))
        }
        try requireAlarmKitAuthorization()
        var record = record
        let snoozeID = alarmKitID(for: record, key: "alarmKitSnoozeId") ?? UUID()
        record.platformMeta["alarmKitSnoozeId"] = snoozeID.uuidString
        store.upsertRecord(record)
        try? AlarmKit.AlarmManager.shared.cancel(id: snoozeID)
        try await addToAlarmKit(id: snoozeID, record: record, schedule: .fixed(fireDate))
        return record
    }

    @available(iOS 26.0, *)
    private func addToAlarmKit(
        id alarmID: UUID,
        record: AlarmRecord,
        schedule: AlarmKit.Alarm.Schedule
    ) async throws {
        let settings = record.platformMeta["notificationSettings"] as? [String: Any]
        let title = settings?["title"] as? String ?? "Alarm"
        let alert: AlarmKit.AlarmPresentation.Alert
        if #available(iOS 26.1, *) {
            alert = AlarmKit.AlarmPresentation.Alert(
                title: LocalizedStringResource(stringLiteral: title)
            )
        } else {
            alert = AlarmKit.AlarmPresentation.Alert(
                title: LocalizedStringResource(stringLiteral: title),
                stopButton: AlarmKit.AlarmButton(
                    text: "Stop",
                    textColor: .white,
                    systemImageName: "stop.fill"
                )
            )
        }
        let attributes = AlarmKit.AlarmAttributes<AlarmKitMetadata>(
            presentation: AlarmKit.AlarmPresentation(alert: alert),
            metadata: AlarmKitMetadata(alarmID: record.id),
            tintColor: .blue
        )
        let configuration = AlarmKit.AlarmManager.AlarmConfiguration<AlarmKitMetadata>.alarm(
            schedule: schedule,
            attributes: attributes,
            sound: alarmKitSound(from: settings)
        )

        _ = try await AlarmKit.AlarmManager.shared.schedule(
            id: alarmID,
            configuration: configuration
        )

        // The app may have deleted, canceled or replaced it in the meantime.
        let stored = store.getRecord(for: record.id)
        let isCurrent = stored.map { $0.status != "canceled" && alarmKitIDs(for: $0).contains(alarmID) }
        if isCurrent != true {
            try? AlarmKit.AlarmManager.shared.cancel(id: alarmID)
        }
    }

    @available(iOS 26.0, *)
    private func requireAlarmKitAuthorization() throws {
        guard AlarmKit.AlarmManager.shared.authorizationState == .authorized else {
            throw AlarmKitSchedulingError.notAuthorized
        }
    }

    @available(iOS 26.0, *)
    private func cancelInAlarmKit(_ record: AlarmRecord) {
        for alarmID in alarmKitIDs(for: record) {
            try? AlarmKit.AlarmManager.shared.cancel(id: alarmID)
        }
    }

    @available(iOS 26.0, *)
    private func stopInAlarmKit(_ record: AlarmRecord) {
        for alarmID in alertingAlarmKitIDs(for: record) {
            try? AlarmKit.AlarmManager.shared.stop(id: alarmID)
        }
    }

    @available(iOS 26.0, *)
    private func alarmKitSound(from settings: [String: Any]?) -> ActivityKit.AlertConfiguration.AlertSound {
        guard
            let soundAsset = settings?["soundAsset"] as? String,
            let soundName = assetResolver.resolveSoundAsset(soundAsset)
        else {
            return .default
        }
        return .named(soundName)
    }

    @available(iOS 26.0, *)
    private func startAlarmKitUpdates() {
        alarmKitTask = Task { [weak self] in
            var previousStates: [UUID: AlarmKit.Alarm.State] = [:]

            for await alarms in AlarmKit.AlarmManager.shared.alarmUpdates {
                guard let self, !Task.isCancelled else { break }
                let currentIDs = Set(alarms.map(\.id))

                for (alarmID, state) in previousStates where !currentIDs.contains(alarmID) {
                    if state == .alerting {
                        self.markAlarmKitStopped(alarmID: alarmID)
                    }
                }

                for alarm in alarms {
                    self.syncAlarmKitState(alarm)
                }
                self.markFinishedAlarms(in: alarms)
                previousStates = Dictionary(uniqueKeysWithValues: alarms.map { ($0.id, $0.state) })
            }
        }
    }

    @available(iOS 26.0, *)
    private func syncAlarmKitState(_ alarm: AlarmKit.Alarm) {
        guard var record = record(forAlarmKitID: alarm.id) else { return }

        switch alarm.state {
        case .alerting:
            guard record.status != "triggered" else { return }
            let now = currentTimeMillis()
            if alarm.id == alarmKitID(for: record),
               let timeOfDay = AlarmTimeOfDay(record: record),
               record.status == "scheduled" || timeOfDay.repeats,
               let fireDate = timeOfDay.latestFireDate(before: Date().addingTimeInterval(60)) {
                record.scheduledTimeUtcMs = millis(from: fireDate)
                record.scheduledTimeLocalIso = isoFromMillis(record.scheduledTimeUtcMs)
            }
            let drift = now - record.scheduledTimeUtcMs
            record.status = "triggered"
            record.updatedAtMs = now
            record.lastTriggeredAtMs = now
            record.lastDriftMs = drift
            store.upsertRecord(record)
            store.setLaunchAlarmId(record.id)
            limitRinging(record)
            emitEvent(
                AlarmEvent(
                    type: "triggered",
                    id: record.id,
                    alarm: record,
                    meta: ["driftMs": drift]
                )
            )
        case .scheduled, .countdown, .paused:
            break
        @unknown default:
            break
        }
    }

    // The system can stop an alarm while the app isn't running.
    @available(iOS 26.0, *)
    private func markFinishedAlarms(in alarms: [AlarmKit.Alarm]) {
        let alertingIDs = Set(alarms.filter { $0.state == .alerting }.map(\.id))
        for record in store.loadAll().values where record.status == "triggered" {
            let alarmIDs = alarmKitIDs(for: record)
            if alertingIDs.isDisjoint(with: alarmIDs), let alarmID = alarmIDs.first {
                markAlarmKitStopped(alarmID: alarmID)
            }
        }
    }

    @available(iOS 26.0, *)
    private func alertingAlarmKitIDs(for record: AlarmRecord) -> [UUID] {
        let alarmIDs = alarmKitIDs(for: record)
        guard let alarms = try? AlarmKit.AlarmManager.shared.alarms else { return alarmIDs }
        return alarmIDs.filter { id in alarms.contains { $0.id == id && $0.state == .alerting } }
    }

    @available(iOS 26.0, *)
    private func markAlarmKitStopped(alarmID: UUID) {
        guard var record = record(forAlarmKitID: alarmID), record.status == "triggered" else {
            return
        }
        record.status = "stopped"
        record.updatedAtMs = currentTimeMillis()
        store.upsertRecord(withNextOccurrence(record))
        store.clearLaunchAlarmId(record.id)
        emitEvent(AlarmEvent(type: "stopped", id: record.id, alarm: record))
    }

    @available(iOS 26.0, *)
    private func alarmKitPermissionStatus() -> PermissionStatus {
        let authorization = AlarmKit.AlarmManager.shared.authorizationState
        return PermissionStatus(
            notificationsGranted: authorization == .authorized,
            criticalAlertsEligible: false,
            platformMeta: ["alarmKitAuthorization": alarmKitAuthorizationName(authorization)]
        )
    }

    @available(iOS 26.0, *)
    private func alarmKitAuthorizationName(_ authorization: AlarmKit.AlarmManager.AuthorizationState) -> String {
        switch authorization {
        case .authorized:
            return "authorized"
        case .denied:
            return "denied"
        case .notDetermined:
            return "notDetermined"
        @unknown default:
            return "unknown"
        }
    }

    @available(iOS 26.0, *)
    private func alarmKitID(for record: AlarmRecord, key: String = "alarmKitId") -> UUID? {
        guard let value = record.platformMeta[key] as? String else { return nil }
        return UUID(uuidString: value)
    }

    @available(iOS 26.0, *)
    private func alarmKitIDs(for record: AlarmRecord) -> [UUID] {
        ["alarmKitId", "alarmKitSnoozeId"].compactMap { alarmKitID(for: record, key: $0) }
    }

    @available(iOS 26.0, *)
    private func record(forAlarmKitID alarmID: UUID) -> AlarmRecord? {
        store.loadAll().values.first { alarmKitIDs(for: $0).contains(alarmID) }
    }
#endif

    // MARK: - Helpers

    private var usesAlarmKit: Bool {
#if canImport(AlarmKit)
        if #available(iOS 26.0, *) { return true }
#endif
        return false
    }

    private func emitEvent(_ event: AlarmEvent) {
        let payload = event.toMap()
        runOnMain { [weak self] in
            self?.eventSink?(payload)
        }
    }

    private func currentTimeMillis() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000)
    }

    private func millis(from date: Date) -> Int64 {
        Int64((date.timeIntervalSince1970 * 1000).rounded())
    }

    private func isoFromMillis(_ millis: Int64) -> String {
        let date = Date(timeIntervalSince1970: TimeInterval(millis) / 1000)
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.string(from: date)
    }

    private func jsonString(_ map: [String: Any]) -> String? {
        guard JSONSerialization.isValidJSONObject(map) else { return nil }
        let data = try? JSONSerialization.data(withJSONObject: map, options: [])
        return data.flatMap { String(data: $0, encoding: .utf8) }
    }
}

#if canImport(AlarmKit)
private enum AlarmKitSchedulingError: LocalizedError {
    case notAuthorized

    var errorDescription: String? {
        switch self {
        case .notAuthorized:
            return "AlarmKit permission has not been granted"
        }
    }
}
#endif
