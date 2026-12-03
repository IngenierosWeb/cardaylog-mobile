import SwiftUI

@main struct CarDayLogApp: App {
    @StateObject private var garage = Garage()
    @StateObject private var link = OBDLink()
    @StateObject private var archive = Archive()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            GarageView(garage: garage, link: link, archive: archive)
                .tint(Color(red: 0.08, green: 0.35, blue: 0.36))
                .onAppear {
                    link.onSpeed = { [weak garage] speed, time in garage?.receive(speed, at: time) }
                    link.onDisconnect = { [weak garage] in garage?.finish(interrupted: true) }
                }
                .onChange(of: phase) { _, next in
                    if next == .active, archive.code != nil { Task { await archive.check() } }
                }
        }
    }
}

struct GarageView: View {
    @ObservedObject var garage: Garage
    @ObservedObject var link: OBDLink
    @ObservedObject var archive: Archive
    @State private var newName = ""
    @State private var adding = false
    @State private var identifying = false
    @State private var chassis = ""
    @State private var tab = 0

    var body: some View {
        TabView(selection: $tab) {
            NavigationStack {
                List {
                    Section("Mis vehículos") {
                        ForEach(garage.vehicles) { car in
                            Button {
                                garage.select(car.id)
                            } label: {
                                HStack {
                                    Label(car.name, systemImage: "car")
                                    Spacer()
                                    if garage.selected?.id == car.id { Image(systemName: "checkmark").accessibilityLabel("Seleccionado") }
                                }
                            }.accessibilityIdentifier("vehicle-" + car.name).disabled(garage.active != nil)
                        }
                        Button("Añadir vehículo", systemImage: "plus") { adding = true }.disabled(garage.active != nil)
                    }
                    if let car = garage.selected {
                        Section(car.name) {
                            if let vin = car.vin {
                                LabeledContent("Bastidor", value: vin)
                            } else {
                                Button("Añadir número de bastidor") { identifying = true }
                                Text("El bastidor permite reunir los viajes de este vehículo en el archivo de tu cuenta.").font(.footnote)
                            }
                        }
                    }
                    Section("Cuenta y archivo") {
                        if let email = archive.email {
                            Text(email)
                            Button("Enviar viajes pendientes (\(garage.pending.count))") { Task { await archive.send(garage) } }
                                .disabled(garage.pending.isEmpty || archive.busy)
                        } else if let code = archive.code, let url = archive.browserURL {
                            LabeledContent("Código del iPhone", value: code)
                            Link("Autorizar con Google", destination: url)
                            Button("Comprobar autorización") { Task { await archive.check() } }.disabled(archive.busy)
                            Button("Cancelar solicitud", role: .cancel) { Task { await archive.cancel() } }.disabled(archive.busy)
                        } else {
                            Button("Vincular cuenta de Google") { Task { await archive.begin() } }.disabled(archive.busy)
                        }
                        if !archive.message.isEmpty { Text(archive.message).font(.footnote) }
                        Link("Consultar el garaje sincronizado", destination: URL(string:"https://cardaylog-web.vercel.app/")!)
                        Link("Eliminar mi cuenta de CarDayLog", destination: URL(string:"https://cardaylog-web.vercel.app/01-eliminar-cuenta.html")!)
                    }
                }
                .navigationTitle("Garaje")
                .alert("Añadir vehículo", isPresented: $adding) {
                    TextField("Nombre del vehículo", text: $newName)
                    Button("Guardar") { garage.add(newName); newName = "" }
                    Button("Cancelar", role: .cancel) { newName = "" }
                }
                .alert("Número de bastidor", isPresented: $identifying) {
                    TextField("VIN de 17 caracteres", text: $chassis)
                        .textInputAutocapitalization(.characters).autocorrectionDisabled()
                    Button("Guardar") {
                        if let car = garage.selected { garage.identify(car.id, vin: chassis) }
                        chassis = ""
                    }.disabled(GarageVehicle.normalizedVIN(chassis) == nil)
                    Button("Cancelar", role: .cancel) { chassis = "" }
                } message: { Text("Copia los 17 caracteres del vehículo que tienes seleccionado.") }
            }.tabItem { Label("Garaje", systemImage: "car.2") }.tag(0)

            NavigationStack {
                List {
                    Section("Adaptador OBD") {
                        Text(link.status)
                        if !link.connected {
                            Button("Buscar OpenDiag") { link.scan() }.disabled(link.scanning || link.connecting)
                            ForEach(link.adapters) { adapter in Button(adapter.name) { link.connect(adapter) } }
                        }
                        if link.connected || link.connecting { Button("Desconectar") { link.disconnect() } }
                    }
                    Section(garage.selected?.name ?? "Vehículo") {
                        if let speed = link.speed {
                            LabeledContent("Velocidad", value: "\(Int(speed)) km/h")
                        }
                        if let trip = garage.active {
                            LabeledContent("Distancia", value: trip.distanceKm.formatted(.number.precision(.fractionLength(2))) + " km")
                            Button("Finalizar viaje") { garage.finish(); tab = 2 }
                        } else if garage.selected == nil {
                            Button("Elegir vehículo en el garaje") { tab = 0 }
                        } else {
                            Button("Iniciar viaje") { garage.start() }.disabled(link.speed == nil)
                        }
                    }
                }.navigationTitle("Viaje")
            }.tabItem { Label("Viaje", systemImage:"gauge.with.dots.needle.67percent") }.tag(1)

            NavigationStack {
                List {
                    if let car = garage.selected {
                        let trips = garage.trips.filter { $0.vehicleID == car.id }
                        Section(car.name) {
                            if trips.isEmpty { Text("Todavía no hay viajes registrados en este iPhone.") }
                            ForEach(trips) { trip in
                                VStack(alignment:.leading,spacing:4) {
                                    Text(trip.started.formatted(date:.abbreviated,time:.shortened)).font(.headline)
                                    let seconds = Int(max(0,(trip.ended ?? trip.started).timeIntervalSince(trip.started)))
                                    Text("\(trip.distanceKm.formatted(.number.precision(.fractionLength(2)))) km · \(seconds / 60) min \(seconds % 60) s")
                                    if trip.interrupted { Text("Registro interrumpido").font(.caption) }
                                }
                            }
                        }
                    } else { Button("Elegir vehículo") { tab = 0 } }
                    Link("Ver historial del archivo",destination:URL(string:"https://cardaylog-web.vercel.app/")!)
                }.navigationTitle("Historial")
            }.tabItem { Label("Historial",systemImage:"clock") }.tag(2)
        }
        .safeAreaInset(edge:.bottom) {
            if let warning = garage.warning { Text(warning).font(.footnote).padding().background(.regularMaterial) }
        }
    }
}
