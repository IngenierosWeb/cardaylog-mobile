// swift-tools-version: 5.9
import PackageDescription
let package = Package(name: "TravelCore", targets: [
    .target(name: "TravelCore", path: "Core"),
    .testTarget(name: "TravelCoreTests", dependencies: ["TravelCore"], path: "Tests")
])
