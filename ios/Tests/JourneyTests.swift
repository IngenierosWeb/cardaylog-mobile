import XCTest
@testable import TravelCore

final class JourneyTests: XCTestCase {
    func testReadFrames() {
        XCTAssertEqual(OBDReading.speed(in: "010D\r41 0D 48\r>"), 72)
        XCTAssertEqual(OBDReading.speed(in: "410D00"), 0)
        XCTAssertNil(OBDReading.speed(in: "NO DATA"))
        XCTAssertNil(OBDReading.speed(in: "410DFFFF"))
    }
    func testDistanceSkipsGapsAndOldSamples() {
        let start = Date()
        var trip = Journey(id: UUID(), vehicleID: UUID(), started: start)
        for t in [0, 1, 21, 20, 22] { trip.record(speed: 72, at: start.addingTimeInterval(Double(t))) }
        XCTAssertEqual(trip.samples, 4)
        XCTAssertEqual(trip.distanceKm, 0.04, accuracy: 0.00001)
    }
}
