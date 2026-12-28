import SwiftUI
import UIKit

struct CockpitView: View {
    @ObservedObject var viewModel: FiringOrderViewModel
    @ObservedObject var telemetryStore: TelemetryStore
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass

    @State private var showGarageSheet = false
    @State private var showAboutSheet = false

    var body: some View {
        GeometryReader { geo in
            let isExpanded = horizontalSizeClass == .regular && geo.size.width >= 820
            let isLandscapeCompact = !isExpanded && geo.size.width > geo.size.height && geo.size.width >= 580

            ZStack(alignment: .top) {
                FiringColors.background.ignoresSafeArea()

                // Hidden hardware keyboard responder for iPad keyboards
                KeyPressCatcher(
                    onKeyDown: { viewModel.handleKeyDown($0) },
                    onKeyUp: { viewModel.handleKeyUp($0) }
                )
                .frame(width: 0, height: 0)
                .allowsHitTesting(false)

                if isExpanded {
                    expandedLayout
                        .padding(14)
                } else if isLandscapeCompact {
                    landscapeLayout
                        .padding(10)
                } else {
                    compactLayout
                        .padding(.horizontal, 10)
                        .padding(.vertical, 8)
                }

                if let msg = viewModel.audioError ?? viewModel.bannerMessage {
                    Text(msg)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundColor(FiringColors.textPrimary)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(viewModel.audioError != nil ? FiringColors.redDim : FiringColors.surfaceElevated)
                        .overlay(
                            RoundedRectangle(cornerRadius: 10)
                                .stroke(viewModel.audioError != nil ? FiringColors.red : FiringColors.amber, lineWidth: 1)
                        )
                        .cornerRadius(10)
                        .padding(.top, 58)
                        .padding(.horizontal, 16)
                        .transition(.opacity)
                }
            }
        }
        .sheet(isPresented: $showGarageSheet) {
            NavigationStack {
                VStack {
                    EngineListView(
                        engines: viewModel.engines,
                        selectedIndex: viewModel.selectedEngineIndex,
                        telemetryStore: telemetryStore,
                        onSelect: { idx in
                            viewModel.selectEngine(idx)
                            showGarageSheet = false
                        }
                    )
                    .padding()
                }
                .background(FiringColors.background.ignoresSafeArea())
                .navigationTitle("Engine Garage (\(viewModel.engines.count))")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") { showGarageSheet = false }
                    }
                }
            }
            .preferredColorScheme(.dark)
        }
        .sheet(isPresented: $showAboutSheet) {
            AboutCreditsView()
                .preferredColorScheme(.dark)
        }
        .sheet(item: Binding(
            get: { viewModel.shareURL.map { IdentifiableURL(url: $0) } },
            set: { if $0 == nil { viewModel.shareURL = nil } }
        )) { item in
            ShareSheet(url: item.url)
        }
    }

    private var expandedLayout: some View {
        HStack(spacing: 14) {
            VStack(spacing: 8) {
                HStack {
                    Text("REV LAB")
                        .font(.system(size: 18, weight: .bold))
                        .foregroundColor(FiringColors.textPrimary)
                    Spacer()
                    Text(viewModel.ecoMode ? "ECO 48kHz" : "LIVE 96kHz")
                        .font(.system(size: 10, weight: .semibold, design: .monospaced))
                        .foregroundColor(FiringColors.cyan)
                }
                EngineListView(
                    engines: viewModel.engines,
                    selectedIndex: viewModel.selectedEngineIndex,
                    telemetryStore: telemetryStore,
                    onSelect: { viewModel.selectEngine($0) }
                )
            }
            .padding(12)
            .frame(width: 320)
            .background(FiringColors.surface.opacity(0.65))
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(FiringColors.outline, lineWidth: 1))
            .cornerRadius(16)

            VStack(spacing: 10) {
                topEngineBar(showGarageButton: false)
                InstrumentClusterView(
                    engine: viewModel.currentEngine,
                    telemetryStore: telemetryStore,
                    compact: false
                )
                controlStrip(inlineVolume: true)
                PedalDeckView(
                    isPropeller: viewModel.currentEngine?.propeller ?? false,
                    touchGas: viewModel.touchGas,
                    touchBrake: viewModel.touchBrake,
                    touchClutch: viewModel.touchClutch,
                    latchedThrottle: viewModel.latchedThrottle,
                    onGasChange: { viewModel.setGasTouch($0) },
                    onBrakeChange: { viewModel.setBrakeTouch($0) },
                    onClutchChange: { viewModel.setClutchTouch($0) },
                    onLatchedThrottleChange: { viewModel.setLatchedThrottle($0) },
                    onBlip: { viewModel.blipThrottle() },
                    onShift: { viewModel.shift($0) }
                )
            }
        }
    }

    private var landscapeLayout: some View {
        HStack(spacing: 10) {
            VStack(spacing: 8) {
                topEngineBar(showGarageButton: true)
                InstrumentClusterView(
                    engine: viewModel.currentEngine,
                    telemetryStore: telemetryStore,
                    compact: true
                )
                controlStrip(inlineVolume: false)
                volumeBar
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity)

            PedalDeckView(
                isPropeller: viewModel.currentEngine?.propeller ?? false,
                touchGas: viewModel.touchGas,
                touchBrake: viewModel.touchBrake,
                touchClutch: viewModel.touchClutch,
                latchedThrottle: viewModel.latchedThrottle,
                onGasChange: { viewModel.setGasTouch($0) },
                onBrakeChange: { viewModel.setBrakeTouch($0) },
                onClutchChange: { viewModel.setClutchTouch($0) },
                onLatchedThrottleChange: { viewModel.setLatchedThrottle($0) },
                onBlip: { viewModel.blipThrottle() },
                onShift: { viewModel.shift($0) }
            )
            .frame(maxWidth: .infinity)
        }
    }

    private var compactLayout: some View {
        VStack(spacing: 8) {
            topEngineBar(showGarageButton: true)
            InstrumentClusterView(
                engine: viewModel.currentEngine,
                telemetryStore: telemetryStore,
                compact: true
            )
            controlStrip(inlineVolume: false)
            volumeBar
            PedalDeckView(
                isPropeller: viewModel.currentEngine?.propeller ?? false,
                touchGas: viewModel.touchGas,
                touchBrake: viewModel.touchBrake,
                touchClutch: viewModel.touchClutch,
                latchedThrottle: viewModel.latchedThrottle,
                onGasChange: { viewModel.setGasTouch($0) },
                onBrakeChange: { viewModel.setBrakeTouch($0) },
                onClutchChange: { viewModel.setClutchTouch($0) },
                onLatchedThrottleChange: { viewModel.setLatchedThrottle($0) },
                onBlip: { viewModel.blipThrottle() },
                onShift: { viewModel.shift($0) }
            )
        }
    }

    private func topEngineBar(showGarageButton: Bool) -> some View {
        let engine = viewModel.currentEngine
        return HStack(spacing: 4) {
            Button { viewModel.prevEngine() } label: {
                Image(systemName: "chevron.left")
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundColor(FiringColors.textPrimary)
                    .frame(width: 36, height: 36)
            }

            Button {
                if showGarageButton { showGarageSheet = true }
            } label: {
                VStack(spacing: 1) {
                    HStack(spacing: 6) {
                        Text(engine.map { "\($0.index + 1). \($0.name)" } ?? "Loading…")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundColor(FiringColors.textPrimary)
                            .lineLimit(1)
                        if telemetryStore.snapshot.switchingEngine {
                            ProgressView()
                                .scaleEffect(0.7)
                                .tint(FiringColors.cyan)
                        }
                    }
                    Text(engine?.blurb ?? "")
                        .font(.system(size: 10, design: .monospaced))
                        .foregroundColor(FiringColors.textSecondary)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(.plain)

            Button { viewModel.nextEngine() } label: {
                Image(systemName: "chevron.right")
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundColor(FiringColors.textPrimary)
                    .frame(width: 36, height: 36)
            }

            if showGarageButton {
                Button { showGarageSheet = true } label: {
                    Image(systemName: "slider.horizontal.3")
                        .foregroundColor(FiringColors.cyan)
                        .frame(width: 34, height: 34)
                }
            }

            Button { viewModel.toggleRecording() } label: {
                Image(systemName: viewModel.isRecording ? "stop.circle.fill" : "record.circle")
                    .foregroundColor(viewModel.isRecording ? FiringColors.red : FiringColors.textSecondary)
                    .frame(width: 34, height: 34)
            }

            if viewModel.lastRecordingURL != nil && !viewModel.isRecording {
                Button { viewModel.shareLastRecording() } label: {
                    Image(systemName: "square.and.arrow.up")
                        .foregroundColor(FiringColors.cyan)
                        .frame(width: 34, height: 34)
                }
            }

            Button { showAboutSheet = true } label: {
                Image(systemName: "info.circle")
                    .foregroundColor(FiringColors.textSecondary)
                    .frame(width: 34, height: 34)
            }
            .accessibilityLabel("About & Credits")
        }
        .padding(.horizontal, 4)
        .padding(.vertical, 4)
        .background(FiringColors.surface)
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(FiringColors.outline, lineWidth: 1))
        .cornerRadius(14)
    }

    private func controlStrip(inlineVolume: Bool) -> some View {
        let isProp = viewModel.currentEngine?.propeller ?? false
        let running = telemetryStore.snapshot.running
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ToggleChip(
                    label: running ? "IGN ON" : "START",
                    active: running,
                    activeColor: FiringColors.green,
                    systemImage: "power"
                ) { viewModel.toggleIgnition() }

                ToggleChip(label: "COLD START", active: false, activeColor: FiringColors.cyan) {
                    viewModel.coldStart()
                }
                ToggleChip(label: "AUTO DRIVE", active: viewModel.autoDrive, activeColor: FiringColors.amber) {
                    viewModel.toggleAutoDrive()
                }
                if !isProp {
                    ToggleChip(
                        label: viewModel.autoGearbox ? "AUTO GBX" : "MANUAL GBX",
                        active: viewModel.autoGearbox,
                        activeColor: FiringColors.cyan
                    ) { viewModel.toggleAutoGearbox() }

                    ToggleChip(
                        label: viewModel.tractionControl ? "TC ON" : "TC OFF",
                        active: viewModel.tractionControl,
                        activeColor: FiringColors.green
                    ) { viewModel.toggleTractionControl() }
                }
                ToggleChip(
                    label: viewModel.ecoMode ? "ECO 48k" : "HQ 96k",
                    active: viewModel.ecoMode,
                    activeColor: FiringColors.cyan
                ) { viewModel.toggleEcoMode() }

                ToggleChip(
                    label: PedalMixer.micLabel(viewModel.mic).uppercased(),
                    active: viewModel.mic != 0,
                    activeColor: FiringColors.cyan,
                    systemImage: "mic.fill"
                ) { viewModel.cycleMic() }

                if inlineVolume {
                    HStack(spacing: 6) {
                        Image(systemName: "speaker.wave.2.fill")
                            .font(.system(size: 13))
                            .foregroundColor(FiringColors.textSecondary)
                        Slider(value: Binding(get: { viewModel.volume }, set: { viewModel.setVolume($0) }), in: 0...1.5)
                            .tint(FiringColors.cyan)
                            .frame(width: 110)
                        Text("\(Int((viewModel.volume * 100).rounded()))%")
                            .font(.system(size: 10, weight: .medium, design: .monospaced))
                            .foregroundColor(FiringColors.textSecondary)
                            .frame(width: 36, alignment: .trailing)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(FiringColors.surface)
                    .overlay(RoundedRectangle(cornerRadius: 10).stroke(FiringColors.outline, lineWidth: 1))
                    .cornerRadius(10)
                }
            }
        }
    }

    private var volumeBar: some View {
        HStack(spacing: 8) {
            Image(systemName: "speaker.wave.2.fill")
                .font(.system(size: 14))
                .foregroundColor(FiringColors.textSecondary)
            Slider(value: Binding(get: { viewModel.volume }, set: { viewModel.setVolume($0) }), in: 0...1.5)
                .tint(FiringColors.cyan)
            Text("\(Int((viewModel.volume * 100).rounded()))%")
                .font(.system(size: 10, weight: .medium, design: .monospaced))
                .foregroundColor(FiringColors.textSecondary)
                .frame(width: 36, alignment: .trailing)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 5)
        .background(FiringColors.surface)
        .overlay(RoundedRectangle(cornerRadius: 10).stroke(FiringColors.outline, lineWidth: 1))
        .cornerRadius(10)
    }
}

private struct ToggleChip: View {
    let label: String
    let active: Bool
    let activeColor: Color
    var systemImage: String? = nil
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                if let systemImage {
                    Image(systemName: systemImage)
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(active ? activeColor : FiringColors.textSecondary)
                } else {
                    Circle()
                        .fill(active ? activeColor : FiringColors.textMuted)
                        .frame(width: 6, height: 6)
                }
                Text(label)
                    .font(.system(size: 11, weight: .bold))
                    .foregroundColor(active ? activeColor : FiringColors.textSecondary)
                    .lineLimit(1)
            }
            .padding(.horizontal, 11)
            .padding(.vertical, 8)
            .background(active ? activeColor.opacity(0.18) : FiringColors.surface)
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(active ? activeColor : FiringColors.outline, lineWidth: 1))
            .cornerRadius(10)
        }
        .buttonStyle(.plain)
    }
}

private struct IdentifiableURL: Identifiable {
    let url: URL
    var id: String { url.path }
}

private struct ShareSheet: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [url], applicationActivities: nil)
    }
    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

private struct KeyPressCatcher: UIViewRepresentable {
    let onKeyDown: (UIKey) -> Bool
    let onKeyUp: (UIKey) -> Bool

    func makeUIView(context: Context) -> KeyCatcherView {
        let v = KeyCatcherView()
        v.onKeyDown = onKeyDown
        v.onKeyUp = onKeyUp
        DispatchQueue.main.async { v.becomeFirstResponder() }
        return v
    }

    func updateUIView(_ uiView: KeyCatcherView, context: Context) {
        uiView.onKeyDown = onKeyDown
        uiView.onKeyUp = onKeyUp
    }
}

final class KeyCatcherView: UIView {
    var onKeyDown: ((UIKey) -> Bool)?
    var onKeyUp: ((UIKey) -> Bool)?

    override var canBecomeFirstResponder: Bool { true }

    override func pressesBegan(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        var handled = false
        for p in presses {
            if let key = p.key, onKeyDown?(key) == true { handled = true }
        }
        if !handled { super.pressesBegan(presses, with: event) }
    }

    override func pressesEnded(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        var handled = false
        for p in presses {
            if let key = p.key, onKeyUp?(key) == true { handled = true }
        }
        if !handled { super.pressesEnded(presses, with: event) }
    }
}

private struct AboutCreditsView: View {
    @Environment(\.dismiss) private var dismiss

    private let mitLicense = """
    MIT License

    Copyright (c) 2026 Meenic

    Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

    The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

    THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
    """

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text("Rev Lab (fun.tapps.revlab) synthesizes 25 engines live at up to 96 kHz with zero audio samples and zero third-party audio libraries.")
                        .font(.system(size: 14))
                        .foregroundColor(FiringColors.textPrimary)

                    Text("Engine physics simulation originally created by Meenic in Meenic/firing-order (MIT License).")
                        .font(.system(size: 13))
                        .foregroundColor(FiringColors.textSecondary)

                    HStack(spacing: 12) {
                        Link("Original Repo", destination: URL(string: "https://github.com/Meenic/firing-order")!)
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundColor(FiringColors.cyan)
                        Link("Info & Web", destination: URL(string: "https://revlab.tapps.fun/info.html")!)
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundColor(FiringColors.cyan)
                    }

                    Text(mitLicense)
                        .font(.system(size: 10, design: .monospaced))
                        .foregroundColor(FiringColors.textSecondary)
                        .padding(12)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(FiringColors.surface)
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(FiringColors.outline, lineWidth: 1))
                        .cornerRadius(10)
                }
                .padding(16)
            }
            .background(FiringColors.background.ignoresSafeArea())
            .navigationTitle("About Rev Lab")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }
}

