import Foundation
import Combine
import UIKit

final class TelemetryStore: ObservableObject {
    @Published var snapshot = TelemetrySnapshot()
    @Published var peakPosG: Double = 0
    @Published var peakNegG: Double = 0
}

final class FiringOrderViewModel: ObservableObject {
    @Published private(set) var engines: [EngineMetadata] = []
    @Published var selectedEngineIndex: Int = 0
    @Published var autoDrive: Bool = false
    @Published var autoGearbox: Bool = true
    @Published var tractionControl: Bool = true
    @Published var mic: Int = 0
    @Published var volume: Double = 0.85
    @Published var ecoMode: Bool = false
    @Published var latchedThrottle: Double = 0
    @Published var touchGas: Double = 0
    @Published var touchBrake: Double = 0
    @Published var touchClutch: Double = 0
    @Published var isRecording: Bool = false
    @Published var lastRecordingURL: URL?
    @Published var shareURL: URL?
    @Published var audioError: String?
    @Published var bannerMessage: String?

    let telemetryStore = TelemetryStore()

    private let bridge = FiringOrderBridge.shared()
    private var pollTimer: Timer?
    private var doubleBuf = [Double](repeating: 0, count: 14)
    private var intBuf = [Int32](repeating: 0, count: 16)
    private var blipUntil: Date = .distantPast
    private var bannerUntil: Date = .distantPast
    private var peakPosAt: Date = .distantPast
    private var peakNegAt: Date = .distantPast
    private var keyGasHeld = false
    private var keyBrakeHeld = false
    private var keyClutchHeld = false
    private var rawTouchGas: Double = 0
    private var rawTouchBrake: Double = 0
    private var rawTouchClutch: Double = 0

    var currentEngine: EngineMetadata? {
        guard engines.indices.contains(selectedEngineIndex) else { return nil }
        return engines[selectedEngineIndex]
    }

    init() {
        bridge.initializeEngine()
        let count = Int(bridge.engineCount())
        engines = (0..<count).compactMap { idx in
            EngineMetadata.parse(index: idx, raw: bridge.engineInfo(at: Int32(idx)))
        }
        startPolling()
    }

    deinit {
        pollTimer?.invalidate()
        bridge.releaseEngine()
    }

    func startAudio() {
        let ok = bridge.startAudio()
        audioError = ok ? nil : "Could not start iOS audio session"
    }

    func stopAudio() {
        if isRecording {
            stopRecording(promptShare: false)
        }
        bridge.stopAudio()
    }

    private func startPolling() {
        pollTimer?.invalidate()
        pollTimer = Timer.scheduledTimer(withTimeInterval: 0.04, repeats: true) { [weak self] _ in
            self?.tick()
        }
    }

    private func tick() {
        let now = Date()
        let blipping = now < blipUntil
        let gas = max(rawTouchGas, keyGasHeld ? 1.0 : 0.0)
        let brake = max(rawTouchBrake, keyBrakeHeld ? 0.85 : 0.0)
        let clutch = max(rawTouchClutch, keyClutchHeld ? 1.0 : 0.0)

        if !autoDrive {
            let effGas = PedalMixer.mixThrottle(touchGas: gas, latchedThrottle: latchedThrottle, blipping: blipping)
            bridge.setThrottle(effGas, brake: brake, clutch: clutch)
        }

        doubleBuf.withUnsafeMutableBufferPointer { dp in
            intBuf.withUnsafeMutableBufferPointer { ip in
                bridge.pollTelemetryDoubles(dp.baseAddress!, count: Int32(dp.count),
                                            ints: ip.baseAddress!, count: Int32(ip.count))
            }
        }

        let snap = TelemetrySnapshot(
            rpm: doubleBuf[0],
            throttle: doubleBuf[1],
            pedal: doubleBuf[2],
            brake: doubleBuf[3],
            clutch: doubleBuf[4],
            map: doubleBuf[5],
            boost: doubleBuf[6],
            kmh: doubleBuf[7],
            kw: doubleBuf[8],
            nm: doubleBuf[9],
            slip: doubleBuf[10],
            g: doubleBuf[11],
            cpuLoad: doubleBuf[12],
            volume: doubleBuf[13],
            gear: Int(intBuf[0]),
            running: intBuf[1] != 0,
            limiter: intBuf[2] != 0,
            shifting: intBuf[3] != 0,
            clutchSlip: intBuf[4] != 0,
            tractionActive: intBuf[5] != 0,
            launchControl: intBuf[6] != 0,
            automatic: intBuf[7] != 0,
            tcOn: intBuf[8] != 0,
            tooFastWarning: intBuf[9] != 0,
            switchingEngine: intBuf[10] != 0,
            recording: intBuf[11] != 0,
            engineIndex: Int(intBuf[12]),
            mic: Int(intBuf[13]),
            xrunCount: Int(intBuf[14]),
            ecoMode: intBuf[15] != 0
        )

        if snap.tooFastWarning {
            showBanner("Too fast for that gear: it would over-rev the engine")
        }

        var pos = telemetryStore.peakPosG
        var neg = telemetryStore.peakNegG
        if snap.g >= pos {
            pos = snap.g
            peakPosAt = now
        } else if now.timeIntervalSince(peakPosAt) > 1.5 {
            pos = max(snap.g, pos * 0.94)
        }
        if snap.g <= neg {
            neg = snap.g
            peakNegAt = now
        } else if now.timeIntervalSince(peakNegAt) > 1.5 {
            neg = min(snap.g, neg * 0.94)
        }
        if abs(pos) < 0.01 { pos = 0 }
        if abs(neg) < 0.01 { neg = 0 }

        telemetryStore.snapshot = snap
        telemetryStore.peakPosG = pos
        telemetryStore.peakNegG = neg

        if isRecording != snap.recording { isRecording = snap.recording }
        let nextBanner = now < bannerUntil ? bannerMessage : nil
        if bannerMessage != nextBanner { bannerMessage = nextBanner }
    }

    func selectEngine(_ index: Int) {
        guard !engines.isEmpty else { return }
        let wrapped = ((index % engines.count) + engines.count) % engines.count
        bridge.selectEngine(Int32(wrapped))
        selectedEngineIndex = wrapped
        latchedThrottle = 0
        telemetryStore.peakPosG = 0
        telemetryStore.peakNegG = 0
    }

    func nextEngine() { selectEngine(selectedEngineIndex + 1) }
    func prevEngine() { selectEngine(selectedEngineIndex - 1) }

    func setGasTouch(_ level: Double) {
        let c = min(max(level, 0), 1)
        rawTouchGas = c
        if touchGas != c { touchGas = c }
        if c > 0 && autoDrive { setAutoDrive(false, message: "Auto-drive off, you have the pedals") }
        if c > 0 && latchedThrottle > 0 { latchedThrottle = 0 }
        pushPedalsNow()
    }

    func setBrakeTouch(_ level: Double) {
        let c = min(max(level, 0), 1)
        rawTouchBrake = c
        if touchBrake != c { touchBrake = c }
        if c > 0 && autoDrive { setAutoDrive(false, message: "Auto-drive off, you have the pedals") }
        if c > 0 && latchedThrottle > 0 { latchedThrottle = 0 }
        pushPedalsNow()
    }

    func setClutchTouch(_ level: Double) {
        let c = min(max(level, 0), 1)
        rawTouchClutch = c
        if touchClutch != c { touchClutch = c }
        pushPedalsNow()
    }

    func setLatchedThrottle(_ level: Double) {
        let c = min(max(level, 0), 1)
        if c > 0 && autoDrive { setAutoDrive(false, message: "Auto-drive off, you have the pedals") }
        latchedThrottle = c
        pushPedalsNow()
    }

    func blipThrottle() {
        blipUntil = Date().addingTimeInterval(0.22)
        if autoDrive { setAutoDrive(false, message: "Auto-drive off, you have the pedals") }
        pushPedalsNow()
    }

    private func pushPedalsNow() {
        guard !autoDrive else { return }
        let gas = max(rawTouchGas, keyGasHeld ? 1.0 : 0.0)
        let brake = max(rawTouchBrake, keyBrakeHeld ? 0.85 : 0.0)
        let clutch = max(rawTouchClutch, keyClutchHeld ? 1.0 : 0.0)
        let eff = PedalMixer.mixThrottle(touchGas: gas, latchedThrottle: latchedThrottle, blipping: Date() < blipUntil)
        bridge.setThrottle(eff, brake: brake, clutch: clutch)
    }

    func shift(_ dir: Int) { bridge.shift(Int32(dir)) }
    func toggleIgnition() { bridge.toggleIgnition() }

    func coldStart() {
        setAutoDrive(false)
        latchedThrottle = 0
        bridge.coldStart()
        showBanner("Cold start: the engine stops first")
    }

    func toggleAutoDrive() {
        let next = !autoDrive
        setAutoDrive(next, message: next ? "Auto-drive on" : "Auto-drive off")
    }

    private func setAutoDrive(_ enabled: Bool, message: String? = nil) {
        autoDrive = enabled
        bridge.setAutoDrive(enabled)
        if let message { showBanner(message) }
    }

    func toggleAutoGearbox() {
        autoGearbox.toggle()
        bridge.setAutoGearbox(autoGearbox)
        showBanner(autoGearbox ? "Automatic gearbox on" : "Manual gearbox: use + / − paddles")
    }

    func toggleTractionControl() {
        tractionControl.toggle()
        bridge.setTractionControl(tractionControl)
        showBanner(tractionControl ? "Traction control on" : "Traction control off: expect wheelspin")
    }

    func toggleEcoMode() {
        if isRecording { stopRecording(promptShare: false) }
        ecoMode.toggle()
        bridge.setEcoMode(ecoMode)
        showBanner(ecoMode ? "ECO 48 kHz simulation (lower CPU)" : "HQ 96 kHz simulation")
    }

    func cycleMic() {
        mic = (mic + 1) % 3
        bridge.setMic(Int32(mic))
    }

    func setVolume(_ value: Double) {
        let c = min(max(value, 0), 1.5)
        volume = c
        bridge.setVolume(c)
    }

    func toggleRecording() {
        if isRecording {
            stopRecording(promptShare: true)
        } else {
            startRecording()
        }
    }

    private func startRecording() {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first!
        let dir = caches.appendingPathComponent("recordings", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let slug = (currentEngine?.name ?? "engine")
            .lowercased()
            .replacingOccurrences(of: "[^a-z0-9]+", with: "_", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: "_"))
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.dateFormat = "yyyyMMdd_HHmmss"
        let url = dir.appendingPathComponent("firing_order_\(slug)_\(fmt.string(from: Date())).wav")
        if bridge.startRecording(toPath: url.path) {
            lastRecordingURL = url
            isRecording = true
            showBanner("Recording \(url.lastPathComponent)")
        } else {
            showBanner("Could not start WAV recording")
        }
    }

    private func stopRecording(promptShare: Bool) {
        _ = bridge.stopRecording()
        isRecording = false
        if let url = lastRecordingURL, FileManager.default.fileExists(atPath: url.path) {
            showBanner("Saved \(url.lastPathComponent)")
            if promptShare { shareURL = url }
        }
    }

    func shareLastRecording() {
        if let url = lastRecordingURL, FileManager.default.fileExists(atPath: url.path) {
            shareURL = url
        } else {
            showBanner("No recording to share yet")
        }
    }

    func handleKeyDown(_ key: UIKey) -> Bool {
        switch key.keyCode {
        case .keyboardW, .keyboardUpArrow:
            keyGasHeld = true
            if autoDrive { setAutoDrive(false, message: "Auto-drive off, you have the pedals") }
            latchedThrottle = 0
            pushPedalsNow()
            return true
        case .keyboardS, .keyboardDownArrow:
            keyBrakeHeld = true
            if autoDrive { setAutoDrive(false, message: "Auto-drive off, you have the pedals") }
            latchedThrottle = 0
            pushPedalsNow()
            return true
        case .keyboardV:
            keyClutchHeld = true
            pushPedalsNow()
            return true
        case .keyboardSpacebar:
            blipThrottle(); return true
        case .keyboardX:
            shift(1); return true
        case .keyboardZ:
            shift(-1); return true
        case .keyboardG:
            toggleAutoGearbox(); return true
        case .keyboardT:
            toggleTractionControl(); return true
        case .keyboardE:
            toggleIgnition(); return true
        case .keyboardK:
            coldStart(); return true
        case .keyboardA:
            toggleAutoDrive(); return true
        case .keyboardC:
            cycleMic(); return true
        case .keyboardR:
            toggleRecording(); return true
        case .keyboardRightArrow, .keyboardN:
            nextEngine(); return true
        case .keyboardLeftArrow, .keyboardP:
            prevEngine(); return true
        case .keyboardEqualSign:
            setVolume(volume + 0.1); return true
        case .keyboardHyphen:
            setVolume(volume - 0.1); return true
        case .keyboard0:
            setLatchedThrottle(0); return true
        case .keyboard1, .keyboard2, .keyboard3, .keyboard4, .keyboard5,
             .keyboard6, .keyboard7, .keyboard8, .keyboard9:
            let d = Double(key.keyCode.rawValue - UIKeyboardHIDUsage.keyboard1.rawValue + 1)
            setLatchedThrottle(d / 9.0)
            return true
        default:
            return false
        }
    }

    func handleKeyUp(_ key: UIKey) -> Bool {
        switch key.keyCode {
        case .keyboardW, .keyboardUpArrow:
            keyGasHeld = false; pushPedalsNow(); return true
        case .keyboardS, .keyboardDownArrow:
            keyBrakeHeld = false; pushPedalsNow(); return true
        case .keyboardV:
            keyClutchHeld = false; pushPedalsNow(); return true
        default:
            return false
        }
    }

    private func showBanner(_ msg: String) {
        bannerUntil = Date().addingTimeInterval(3.5)
        bannerMessage = msg
    }
}
