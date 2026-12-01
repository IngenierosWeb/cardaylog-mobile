import Foundation

struct GarageVehicle: Codable, Identifiable {
    let id: UUID
    let name: String
    var vin: String?

    static func normalizedVIN(_ input: String) -> String? {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard value.range(of: "^[A-HJ-NPR-Z0-9]{17}$", options: .regularExpression) != nil else { return nil }
        return value
    }
}

struct Journey: Codable, Identifiable {
    let id: UUID
    let vehicleID: UUID
    let started: Date
    var ended: Date?
    var lastReading: Date?
    var lastSpeed: Double?
    var distanceKm: Double = 0
    var samples = 0
    var interrupted = false

    mutating func record(speed: Double, at date: Date) {
        guard ended == nil, (0...255).contains(speed), date >= started else { return }
        if let lastReading, let lastSpeed {
            let seconds = date.timeIntervalSince(lastReading)
            guard seconds > 0 else { return }
            if seconds <= 5 { distanceKm += (speed + lastSpeed) * 0.5 * seconds / 3600 }
        }
        lastSpeed = speed
        lastReading = date
        samples += 1
    }
}

enum OBDReading {
    static func speed(in response: String) -> Double? {
        // With headers off, an ECU returns 41 0D followed by one speed byte.
        for line in response.uppercased().components(separatedBy: .newlines) {
            let bytes = line.filter { !$0.isWhitespace && $0 != ">" }
            if bytes.count == 6, bytes.hasPrefix("410D"), let speed = UInt8(bytes.suffix(2), radix: 16) {
                return Double(speed)
            }
        }
        return nil
    }
}
