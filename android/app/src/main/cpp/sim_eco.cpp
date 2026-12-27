#include "sim_iface.h"

// Include standard headers at global scope before placing generated firing-order code in its own namespace.
#if defined(__SSE2__) || defined(_M_X64)
  #include <xmmintrin.h>
#endif
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#define FIRING_ORDER_NO_APP
namespace fo_eco {
#include "firing_order_eco_gen.inc"
}  // namespace fo_eco

namespace {

class EcoEngineInstance final : public ISimEngineInstance {
public:
    explicit EcoEngineInstance(const fo_eco::EngineSpec& spec)
        : engine(spec) {
        engine.setCold(0);
        engine.start();
        driver.reset();
    }

    int sampleRate() const override { return fo_eco::RATE; }

    void render(float* outStereo, int frames, double fade0, double fade1) override {
        studio.render(engine, outStereo, frames, fade0, fade1);
    }

    void driveAuto(double dt) override { driver.drive(engine, dt); }
    void resetAuto() override { driver.reset(); }

    void setPedals(double throttle, double brake, double clutch) override {
        engine.setThrottle(throttle);
        engine.setBrake(brake);
        engine.setClutch(clutch);
    }

    void setAutomatic(bool on) override { engine.setAutomatic(on); }
    void setTraction(bool on) override { engine.setTraction(on); }
    bool shift(int dir) override { return engine.userShift(dir) == fo_eco::Engine::Shift::TooFast; }
    void neutral() override { engine.neutral(); }
    void toggleIgnition() override { engine.toggleIgnition(); }
    void coldStart() override { engine.coldStart(); }
    void setMic(int mic) override { studio.mic.store(mic); }
    void setVolume(double volume) override { studio.volume.store(volume); }
    void hold(double rpm, double gas, bool cut, bool on) override { engine.hold(rpm, gas, cut, on); }
    void releaseHold() override { engine.release(); }

    SimTelemetry telemetry() const override {
        const fo_eco::Telemetry t = engine.telemetry();
        SimTelemetry out;
        out.rpm = t.rpm; out.throttle = t.throttle; out.pedal = t.pedal;
        out.brake = t.brake; out.clutch = t.clutch; out.map = t.map;
        out.boost = t.boost; out.kmh = t.kmh; out.kw = t.kw; out.nm = t.nm;
        out.slip = t.slip; out.g = t.g; out.gear = t.gear;
        out.running = t.running; out.limiter = t.limiter; out.shifting = t.shifting;
        out.clutchSlip = t.clutchSlip; out.traction = t.traction; out.launch = t.launch;
        out.automatic = t.automatic; out.tcOn = t.tcOn;
        return out;
    }

private:
    fo_eco::Engine engine;
    fo_eco::Studio studio;
    fo_eco::AutoDriver driver;
};

class EcoBackend final : public ISimBackend {
public:
    EcoBackend() : specs(fo_eco::makeEngines()) {}

    int sampleRate() const override { return fo_eco::RATE; }
    int engineCount() const override { return static_cast<int>(specs.size()); }

    SimEngineMeta engineMeta(int index) const override {
        SimEngineMeta m;
        if (index < 0 || index >= static_cast<int>(specs.size())) return m;
        const auto& s = specs[index];
        m.name = s.name;
        m.blurb = s.blurb;
        m.redline = s.redline;
        m.idle = s.idle;
        m.gears = s.gears;
        m.propeller = s.propeller;
        m.litres = s.litres;
        m.blown = static_cast<int>(s.blown);
        m.cylCount = static_cast<int>(s.cyl.size());
        return m;
    }

    std::unique_ptr<ISimEngineInstance> createEngine(int index) const override {
        if (specs.empty()) return nullptr;
        const int idx = std::max(0, std::min(static_cast<int>(specs.size()) - 1, index));
        return std::make_unique<EcoEngineInstance>(specs[idx]);
    }

private:
    std::vector<fo_eco::EngineSpec> specs;
};

}  // namespace

std::unique_ptr<ISimBackend> createEcoBackend() {
    return std::make_unique<EcoBackend>();
}
