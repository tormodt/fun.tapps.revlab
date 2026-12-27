#include "sim_iface.h"

#include <aaudio/AAudio.h>
#include <android/api-level.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <sys/resource.h>
#include <unistd.h>

#if defined(__SSE2__) || defined(_M_X64)
  #include <xmmintrin.h>
#endif

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

#define LOG_TAG "FiringOrderNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr int kDefaultOutRate = 48000;
constexpr size_t kFifoCapFrames = 8192;           // power of two (~170 ms at 48 kHz, ~340 ms at 24 kHz)
constexpr size_t kFifoMask = kFifoCapFrames - 1;
constexpr size_t kRecRingCapFloats = 48000 * 2 * 4;  // 4 s stereo float cushion
constexpr int64_t kAdpfTargetNs = 8500000LL;      // 8.5 ms target for ~10.67 ms render blocks

inline double clampdLocal(double x, double lo, double hi) {
    return x < lo ? lo : (x > hi ? hi : x);
}

void flushDenormalsAllArch() {
#if defined(__SSE2__) || defined(_M_X64)
    _mm_setcsr(_mm_getcsr() | 0x8040);
#endif
#if defined(__aarch64__)
    uint64_t fpcr = 0;
    __asm__ __volatile__("mrs %0, fpcr" : "=r"(fpcr));
    fpcr |= (1ULL << 24);  // FZ: flush-to-zero
    __asm__ __volatile__("msr fpcr, %0" : : "r"(fpcr));
#elif defined(__arm__) && defined(__ARM_FP)
    uint32_t fpscr = 0;
    __asm__ __volatile__("vmrs %0, fpscr" : "=r"(fpscr));
    fpscr |= (1U << 24);   // FZ: flush-to-zero
    __asm__ __volatile__("vmsr fpscr, %0" : : "r"(fpscr));
#endif
}

// Dynamic wrapper for Android ADPF (API 31+) so minSdk stays 26.
class AdpfHintSession {
public:
    void startForCurrentThread(int64_t targetDurationNs) {
        if (android_get_device_api_level() < 31) return;
        lib = dlopen("libandroid.so", RTLD_NOW);
        if (!lib) return;

        using GetManagerFn = void* (*)();
        using CreateSessionFn = void* (*)(void*, const int32_t*, size_t, int64_t);
        using ReportFn = int (*)(void*, int64_t);
        using CloseFn = void (*)(void*);

        auto getManager = reinterpret_cast<GetManagerFn>(dlsym(lib, "APerformanceHint_getManager"));
        auto createSession = reinterpret_cast<CreateSessionFn>(dlsym(lib, "APerformanceHint_createSession"));
        reportFn = reinterpret_cast<ReportFn>(dlsym(lib, "APerformanceHint_reportActualWorkDuration"));
        closeFn = reinterpret_cast<CloseFn>(dlsym(lib, "APerformanceHint_closeSession"));

        if (!getManager || !createSession || !reportFn || !closeFn) {
            cleanupLib();
            return;
        }
        void* manager = getManager();
        if (!manager) {
            cleanupLib();
            return;
        }
        const int32_t tid = static_cast<int32_t>(gettid());
        session = createSession(manager, &tid, 1, targetDurationNs);
        if (!session) {
            LOGW("APerformanceHint_createSession returned null");
            cleanupLib();
        } else {
            LOGI("ADPF session started for tid=%d target=%lld ns",
                 tid, static_cast<long long>(targetDurationNs));
        }
    }

    void report(int64_t actualDurationNs) {
        if (session && reportFn && actualDurationNs > 0) {
            reportFn(session, actualDurationNs);
        }
    }

    ~AdpfHintSession() {
        if (session && closeFn) {
            closeFn(session);
            session = nullptr;
        }
        cleanupLib();
    }

private:
    void* lib = nullptr;
    void* session = nullptr;
    int (*reportFn)(void*, int64_t) = nullptr;
    void (*closeFn)(void*) = nullptr;

    void cleanupLib() {
        if (lib) {
            dlclose(lib);
            lib = nullptr;
        }
        reportFn = nullptr;
        closeFn = nullptr;
    }
};

// Lock-free SPSC stereo FIFO (power-of-two frames).
class PlaybackFifo {
public:
    PlaybackFifo() : buf(kFifoCapFrames * 2, 0.0f) {}

    void clear() {
        // Only called when producer/consumer agree or audio is restarting / rate switching.
        readFrames.store(writeFrames.load(std::memory_order_acquire), std::memory_order_release);
    }

    size_t availableFrames() const {
        const uint64_t w = writeFrames.load(std::memory_order_acquire);
        const uint64_t r = readFrames.load(std::memory_order_relaxed);
        return w >= r ? static_cast<size_t>(w - r) : 0;
    }

    size_t pushFrames(const float* interleaved, size_t frames) {
        const uint64_t w = writeFrames.load(std::memory_order_relaxed);
        const uint64_t r = readFrames.load(std::memory_order_acquire);
        const size_t used = static_cast<size_t>(w - r);
        if (used >= kFifoCapFrames) return 0;
        const size_t avail = kFifoCapFrames - used;
        const size_t n = std::min(frames, avail);
        const size_t idx = static_cast<size_t>(w & kFifoMask);
        const size_t first = std::min(n, kFifoCapFrames - idx);
        std::memcpy(&buf[idx * 2], interleaved, first * 2 * sizeof(float));
        if (n > first) {
            std::memcpy(&buf[0], interleaved + first * 2, (n - first) * 2 * sizeof(float));
        }
        writeFrames.store(w + n, std::memory_order_release);
        return n;
    }

    size_t popFrames(float* outInterleaved, size_t maxFrames) {
        const uint64_t r = readFrames.load(std::memory_order_relaxed);
        const uint64_t w = writeFrames.load(std::memory_order_acquire);
        const size_t avail = w >= r ? static_cast<size_t>(w - r) : 0;
        if (avail == 0) return 0;
        const size_t n = std::min(maxFrames, avail);
        const size_t idx = static_cast<size_t>(r & kFifoMask);
        const size_t first = std::min(n, kFifoCapFrames - idx);
        std::memcpy(outInterleaved, &buf[idx * 2], first * 2 * sizeof(float));
        if (n > first) {
            std::memcpy(outInterleaved + first * 2, &buf[0], (n - first) * 2 * sizeof(float));
        }
        readFrames.store(r + n, std::memory_order_release);
        return n;
    }

    bool popOneFrame(float& l, float& rOut) {
        const uint64_t r = readFrames.load(std::memory_order_relaxed);
        const uint64_t w = writeFrames.load(std::memory_order_acquire);
        if (w <= r) return false;
        const size_t idx = static_cast<size_t>(r & kFifoMask);
        l = buf[idx * 2];
        rOut = buf[idx * 2 + 1];
        readFrames.store(r + 1, std::memory_order_release);
        return true;
    }

private:
    std::vector<float> buf;
    std::atomic<uint64_t> writeFrames{0};
    std::atomic<uint64_t> readFrames{0};
};

// SPSC ring buffer for WAV recording.
class StereoRingBuffer {
public:
    explicit StereoRingBuffer(size_t capacityFloats)
        : buf(capacityFloats, 0.0f), cap(capacityFloats) {}

    void reset() {
        readPos.store(0, std::memory_order_relaxed);
        writePos.store(0, std::memory_order_relaxed);
    }

    size_t push(const float* data, size_t count) {
        const size_t w = writePos.load(std::memory_order_relaxed);
        const size_t r = readPos.load(std::memory_order_acquire);
        const size_t used = w - r;
        if (used >= cap) return 0;
        const size_t n = std::min(count, cap - used);
        const size_t first = std::min(n, cap - (w % cap));
        std::memcpy(&buf[w % cap], data, first * sizeof(float));
        if (n > first) {
            std::memcpy(&buf[0], data + first, (n - first) * sizeof(float));
        }
        writePos.store(w + n, std::memory_order_release);
        return n;
    }

    size_t pop(float* out, size_t maxCount) {
        const size_t r = readPos.load(std::memory_order_relaxed);
        const size_t w = writePos.load(std::memory_order_acquire);
        const size_t avail = w - r;
        if (avail == 0) return 0;
        const size_t n = std::min(maxCount, avail);
        const size_t first = std::min(n, cap - (r % cap));
        std::memcpy(out, &buf[r % cap], first * sizeof(float));
        if (n > first) {
            std::memcpy(out + first, &buf[0], (n - first) * sizeof(float));
        }
        readPos.store(r + n, std::memory_order_release);
        return n;
    }

private:
    std::vector<float> buf;
    const size_t cap;
    std::atomic<size_t> writePos{0};
    std::atomic<size_t> readPos{0};
};

class AndroidWavWriter {
public:
    bool open(const std::string& path, int rate) {
        sampleRate = rate > 0 ? rate : kDefaultOutRate;
        f = std::fopen(path.c_str(), "wb");
        if (!f) return false;
        dataBytes = 0;
        writeHeader();
        return true;
    }

    void write(const float* samples, size_t count) {
        if (!f || count == 0) return;
        std::vector<uint8_t> pcm(count * 2);
        for (size_t i = 0; i < count; ++i) {
            const int v = static_cast<int>(std::lround(clampdLocal(samples[i], -1.0, 1.0) * 32767.0));
            pcm[2 * i] = static_cast<uint8_t>(v & 0xFF);
            pcm[2 * i + 1] = static_cast<uint8_t>((v >> 8) & 0xFF);
        }
        std::fwrite(pcm.data(), 1, pcm.size(), f);
        dataBytes += static_cast<uint32_t>(pcm.size());
    }

    void close() {
        if (f) {
            std::fseek(f, 0, SEEK_SET);
            writeHeader();
            std::fclose(f);
            f = nullptr;
        }
    }

    bool active() const { return f != nullptr; }
    ~AndroidWavWriter() { close(); }

private:
    FILE* f = nullptr;
    int sampleRate = kDefaultOutRate;
    uint32_t dataBytes = 0;

    void u32(uint32_t v) {
        const uint8_t b[4] = {
            static_cast<uint8_t>(v & 0xFF),
            static_cast<uint8_t>((v >> 8) & 0xFF),
            static_cast<uint8_t>((v >> 16) & 0xFF),
            static_cast<uint8_t>((v >> 24) & 0xFF),
        };
        std::fwrite(b, 1, 4, f);
    }

    void u16(uint16_t v) {
        const uint8_t b[2] = {
            static_cast<uint8_t>(v & 0xFF),
            static_cast<uint8_t>((v >> 8) & 0xFF),
        };
        std::fwrite(b, 1, 2, f);
    }

    void writeHeader() {
        std::fwrite("RIFF", 1, 4, f);
        u32(36 + dataBytes);
        std::fwrite("WAVEfmt ", 1, 8, f);
        u32(16);
        u16(1);
        u16(2);
        u32(static_cast<uint32_t>(sampleRate));
        u32(static_cast<uint32_t>(sampleRate * 4));
        u16(4);
        u16(16);
        std::fwrite("data", 1, 4, f);
        u32(dataBytes);
    }
};

class AndroidSim {
public:
    static AndroidSim& instance() {
        static AndroidSim sim;
        return sim;
    }

    void init() {
        std::lock_guard<std::mutex> lifecycleLock(lifecycleMx);
        if (initialized) return;

        hqBackend = createHqBackend();
        ecoBackend = createEcoBackend();
        if (!hqBackend || hqBackend->engineCount() == 0) {
            LOGE("Failed to initialize simulation backends");
            return;
        }

        ecoMode.store(false);
        micPos.store(0);
        baseVolume.store(0.85);
        duckFactor.store(1.0);
        autoGear.store(true);
        traction.store(true);
        autoDrive.store(false);
        thrCmd.store(0.0);
        brakeCmd.store(0.0);
        clutchCmd.store(0.0);
        cpuLoad.store(0.0);
        tooFastFlag.store(false);
        switchPending.store(false);
        fifoUnderruns.store(0);
        lastStreamXRuns.store(0);

        currentIdx.store(0);
        activeEngineIdx = 0;
        running = hqBackend->createEngine(0);
        running->setMic(micPos.load());
        running->setVolume(effectiveVolume());
        simRateAtomic.store(running->sampleRate());
        level = 0.0;
        shown = running->telemetry();

        workerStop = false;
        pendingBuildReq = false;
        pendingBuildIdx = -1;
        pendingBuildEco = false;
        needAudioRestart = false;
        loaderThread = std::thread([this] { workerLoop(); });

        initialized = true;
        LOGI("Initialized with %d engines (HQ=%d Hz, ECO=%d Hz)",
             hqBackend->engineCount(), hqBackend->sampleRate(), ecoBackend->sampleRate());
    }

    void release() {
        stopRecording();
        stopAudio();

        std::lock_guard<std::mutex> lifecycleLock(lifecycleMx);
        if (!initialized) return;

        {
            std::lock_guard<std::mutex> w(workerMx);
            workerStop = true;
            pendingBuildReq = false;
            needAudioRestart = false;
        }
        workerCv.notify_all();
        if (loaderThread.joinable()) loaderThread.join();

        {
            std::lock_guard<std::mutex> l(stateMx);
            running.reset();
            incoming.reset();
            outgoing.reset();
        }
        hqBackend.reset();
        ecoBackend.reset();
        initialized = false;
    }

    bool startAudio() {
        std::lock_guard<std::mutex> a(audioMx);
        if (!initialized) return false;
        audioWanted.store(true);

        if (!renderRunning.load()) {
            playbackFifo.clear();
            resamplerReset.store(true);
            fifoUnderruns.store(0);
            renderRunning.store(true);
            renderThread = std::thread([this] { renderLoop(); });
            // Pre-warm FIFO briefly before opening AAudio so startup never clicks.
            for (int i = 0; i < 40; ++i) {
                if (playbackFifo.availableFrames() >= static_cast<size_t>(simRateAtomic.load() / 24)) break;
                std::this_thread::sleep_for(std::chrono::milliseconds(2));
            }
        }

        if (stream != nullptr) {
            const aaudio_stream_state_t st = AAudioStream_getState(stream);
            if (st == AAUDIO_STREAM_STATE_STARTED || st == AAUDIO_STREAM_STATE_STARTING) {
                return true;
            }
            closeStreamLocked();
        }
        return openAndStartStreamLocked();
    }

    void stopAudio() {
        std::lock_guard<std::mutex> a(audioMx);
        audioWanted.store(false);
        closeStreamLocked();
        if (renderRunning.exchange(false)) {
            if (renderThread.joinable()) renderThread.join();
        }
    }

    int engineCount() const {
        return hqBackend ? hqBackend->engineCount() : 0;
    }

    std::string engineInfo(int index) const {
        if (!hqBackend || index < 0 || index >= hqBackend->engineCount()) return "";
        const SimEngineMeta m = hqBackend->engineMeta(index);
        std::ostringstream oss;
        oss << m.name << '\t'
            << m.blurb << '\t'
            << m.redline << '\t'
            << m.idle << '\t'
            << m.gears << '\t'
            << (m.propeller ? 1 : 0) << '\t'
            << m.litres << '\t'
            << m.blown << '\t'
            << m.cylCount;
        return oss.str();
    }

    void selectEngine(int index) {
        if (!initialized || !hqBackend) return;
        const int count = hqBackend->engineCount();
        if (count <= 0) return;
        const int clamped = std::max(0, std::min(count - 1, index));
        if (clamped == currentIdx.load() && !switchPending.load()) return;

        currentIdx.store(clamped);
        requestBuild(clamped, ecoMode.load());
    }

    void setEcoMode(bool enabled) {
        if (!initialized) return;
        if (enabled == ecoMode.load() && !switchPending.load()) return;
        // Stop any active WAV recording so its header sample rate always matches its data.
        stopRecording();
        ecoMode.store(enabled);
        fifoUnderruns.store(0);
        requestBuild(currentIdx.load(), enabled);
    }

    void setPedals(double throttle, double brake, double clutch) {
        thrCmd.store(clampdLocal(throttle, 0.0, 1.0));
        brakeCmd.store(clampdLocal(brake, 0.0, 1.0));
        clutchCmd.store(clampdLocal(clutch, 0.0, 1.0));
    }

    void shift(int dir) {
        std::lock_guard<std::mutex> l(stateMx);
        if (dir == 0) {
            cmdNeutral = true;
            cmdShift = 0;
        } else {
            cmdShift = dir > 0 ? 1 : -1;
        }
    }

    void toggleIgnition() {
        std::lock_guard<std::mutex> l(stateMx);
        cmdIgnition = true;
    }

    void coldStart() {
        std::lock_guard<std::mutex> l(stateMx);
        cmdCold = true;
    }

    void setAutoDrive(bool enabled) {
        autoDrive.store(enabled);
        std::lock_guard<std::mutex> l(stateMx);
        cmdAuto = true;
    }

    void setAutoGearbox(bool enabled) {
        autoGear.store(enabled);
    }

    void setTractionControl(bool enabled) {
        traction.store(enabled);
    }

    void setMic(int mic) {
        micPos.store(std::max(0, std::min(2, mic)));
    }

    void setVolume(double volume) {
        baseVolume.store(clampdLocal(volume, 0.0, 1.5));
    }

    void setDuckFactor(double factor) {
        duckFactor.store(clampdLocal(factor, 0.0, 1.0));
    }

    void setHold(double rpm, double gas, bool cut, bool on) {
        holdRpmVal.store(std::max(0.0, rpm));
        holdGasVal.store(clampdLocal(gas, 0.0, 1.0));
        holdCutFlag.store(cut);
        holdOnFlag.store(on);
        holdActive.store(true);
    }

    void releaseHold() {
        holdActive.store(false);
    }

    bool startRecording(const std::string& path) {
        std::lock_guard<std::mutex> r(recMx);
        if (recording.load()) return false;
        const int rate = simRateAtomic.load();
        wav = std::make_unique<AndroidWavWriter>();
        if (!wav->open(path, rate)) {
            wav.reset();
            LOGE("Failed to open WAV recording path: %s", path.c_str());
            return false;
        }
        recRing.reset();
        recStop.store(false);
        recording.store(true, std::memory_order_release);
        recorderThread = std::thread([this] { recorderLoop(); });
        LOGI("Started recording (%d Hz) to %s", rate, path.c_str());
        return true;
    }

    bool stopRecording() {
        std::lock_guard<std::mutex> r(recMx);
        if (!recording.load()) return false;
        recording.store(false, std::memory_order_release);
        recStop.store(true, std::memory_order_release);
        if (recorderThread.joinable()) recorderThread.join();
        drainRingToWav();
        if (wav) {
            wav->close();
            wav.reset();
        }
        LOGI("Stopped recording");
        return true;
    }

    void pollTelemetry(double* outD, int outDLen, int32_t* outI, int outILen) {
        SimTelemetry t;
        {
            std::lock_guard<std::mutex> l(stateMx);
            t = shown;
        }
        const bool tooFast = tooFastFlag.exchange(false);
        if (outDLen >= 14) {
            outD[0] = t.rpm;
            outD[1] = t.throttle;
            outD[2] = t.pedal;
            outD[3] = t.brake;
            outD[4] = t.clutch;
            outD[5] = t.map;
            outD[6] = t.boost;
            outD[7] = t.kmh;
            outD[8] = t.kw;
            outD[9] = t.nm;
            outD[10] = t.slip;
            outD[11] = t.g;
            outD[12] = cpuLoad.load();
            outD[13] = baseVolume.load();
        }
        if (outILen >= 16) {
            outI[0] = t.gear;
            outI[1] = t.running ? 1 : 0;
            outI[2] = t.limiter ? 1 : 0;
            outI[3] = t.shifting ? 1 : 0;
            outI[4] = t.clutchSlip ? 1 : 0;
            outI[5] = t.traction ? 1 : 0;
            outI[6] = t.launch ? 1 : 0;
            outI[7] = t.automatic ? 1 : 0;
            outI[8] = t.tcOn ? 1 : 0;
            outI[9] = tooFast ? 1 : 0;
            outI[10] = switchPending.load() ? 1 : 0;
            outI[11] = recording.load() ? 1 : 0;
            outI[12] = currentIdx.load();
            outI[13] = micPos.load();
            outI[14] = static_cast<int32_t>(fifoUnderruns.load() + lastStreamXRuns.load());
            outI[15] = ecoMode.load() ? 1 : 0;
        }
    }

private:
    std::unique_ptr<ISimBackend> hqBackend;
    std::unique_ptr<ISimBackend> ecoBackend;

    std::mutex lifecycleMx;
    bool initialized = false;

    std::mutex stateMx;
    std::unique_ptr<ISimEngineInstance> running, incoming, outgoing;
    int incomingIdx = -1;
    int activeEngineIdx = 0;
    int cmdShift = 0;
    bool cmdNeutral = false;
    bool cmdIgnition = false;
    bool cmdCold = false;
    bool cmdAuto = false;
    SimTelemetry shown{};
    double level = 0.0;

    std::atomic<int> currentIdx{0};
    std::atomic<bool> ecoMode{false};
    std::atomic<bool> switchPending{false};
    std::atomic<int> simRateAtomic{kDefaultOutRate};
    std::atomic<int> actualOutRate{kDefaultOutRate};
    std::atomic<bool> resamplerReset{true};

    std::atomic<double> thrCmd{0.0};
    std::atomic<double> brakeCmd{0.0};
    std::atomic<double> clutchCmd{0.0};
    std::atomic<double> cpuLoad{0.0};
    std::atomic<int> micPos{0};
    std::atomic<double> baseVolume{0.85};
    std::atomic<double> duckFactor{1.0};
    std::atomic<bool> autoDrive{false};
    std::atomic<bool> autoGear{true};
    std::atomic<bool> traction{true};
    std::atomic<bool> tooFastFlag{false};
    std::atomic<bool> holdActive{false};
    std::atomic<double> holdRpmVal{800.0};
    std::atomic<double> holdGasVal{0.0};
    std::atomic<bool> holdCutFlag{false};
    std::atomic<bool> holdOnFlag{true};

    std::atomic<uint32_t> fifoUnderruns{0};
    std::atomic<int32_t> lastStreamXRuns{0};

    // Background loader + AAudio restart worker
    std::mutex workerMx;
    std::condition_variable workerCv;
    std::thread loaderThread;
    bool workerStop = false;
    bool pendingBuildReq = false;
    int pendingBuildIdx = -1;
    bool pendingBuildEco = false;
    bool needAudioRestart = false;

    // Dedicated high-priority render thread + playback FIFO
    std::thread renderThread;
    std::atomic<bool> renderRunning{false};
    PlaybackFifo playbackFifo;

    // Resampler state (owned exclusively by AAudio callback thread)
    float rsCurL = 0.0f, rsCurR = 0.0f;
    float rsNextL = 0.0f, rsNextR = 0.0f;
    float rsLastL = 0.0f, rsLastR = 0.0f;
    double rsPhase = 0.0;
    bool rsPrimed = false;

    // AAudio stream
    std::mutex audioMx;
    AAudioStream* stream = nullptr;
    std::atomic<bool> audioWanted{false};

    // WAV recording
    std::mutex recMx;
    std::unique_ptr<AndroidWavWriter> wav;
    StereoRingBuffer recRing{kRecRingCapFloats};
    std::atomic<bool> recording{false};
    std::atomic<bool> recStop{false};
    std::thread recorderThread;

    double effectiveVolume() const {
        return clampdLocal(baseVolume.load() * duckFactor.load(), 0.0, 1.5);
    }

    void requestBuild(int index, bool useEco) {
        switchPending.store(true);
        {
            std::lock_guard<std::mutex> w(workerMx);
            pendingBuildReq = true;
            pendingBuildIdx = index;
            pendingBuildEco = useEco;
        }
        workerCv.notify_all();
    }

    static aaudio_data_callback_result_t onAudioDataStatic(
            AAudioStream* s, void* userData, void* audioData, int32_t numFrames) {
        return static_cast<AndroidSim*>(userData)->onAudioData(
                s, static_cast<float*>(audioData), numFrames);
    }

    static void onAudioErrorStatic(
            AAudioStream* /*s*/, void* userData, aaudio_result_t error) {
        static_cast<AndroidSim*>(userData)->onAudioError(error);
    }

    // Ultra-lightweight RT callback: zero locks, zero allocations, zero physics.
    aaudio_data_callback_result_t onAudioData(AAudioStream* s, float* out, int32_t numFrames) {
        if (!out || numFrames <= 0) return AAUDIO_CALLBACK_RESULT_CONTINUE;

        if (s) {
            lastStreamXRuns.store(AAudioStream_getXRunCount(s), std::memory_order_relaxed);
        }

        if (resamplerReset.exchange(false, std::memory_order_acq_rel)) {
            rsPrimed = false;
            rsPhase = 0.0;
        }

        const int inRate = simRateAtomic.load(std::memory_order_relaxed);
        const int outRate = actualOutRate.load(std::memory_order_relaxed);

        if (inRate == outRate) {
            // Fast path: direct stereo float bulk copy.
            const size_t got = playbackFifo.popFrames(out, static_cast<size_t>(numFrames));
            if (got > 0) {
                rsLastL = out[(got - 1) * 2];
                rsLastR = out[(got - 1) * 2 + 1];
            }
            if (got < static_cast<size_t>(numFrames)) {
                fifoUnderruns.fetch_add(1, std::memory_order_relaxed);
                for (size_t i = got; i < static_cast<size_t>(numFrames); ++i) {
                    rsLastL *= 0.96f;
                    rsLastR *= 0.96f;
                    out[i * 2] = rsLastL;
                    out[i * 2 + 1] = rsLastR;
                }
            }
            return AAUDIO_CALLBACK_RESULT_CONTINUE;
        }

        // Linear interpolation resampler (e.g., 24 kHz -> 48 kHz or 48 kHz -> 44.1 kHz).
        const double step = static_cast<double>(inRate) / static_cast<double>(std::max(1, outRate));
        bool underran = false;

        for (int32_t i = 0; i < numFrames; ++i) {
            if (!rsPrimed) {
                if (!playbackFifo.popOneFrame(rsCurL, rsCurR)) {
                    underran = true;
                } else if (!playbackFifo.popOneFrame(rsNextL, rsNextR)) {
                    rsNextL = rsCurL;
                    rsNextR = rsCurR;
                    rsPrimed = true;
                } else {
                    rsPrimed = true;
                    rsPhase = 0.0;
                }
            }

            if (rsPrimed) {
                while (rsPhase >= 1.0) {
                    float nl = 0.0f, nr = 0.0f;
                    if (!playbackFifo.popOneFrame(nl, nr)) {
                        underran = true;
                        break;
                    }
                    rsCurL = rsNextL;
                    rsCurR = rsNextR;
                    rsNextL = nl;
                    rsNextR = nr;
                    rsPhase -= 1.0;
                }
            }

            if (underran || !rsPrimed) {
                rsLastL *= 0.96f;
                rsLastR *= 0.96f;
                out[i * 2] = rsLastL;
                out[i * 2 + 1] = rsLastR;
                continue;
            }

            const float frac = static_cast<float>(clampdLocal(rsPhase, 0.0, 1.0));
            const float l = rsCurL + (rsNextL - rsCurL) * frac;
            const float r = rsCurR + (rsNextR - rsCurR) * frac;
            out[i * 2] = l;
            out[i * 2 + 1] = r;
            rsLastL = l;
            rsLastR = r;
            rsPhase += step;
        }

        if (underran) {
            fifoUnderruns.fetch_add(1, std::memory_order_relaxed);
        }
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    void onAudioError(aaudio_result_t error) {
        LOGW("AAudio error callback: %s (%d)", AAudio_convertResultToText(error), error);
        if (error == AAUDIO_ERROR_DISCONNECTED && audioWanted.load()) {
            {
                std::lock_guard<std::mutex> w(workerMx);
                needAudioRestart = true;
            }
            workerCv.notify_all();
        }
    }

    // Dedicated high-priority producer thread that feeds playbackFifo in steady ~10.7 ms blocks.
    void renderLoop() {
        flushDenormalsAllArch();
        setpriority(PRIO_PROCESS, 0, -19);

        AdpfHintSession adpf;
        adpf.startForCurrentThread(kAdpfTargetNs);

        float blockBuf[512 * 2];  // max block = 512 stereo frames

        while (renderRunning.load(std::memory_order_acquire)) {
            const int curRate = simRateAtomic.load(std::memory_order_relaxed);
            const size_t targetFill = static_cast<size_t>(curRate / 12);  // ~83 ms cushion

            if (playbackFifo.availableFrames() >= targetFill) {
                std::this_thread::sleep_for(std::chrono::milliseconds(2));
                continue;
            }

            std::unique_ptr<ISimEngineInstance> next;
            int nextIdx = -1;
            int blockFrames = (curRate <= 24000) ? 256 : 512;

            {
                std::lock_guard<std::mutex> l(stateMx);
                if (!running) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(4));
                    continue;
                }
                if (incoming && !outgoing) {
                    next = std::move(incoming);
                    nextIdx = incomingIdx;
                }
                if (cmdNeutral) {
                    running->neutral();
                    cmdNeutral = false;
                    cmdShift = 0;
                } else if (cmdShift != 0) {
                    if (running->shift(cmdShift)) tooFastFlag.store(true);
                    cmdShift = 0;
                }
                if (cmdIgnition) {
                    running->toggleIgnition();
                    cmdIgnition = false;
                }
                if (cmdCold) {
                    running->coldStart();
                    cmdCold = false;
                }
                if (cmdAuto) {
                    cmdAuto = false;
                    running->resetAuto();
                    if (!autoDrive.load()) running->neutral();
                }

                const int rate = running->sampleRate();
                blockFrames = (rate <= 24000) ? 256 : 512;
                const double dt = static_cast<double>(blockFrames) / static_cast<double>(rate);
                if (holdActive.load()) {
                    running->hold(holdRpmVal.load(), holdGasVal.load(), holdCutFlag.load(), holdOnFlag.load());
                } else {
                    running->releaseHold();
                    if (autoDrive.load()) {
                        running->driveAuto(dt);
                    } else {
                        running->setPedals(thrCmd.load(), brakeCmd.load(), clutchCmd.load());
                        running->setAutomatic(autoGear.load());
                    }
                }
                running->setTraction(traction.load());
                running->setMic(micPos.load());
                running->setVolume(effectiveVolume());

                const auto t0 = std::chrono::steady_clock::now();
                if (next) {
                    running->render(blockBuf, blockFrames, level, 0.0);
                    running->resetAuto();
                    std::swap(running, next);
                    activeEngineIdx = nextIdx;
                    level = 0.0;
                    const int newRate = running->sampleRate();
                    if (newRate != rate) {
                        simRateAtomic.store(newRate, std::memory_order_release);
                        playbackFifo.clear();
                        resamplerReset.store(true, std::memory_order_release);
                    }
                    outgoing = std::move(next);
                    if (activeEngineIdx == currentIdx.load() &&
                        ((running->sampleRate() <= 24000) == ecoMode.load())) {
                        switchPending.store(false);
                    }
                    workerCv.notify_all();
                } else {
                    const double to = std::min(1.0, level + 0.12);
                    running->render(blockBuf, blockFrames, level, to);
                    level = to;
                }
                const auto elapsedNs = std::chrono::duration_cast<std::chrono::nanoseconds>(
                        std::chrono::steady_clock::now() - t0).count();
                adpf.report(static_cast<int64_t>(elapsedNs));

                const double usedSec = static_cast<double>(elapsedNs) * 1e-9;
                const double load = dt > 0.0 ? usedSec / dt : 0.0;
                cpuLoad.store(cpuLoad.load() * 0.94 + 0.06 * load);

                shown = running->telemetry();
            }

            playbackFifo.pushFrames(blockBuf, static_cast<size_t>(blockFrames));
            if (recording.load(std::memory_order_acquire)) {
                recRing.push(blockBuf, static_cast<size_t>(blockFrames) * 2);
            }
        }
    }

    bool openAndStartStreamLocked() {
        AAudioStreamBuilder* builder = nullptr;
        aaudio_result_t res = AAudio_createStreamBuilder(&builder);
        if (res != AAUDIO_OK || !builder) {
            LOGE("AAudio_createStreamBuilder failed: %s", AAudio_convertResultToText(res));
            return false;
        }

        AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
        AAudioStreamBuilder_setSampleRate(builder, kDefaultOutRate);
        AAudioStreamBuilder_setChannelCount(builder, 2);
        AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
        AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_NONE);
        AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
        if (android_get_device_api_level() >= 28) {
            using SetUsageFn = void (*)(AAudioStreamBuilder*, aaudio_usage_t);
            using SetContentTypeFn = void (*)(AAudioStreamBuilder*, aaudio_content_type_t);
            if (void* lib = dlopen("libaaudio.so", RTLD_NOW)) {
                auto setUsage = reinterpret_cast<SetUsageFn>(dlsym(lib, "AAudioStreamBuilder_setUsage"));
                auto setContent = reinterpret_cast<SetContentTypeFn>(dlsym(lib, "AAudioStreamBuilder_setContentType"));
                if (setUsage) setUsage(builder, AAUDIO_USAGE_GAME);
                if (setContent) setContent(builder, AAUDIO_CONTENT_TYPE_SONIFICATION);
                dlclose(lib);
            }
        }
        AAudioStreamBuilder_setDataCallback(builder, onAudioDataStatic, this);
        AAudioStreamBuilder_setErrorCallback(builder, onAudioErrorStatic, this);

        res = AAudioStreamBuilder_openStream(builder, &stream);
        AAudioStreamBuilder_delete(builder);
        if (res != AAUDIO_OK || !stream) {
            LOGE("AAudioStreamBuilder_openStream failed: %s", AAudio_convertResultToText(res));
            stream = nullptr;
            return false;
        }

        const int32_t outRate = AAudioStream_getSampleRate(stream);
        actualOutRate.store(outRate > 0 ? outRate : kDefaultOutRate, std::memory_order_release);
        resamplerReset.store(true, std::memory_order_release);

        const int32_t burst = AAudioStream_getFramesPerBurst(stream);
        const int32_t cap = AAudioStream_getBufferCapacityInFrames(stream);
        const int32_t targetBuf = std::min(cap, std::max(2048, 4 * burst));
        if (targetBuf > 0) {
            AAudioStream_setBufferSizeInFrames(stream, targetBuf);
        }
        LOGI("Opened AAudio stream (NONE): rate=%d burst=%d buf=%d cap=%d",
             outRate, burst, AAudioStream_getBufferSizeInFrames(stream), cap);

        res = AAudioStream_requestStart(stream);
        if (res != AAUDIO_OK) {
            LOGE("AAudioStream_requestStart failed: %s", AAudio_convertResultToText(res));
            closeStreamLocked();
            return false;
        }
        return true;
    }

    void closeStreamLocked() {
        if (stream) {
            AAudioStream_requestStop(stream);
            AAudioStream_close(stream);
            stream = nullptr;
        }
    }

    void workerLoop() {
        while (true) {
            int buildIdx = -1;
            bool buildEco = false;
            bool doBuild = false;
            bool doRestart = false;
            std::unique_ptr<ISimEngineInstance> dead;

            {
                std::lock_guard<std::mutex> l(stateMx);
                dead = std::move(outgoing);
            }
            dead.reset();

            {
                std::unique_lock<std::mutex> w(workerMx);
                workerCv.wait(w, [&] {
                    return workerStop || needAudioRestart || pendingBuildReq;
                });
                if (workerStop) break;
                if (needAudioRestart) {
                    needAudioRestart = false;
                    doRestart = true;
                }
                if (pendingBuildReq) {
                    doBuild = true;
                    buildIdx = pendingBuildIdx;
                    buildEco = pendingBuildEco;
                    pendingBuildReq = false;
                }
            }

            if (doRestart && audioWanted.load()) {
                std::lock_guard<std::mutex> a(audioMx);
                if (audioWanted.load()) {
                    closeStreamLocked();
                    openAndStartStreamLocked();
                }
            }

            if (doBuild) {
                {
                    std::lock_guard<std::mutex> l(stateMx);
                    dead = std::move(outgoing);
                }
                dead.reset();

                ISimBackend* backend = buildEco ? ecoBackend.get() : hqBackend.get();
                if (!backend) continue;

                auto built = backend->createEngine(buildIdx);
                if (!built) continue;
                built->setMic(micPos.load());
                built->setVolume(effectiveVolume());

                bool installed = false;
                while (!installed) {
                    {
                        std::lock_guard<std::mutex> w(workerMx);
                        if (workerStop) break;
                        if (pendingBuildReq && (pendingBuildIdx != buildIdx || pendingBuildEco != buildEco)) {
                            installed = true;  // newer request superseded this build
                            break;
                        }
                    }

                    {
                        std::lock_guard<std::mutex> l(stateMx);
                        dead = std::move(outgoing);
                        if (!renderRunning.load()) {
                            const int oldRate = running ? running->sampleRate() : built->sampleRate();
                            running = std::move(built);
                            incoming.reset();
                            activeEngineIdx = buildIdx;
                            level = 0.0;
                            if (running->sampleRate() != oldRate) {
                                simRateAtomic.store(running->sampleRate(), std::memory_order_release);
                                playbackFifo.clear();
                                resamplerReset.store(true, std::memory_order_release);
                            }
                            shown = running->telemetry();
                            if (activeEngineIdx == currentIdx.load() &&
                                ((running->sampleRate() <= 24000) == ecoMode.load())) {
                                switchPending.store(false);
                            }
                            installed = true;
                        } else if (!incoming && !outgoing) {
                            incoming = std::move(built);
                            incomingIdx = buildIdx;
                            installed = true;
                        }
                    }
                    dead.reset();

                    if (!installed) {
                        std::this_thread::sleep_for(std::chrono::milliseconds(5));
                    }
                }
            }
        }
    }

    void drainRingToWav() {
        if (!wav || !wav->active()) return;
        float chunk[4096];
        while (true) {
            const size_t n = recRing.pop(chunk, 4096);
            if (n == 0) break;
            wav->write(chunk, n);
        }
    }

    void recorderLoop() {
        while (!recStop.load(std::memory_order_acquire)) {
            drainRingToWav();
            std::this_thread::sleep_for(std::chrono::milliseconds(40));
        }
        drainRingToWav();
    }
};

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeInit(JNIEnv*, jobject) {
    AndroidSim::instance().init();
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeRelease(JNIEnv*, jobject) {
    AndroidSim::instance().release();
}

JNIEXPORT jboolean JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeStartAudio(JNIEnv*, jobject) {
    return AndroidSim::instance().startAudio() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeStopAudio(JNIEnv*, jobject) {
    AndroidSim::instance().stopAudio();
}

JNIEXPORT jint JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeGetEngineCount(JNIEnv*, jobject) {
    return AndroidSim::instance().engineCount();
}

JNIEXPORT jstring JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeGetEngineInfo(
        JNIEnv* env, jobject, jint index) {
    const std::string info = AndroidSim::instance().engineInfo(index);
    return env->NewStringUTF(info.c_str());
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSelectEngine(
        JNIEnv*, jobject, jint index) {
    AndroidSim::instance().selectEngine(index);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSetEcoMode(
        JNIEnv*, jobject, jboolean enabled) {
    AndroidSim::instance().setEcoMode(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSetPedals(
        JNIEnv*, jobject, jdouble throttle, jdouble brake, jdouble clutch) {
    AndroidSim::instance().setPedals(throttle, brake, clutch);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeShift(
        JNIEnv*, jobject, jint dir) {
    AndroidSim::instance().shift(dir);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeToggleIgnition(JNIEnv*, jobject) {
    AndroidSim::instance().toggleIgnition();
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeColdStart(JNIEnv*, jobject) {
    AndroidSim::instance().coldStart();
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSetAutoDrive(
        JNIEnv*, jobject, jboolean enabled) {
    AndroidSim::instance().setAutoDrive(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSetAutoGearbox(
        JNIEnv*, jobject, jboolean enabled) {
    AndroidSim::instance().setAutoGearbox(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSetTractionControl(
        JNIEnv*, jobject, jboolean enabled) {
    AndroidSim::instance().setTractionControl(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSetMic(
        JNIEnv*, jobject, jint mic) {
    AndroidSim::instance().setMic(mic);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSetVolume(
        JNIEnv*, jobject, jdouble volume) {
    AndroidSim::instance().setVolume(volume);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSetDuckFactor(
        JNIEnv*, jobject, jdouble factor) {
    AndroidSim::instance().setDuckFactor(factor);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeSetHold(
        JNIEnv*, jobject, jdouble rpm, jdouble gas, jboolean cut, jboolean on) {
    AndroidSim::instance().setHold(rpm, gas, cut == JNI_TRUE, on == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeReleaseHold(JNIEnv*, jobject) {
    AndroidSim::instance().releaseHold();
}

JNIEXPORT jboolean JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeStartRecording(
        JNIEnv* env, jobject, jstring path) {
    if (!path) return JNI_FALSE;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    const std::string p(utf ? utf : "");
    if (utf) env->ReleaseStringUTFChars(path, utf);
    return AndroidSim::instance().startRecording(p) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativeStopRecording(JNIEnv*, jobject) {
    return AndroidSim::instance().stopRecording() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_fun_tapps_firingorder_audio_NativeEngineBridge_nativePollTelemetry(
        JNIEnv* env, jobject, jdoubleArray outDoubles, jintArray outInts) {
    if (!outDoubles || !outInts) return;
    const jsize dLen = env->GetArrayLength(outDoubles);
    const jsize iLen = env->GetArrayLength(outInts);
    double dBuf[16]{};
    int32_t iBuf[16]{};
    const int useD = std::min(static_cast<int>(dLen), 16);
    const int useI = std::min(static_cast<int>(iLen), 16);
    AndroidSim::instance().pollTelemetry(dBuf, useD, iBuf, useI);
    env->SetDoubleArrayRegion(outDoubles, 0, useD, dBuf);
    env->SetIntArrayRegion(outInts, 0, useI, iBuf);
}

}  // extern "C"
