import Foundation

struct EngineMetadata: Identifiable, Equatable {
    let index: Int
    let name: String
    let blurb: String
    let redline: Double
    let idle: Double
    let gears: Int
    let propeller: Bool
    let litres: Double
    let blown: Int
    let cylCount: Int

    var id: Int { index }

    var blownLabel: String? {
        switch blown {
        case 1: return "TURBO"
        case 2: return "SUPERCHARGED"
        default: return nil
        }
    }

    var displacementLabel: String {
        if litres >= 1.0 {
            return String(format: "%.1f L", locale: Locale(identifier: "en_US_POSIX"), litres)
        }
        return "\(Int((litres * 1000.0).rounded())) cc"
    }

    static func parse(index: Int, raw: String) -> EngineMetadata? {
        let parts = raw.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
        guard parts.count >= 9,
              let redline = Double(parts[2]),
              let idle = Double(parts[3]),
              let gears = Int(parts[4]),
              let prop = Int(parts[5]),
              let litres = Double(parts[6]),
              let blown = Int(parts[7]),
              let cylCount = Int(parts[8]) else {
            return nil
        }
        return EngineMetadata(
            index: index,
            name: parts[0],
            blurb: parts[1],
            redline: redline,
            idle: idle,
            gears: gears,
            propeller: prop != 0,
            litres: litres,
            blown: blown,
            cylCount: cylCount
        )
    }
}

struct TelemetrySnapshot: Equatable {
    var rpm: Double = 0
    var throttle: Double = 0
    var pedal: Double = 0
    var brake: Double = 0
    var clutch: Double = 1
    var map: Double = 1
    var boost: Double = 0
    var kmh: Double = 0
    var kw: Double = 0
    var nm: Double = 0
    var slip: Double = 0
    var g: Double = 0
    var cpuLoad: Double = 0
    var volume: Double = 0.85
    var gear: Int = 0
    var running: Bool = false
    var limiter: Bool = false
    var shifting: Bool = false
    var clutchSlip: Bool = false
    var tractionActive: Bool = false
    var launchControl: Bool = false
    var automatic: Bool = true
    var tcOn: Bool = true
    var tooFastWarning: Bool = false
    var switchingEngine: Bool = false
    var recording: Bool = false
    var engineIndex: Int = 0
    var mic: Int = 0
    var xrunCount: Int = 0
    var ecoMode: Bool = false
}

enum PedalMixer {
    static func mixThrottle(touchGas: Double, latchedThrottle: Double, blipping: Bool) -> Double {
        let g = min(max(touchGas, 0.0), 1.0)
        let l = min(max(latchedThrottle, 0.0), 1.0)
        return max(g, max(l, blipping ? 0.85 : 0.0))
    }

    static func formatGear(_ gear: Int, propeller: Bool) -> String {
        if propeller { return "PROP" }
        return gear <= 0 ? "N" : "\(gear)"
    }

    static func micLabel(_ mic: Int) -> String {
        switch mic {
        case 0: return "Outside"
        case 1: return "Engine bay"
        default: return "Cabin"
        }
    }
}
