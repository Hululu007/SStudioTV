// swift-tools-version: 6.0
import Foundation
import PackageDescription

let cltTestingMacroPlugin = "/Library/Developer/CommandLineTools/usr/lib/swift/host/plugins/testing/libTestingMacros.dylib"
var testSwiftSettings: [SwiftSetting] = []
if FileManager.default.fileExists(atPath: cltTestingMacroPlugin) {
    testSwiftSettings.append(.unsafeFlags(["-load-plugin-library", cltTestingMacroPlugin]))
}

let package = Package(
    name: "SStudioCore",
    platforms: [
        .iOS(.v16),
        .macOS(.v13),
    ],
    products: [
        .library(
            name: "SStudioCore",
            targets: ["SStudioCore"]
        ),
    ],
    targets: [
        .target(
            name: "SStudioCore",
            path: "Sources/SStudioCore"
        ),
        .testTarget(
            name: "SStudioCoreTests",
            dependencies: ["SStudioCore"],
            path: "Tests/SStudioCoreTests",
            swiftSettings: testSwiftSettings
        ),
    ]
)
