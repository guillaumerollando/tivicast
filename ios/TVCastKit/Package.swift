// swift-tools-version:5.10
// Le moteur de Tivicast pour iPhone, sans écran : découverte des télés, DLNA, relais HTTP, HLS.
// Se compile et se teste aussi sous Linux (swift build / swift test), sans Mac.
import PackageDescription

let package = Package(
    name: "TVCastKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "TVCastKit", targets: ["TVCastKit"]),
    ],
    dependencies: [
        .package(url: "https://github.com/apple/swift-nio.git", from: "2.65.0"),
        .package(url: "https://github.com/apple/swift-crypto.git", "3.0.0"..<"5.0.0"),
    ],
    targets: [
        .target(
            name: "TVCastKit",
            dependencies: [
                .product(name: "NIOCore", package: "swift-nio"),
                .product(name: "NIOPosix", package: "swift-nio"),
                .product(name: "NIOHTTP1", package: "swift-nio"),
                .product(name: "Crypto", package: "swift-crypto"),
                .product(name: "_CryptoExtras", package: "swift-crypto"),
            ]
        ),
        .testTarget(name: "TVCastKitTests", dependencies: ["TVCastKit"]),
    ]
)
