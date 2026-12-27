import SwiftUI

struct InstrumentClusterView: View {
    let engine: EngineMetadata?
    @ObservedObject var telemetryStore: TelemetryStore
    let compact: Bool

    var body: some View {
        let t = telemetryStore.snapshot
        let redline = engine?.redline ?? 7000
        let scale = redline * 1.08
        let rpmFrac = min(max(t.rpm / scale, 0), 1)
        let shiftZone = (redline * 0.93) / scale
        let redZone = redline / scale
        let isProp = engine?.propeller ?? false
        let shiftNow = !isProp && t.gear > 0 && t.gear < (engine?.gears ?? 6) && t.rpm > redline * 0.93
        let cpuPct = Int((t.cpuLoad * 100.0).rounded())

        VStack(spacing: compact ? 8 : 12) {
            // Top row: RPM + Gear + Speed
            HStack(alignment: .center) {
                VStack(alignment: .leading, spacing: 3) {
                    HStack(alignment: .lastTextBaseline, spacing: 4) {
                        Text(String(format: "%5d", Int(t.rpm.rounded())))
                            .font(.system(size: compact ? 28 : 40, weight: .bold, design: .monospaced))
                            .monospacedDigit()
                            .foregroundColor(t.limiter ? FiringColors.red : (shiftNow ? FiringColors.amber : FiringColors.textPrimary))
                        Text("RPM")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(FiringColors.textSecondary)
                    }
                    if t.limiter || shiftNow {
                        StatusBadge(text: t.limiter ? "LIMIT" : "▲ SHIFT",
                                    color: t.limiter ? FiringColors.red : FiringColors.green)
                    } else {
                        StatusBadge(text: t.running ? "RUNNING" : "OFF",
                                    color: t.running ? FiringColors.green : FiringColors.amber)
                    }
                }

                Spacer()

                // Gear badge
                VStack(spacing: 1) {
                    Text("GEAR")
                        .font(.system(size: 9, weight: .semibold, design: .monospaced))
                        .foregroundColor(FiringColors.textMuted)
                    Text(PedalMixer.formatGear(t.gear, propeller: isProp))
                        .font(.system(size: compact ? 24 : 32, weight: .black, design: .monospaced))
                        .foregroundColor(t.gear == 0 && !isProp ? FiringColors.cyan : FiringColors.textPrimary)
                }
                .padding(.horizontal, compact ? 16 : 22)
                .padding(.vertical, compact ? 5 : 8)
                .background(FiringColors.surfaceElevated)
                .overlay(
                    RoundedRectangle(cornerRadius: 12)
                        .stroke(t.limiter ? FiringColors.red : (shiftNow ? FiringColors.green : FiringColors.outline), lineWidth: 1.5)
                )
                .cornerRadius(12)

                Spacer()

                VStack(alignment: .trailing, spacing: 3) {
                    HStack(alignment: .lastTextBaseline, spacing: 4) {
                        Text(String(format: "%3d", Int(t.kmh.rounded())))
                            .font(.system(size: compact ? 26 : 36, weight: .bold, design: .monospaced))
                            .monospacedDigit()
                            .foregroundColor(FiringColors.textPrimary)
                        Text("km/h")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(FiringColors.textSecondary)
                    }
                    HStack(spacing: 4) {
                        if t.ecoMode {
                            Text("ECO")
                                .font(.system(size: 10, weight: .bold, design: .monospaced))
                                .foregroundColor(FiringColors.cyan)
                        }
                        Text(t.xrunCount > 0 ? "CPU \(cpuPct)% · \(t.xrunCount) xrun" : "CPU \(cpuPct)%")
                            .font(.system(size: 10, weight: .medium, design: .monospaced))
                            .foregroundColor(cpuPct > 85 ? FiringColors.red : (t.xrunCount > 0 ? FiringColors.amber : FiringColors.textMuted))
                    }
                }
            }

            // Segmented LED RPM bar
            Canvas { ctx, size in
                let segments = 32
                let gap: CGFloat = 3
                let segW = (size.width - gap * CGFloat(segments - 1)) / CGFloat(segments)
                let lit = Int(rpmFrac * Double(segments))
                for i in 0..<segments {
                    let pos = (Double(i) + 0.5) / Double(segments)
                    let base: Color = pos >= redZone ? FiringColors.red : (pos >= shiftZone ? FiringColors.amber : (pos >= 0.65 ? FiringColors.lime : FiringColors.green))
                    let isLit = i < lit || (t.limiter && pos >= redZone)
                    let rect = CGRect(x: CGFloat(i) * (segW + gap), y: 0, width: segW, height: size.height)
                    ctx.fill(Path(roundedRect: rect, cornerRadius: 3), with: .color(isLit ? base : base.opacity(0.14)))
                }
            }
            .frame(height: compact ? 18 : 24)

            // Bipolar G-meter with peak markers
            HStack(spacing: 8) {
                let displayG = abs(t.g) < 0.005 ? 0.0 : t.g
                Text(String(format: "%+.2f g", displayG))
                    .font(.system(size: 10, weight: .medium, design: .monospaced))
                    .foregroundColor(displayG > 0.05 ? FiringColors.green : (displayG < -0.05 ? FiringColors.red : FiringColors.textSecondary))
                    .frame(width: 52, alignment: .leading)

                Canvas { ctx, size in
                    let maxG = 1.6
                    let mid = size.width / 2
                    ctx.fill(Path(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: 4), with: .color(FiringColors.surfaceElevated))
                    let clamped = min(max(displayG / maxG, -1), 1)
                    if clamped > 0 {
                        ctx.fill(Path(CGRect(x: mid, y: 0, width: mid * clamped, height: size.height)), with: .color(FiringColors.green))
                    } else if clamped < 0 {
                        let w = mid * (-clamped)
                        ctx.fill(Path(CGRect(x: mid - w, y: 0, width: w, height: size.height)), with: .color(FiringColors.red))
                    }
                    if telemetryStore.peakPosG > 0.03 {
                        let px = mid + mid * min(max(telemetryStore.peakPosG / maxG, 0), 1)
                        ctx.fill(Path(CGRect(x: min(max(px - 1.5, 0), size.width - 3), y: 0, width: 3, height: size.height)), with: .color(FiringColors.amber))
                    }
                    if telemetryStore.peakNegG < -0.03 {
                        let nx = mid + mid * min(max(telemetryStore.peakNegG / maxG, -1), 0)
                        ctx.fill(Path(CGRect(x: min(max(nx - 1.5, 0), size.width - 3), y: 0, width: 3, height: size.height)), with: .color(FiringColors.amber))
                    }
                    ctx.fill(Path(CGRect(x: mid - 1, y: 0, width: 2, height: size.height)), with: .color(FiringColors.textMuted))
                }
                .frame(height: compact ? 12 : 16)

                Text(String(format: "PK %.2f", max(abs(telemetryStore.peakPosG), abs(telemetryStore.peakNegG))))
                    .font(.system(size: 10, weight: .medium, design: .monospaced))
                    .foregroundColor(FiringColors.textMuted)
                    .frame(width: 50, alignment: .trailing)
            }

            // Metrics row
            HStack {
                MetricCell(label: "POWER", value: "\(Int(t.kw.rounded())) kW")
                Spacer()
                MetricCell(label: "TORQUE", value: "\(Int(t.nm.rounded())) Nm")
                Spacer()
                let isBlown = (engine?.blown ?? 0) > 0
                let pressureText = isBlown
                    ? String(format: "%+.2f bar", t.boost)
                    : String(format: "%.2f bar", t.map * 1.013)
                MetricCell(label: isBlown ? "BOOST" : "MAP", value: pressureText, highlight: t.boost > 0.05)
                Spacer()
                MetricCell(label: "GAS", value: "\(Int((t.throttle * 100).rounded()))%")
                Spacer()
                MetricCell(label: "BRAKE", value: "\(Int((t.brake * 100).rounded()))%")
            }

            // Event strip
            if let event = activeEvent(t) {
                Text(event.0)
                    .font(.system(size: 11, weight: .bold))
                    .foregroundColor(event.1)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 4)
                    .background(event.1.opacity(0.16))
                    .overlay(RoundedRectangle(cornerRadius: 8).stroke(event.1.opacity(0.5), lineWidth: 1))
                    .cornerRadius(8)
            }
        }
        .padding(.horizontal, compact ? 12 : 18)
        .padding(.vertical, compact ? 10 : 14)
        .background(FiringColors.surface)
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(FiringColors.outline, lineWidth: 1))
        .cornerRadius(16)
    }

    private func activeEvent(_ t: TelemetrySnapshot) -> (String, Color)? {
        if t.launchControl { return ("LAUNCH CONTROL — RELEASE BRAKE", FiringColors.amber) }
        if abs(t.slip) > 0.3 && t.kmh > 1.0 {
            return (t.slip > 0 ? "WHEELSPIN" : "WHEELS LOCKING", FiringColors.red)
        }
        if t.tractionActive { return ("TRACTION CONTROL", FiringColors.amber) }
        if t.clutchSlip { return ("CLUTCH SLIPPING", FiringColors.textSecondary) }
        return nil
    }
}

private struct StatusBadge: View {
    let text: String
    let color: Color
    var body: some View {
        Text(text)
            .font(.system(size: 10, weight: .bold, design: .monospaced))
            .foregroundColor(color)
            .padding(.horizontal, 8)
            .padding(.vertical, 2)
            .background(color.opacity(0.16))
            .cornerRadius(6)
    }
}

private struct MetricCell: View {
    let label: String
    let value: String
    var highlight: Bool = false
    var body: some View {
        VStack(spacing: 1) {
            Text(label)
                .font(.system(size: 9, weight: .medium, design: .monospaced))
                .foregroundColor(FiringColors.textMuted)
            Text(value)
                .font(.system(size: 12, weight: .semibold, design: .monospaced))
                .monospacedDigit()
                .foregroundColor(highlight ? FiringColors.cyan : FiringColors.textPrimary)
        }
    }
}
