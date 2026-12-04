// Prints BleedFixtures.kt: what the iOS Bleed engine returns for a set of synthetic covers and base
// colours, so the Kotlin port can be held to it. The covers come from integer-only generators that
// BleedFixtureCovers.kt repeats in Kotlin, so both sides read the same pixels.

import CoreGraphics
import Foundation
import SwiftUI
import UIKit

// MARK: - Covers

struct LCG {
    var state: UInt32
    mutating func next() -> Int {
        state = state &* 1664525 &+ 1013904223
        return Int(state >> 24)
    }
}

func clamp(_ value: Int) -> Int { min(255, max(0, value)) }

typealias PixelFunction = (_ x: Int, _ y: Int, _ w: Int, _ h: Int, _ n0: Int, _ n1: Int, _ n2: Int) -> (Int, Int, Int)

let generators: [String: PixelFunction] = [
    "solidTeal": { _, _, _, _, _, _, _ in (32, 128, 140) },
    "verticalSunset": { _, y, _, h, _, _, _ in
        (40 + (230 - 40) * y / (h - 1), 60 + (120 - 60) * y / (h - 1), 160 + (40 - 160) * y / (h - 1))
    },
    "noisyForest": { _, _, _, _, n0, n1, n2 in
        (clamp(40 + n0 % 48 - 24), clamp(90 + n1 % 48 - 24), clamp(50 + n2 % 48 - 24))
    },
    "grayStone": { _, _, _, _, n0, _, _ in
        let v = 128 + n0 % 17 - 8
        return (v, v, v + 2)
    },
    "whitePlate": { _, _, _, _, n0, _, _ in
        let d = n0 % 9 - 4
        return (clamp(245 + d), clamp(244 + d), clamp(240 + d))
    },
    "nightSky": { _, _, _, _, n0, _, _ in n0 % 20 == 0 ? (250, 250, 240) : (8, 10, 22) },
    "redBottomBand": { _, y, _, h, _, _, _ in y >= h - 6 ? (200, 30, 40) : (30, 40, 200) },
    "centerSubject": { x, _, w, _, _, _, _ in x >= w / 3 && x < 2 * w / 3 ? (230, 200, 40) : (60, 60, 70) },
    "threeStripes": { x, _, w, _, _, _, _ in
        x < w / 3 ? (220, 40, 40) : (x < 2 * w / 3 ? (40, 200, 60) : (40, 60, 220))
    },
    "pinkNeon": { _, _, _, _, _, _, _ in (255, 0, 200) },
]

/// Alpha per pixel; draws on no extra random numbers, so a cover's colours don't depend on it.
typealias AlphaFunction = (_ x: Int, _ y: Int, _ w: Int, _ h: Int, _ n0: Int) -> Int

let alphas: [String: AlphaFunction] = [
    "opaque": { _, _, _, _, _ in 255 },
    "halfClear": { _, _, _, _, _ in 128 },
    "fadeToClear": { _, y, _, h, _ in 255 - 223 * y / (h - 1) },
    "speckled": { _, _, _, _, n0 in n0 % 3 == 0 ? 64 : 255 },
]

struct Cover {
    let name: String
    let generator: String
    let width: Int
    let height: Int
    let seed: UInt32
    var alpha = "opaque"
    /// Whether the extractor samples an opaque strip 1:1, where Android's resampling matches Core
    /// Graphics exactly; otherwise the two filters, or their alpha rounding, differ slightly.
    var exact: Bool { width == 48 && height == 46 && alpha == "opaque" }
}

let covers: [Cover] = [
    Cover(name: "solidTeal", generator: "solidTeal", width: 48, height: 46, seed: 1),
    Cover(name: "verticalSunset", generator: "verticalSunset", width: 48, height: 46, seed: 1),
    Cover(name: "noisyForest", generator: "noisyForest", width: 48, height: 46, seed: 7),
    Cover(name: "grayStone", generator: "grayStone", width: 48, height: 46, seed: 11),
    Cover(name: "whitePlate", generator: "whitePlate", width: 48, height: 46, seed: 13),
    Cover(name: "nightSky", generator: "nightSky", width: 48, height: 46, seed: 17),
    Cover(name: "redBottomBand", generator: "redBottomBand", width: 48, height: 46, seed: 1),
    Cover(name: "centerSubject", generator: "centerSubject", width: 48, height: 46, seed: 1),
    Cover(name: "threeStripes", generator: "threeStripes", width: 48, height: 46, seed: 1),
    Cover(name: "pinkNeon", generator: "pinkNeon", width: 48, height: 46, seed: 1),
    Cover(name: "verticalSunset2x", generator: "verticalSunset", width: 96, height: 92, seed: 1),
    Cover(name: "noisyForestLarge", generator: "noisyForest", width: 400, height: 300, seed: 7),
    Cover(name: "centerSubjectOdd", generator: "centerSubject", width: 101, height: 67, seed: 1),
    Cover(name: "solidTealHalfClear", generator: "solidTeal", width: 48, height: 46, seed: 1, alpha: "halfClear"),
    Cover(name: "pinkNeonFadeToClear", generator: "pinkNeon", width: 48, height: 46, seed: 1, alpha: "fadeToClear"),
    Cover(name: "threeStripesSpeckled", generator: "threeStripes", width: 48, height: 46, seed: 5, alpha: "speckled"),
]

/// Covers read through the `UIImage` entry point, which downsamples to 192 px wide first.
let imageCovers: [Cover] = [
    Cover(name: "noisyForestLarge", generator: "noisyForest", width: 400, height: 300, seed: 7),
    Cover(name: "centerSubject12MP", generator: "centerSubject", width: 4000, height: 3000, seed: 1),
    Cover(name: "verticalSunsetPortrait", generator: "verticalSunset", width: 1080, height: 1920, seed: 1),
    Cover(name: "threeStripesOdd", generator: "threeStripes", width: 999, height: 701, seed: 3),
    Cover(name: "solidTealHalfClear", generator: "solidTeal", width: 600, height: 400, seed: 1, alpha: "halfClear"),
    Cover(name: "pinkNeonFadeToClear", generator: "pinkNeon", width: 800, height: 600, seed: 1, alpha: "fadeToClear"),
    Cover(name: "noisyForestSpeckled", generator: "noisyForest", width: 1000, height: 750, seed: 9, alpha: "speckled"),
]

@MainActor func pixels(of cover: Cover) -> [UInt8] {
    let generate = generators[cover.generator]!
    let alpha = alphas[cover.alpha]!
    var rng = LCG(state: cover.seed)
    var bytes = [UInt8]()
    bytes.reserveCapacity(cover.width * cover.height * 4)
    for y in 0..<cover.height {
        for x in 0..<cover.width {
            let n0 = rng.next(), n1 = rng.next(), n2 = rng.next()
            let (r, g, b) = generate(x, y, cover.width, cover.height, n0, n1, n2)
            bytes += [UInt8(r), UInt8(g), UInt8(b), UInt8(alpha(x, y, cover.width, cover.height, n0))]
        }
    }
    return bytes
}

@MainActor func cgImage(of cover: Cover) -> CGImage {
    let data = Data(pixels(of: cover)) as CFData
    return CGImage(
        width: cover.width,
        height: cover.height,
        bitsPerComponent: 8,
        bitsPerPixel: 32,
        bytesPerRow: cover.width * 4,
        space: CGColorSpace(name: CGColorSpace.sRGB)!,
        bitmapInfo: CGBitmapInfo(rawValue: (cover.alpha == "opaque" ? CGImageAlphaInfo.noneSkipLast : .last).rawValue),
        provider: CGDataProvider(data: data)!,
        decode: nil,
        shouldInterpolate: false,
        intent: .defaultIntent
    )!
}

// MARK: - Output

func d(_ value: Double) -> String {
    let text = String(format: "%.17g", value)
    return text.contains(".") || text.contains("e") ? text : text + ".0"
}
func f(_ value: Float) -> String { String(format: "%.9gf", value) }

func rgba(_ color: Color) -> String {
    let r = color.resolve(in: EnvironmentValues())
    return "floatArrayOf(\(f(r.red)), \(f(r.green)), \(f(r.blue)), \(f(r.opacity)))"
}

func style(_ style: BleedTextStyle) -> String {
    "Style(\(rgba(style.color)), vibrant = \(style.blendMode == .plusLighter))"
}

func rgb(_ color: BleedRGB) -> String { "doubleArrayOf(\(d(color.red)), \(d(color.green)), \(d(color.blue)))" }

var out = ""
out += "// Generated by ui/theme/scripts/bleed-fixtures/generate.sh from the iOS Bleed engine. Do not edit.\n"
out += "package com.getcode.theme.bleed\n\n"
out += "internal object BleedFixtures {\n\n"
out += "    val extractions: List<ExtractionFixture> = listOf(\n"
func fixture(_ cover: Cover, _ result: BleedRGB) -> String {
    let alpha = cover.alpha == "opaque" ? "" : ", alpha = \"\(cover.alpha)\""
    return "        ExtractionFixture(\"\(cover.name)\", \"\(cover.generator)\", \(cover.width), \(cover.height), \(cover.seed), exact = \(cover.exact), \(rgb(result))\(alpha)),\n"
}

var bases: [(String, BleedRGB)] = []
for cover in covers {
    let result = BleedColorExtractor.extract(from: cgImage(of: cover))!
    if cover.alpha == "opaque" { bases.append(("cover \(cover.name)", result)) }
    out += fixture(cover, result)
}
out += "    )\n\n"

out += "    /** Covers read through iOS's `UIImage` entry point, which downsamples to 192 px wide first. */\n"
out += "    val imageExtractions: List<ExtractionFixture> = listOf(\n"
for cover in imageCovers {
    let result = await BleedColorExtractor.extract(image: UIImage(cgImage: cgImage(of: cover)))!
    out += fixture(cover, result)
}
out += "    )\n\n"

let explicitBases: [(String, BleedRGB)] = [
    ("black", BleedRGB(red: 0, green: 0, blue: 0)),
    ("white", BleedRGB(red: 1, green: 1, blue: 1)),
    ("midGray", BleedRGB(red: 0.5, green: 0.5, blue: 0.5)),
    ("red", BleedRGB(red: 1, green: 0, blue: 0)),
    ("green", BleedRGB(red: 0, green: 1, blue: 0)),
    ("blue", BleedRGB(red: 0, green: 0, blue: 1)),
    ("yellow", BleedRGB(red: 0.95, green: 0.85, blue: 0.2)),
    ("sky", BleedRGB(red: 0.1, green: 0.6, blue: 0.9)),
    ("brown", BleedRGB(red: 0.55, green: 0.35, blue: 0.25)),
    ("coolWhite", BleedRGB(red: 0.9, green: 0.9, blue: 0.92)),
    ("deepPurple", BleedRGB(red: 0.2, green: 0.05, blue: 0.3)),
]

let settingsVariants: [(String, BleedSettings)] = [
    ("default", .default),
    ("flat", BleedSettings(vibrantText: false)),
    ("punchy", BleedSettings(saturation: 2, lightnessDark: 0.3, lightnessPull: 0.3, neutralWarmth: 0, vibrantOpacity: 0.45, saturationLight: 1.5, lightnessLight: 0.9, lightnessPullLight: 0.5, lightnessRangeLight: 0.85...0.95, chromaCeilingLight: 0.06)),
]

out += "    val palettes: List<PaletteFixture> = listOf(\n"
for (name, base) in explicitBases + bases {
    for (settingsName, settings) in settingsVariants {
        if settingsName != "default" && name.hasPrefix("cover") { continue }
        for scheme in [ColorScheme.dark, .light] {
            let p = BleedPalette(base: base, settings: settings, colorScheme: scheme)
            out += "        PaletteFixture(\n"
            out += "            \"\(name)\", \(rgb(base)), isDark = \(scheme == .dark), settings = \"\(settingsName)\",\n"
            out += "            background = \(rgb(p.backgroundRGB!)),\n"
            out += "            primaryText = \(rgba(p.primaryText)),\n"
            out += "            secondaryText = \(rgba(p.secondaryText)),\n"
            out += "            bodyText = \(rgba(p.bodyText)),\n"
            out += "            secondaryStyle = \(style(p.secondaryTextStyle)),\n"
            out += "            tertiaryStyle = \(style(p.tertiaryTextStyle)),\n"
            out += "            bodyStyle = \(style(p.bodyTextStyle)),\n"
            out += "            controlSecondaryStyle = \(style(p.controlSecondaryTextStyle)),\n"
            out += "            hairline = \(rgba(p.hairline)),\n"
            out += "            controlTint = \(rgba(p.controlTint)),\n"
            out += "            controlLabel = \(rgba(p.controlLabel)),\n"
            out += "        ),\n"
        }
    }
}
out += "    )\n\n"

out += "    val smootherstep: List<Pair<Double, Double>> = listOf(\n"
for t in [-0.5, 0, 0.1, 0.25, 0.5, 0.75, 0.9, 1, 1.5] {
    out += "        \(d(t)) to \(d(EasedStops.smootherstep(t))),\n"
}
out += "    )\n"
out += "}\n"
print(out, terminator: "")
