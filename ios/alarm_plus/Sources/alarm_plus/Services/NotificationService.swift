import Foundation
import UserNotifications

protocol NotificationServiceDelegate: AnyObject {
    func onAlarmTriggered(id: String)
    func onNotificationResponse(alarmId: String, actionId: String?, payload: String?, type: Int)
}

class NotificationService: NSObject, UNUserNotificationCenterDelegate {
    private let notificationCenter = UNUserNotificationCenter.current()
    private weak var assetResolver: AssetResolver?
    weak var delegate: NotificationServiceDelegate?
    private weak var previousDelegate: UNUserNotificationCenterDelegate?

    init(assetResolver: AssetResolver?) {
        self.assetResolver = assetResolver
        super.init()
        self.previousDelegate = notificationCenter.delegate
        notificationCenter.delegate = self
    }

    func requestPermissions(completion: @escaping (PermissionStatus) -> Void) {
        notificationCenter.requestAuthorization(options: [.alert, .badge, .sound, .criticalAlert]) { _, _ in
            self.getPermissionStatus(completion: completion)
        }
    }

    func getPermissionStatus(completion: @escaping (PermissionStatus) -> Void) {
        notificationCenter.getNotificationSettings { settings in
            completion(PermissionStatus(settings: settings))
        }
    }

    func scheduleNotification(
        record: AlarmRecord,
        fireDate: Date,
        timeOfDay: AlarmTimeOfDay? = nil,
        completion: @escaping (Error?) -> Void
    ) {
        let content = UNMutableNotificationContent()
        let ns = record.platformMeta["notificationSettings"] as? [String: Any]
        
        content.title = ns?["title"] as? String ?? "Alarm"
        content.body = ns?["body"] as? String ?? "Alarm is ringing"
        content.interruptionLevel = .timeSensitive
        
        if let soundAsset = ns?["soundAsset"] as? String,
           let soundName = assetResolver?.resolveSoundAsset(soundAsset) {
            content.sound = UNNotificationSound(named: UNNotificationSoundName(soundName))
        } else {
            content.sound = UNNotificationSound.default
        }
        
        let stopText = ns?["stopButtonText"] as? String ?? "Stop"
        let snoozeText = ns?["snoozeButtonText"] as? String ?? "Snooze"
        let stopAction = UNNotificationAction(identifier: AlarmConstants.actionStopId, title: stopText, options: [.foreground])
        let snoozeAction = UNNotificationAction(identifier: AlarmConstants.actionSnoozeId, title: snoozeText, options: [.foreground])
        let categoryId = "\(AlarmConstants.notificationCategoryId)_\(record.id)"
        let category = UNNotificationCategory(identifier: categoryId, actions: [stopAction, snoozeAction], intentIdentifiers: [], options: [.customDismissAction])
        
        notificationCenter.getNotificationCategories { categories in
            var newCategories = categories.filter { $0.identifier != categoryId }
            newCategories.insert(category)
            self.notificationCenter.setNotificationCategories(newCategories)
        }

        content.categoryIdentifier = categoryId
        let bookingId = UUID().uuidString
        content.userInfo = [
            AlarmConstants.userInfoAlarmIdKey: record.id,
            AlarmConstants.userInfoPayloadJsonKey: record.payloadJson ?? "",
            AlarmConstants.userInfoBookingIdKey: bookingId
        ]

        let add = { (attachment: UNNotificationAttachment?) in
            let fireComponents = timeOfDay?.dateComponents
                ?? [Calendar.current.dateComponents([.year, .month, .day, .hour, .minute, .second], from: fireDate)]
            // iOS moves the image file, so only one request can use it.
            if let attachment = attachment, fireComponents.count == 1 { content.attachments = [attachment] }
            // A calendar trigger whose second has passed never fires.
            let isDue = timeOfDay == nil && fireDate.timeIntervalSinceNow < 2
            for components in fireComponents {
                let trigger: UNNotificationTrigger = isDue
                    ? UNTimeIntervalNotificationTrigger(timeInterval: 1, repeats: false)
                    : UNCalendarNotificationTrigger(dateMatching: components, repeats: timeOfDay?.repeats ?? false)
                let request = UNNotificationRequest(
                    identifier: self.notificationId(for: record.id, weekday: components.weekday),
                    content: content,
                    trigger: trigger
                )
                self.notificationCenter.add(request, withCompletionHandler: completion)
            }
        }

        let localImage = ["bigPictureAsset", "largeIconAsset"].lazy
            .compactMap { ns?[$0] as? String }
            .compactMap { self.assetResolver?.resolveImageAsset($0) }
            .first
        add(localImage)
        guard localImage == nil, timeOfDay?.dateComponents.count ?? 1 == 1 else { return }

        // The alarm is booked first, so a slow download can't delay it or bring it back.
        resolveRemoteImage(["bigPictureUrl", "largeIconUrl"].compactMap { ns?[$0] as? String }) { attachment in
            self.notificationCenter.getPendingNotificationRequests { requests in
                let isWaiting = requests.contains {
                    $0.content.userInfo[AlarmConstants.userInfoBookingIdKey] as? String == bookingId
                }
                guard isWaiting, timeOfDay != nil || fireDate.timeIntervalSinceNow > 2 else { return }
                add(attachment)
            }
        }
    }

    private func resolveRemoteImage(
        _ urls: [String],
        completion: @escaping (UNNotificationAttachment) -> Void
    ) {
        guard let url = urls.first else { return }
        assetResolver?.resolveImageUrl(url) { attachment in
            if let attachment {
                completion(attachment)
            } else {
                self.resolveRemoteImage(Array(urls.dropFirst()), completion: completion)
            }
        }
    }

    func cancelNotification(for id: String) {
        let weekdays: [Int?] = [nil] + Array(1...7)
        notificationCenter.removePendingNotificationRequests(
            withIdentifiers: weekdays.map { notificationId(for: id, weekday: $0) }
        )
    }

    // A repeating alarm keeps its weekly requests.
    func cancelSnooze(for id: String) {
        notificationCenter.removePendingNotificationRequests(withIdentifiers: [notificationId(for: id)])
    }

    func removeAllDelivered() {
        notificationCenter.removeAllDeliveredNotifications()
    }

    private func notificationId(for id: String, weekday: Int? = nil) -> String {
        let suffix = weekday.map { "_weekday_\($0)" } ?? ""
        return "alarm_plus_\(id)\(suffix)"
    }

    // MARK: - UNUserNotificationCenterDelegate
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification, withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        if let id = notification.request.content.userInfo[AlarmConstants.userInfoAlarmIdKey] as? String {
            delegate?.onAlarmTriggered(id: id)
        }
        if let previous = previousDelegate, previous.responds(to: #selector(UNUserNotificationCenterDelegate.userNotificationCenter(_:willPresent:withCompletionHandler:))) {
            previous.userNotificationCenter?(center, willPresent: notification) { options in
                completionHandler(options.union([.banner, .sound, .list]))
            }
        } else {
            completionHandler([.banner, .sound, .list])
        }
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse, withCompletionHandler completionHandler: @escaping () -> Void) {
        let userInfo = response.notification.request.content.userInfo
        if let id = userInfo[AlarmConstants.userInfoAlarmIdKey] as? String {
            delegate?.onAlarmTriggered(id: id)
            let type = response.actionIdentifier == UNNotificationDefaultActionIdentifier ? 0 : 1
            delegate?.onNotificationResponse(alarmId: id, actionId: response.actionIdentifier, payload: userInfo[AlarmConstants.userInfoPayloadJsonKey] as? String, type: type)
        }
        if let previous = previousDelegate, previous.responds(to: #selector(UNUserNotificationCenterDelegate.userNotificationCenter(_:didReceive:withCompletionHandler:))) {
            previous.userNotificationCenter?(center, didReceive: response, withCompletionHandler: completionHandler)
        } else {
            completionHandler()
        }
    }
}
