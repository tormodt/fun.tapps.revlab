#pragma once

#include <memory>
#include <string>

struct SimEngineMeta {
    std::string name;
    std::string blurb;
    double redline = 0.0;
    double idle = 0.0;
    int gears = 0;
    bool propeller = false;
    double litres = 0.0;
    int blown = 0;
    int cylCount = 0;
};

struct SimTelemetry {
    double rpm = 0.0, throttle = 0.0, pedal = 0.0, brake = 0.0, clutch = 1.0;
    double map = 1.0, boost = 0.0, kmh = 0.0, kw = 0.0, nm = 0.0, slip = 0.0, g = 0.0;
    int gear = 0;
    bool running = false, limiter = false, shifting = false, clutchSlip = false;
    bool traction = false, launch = false, automatic = false, tcOn = true;
};

class ISimEngineInstance {
public:
    virtual ~ISimEngineInstance() = default;
    virtual int sampleRate() const = 0;
    virtual void render(float* outStereo, int frames, double fade0, double fade1) = 0;
    virtual void driveAuto(double dt) = 0;
    virtual void resetAuto() = 0;
    virtual void setPedals(double throttle, double brake, double clutch) = 0;
    virtual void setAutomatic(bool on) = 0;
    virtual void setTraction(bool on) = 0;
    virtual bool shift(int dir) = 0;  // returns true if downshift was rejected (too fast)
    virtual void neutral() = 0;
    virtual void toggleIgnition() = 0;
    virtual void coldStart() = 0;
    virtual void setMic(int mic) = 0;
    virtual void setVolume(double volume) = 0;
    virtual void hold(double rpm, double gas, bool cut, bool on) = 0;
    virtual void releaseHold() = 0;
    virtual SimTelemetry telemetry() const = 0;
};

class ISimBackend {
public:
    virtual ~ISimBackend() = default;
    virtual int sampleRate() const = 0;
    virtual int engineCount() const = 0;
    virtual SimEngineMeta engineMeta(int index) const = 0;
    virtual std::unique_ptr<ISimEngineInstance> createEngine(int index) const = 0;
};

std::unique_ptr<ISimBackend> createHqBackend();
std::unique_ptr<ISimBackend> createEcoBackend();
