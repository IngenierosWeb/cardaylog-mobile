import Foundation
import Combine

private struct Journal: Codable {
    var vehicles: [GarageVehicle] = []
    var selected: UUID?
    var trips: [Journey] = []
    var active: Journey?
    var uploaded: Set<UUID> = []
}

final class Garage: ObservableObject {
    @Published private var journal = Journal()
    @Published var warning: String?
    private var readable = true
    private let file: URL
    var vehicles: [GarageVehicle] { journal.vehicles }
    var selected: GarageVehicle? { vehicles.first { $0.id == journal.selected } }
    var trips: [Journey] { journal.trips }
    var active: Journey? { journal.active }
    var pending: [Journey] { trips.filter { !journal.uploaded.contains($0.id) } }

    init() {
        let directory = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        file = directory.appendingPathComponent("journeys.json")
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            if FileManager.default.fileExists(atPath: file.path) {
                journal = try JSONDecoder().decode(Journal.self, from: Data(contentsOf: file))
                if journal.active != nil { finish(interrupted: true) }
            }
        } catch {
            readable = false
            warning = "No se pudo abrir el historial. Conserva los datos de la app."
        }
    }

    private func change(_ update: (inout Journal) -> Void) {
        guard readable else { return }
        var next = journal
        update(&next)
        do {
            try JSONEncoder().encode(next).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            journal = next
            warning = nil
        } catch { warning = "No se ha podido guardar el cambio. Comprueba el espacio disponible." }
    }

    func add(_ name: String) {
        let label = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard active == nil, !label.isEmpty else { return }
        let car = GarageVehicle(id: UUID(), name: String(label.prefix(80)))
        change { $0.vehicles.append(car); $0.selected = car.id }
    }
    func select(_ id: UUID) {
        guard active == nil, vehicles.contains(where: { $0.id == id }) else { return }
        change { $0.selected = id }
    }
    func identify(_ id: UUID, vin: String) {
        guard let value = GarageVehicle.normalizedVIN(vin),
              let index = vehicles.firstIndex(where: { $0.id == id && $0.vin == nil }) else { return }
        change { $0.vehicles[index].vin = value }
    }
    func start() {
        guard active == nil, let selected else { return }
        change { $0.active = Journey(id: UUID(), vehicleID: selected.id, started: Date()) }
    }
    func receive(_ speed: Double, at time: Date) {
        guard active != nil else { return }
        change { $0.active?.record(speed: speed, at: time) }
    }
    func finish(interrupted: Bool = false) {
        guard var trip = active else { return }
        trip.ended = interrupted ? (trip.lastReading ?? trip.started) : Date()
        trip.interrupted = interrupted
        change { $0.trips.insert(trip, at: 0); $0.active = nil }
    }
    func markUploaded(_ id: UUID) { change { $0.uploaded.insert(id) } }
}
