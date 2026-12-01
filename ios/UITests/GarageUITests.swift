import XCTest

final class GarageUITests: XCTestCase {
    func testVehiclePersistsAndTripNeedsAReading() {
        let app = XCUIApplication()
        app.launch()
        let name = "Mi coche"
        app.buttons["Añadir vehículo"].tap()
        let dialog = app.alerts["Añadir vehículo"]
        let field = dialog.textFields.firstMatch
        field.tap()
        field.typeText(name)
        dialog.buttons["Guardar"].tap()
        XCTAssertTrue(app.buttons["vehicle-" + name].firstMatch.waitForExistence(timeout: 8))
        let garageScreenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        garageScreenshot.name = "01-garaje"
        garageScreenshot.lifetime = .keepAlways
        add(garageScreenshot)
        app.terminate()
        app.launch()
        app.tabBars.buttons["Viaje"].tap()
        XCTAssertTrue(app.buttons["Buscar OpenDiag"].waitForExistence(timeout: 8))
        XCTAssertFalse(app.buttons["Iniciar viaje"].isEnabled)
        app.tabBars.buttons["Historial"].tap()
        XCTAssertTrue(app.staticTexts["Todavía no hay viajes registrados en este iPhone."].waitForExistence(timeout: 8))
    }
}
