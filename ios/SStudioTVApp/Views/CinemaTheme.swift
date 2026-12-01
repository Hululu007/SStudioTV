import Foundation
import SStudioCore
import SwiftUI

#if os(iOS)
import UIKit
#endif

/// Shared cinema dark palette aligned with Android SStudioTV (`#0B0D12` canvas, `#151820` surfaces, warm amber accent).
public enum CinemaPalette {
    public static let bg = Color(red: 11.0 / 255.0, green: 13.0 / 255.0, blue: 18.0 / 255.0)
    public static let surface = Color(red: 21.0 / 255.0, green: 24.0 / 255.0, blue: 32.0 / 255.0)
    public static let surfaceElevated = Color(red: 30.0 / 255.0, green: 34.0 / 255.0, blue: 45.0 / 255.0)
    public static let accent = Color(red: 1.0, green: 159.0 / 255.0, blue: 10.0 / 255.0)
    public static let textPrimary = Color.white
    public static let textSecondary = Color.white.opacity(0.68)
    public static let textTertiary = Color.white.opacity(0.45)
}

/// In-memory poster image cache preventing flicker on scroll and tab switches.
@MainActor
public final class PosterImageCache {
    public static let shared = PosterImageCache()
    #if os(iOS)
    private let cache = NSCache<NSString, UIImage>()
    private init() {
        cache.countLimit = 180
        cache.totalCostLimit = 64 * 1024 * 1024
    }

    public func image(for key: String) -> UIImage? {
        cache.object(forKey: key as NSString)
    }

    public func store(_ image: UIImage, for key: String) {
        let cost = Int(image.size.width * image.size.height * image.scale * image.scale * 4)
        cache.setObject(image, forKey: key as NSString, cost: max(cost, 1))
    }
    #else
    private let cache = NSCache<NSString, NSData>()
    private init() { cache.countLimit = 180 }
    public func data(for key: String) -> Data? { cache.object(forKey: key as NSString) as Data? }
    public func store(_ data: Data, for key: String) { cache.setObject(data as NSData, forKey: key as NSString) }
    #endif
}
