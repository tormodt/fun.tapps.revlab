#define FIRING_ORDER_NO_APP
#include "firing-order.cpp"

#include <aaudio/AAudio.h>
#include <android/api-level.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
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

void flushDenormalsAllArch() {
    flushDenormals();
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

// Single-producer (audio callback), single-consumer (recorder thread) ring buffer.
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
        const size_t avail = cap - used;
        const size_t n = std::min(count, avail);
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

class AndroidSim {
public:
    static AndroidSim& instance() {
        static AndroidSim sim;
        return sim;
    }

    void init() {
        std::lock_guard<std::mutex> lifecycleLock(lifecycleMx);
        if (initialized) return;

        specs = makeEngines();
        if (specs.empty()) {
            LOGE("makeEngines() returned an empty list");
            return;
        }

        studio.mic.store(0);
        baseVolume.store(0.85);
        duckFactor.store(1.0);
        updateStudioVolume();

        autoGear.store(true);
        traction.store(true);
        autoDrive.store(false);
        thrCmd.store(0.0);
        brakeCmd.store(0.0);
        clutchCmd.store(0.0);
        cpuLoad.store(0.0);
        tooFastFlag.store(false);
        switchPending.store(false);

        currentIdx.store(0);
        activeEngineIdx = 0;
        running = std::make_unique<Engine>(specs[0]);
        running->setCold(0);
        running->start();
        driver.reset();
        level = 0.0;
        shown = running->telemetry();

        workerStop = false;
        pendingEngineIdx = -1;
        needAudioRestart = false;
        loaderThread = std::thread([this] { workerLoop(); });

        initialized = true;
        LOGI("Initialized with %zu engines", specs.size());
    }

    void release() {
        stopRecording();
        stopAudio();

        std::lock_guard<std::mutex> lifecycleLock(lifecycleMx);
        if (!initialized) return;

        {
            std::lock_guard<std::mutex> w(workerMx);
            workerStop = true;
            pendingEngineIdx = -1;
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
        specs.clear();
        initialized = false;
    }

    bool startAudio() {
        std::lock_guard<std::mutex> a(audioMx);
        if (!initialized) return false;
        audioWanted.store(true);
        if (stream != nullptr) {
            aaudio_stream_state_t st = AAudioStream_getState(stream);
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
    }

    int engineCount() const {
        return static_cast<int>(specs.size());
    }

    std::string engineInfo(int index) const {
        if (index < 0 || index >= static_cast<int>(specs.size())) return "";
        const EngineSpec& s = specs[index];
        std::ostringstream oss;
        oss << s.name << '\t'
            << s.blurb << '\t'
            << s.redline << '\t'
            << s.idle << '\t'
            << s.gears << '\t'
            << (s.propeller ? 1 : 0) << '\t'
            << s.litres << '\t'
            << static_cast<int>(s.blown) << '\t'
            << s.cyl.size();
        return oss.str();
    }

    void selectEngine(int index) {
        if (!initialized || specs.empty()) return;
        const int clamped = std::max(0, std::min(static_cast<int>(specs.size()) - 1, index));
        if (clamped == currentIdx.load() && !switchPending.load()) return;

        currentIdx.store(clamped);
        switchPending.store(true);
        {
            std::lock_guard<std::mutex> w(workerMx);
            pendingEngineIdx = clamped;
        }
        workerCv.notify_all();
    }

    void setPedals(double throttle, double brake, double clutch) {
        thrCmd.store(clampd(throttle, 0.0, 1.0));
        brakeCmd.store(clampd(brake, 0.0, 1.0));
        clutchCmd.store(clampd(clutch, 0.0, 1.0));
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
        studio.mic.store(std::max(0, std::min(2, mic)));
    }

    void setVolume(double volume) {
        baseVolume.store(clampd(volume, 0.0, 1.5));
        updateStudioVolume();
    }

    void setDuckFactor(double factor) {
        duckFactor.store(clampd(factor, 0.0, 1.0));
        updateStudioVolume();
    }

    bool startRecording(const std::string& path) {
        std::lock_guard<std::mutex> r(recMx);
        if (recording.load()) return false;
        wav = std::make_unique<WavWriter>();
        if (!wav->open(path)) {
            wav.reset();
            LOGE("Failed to open WAV recording path: %s", path.c_str());
            return false;
        }
        ring.reset();
        recStop.store(false);
        recording.store(true, std::memory_order_release);
        recorderThread = std::thread([this] { recorderLoop(); });
        LOGI("Started recording to %s", path.c_str());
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
        Telemetry t;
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
        if (outILen >= 14) {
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
            outI[13] = studio.mic.load();
        }
    }

private:
    static constexpr size_t kRingCapacity = RATE * 2 * 4;  // 4 seconds stereo float

    std::vector<EngineSpec> specs;
    Studio studio;
    AutoDriver driver;

    std::mutex lifecycleMx;
    bool initialized = false;

    std::mutex stateMx;
    std::unique_ptr<Engine> running, incoming, outgoing;
    int incomingIdx = -1;
    int activeEngineIdx = 0;
    int cmdShift = 0;
    bool cmdNeutral = false;
    bool cmdIgnition = false;
    bool cmdCold = false;
    bool cmdAuto = false;
    Telemetry shown{};
    double level = 0.0;

    std::atomic<int> currentIdx{0};
    std::atomic<bool> switchPending{false};
    std::atomic<double> thrCmd{0.0};
    std::atomic<double> brakeCmd{0.0};
    std::atomic<double> clutchCmd{0.0};
    std::atomic<double> cpuLoad{0.0};
    std::atomic<double> baseVolume{0.85};
    std::atomic<double> duckFactor{1.0};
    std::atomic<bool> autoDrive{false};
    std::atomic<bool> autoGear{true};
    std::atomic<bool> traction{true};
    std::atomic<bool> tooFastFlag{false};

    // Background loader + AAudio restart worker
    std::mutex workerMx;
    std::condition_variable workerCv;
    std::thread loaderThread;
    bool workerStop = false;
    int pendingEngineIdx = -1;
    bool needAudioRestart = false;

    // AAudio stream
    std::mutex audioMx;
    AAudioStream* stream = nullptr;
    std::atomic<bool> audioWanted{false};

    // Recording
    std::mutex recMx;
    std::unique_ptr<WavWriter> wav;
    StereoRingBuffer ring{kRingCapacity};
    std::atomic<bool> recording{false};
    std::atomic<bool> recStop{false};
    std::thread recorderThread;

    void updateStudioVolume() {
        studio.volume.store(clampd(baseVolume.load() * duckFactor.load(), 0.0, 1.5));
    }

    static aaudio_data_callback_result_t onAudioDataStatic(
            AAudioStream* /*s*/, void* userData, void* audioData, int32_t numFrames) {
        return static_cast<AndroidSim*>(userData)->onAudioData(
                static_cast<float*>(audioData), numFrames);
    }

    static void onAudioErrorStatic(
            AAudioStream* /*s*/, void* userData, aaudio_result_t error) {
        static_cast<AndroidSim*>(userData)->onAudioError(error);
    }

    aaudio_data_callback_result_t onAudioData(float* out, int32_t numFrames) {
        static thread_local bool ftzSet = false;
        if (!ftzSet) {
            flushDenormalsAllArch();
            ftzSet = true;
        }

        if (!running || numFrames <= 0) {
            if (out && numFrames > 0) {
                std::memset(out, 0, static_cast<size_t>(numFrames) * 2 * sizeof(float));
            }
            return AAUDIO_CALLBACK_RESULT_CONTINUE;
        }

        const auto t0 = std::chrono::steady_clock::now();
        std::unique_ptr<Engine> next;
        int nextIdx = -1;

        {
            std::unique_lock<std::mutex> l(stateMx, std::try_to_lock);
            if (l.owns_lock()) {
                if (incoming && !outgoing) {
                    next = std::move(incoming);
                    nextIdx = incomingIdx;
                }
                if (cmdNeutral) {
                    running->neutral();
                    cmdNeutral = false;
                    cmdShift = 0;
                } else if (cmdShift != 0) {
                    if (running->userShift(cmdShift) == Engine::Shift::TooFast) {
                        tooFastFlag.store(true);
                    }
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
                    driver.reset();
                    if (!autoDrive.load()) running->neutral();
                }
            }
        }

        const double dt = static_cast<double>(numFrames) / static_cast<double>(RATE);
        if (autoDrive.load()) {
            driver.drive(*running, dt);
        } else {
            running->setThrottle(thrCmd.load());
            running->setBrake(brakeCmd.load());
            running->setClutch(clutchCmd.load());
            running->setAutomatic(autoGear.load());
        }
        running->setTraction(traction.load());

        if (next) {
            studio.render(*running, out, numFrames, level, 0.0);
            driver.reset();
            std::swap(running, next);
            activeEngineIdx = nextIdx;
            level = 0.0;
            {
                std::unique_lock<std::mutex> l(stateMx, std::try_to_lock);
                if (l.owns_lock()) {
                    outgoing = std::move(next);
                } else {
                    // Should not happen normally; fall back to locking briefly to avoid freeing on audio thread.
                    l.lock();
                    outgoing = std::move(next);
                }
            }
            if (activeEngineIdx == currentIdx.load()) {
                switchPending.store(false);
            }
            workerCv.notify_all();
        } else {
            const double step = 0.12 * (static_cast<double>(numFrames) / 512.0);
            const double to = std::min(1.0, level + step);
            studio.render(*running, out, numFrames, level, to);
            level = to;
        }

        if (recording.load(std::memory_order_acquire)) {
            ring.push(out, static_cast<size_t>(numFrames) * 2);
        }

        const double used = std::chrono::duration<double>(
                std::chrono::steady_clock::now() - t0).count();
        const double load = dt > 0.0 ? used / dt : 0.0;
        cpuLoad.store(cpuLoad.load() * 0.95 + 0.05 * load);

        {
            std::unique_lock<std::mutex> l(stateMx, std::try_to_lock);
            if (l.owns_lock()) {
                shown = running->telemetry();
            }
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

    bool openAndStartStreamLocked() {
        AAudioStreamBuilder* builder = nullptr;
        aaudio_result_t res = AAudio_createStreamBuilder(&builder);
        if (res != AAUDIO_OK || !builder) {
            LOGE("AAudio_createStreamBuilder failed: %s", AAudio_convertResultToText(res));
            return false;
        }

        AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
        AAudioStreamBuilder_setSampleRate(builder, RATE);
        AAudioStreamBuilder_setChannelCount(builder, 2);
        AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
        AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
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

        const int32_t actualRate = AAudioStream_getSampleRate(stream);
        const int32_t burst = AAudioStream_getFramesPerBurst(stream);
        const int32_t cap = AAudioStream_getBufferCapacityInFrames(stream);
        const int32_t targetBuf = std::min(cap, std::max(512, 2 * burst));
        if (targetBuf > 0) {
            AAudioStream_setBufferSizeInFrames(stream, targetBuf);
        }
        LOGI("Opened AAudio stream: rate=%d burst=%d buf=%d cap=%d",
             actualRate, burst, AAudioStream_getBufferSizeInFrames(stream), cap);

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
            bool doRestart = false;
            std::unique_ptr<Engine> dead;

            {
                std::lock_guard<std::mutex> l(stateMx);
                dead = std::move(outgoing);
            }
            dead.reset();

            {
                std::unique_lock<std::mutex> w(workerMx);
                workerCv.wait(w, [&] {
                    if (workerStop || needAudioRestart) return true;
                    if (pendingEngineIdx >= 0) return true;
                    return false;
                });
                if (workerStop) break;
                if (needAudioRestart) {
                    needAudioRestart = false;
                    doRestart = true;
                }
                if (pendingEngineIdx >= 0) {
                    buildIdx = pendingEngineIdx;
                    pendingEngineIdx = -1;
                }
            }

            if (doRestart && audioWanted.load()) {
                std::lock_guard<std::mutex> a(audioMx);
                if (audioWanted.load()) {
                    closeStreamLocked();
                    openAndStartStreamLocked();
                }
            }

            if (buildIdx >= 0 && buildIdx < static_cast<int>(specs.size())) {
                // Free any previously swapped-out engine first.
                {
                    std::lock_guard<std::mutex> l(stateMx);
                    dead = std::move(outgoing);
                }
                dead.reset();

                auto built = std::make_unique<Engine>(specs[buildIdx]);
                built->setCold(0);
                built->start();

                bool installed = false;
                while (!installed) {
                    {
                        std::lock_guard<std::mutex> w(workerMx);
                        if (workerStop) break;
                        if (pendingEngineIdx >= 0 && pendingEngineIdx != buildIdx) {
                            // A newer engine was requested while we were calibrating; drop this one.
                            installed = true;
                            break;
                        }
                    }

                    bool isAudioRunning = false;
                    {
                        std::lock_guard<std::mutex> a(audioMx);
                        isAudioRunning = (stream != nullptr);
                    }

                    {
                        std::lock_guard<std::mutex> l(stateMx);
                        dead = std::move(outgoing);
                        if (!isAudioRunning) {
                            // Audio is paused: swap directly so UI reflects the new engine immediately.
                            running = std::move(built);
                            incoming.reset();
                            activeEngineIdx = buildIdx;
                            driver.reset();
                            level = 0.0;
                            shown = running->telemetry();
                            installed = true;
                            if (activeEngineIdx == currentIdx.load()) {
                                switchPending.store(false);
                            }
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
            const size_t n = ring.pop(chunk, 4096);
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
