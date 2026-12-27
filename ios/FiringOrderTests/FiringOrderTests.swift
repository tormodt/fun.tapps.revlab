import XCTest
@testable import FiringOrder

final class FiringOrderTests: XCTestCase {

    func testParsesValidMetadataLine() {
        let raw = "Muscle V8\t6.2 L cross-plane, X-pipe, street mufflers\t6600\t750\t6\t0\t6.2\t0\t8"
        let parsed = EngineMetadata.parse(index: 0, raw: raw)
        XCTAssertNotNil(parsed)
        XCTAssertEqual(parsed?.index, 0)
        XCTAssertEqual(parsed?.name, "Muscle V8")
        XCTAssertEqual(parsed?.redline ?? 0, 6600, accuracy: 0.001)
        XCTAssertEqual(parsed?.gears, 6)
        XCTAssertFalse(parsed?.propeller ?? true)
        XCTAssertEqual(parsed?.displacementLabel, "6.2 L")
        XCTAssertNil(parsed?.blownLabel)
        XCTAssertEqual(parsed?.cylCount, 8)
    }

    func testFormatsSmallDisplacementAndBlownLabels() {
        let raw = "Two-stroke Dirt Bike\t200 cc single\t11000\t1500\t5\t0\t0.2\t1\t1"
        let parsed = EngineMetadata.parse(index: 14, raw: raw)!
        XCTAssertEqual(parsed.displacementLabel, "200 cc")
        XCTAssertEqual(parsed.blownLabel, "TURBO")
    }

    func testMixesThrottleAndFormatsGear() {
        XCTAssertEqual(PedalMixer.mixThrottle(touchGas: 0, latchedThrottle: 0, blipping: false), 0, accuracy: 0.0001)
        XCTAssertEqual(PedalMixer.mixThrottle(touchGas: 0.2, latchedThrottle: 0.3, blipping: true), 0.85, accuracy: 0.0001)
        XCTAssertEqual(PedalMixer.mixThrottle(touchGas: 0.95, latchedThrottle: 0.3, blipping: true), 0.95, accuracy: 0.0001)
        XCTAssertEqual(PedalMixer.formatGear(0, propeller: false), "N")
        XCTAssertEqual(PedalMixer.formatGear(4, propeller: false), "4")
        XCTAssertEqual(PedalMixer.formatGear(0, propeller: true), "PROP")
    }

    func testNativeBridgeLoadsAll25Engines() {
        let vm = FiringOrderViewModel()
        XCTAssertEqual(vm.engines.count, 25)
        XCTAssertEqual(vm.engines.first?.name, "Muscle V8")
        XCTAssertEqual(vm.currentEngine?.index, 0)
        XCTAssertEqual(vm.telemetryStore.snapshot.engineIndex, 0)
    }
}
