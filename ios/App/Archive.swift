import Foundation
import Security
import CryptoKit
import Combine

private struct DeviceAccount: Codable {
    var producer = UUID().uuidString.lowercased()
    var token: String?
    var email: String?
    var pending: Attempt?
}
private struct Attempt: Codable {
    let candidate: String
    let deviceCode: String
    let userCode: String
}
private struct ArchiveProblem: LocalizedError {
    let errorDescription: String?
    init(_ text: String) { errorDescription = text }
}
private final class SameOrigin: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}

@MainActor final class Archive: ObservableObject {
    @Published private var account = DeviceAccount()
    @Published private(set) var busy = false
    @Published private(set) var message = ""
    var email: String? { account.email }
    var code: String? { account.pending?.userCode }
    var browserURL: URL? { code.flatMap { URL(string: "https://cardaylog-web.vercel.app/vincular.html#code=" + $0) } }
    private var usable = true
    private let session = URLSession(configuration: .ephemeral, delegate: SameOrigin(), delegateQueue: nil)
    private let key: [String:Any] = [kSecClass as String:kSecClassGenericPassword,
        kSecAttrService as String:"com.ingenierosweb.cardaylog.archive", kSecAttrAccount as String:"account"]

    init() {
        var query = key
        query[kSecReturnData as String] = true
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecItemNotFound { return }
        if status == errSecSuccess, let data = item as? Data, let value = try? JSONDecoder().decode(DeviceAccount.self, from: data) {
            account = value
        } else {
            usable = false
            message = "Desbloquea el iPhone para acceder a la cuenta guardada."
        }
    }

    private func save(_ value: DeviceAccount) throws {
        let attrs = [kSecValueData as String:try JSONEncoder().encode(value)] as [String:Any]
        var status = SecItemUpdate(key as CFDictionary, attrs as CFDictionary)
        if status == errSecItemNotFound {
            var new = key.merging(attrs) { _, rhs in rhs }
            new[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = SecItemAdd(new as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw ArchiveProblem("No se pudo guardar la cuenta en el llavero.") }
        account = value
    }

    private func post(_ path: String, _ body: [String:Any], token: String? = nil) async throws -> [String:Any] {
        var request = URLRequest(url: URL(string:"https://furgo.ingenierosweb.co/v1/" + path)!)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField:"Content-Type")
        request.setValue("CarDayLog/iOS", forHTTPHeaderField:"User-Agent")
        if let token { request.setValue("Bearer " + token, forHTTPHeaderField:"Authorization") }
        request.httpBody = try JSONSerialization.data(withJSONObject:body,options:[.sortedKeys])
        let (data,reply) = try await session.data(for:request)
        let status = (reply as? HTTPURLResponse)?.statusCode
        if status == 410, path == "device-link/poll" {
            var next = account; next.pending = nil; try save(next)
            throw ArchiveProblem("La solicitud ha caducado. Solicita un nuevo código.")
        }
        guard status == 200 || status == 201, let result = try JSONSerialization.jsonObject(with:data) as? [String:Any] else {
            throw ArchiveProblem(status == 429 ? "Espera unos segundos antes de comprobar el código." : "El archivo no ha aceptado la solicitud. Comprueba la conexión y los permisos.")
        }
        return result
    }

    private func run(_ action: () async throws -> Void) async {
        guard usable, !busy else { return }
        busy = true; message = ""
        defer { busy = false }
        do { try await action() } catch { message = error.localizedDescription }
    }

    func begin() async {
        await run {
            guard account.pending == nil, account.email == nil else { return }
            var keyBytes = [UInt8](repeating:0,count:32)
            guard SecRandomCopyBytes(kSecRandomDefault,keyBytes.count,&keyBytes) == errSecSuccess else { throw ArchiveProblem("No se pudo generar la solicitud.") }
            let candidate = Data(keyBytes).base64EncodedString().replacingOccurrences(of:"+",with:"-").replacingOccurrences(of:"/",with:"_").replacingOccurrences(of:"=",with:"")
            let reply = try await post("device-link/start",["producerId":account.producer,"credentialSha256":digest(Data(candidate.utf8))], token:account.token)
            guard let rawCode = reply["userCode"] as? String, let secret = reply["deviceCode"] as? String,
                  secret.range(of:"^[A-Za-z0-9_-]{32,128}$",options:.regularExpression) != nil else { throw ArchiveProblem("Código de vinculación no válido.") }
            let code = rawCode.replacingOccurrences(of:"-",with:"")
            guard code.range(of:"^[A-HJ-NP-Z2-9]{8}$",options:.regularExpression) != nil else { throw ArchiveProblem("Código de vinculación no válido.") }
            var next = account
            next.pending = Attempt(candidate:candidate,deviceCode:secret,userCode:code)
            try save(next)
        }
    }

    func check() async {
        await run {
            guard let attempt = account.pending else { return }
            let reply = try await post("device-link/poll",["deviceCode":attempt.deviceCode],token:attempt.candidate)
            if reply["status"] as? String == "pending" { message = "Autoriza este código en el navegador."; return }
            guard reply["status"] as? String == "linked", reply["producerId"] as? String == account.producer,
                  let email = reply["email"] as? String, !email.isEmpty else { throw ArchiveProblem("No se pudo verificar la cuenta.") }
            var next = account; next.email = email; next.token = attempt.candidate; next.pending = nil
            try save(next)
        }
    }

    func cancel() async {
        await run {
            guard let attempt = account.pending else { return }
            _ = try await post("device-link/cancel",["deviceCode":attempt.deviceCode],token:attempt.candidate)
            var next = account; next.pending = nil; try save(next)
        }
    }

    func send(_ garage: Garage) async {
        await run {
            guard let token = account.token else { return }
            for trip in garage.pending {
                guard let end = trip.ended, let car = garage.vehicles.first(where: { $0.id == trip.vehicleID }) else { continue }
                guard let vin = car.vin else { continue }
                let vehicle = ["id":car.id.uuidString.lowercased(),"name":car.name,"vin":vin]
                let iso = ISO8601DateFormatter()
                let payload: [String:Any] = ["vehicle":vehicle,"started":iso.string(from:trip.started),"ended":iso.string(from:end),
                    "duration_seconds":max(0,end.timeIntervalSince(trip.started)),"distance_km":trip.distanceKm,
                    "samples":trip.samples,"interrupted":trip.interrupted,"complete":!trip.interrupted]
                let bytes = try JSONSerialization.data(withJSONObject:payload,options:[.sortedKeys])
                let hash = digest(bytes)
                let reply = try await post("chunks",["schema_version":1,"producer_id":account.producer,"vehicle_id":car.id.uuidString.lowercased(),
                    "path":"sessions/" + trip.id.uuidString.lowercased() + "/session.json","generation":hash,"mode":"snapshot","offset":0,
                    "data_base64":bytes.base64EncodedString(),"sha256":hash,"metadata":["vehicle":vehicle,"source_length":bytes.count]], token:token)
                guard reply["next_offset"] as? Int == bytes.count else { throw ArchiveProblem("El archivo no ha confirmado el viaje.") }
                garage.markUploaded(trip.id)
            }
            if garage.pending.contains(where: { trip in garage.vehicles.first(where: { $0.id == trip.vehicleID })?.vin == nil }) {
                message = "Para enviar los viajes pendientes, selecciona su vehículo y añade el número de bastidor."
            } else {
                message = garage.pending.isEmpty ? "Viajes enviados al archivo." : "Quedan viajes pendientes."
            }
        }
    }
    private func digest(_ data: Data) -> String { SHA256.hash(data:data).map { String(format:"%02x",$0) }.joined() }
}
