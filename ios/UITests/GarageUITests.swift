import XCTest

final class GarageUITests: XCTestCase {
    func testVehiclePersistsAndTripNeedsAReading() {
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(es)", "-AppleLocale", "es_ES"]
        app.launch()
        let name = "Vehículo " + String(UUID().uuidString.prefix(6))
        app.buttons["Añadir vehículo"].tap()
        let dialog = app.alerts["Añadir vehículo"]
        dialog.textFields.firstMatch.typeText(String(name))
        dialog.buttons["Guardar"].tap()
        XCTAssertTrue(app.buttons["vehicle-" + name].waitForExistence(timeout: 8))
        app.terminate()
        app.launch()
        app.tabBars.buttons["Viaje"].tap()
        XCTAssertTrue(app.buttons["Buscar OpenDiag"].waitForExistence(timeout: 8))
        XCTAssertFalse(app.buttons["Iniciar viaje"].isEnabled)
        app.tabBars.buttons["Historial"].tap()
        XCTAssertTrue(app.staticTexts["Todavía no hay viajes registrados en este iPhone."].waitForExistence(timeout: 8))
    }
}
