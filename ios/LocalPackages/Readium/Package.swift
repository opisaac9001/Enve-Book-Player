// swift-tools-version:5.10
// Adapted from Readium Swift Toolkit 3.11.0, Copyright 2026 Readium Foundation (Toolkit/LICENSE).
import PackageDescription

let package = Package(
    name: "Readium",
    defaultLocalization: "en",
    platforms: [.iOS(.v15)],
    products: [
        .library(name: "ReadiumShared", targets: ["ReadiumShared"]),
        .library(name: "ReadiumStreamer", targets: ["ReadiumStreamer"]),
        .library(name: "ReadiumNavigator", targets: ["ReadiumNavigator"]),
        .library(name: "ReadiumAdapterGCDWebServer", targets: ["ReadiumAdapterGCDWebServer"])
    ],
    dependencies: [
        .package(url: "https://github.com/krzyzanowskim/CryptoSwift.git", from: "1.10.0"),
        .package(url: "https://github.com/ra1028/DifferenceKit.git", from: "1.3.0"),
        .package(url: "https://github.com/readium/Fuzi.git", from: "4.0.0"),
        .package(url: "https://github.com/readium/GCDWebServer.git", from: "4.0.0"),
        .package(url: "https://github.com/readium/ZIPFoundation.git", from: "3.0.1"),
        .package(url: "https://github.com/scinfu/SwiftSoup.git", from: "2.13.5")
    ],
    targets: [
        // Readium only needs the C reader. Never link the Swift Zip extractor.
        .target(
            name: "Minizip",
            path: "Minizip",
            exclude: ["LICENSE"],
            cSettings: [.define("NOUNCRYPT")],
            linkerSettings: [.linkedLibrary("z")]
        ),
        .target(name: "ReadiumInternal", path: "Toolkit/Sources/Internal"),
        .target(
            name: "ReadiumShared",
            dependencies: [
                "ReadiumInternal", "SwiftSoup", "Minizip",
                .product(name: "ReadiumFuzi", package: "Fuzi"),
                .product(name: "ReadiumZIPFoundation", package: "ZIPFoundation")
            ],
            path: "Toolkit/Sources/Shared",
            resources: [.process("Resources")],
            linkerSettings: [.linkedFramework("CoreServices"), .linkedFramework("UIKit")]
        ),
        .target(
            name: "ReadiumStreamer",
            dependencies: ["CryptoSwift", "ReadiumShared", .product(name: "ReadiumFuzi", package: "Fuzi")],
            path: "Toolkit/Sources/Streamer",
            resources: [.copy("Assets")]
        ),
        .target(
            name: "ReadiumNavigator",
            dependencies: ["ReadiumInternal", "ReadiumShared", "DifferenceKit", "SwiftSoup"],
            path: "Toolkit/Sources/Navigator",
            exclude: ["EPUB/Scripts"],
            resources: [.copy("EPUB/Assets"), .process("Resources")]
        ),
        .target(
            name: "ReadiumAdapterGCDWebServer",
            dependencies: [.product(name: "ReadiumGCDWebServer", package: "GCDWebServer"), "ReadiumShared"],
            path: "Toolkit/Sources/Adapters/GCDWebServer"
        )
    ]
)
