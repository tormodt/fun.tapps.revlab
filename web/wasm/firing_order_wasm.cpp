#ifdef __EMSCRIPTEN__
  #include <emscripten/emscripten.h>
  #define FO_EXPORT EMSCRIPTEN_KEEPALIVE
#else
  #define FO_EXPORT
#endif

#if defined(__SSE2__) || defined(_M_X64)
  #include <xmmintrin.h>
#endif

#define FIRING_ORDER_NO_APP
#include "firing-order.cpp"

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

namespace {

std::vector<EngineSpec> g_specs;
Studio g_studio;
AutoDriver g_driver;
std::unique_ptr<Engine> g_running;
int g_currentIdx = 0;
bool g_autoDrive = false;
bool g_autoGear = true;
bool g_traction = true;
bool g_tooFast = false;
double g_thr = 0.0, g_brk = 0.0, g_clu = 0.0;
double g_fade = 0.0;
double g_dBuf[14]{};
int32_t g_iBuf[16]{};
std::string g_metaScratch;

void ensureInit() {
    if (!g_specs.empty()) return;
    flushDenormals();
    g_specs = makeEngines();
    g_studio.mic.store(0);
    g_studio.volume.store(0.85);
    if (!g_specs.empty()) {
        g_currentIdx = 0;
        g_running = std::make_unique<Engine>(g_specs[0]);
        g_running->setCold(0);
        g_running->start();
        g_driver.reset();
        g_fade = 0.0;
    }
}

}  // namespace

extern "C" {

FO_EXPORT void fo_init() {
    ensureInit();
}

FO_EXPORT int fo_sample_rate() {
    return RATE;
}

FO_EXPORT int fo_engine_count() {
    ensureInit();
    return static_cast<int>(g_specs.size());
}

FO_EXPORT const char* fo_engine_info(int index) {
    ensureInit();
    if (index < 0 || index >= static_cast<int>(g_specs.size())) return "";
    const EngineSpec& s = g_specs[index];
    g_metaScratch.clear();
    g_metaScratch += s.name;
    g_metaScratch.push_back('\t');
    g_metaScratch += s.blurb;
    g_metaScratch.push_back('\t');
    g_metaScratch += std::to_string(s.redline);
    g_metaScratch.push_back('\t');
    g_metaScratch += std::to_string(s.idle);
    g_metaScratch.push_back('\t');
    g_metaScratch += std::to_string(s.gears);
    g_metaScratch.push_back('\t');
    g_metaScratch += (s.propeller ? "1" : "0");
    g_metaScratch.push_back('\t');
    g_metaScratch += std::to_string(s.litres);
    g_metaScratch.push_back('\t');
    g_metaScratch += std::to_string(static_cast<int>(s.blown));
    g_metaScratch.push_back('\t');
    g_metaScratch += std::to_string(s.cyl.size());
    return g_metaScratch.c_str();
}

FO_EXPORT void fo_select_engine(int index) {
    ensureInit();
    if (g_specs.empty()) return;
    const int idx = std::max(0, std::min(static_cast<int>(g_specs.size()) - 1, index));
    g_currentIdx = idx;
    g_running = std::make_unique<Engine>(g_specs[idx]);
    g_running->setCold(0);
    g_running->start();
    g_driver.reset();
    g_fade = 0.0;
}

FO_EXPORT void fo_set_pedals(double throttle, double brake, double clutch) {
    g_thr = clampd(throttle, 0.0, 1.0);
    g_brk = clampd(brake, 0.0, 1.0);
    g_clu = clampd(clutch, 0.0, 1.0);
}

FO_EXPORT void fo_shift(int dir) {
    ensureInit();
    if (!g_running) return;
    if (dir == 0) {
        g_running->neutral();
    } else if (g_running->userShift(dir > 0 ? 1 : -1) == Engine::Shift::TooFast) {
        g_tooFast = true;
    }
}

FO_EXPORT void fo_toggle_ignition() {
    ensureInit();
    if (g_running) g_running->toggleIgnition();
}

FO_EXPORT void fo_cold_start() {
    ensureInit();
    if (g_running) g_running->coldStart();
}

FO_EXPORT void fo_set_auto_drive(int enabled) {
    ensureInit();
    g_autoDrive = enabled != 0;
    g_driver.reset();
    if (!g_autoDrive && g_running) g_running->neutral();
}

FO_EXPORT void fo_set_auto_gearbox(int enabled) {
    g_autoGear = enabled != 0;
}

FO_EXPORT void fo_set_traction(int enabled) {
    g_traction = enabled != 0;
}

FO_EXPORT void fo_set_mic(int mic) {
    g_studio.mic.store(std::max(0, std::min(2, mic)));
}

FO_EXPORT void fo_set_volume(double volume) {
    g_studio.volume.store(clampd(volume, 0.0, 1.5));
}

FO_EXPORT void fo_render(float* outInterleaved, int frames) {
    ensureInit();
    if (!g_running || !outInterleaved || frames <= 0) return;

    const double dt = static_cast<double>(frames) / static_cast<double>(RATE);
    if (g_autoDrive) {
        g_driver.drive(*g_running, dt);
    } else {
        g_running->setThrottle(g_thr);
        g_running->setBrake(g_brk);
        g_running->setClutch(g_clu);
        g_running->setAutomatic(g_autoGear);
    }
    g_running->setTraction(g_traction);

    const double to = std::min(1.0, g_fade + 0.12 * (static_cast<double>(frames) / 512.0));
    g_studio.render(*g_running, outInterleaved, frames, g_fade, to);
    g_fade = to;
}

FO_EXPORT const double* fo_get_telemetry_d() {
    ensureInit();
    if (!g_running) return g_dBuf;
    const Telemetry t = g_running->telemetry();
    g_dBuf[0] = t.rpm;
    g_dBuf[1] = t.throttle;
    g_dBuf[2] = t.pedal;
    g_dBuf[3] = t.brake;
    g_dBuf[4] = t.clutch;
    g_dBuf[5] = t.map;
    g_dBuf[6] = t.boost;
    g_dBuf[7] = t.kmh;
    g_dBuf[8] = t.kw;
    g_dBuf[9] = t.nm;
    g_dBuf[10] = t.slip;
    g_dBuf[11] = t.g;
    g_dBuf[12] = 0.0;  // CPU filled by AudioWorklet
    g_dBuf[13] = g_studio.volume.load();
    return g_dBuf;
}

FO_EXPORT const int32_t* fo_get_telemetry_i() {
    ensureInit();
    if (!g_running) return g_iBuf;
    const Telemetry t = g_running->telemetry();
    g_iBuf[0] = t.gear;
    g_iBuf[1] = t.running ? 1 : 0;
    g_iBuf[2] = t.limiter ? 1 : 0;
    g_iBuf[3] = t.shifting ? 1 : 0;
    g_iBuf[4] = t.clutchSlip ? 1 : 0;
    g_iBuf[5] = t.traction ? 1 : 0;
    g_iBuf[6] = t.launch ? 1 : 0;
    g_iBuf[7] = t.automatic ? 1 : 0;
    g_iBuf[8] = t.tcOn ? 1 : 0;
    g_iBuf[9] = g_tooFast ? 1 : 0;
    g_tooFast = false;
    g_iBuf[10] = 0;
    g_iBuf[11] = 0;
    g_iBuf[12] = g_currentIdx;
    g_iBuf[13] = g_studio.mic.load();
    g_iBuf[14] = 0;
    g_iBuf[15] = (RATE <= 24000) ? 1 : 0;
    return g_iBuf;
}

}  // extern "C"
