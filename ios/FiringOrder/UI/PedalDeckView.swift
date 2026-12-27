import SwiftUI
import UIKit

struct PedalDeckView: View {
    let isPropeller: Bool
    let touchGas: Double
    let touchBrake: Double
    let touchClutch: Double
    let latchedThrottle: Double
    let onGasChange: (Double) -> Void
    let onBrakeChange: (Double) -> Void
    let onClutchChange: (Double) -> Void
    let onLatchedThrottleChange: (Double) -> Void
    let onBlip: () -> Void
    let onShift: (Int) -> Void

    var body: some View {
        VStack(spacing: 8) {
            // Hold-throttle slider + BLIP
            HStack(spacing: 10) {
                Text("HOLD \(Int((latchedThrottle * 100).rounded()))%")
                    .font(.system(size: 10, weight: .semibold, design: .monospaced))
                    .foregroundColor(latchedThrottle > 0 ? FiringColors.green : FiringColors.textSecondary)
                    .frame(width: 66, alignment: .leading)

                Slider(
                    value: Binding(
                        get: { latchedThrottle },
                        set: { onLatchedThrottleChange($0) }
                    ),
                    in: 0...1
                )
                .tint(FiringColors.green)

                Button(action: onBlip) {
                    Text("BLIP")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(FiringColors.cyan)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(FiringColors.cyanDim)
                        .overlay(RoundedRectangle(cornerRadius: 8).stroke(FiringColors.cyan.opacity(0.7), lineWidth: 1))
                        .cornerRadius(8)
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(FiringColors.surface)
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(FiringColors.outline, lineWidth: 1))
            .cornerRadius(12)

            // Multi-touch pedal row
            GeometryReader { geo in
                let spacing: CGFloat = 8
                let totalW = geo.size.width
                if isPropeller {
                    let brakeW = (totalW - spacing) * 0.37
                    let gasW = (totalW - spacing) * 0.63
                    HStack(spacing: spacing) {
                        MultiTouchPedalView(
                            label: "BRAKE",
                            value: touchBrake,
                            color: UIColor(red: 239/255, green: 68/255, blue: 68/255, alpha: 1),
                            proportional: true,
                            minPress: 0.55,
                            onChange: onBrakeChange
                        )
                        .frame(width: brakeW)

                        MultiTouchPedalView(
                            label: "GAS",
                            value: touchGas,
                            color: UIColor(red: 34/255, green: 197/255, blue: 94/255, alpha: 1),
                            proportional: true,
                            minPress: 0.18,
                            onChange: onGasChange
                        )
                        .frame(width: gasW)
                    }
                } else {
                    let unit = (totalW - spacing * 3) / 4.0
                    HStack(spacing: spacing) {
                        VStack(spacing: 6) {
                            ShiftButton(label: "+", sub: "UP", color: FiringColors.cyan) { onShift(1) }
                                .frame(maxHeight: .infinity)
                            ShiftButton(label: "N", sub: "NEUTRAL", color: FiringColors.textSecondary) { onShift(0) }
                                .frame(height: max(40, geo.size.height * 0.24))
                            ShiftButton(label: "−", sub: "DOWN", color: FiringColors.cyan) { onShift(-1) }
                                .frame(maxHeight: .infinity)
                        }
                        .frame(width: unit * 0.78)

                        MultiTouchPedalView(
                            label: "CLUTCH",
                            value: touchClutch,
                            color: UIColor(red: 245/255, green: 158/255, blue: 11/255, alpha: 1),
                            proportional: false,
                            minPress: 1.0,
                            onChange: onClutchChange
                        )
                        .frame(width: unit * 0.78)

                        MultiTouchPedalView(
                            label: "BRAKE",
                            value: touchBrake,
                            color: UIColor(red: 239/255, green: 68/255, blue: 68/255, alpha: 1),
                            proportional: true,
                            minPress: 0.55,
                            onChange: onBrakeChange
                        )
                        .frame(width: unit * 1.1)

                        MultiTouchPedalView(
                            label: "GAS",
                            value: touchGas,
                            color: UIColor(red: 34/255, green: 197/255, blue: 94/255, alpha: 1),
                            proportional: true,
                            minPress: 0.18,
                            onChange: onGasChange
                        )
                        .frame(maxWidth: .infinity)
                    }
                }
            }
        }
    }
}

private struct ShiftButton: View {
    let label: String
    let sub: String
    let color: Color
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 1) {
                Text(label)
                    .font(.system(size: 22, weight: .black, design: .monospaced))
                    .foregroundColor(color)
                Text(sub)
                    .font(.system(size: 9, weight: .medium, design: .monospaced))
                    .foregroundColor(FiringColors.textMuted)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(FiringColors.surface)
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(color.opacity(0.5), lineWidth: 1))
            .cornerRadius(12)
        }
    }
}
