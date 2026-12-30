// swift-tools-version: 6.0
import PackageDescription

// macOS is listed so that the tests run on a Mac without a simulator.
let package = Package(
    name: "ScreenStream",
    platforms: [.iOS("27.0"), .macOS(.v15)],
    products: [.library(name: "ScreenStream", targets: ["ScreenStream"])],
    targets: [
        .target(name: "ScreenStream"),
        .testTarget(name: "ScreenStreamTests", dependencies: ["ScreenStream"]),
    ],
    swiftLanguageModes: [.v5]
)
