import Foundation

struct AlarmTimeOfDay: Equatable {
    static let metaKey = "timeOfDay"

    let hour: Int
    let minute: Int
    let weekdays: [Int]

    var repeats: Bool { !weekdays.isEmpty }

    init?(map: [String: Any]?) {
        guard
            let hour = (map?["hour"] as? NSNumber)?.intValue, (0...23).contains(hour),
            let minute = (map?["minute"] as? NSNumber)?.intValue, (0...59).contains(minute)
        else { return nil }
        let weekdays = (map?["weekdays"] as? [NSNumber] ?? []).map(\.intValue)
        guard weekdays.allSatisfy({ (1...7).contains($0) }) else { return nil }
        self.hour = hour
        self.minute = minute
        self.weekdays = Set(weekdays).sorted()
    }

    init?(record: AlarmRecord) {
        self.init(map: record.platformMeta[Self.metaKey] as? [String: Any])
    }

    func toMap() -> [String: Any] {
        ["hour": hour, "minute": minute, "weekdays": weekdays]
    }

    var dateComponents: [DateComponents] {
        guard repeats else { return [DateComponents(hour: hour, minute: minute, second: 0)] }
        return weekdays.map {
            DateComponents(hour: hour, minute: minute, second: 0, weekday: $0 % 7 + 1)
        }
    }

    func nextFireDate(after date: Date = Date(), calendar: Calendar = .current) -> Date? {
        dateComponents
            .compactMap { calendar.nextDate(after: date, matching: $0, matchingPolicy: .nextTime) }
            .min()
    }

    func latestFireDate(before date: Date = Date(), calendar: Calendar = .current) -> Date? {
        dateComponents
            .compactMap {
                calendar.nextDate(
                    after: date,
                    matching: $0,
                    matchingPolicy: .nextTime,
                    direction: .backward
                )
            }
            .max()
    }
}
