// The iOS stand-ins for the app colours the placeholder palette reads; the fixtures never use the
// placeholder, so any values do.
import SwiftUI

extension Color {
    static let backgroundMain = Color(.sRGB, red: 0, green: 0, blue: 0)
    static let textMain = Color.white
    static let textSecondary = Color.white.opacity(0.6)
    static let textTertiary = Color.white.opacity(0.4)
    static let rowSeparator = Color.white.opacity(0.1)
    static let backgroundRow = Color.white.opacity(0.08)
}
