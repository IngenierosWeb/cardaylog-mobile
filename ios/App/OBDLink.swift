import CoreBluetooth
import Combine
import Foundation

struct Adapter: Identifiable {
    let peripheral: CBPeripheral
    var id: UUID { peripheral.identifier }
    var name: String { peripheral.name ?? "Adaptador OBD" }
}

final class OBDLink: NSObject, ObservableObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    private static let service = CBUUID(string: "6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    private static let tx = CBUUID(string: "6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    private static let rx = CBUUID(string: "6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
    private let setup = ["ATE0", "ATL0", "ATS0", "ATH0", "ATSP0"]
    private var central: CBCentralManager?
    private var device: CBPeripheral?
    private var writer: CBCharacteristic?
    private var commandIndex = 0
    private var pending = ""
    private var buffer = Data()
    private var alarm: DispatchWorkItem?
    @Published private(set) var adapters: [Adapter] = []
    @Published private(set) var scanning = false
    @Published private(set) var connecting = false
    @Published private(set) var connected = false
    @Published private(set) var status = "Adaptador desconectado"
    @Published private(set) var speed: Double?
    var onSpeed: ((Double, Date) -> Void)?
    var onDisconnect: (() -> Void)?

    func scan() {
        guard device == nil else { return }
        if central == nil {
            central = CBCentralManager(delegate: self, queue: .main)
        } else if central?.state == .poweredOn {
            beginScan()
        } else {
            centralManagerDidUpdateState(central!)
        }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn: beginScan()
        case .unauthorized: reset("Permite Bluetooth para CarDayLog en Ajustes.")
        case .poweredOff: reset("Activa Bluetooth en el iPhone.")
        case .unsupported: reset("Bluetooth LE no está disponible.")
        default: reset("Esperando a Bluetooth…")
        }
    }

    private func beginScan() {
        guard device == nil else { return }
        adapters = []
        scanning = true
        status = "Buscando OpenDiag…"
        central?.scanForPeripherals(withServices: [Self.service])
        after(12) { [weak self] in
            guard let self else { return }
            self.central?.stopScan()
            self.scanning = false
            self.status = self.adapters.isEmpty ? "No se ha encontrado OpenDiag. Comprueba que tiene alimentación." : "Selecciona un adaptador"
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard scanning, !adapters.contains(where: { $0.id == peripheral.identifier }) else { return }
        adapters.append(Adapter(peripheral: peripheral))
    }

    func connect(_ adapter: Adapter) {
        guard device == nil, let central, central.state == .poweredOn else { return }
        central.stopScan()
        scanning = false
        adapters = []
        connecting = true
        device = adapter.peripheral
        device?.delegate = self
        status = "Conectando con \(adapter.name)…"
        central.connect(adapter.peripheral)
        after(18) { [weak self] in self?.reset("El adaptador no respondió. Vuelve a buscarlo.") }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard peripheral === device else { return }
        peripheral.discoverServices([Self.service])
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard peripheral === device else { return }
        guard error == nil, let service = peripheral.services?.first(where: { $0.uuid == Self.service }) else {
            return reset("El adaptador no ofrece el servicio de OpenDiag.")
        }
        peripheral.discoverCharacteristics([Self.tx, Self.rx], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard peripheral === device else { return }
        writer = service.characteristics?.first { $0.uuid == Self.tx }
        guard error == nil, let writer,
              writer.properties.contains(.write) || writer.properties.contains(.writeWithoutResponse),
              let rx = service.characteristics?.first(where: { $0.uuid == Self.rx }) else {
            return reset("Este adaptador no permite la lectura OBD compatible.")
        }
        peripheral.setNotifyValue(true, for: rx)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === device else { return }
        guard error == nil, characteristic.isNotifying else { return reset("No se pudo recibir información del adaptador.") }
        commandIndex = 0
        send(setup[0])
    }

    private func send(_ command: String) {
        guard let device, let writer else { return }
        let type: CBCharacteristicWriteType = writer.properties.contains(.write) ? .withResponse : .withoutResponse
        if type == .withoutResponse && !device.canSendWriteWithoutResponse {
            reset("El adaptador está ocupado. Vuelve a conectarlo.")
            return
        }
        pending = command
        buffer.removeAll(keepingCapacity: true)
        device.writeValue(Data((command + "\r").utf8), for: writer, type: type)
        after(18) { [weak self] in self?.reset("Se ha perdido la respuesta OBD.") }
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        if peripheral === device, error != nil { reset("No se pudo consultar el adaptador.") }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === device, characteristic.uuid == Self.rx, !pending.isEmpty else { return }
        guard error == nil, let data = characteristic.value, buffer.count + data.count <= 4096 else {
            return reset("La respuesta OBD no se pudo leer.")
        }
        buffer.append(data)
        guard buffer.contains(62) else { return }
        let text = String(decoding: buffer.prefix { $0 != 62 }, as: UTF8.self)
        let command = pending
        pending = ""
        if command != "010D" {
            guard text.uppercased().components(separatedBy: .newlines).contains(where: { $0.trimmingCharacters(in: .whitespaces) == "OK" }) else {
                return reset("El adaptador no aceptó la configuración OBD.")
            }
            commandIndex += 1
            if commandIndex < setup.count { send(setup[commandIndex]); return }
            connecting = false
            connected = true
            status = "Esperando velocidad del vehículo…"
            send("010D")
            return
        }
        speed = OBDReading.speed(in: text)
        if let speed {
            status = "Recibiendo datos del vehículo"
            onSpeed?(speed, Date())
        } else {
            status = "Adaptador conectado · sin lectura de velocidad"
        }
        after(1) { [weak self] in self?.send("010D") }
    }

    private func after(_ seconds: TimeInterval, _ body: @escaping () -> Void) {
        alarm?.cancel()
        let work = DispatchWorkItem(block: body)
        alarm = work
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: work)
    }

    func disconnect() { reset("Adaptador desconectado") }
    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        if peripheral === device { reset("No se pudo conectar con OpenDiag.") }
    }
    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        if peripheral === device { reset("Se ha desconectado OpenDiag.") }
    }

    private func reset(_ message: String) {
        alarm?.cancel()
        central?.stopScan()
        if let device { central?.cancelPeripheralConnection(device) }
        self.device = nil
        writer = nil
        pending = ""
        speed = nil
        adapters = []
        scanning = false
        connecting = false
        connected = false
        status = message
        onDisconnect?()
    }
}
