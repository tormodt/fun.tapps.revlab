#import "FiringOrderBridge.h"
#import <AVFoundation/AVFoundation.h>
#import <AudioToolbox/AudioToolbox.h>

#include "sim_iface.h"

#include <pthread.h>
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

namespace {

constexpr int kDefaultOutRate = 48000;
constexpr size_t kFifoCapFrames = 8192;
constexpr size_t kFifoMask = kFifoCapFrames - 1;
constexpr size_t kRecRingCapFloats = 48000 * 2 * 4;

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
    fpcr |= (1ULL << 24);
    __asm__ __volatile__("msr fpcr, %0" : : "r"(fpcr));
#endif
}

class PlaybackFifo {
public:
    PlaybackFifo() : buf(kFifoCapFrames * 2, 0.0f) {}

    void clear() {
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
        const size_t n = std::min(frames, kFifoCapFrames - used);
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

class SimpleWavWriter {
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
    ~SimpleWavWriter() { close(); }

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

class AppleSim {
public:
    void init() {
        std::lock_guard<std::mutex> lock(lifecycleMx);
        if (initialized) return;

        hqBackend = createHqBackend();
        ecoBackend = createEcoBackend();
        if (!hqBackend || hqBackend->engineCount() == 0) return;

        ecoMode.store(false);
        micPos.store(0);
        baseVolume.store(0.85);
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

        currentIdx.store(0);
        activeEngineIdx = 0;
        running = hqBackend->createEngine(0);
        running->setMic(0);
        running->setVolume(0.85);
        simRateAtomic.store(running->sampleRate());
        level = 0.0;
        shown = running->telemetry();

        workerStop = false;
        pendingBuildReq = false;
        loaderThread = std::thread([this] { workerLoop(); });
        initialized = true;
    }

    void release() {
        stopRecording();
        stopAudio();

        std::lock_guard<std::mutex> lock(lifecycleMx);
        if (!initialized) return;

        {
            std::lock_guard<std::mutex> w(workerMx);
            workerStop = true;
            pendingBuildReq = false;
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

        if (!configureAudioSession()) {
            return false;
        }

        if (!renderRunning.load()) {
            playbackFifo.clear();
            resamplerReset.store(true);
            fifoUnderruns.store(0);
            renderRunning.store(true);
            renderThread = std::thread([this] { renderLoop(); });
            for (int i = 0; i < 40; ++i) {
                if (playbackFifo.availableFrames() >= static_cast<size_t>(simRateAtomic.load() / 24)) break;
                std::this_thread::sleep_for(std::chrono::milliseconds(2));
            }
        }

        if (audioUnit != nullptr) {
            return AudioOutputUnitStart(audioUnit) == noErr;
        }
        return openAndStartUnitLocked();
    }

    void stopAudio() {
        std::lock_guard<std::mutex> a(audioMx);
        closeUnitLocked();
        if (renderRunning.exchange(false)) {
            if (renderThread.joinable()) renderThread.join();
        }
    }

    bool restartAudioIfRunning() {
        std::lock_guard<std::mutex> a(audioMx);
        if (!audioUnit) return false;
        closeUnitLocked();
        if (!configureAudioSession()) return false;
        resamplerReset.store(true);
        return openAndStartUnitLocked();
    }

    int engineCount() const { return hqBackend ? hqBackend->engineCount() : 0; }

    std::string engineInfo(int index) const {
        if (!hqBackend || index < 0 || index >= hqBackend->engineCount()) return "";
        const SimEngineMeta m = hqBackend->engineMeta(index);
        std::ostringstream oss;
        oss << m.name << '\t' << m.blurb << '\t' << m.redline << '\t'
            << m.idle << '\t' << m.gears << '\t' << (m.propeller ? 1 : 0) << '\t'
            << m.litres << '\t' << m.blown << '\t' << m.cylCount;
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
        stopRecording();
        ecoMode.store(enabled);
        fifoUnderruns.store(0);
        requestBuild(currentIdx.load(), enabled);
    }

    void setPedals(double thr, double brk, double clu) {
        thrCmd.store(clampdLocal(thr, 0.0, 1.0));
        brakeCmd.store(clampdLocal(brk, 0.0, 1.0));
        clutchCmd.store(clampdLocal(clu, 0.0, 1.0));
    }

    void shift(int dir) {
        std::lock_guard<std::mutex> l(stateMx);
        if (dir == 0) { cmdNeutral = true; cmdShift = 0; }
        else { cmdShift = dir > 0 ? 1 : -1; }
    }

    void toggleIgnition() { std::lock_guard<std::mutex> l(stateMx); cmdIgnition = true; }
    void coldStart() { std::lock_guard<std::mutex> l(stateMx); cmdCold = true; }
    void setAutoDrive(bool on) { autoDrive.store(on); std::lock_guard<std::mutex> l(stateMx); cmdAuto = true; }
    void setAutoGearbox(bool on) { autoGear.store(on); }
    void setTractionControl(bool on) { traction.store(on); }
    void setMic(int mic) { micPos.store(std::max(0, std::min(2, mic))); }
    void setVolume(double v) { baseVolume.store(clampdLocal(v, 0.0, 1.5)); }

    bool startRecording(const std::string& path) {
        std::lock_guard<std::mutex> r(recMx);
        if (recording.load()) return false;
        wav = std::make_unique<SimpleWavWriter>();
        if (!wav->open(path, simRateAtomic.load())) {
            wav.reset();
            return false;
        }
        recRing.reset();
        recStop.store(false);
        recording.store(true, std::memory_order_release);
        recorderThread = std::thread([this] { recorderLoop(); });
        return true;
    }

    bool stopRecording() {
        std::lock_guard<std::mutex> r(recMx);
        if (!recording.load()) return false;
        recording.store(false, std::memory_order_release);
        recStop.store(true, std::memory_order_release);
        if (recorderThread.joinable()) recorderThread.join();
        drainRingToWav();
        if (wav) { wav->close(); wav.reset(); }
        return true;
    }

    void pollTelemetry(double* outD, int dLen, int32_t* outI, int iLen) {
        SimTelemetry t;
        {
            std::lock_guard<std::mutex> l(stateMx);
            t = shown;
        }
        const bool tooFast = tooFastFlag.exchange(false);
        if (dLen >= 14) {
            outD[0] = t.rpm; outD[1] = t.throttle; outD[2] = t.pedal; outD[3] = t.brake;
            outD[4] = t.clutch; outD[5] = t.map; outD[6] = t.boost; outD[7] = t.kmh;
            outD[8] = t.kw; outD[9] = t.nm; outD[10] = t.slip; outD[11] = t.g;
            outD[12] = cpuLoad.load(); outD[13] = baseVolume.load();
        }
        if (iLen >= 16) {
            outI[0] = t.gear; outI[1] = t.running ? 1 : 0; outI[2] = t.limiter ? 1 : 0;
            outI[3] = t.shifting ? 1 : 0; outI[4] = t.clutchSlip ? 1 : 0; outI[5] = t.traction ? 1 : 0;
            outI[6] = t.launch ? 1 : 0; outI[7] = t.automatic ? 1 : 0; outI[8] = t.tcOn ? 1 : 0;
            outI[9] = tooFast ? 1 : 0; outI[10] = switchPending.load() ? 1 : 0;
            outI[11] = recording.load() ? 1 : 0; outI[12] = currentIdx.load();
            outI[13] = micPos.load(); outI[14] = static_cast<int32_t>(fifoUnderruns.load());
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
    bool cmdNeutral = false, cmdIgnition = false, cmdCold = false, cmdAuto = false;
    SimTelemetry shown{};
    double level = 0.0;

    std::atomic<int> currentIdx{0};
    std::atomic<bool> ecoMode{false};
    std::atomic<bool> switchPending{false};
    std::atomic<int> simRateAtomic{kDefaultOutRate};
    std::atomic<int> actualOutRate{kDefaultOutRate};
    std::atomic<bool> resamplerReset{true};

    std::atomic<double> thrCmd{0.0}, brakeCmd{0.0}, clutchCmd{0.0};
    std::atomic<double> cpuLoad{0.0}, baseVolume{0.85};
    std::atomic<int> micPos{0};
    std::atomic<bool> autoDrive{false}, autoGear{true}, traction{true}, tooFastFlag{false};
    std::atomic<uint32_t> fifoUnderruns{0};

    std::mutex workerMx;
    std::condition_variable workerCv;
    std::thread loaderThread;
    bool workerStop = false, pendingBuildReq = false, pendingBuildEco = false;
    int pendingBuildIdx = -1;

    std::thread renderThread;
    std::atomic<bool> renderRunning{false};
    PlaybackFifo playbackFifo;

    float rsCurL = 0, rsCurR = 0, rsNextL = 0, rsNextR = 0, rsLastL = 0, rsLastR = 0;
    double rsPhase = 0.0;
    bool rsPrimed = false;

    std::mutex audioMx;
    AudioComponentInstance audioUnit = nullptr;

    std::mutex recMx;
    std::unique_ptr<SimpleWavWriter> wav;
    StereoRingBuffer recRing{kRecRingCapFloats};
    std::atomic<bool> recording{false}, recStop{false};
    std::thread recorderThread;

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

    bool configureAudioSession() {
        AVAudioSession* session = [AVAudioSession sharedInstance];
        NSError* err = nil;
        if (![session setCategory:AVAudioSessionCategoryPlayback error:&err]) {
            return false;
        }
        [session setPreferredSampleRate:kDefaultOutRate error:nil];
        [session setPreferredIOBufferDuration:0.02 error:nil];
        if (![session setActive:YES error:&err]) {
            return false;
        }
        const double sr = session.sampleRate;
        actualOutRate.store(sr > 0 ? static_cast<int>(std::llround(sr)) : kDefaultOutRate,
                            std::memory_order_release);
        return true;
    }

    static OSStatus renderCallbackStatic(void* inRefCon,
                                         AudioUnitRenderActionFlags* /*ioActionFlags*/,
                                         const AudioTimeStamp* /*inTimeStamp*/,
                                         UInt32 /*inBusNumber*/,
                                         UInt32 inNumberFrames,
                                         AudioBufferList* ioData) {
        if (!ioData || ioData->mNumberBuffers == 0) return noErr;
        auto* out = static_cast<float*>(ioData->mBuffers[0].mData);
        static_cast<AppleSim*>(inRefCon)->fillOutput(out, static_cast<int32_t>(inNumberFrames));
        return noErr;
    }

    void fillOutput(float* out, int32_t numFrames) {
        if (!out || numFrames <= 0) return;

        if (resamplerReset.exchange(false, std::memory_order_acq_rel)) {
            rsPrimed = false;
            rsPhase = 0.0;
        }

        const int inRate = simRateAtomic.load(std::memory_order_relaxed);
        const int outRate = actualOutRate.load(std::memory_order_relaxed);

        if (inRate == outRate) {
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
            return;
        }

        const double step = static_cast<double>(inRate) / static_cast<double>(std::max(1, outRate));
        bool underran = false;

        for (int32_t i = 0; i < numFrames; ++i) {
            if (!rsPrimed) {
                if (!playbackFifo.popOneFrame(rsCurL, rsCurR)) {
                    underran = true;
                } else if (!playbackFifo.popOneFrame(rsNextL, rsNextR)) {
                    rsNextL = rsCurL; rsNextR = rsCurR;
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
                    rsCurL = rsNextL; rsCurR = rsNextR;
                    rsNextL = nl; rsNextR = nr;
                    rsPhase -= 1.0;
                }
            }
            if (underran || !rsPrimed) {
                rsLastL *= 0.96f; rsLastR *= 0.96f;
                out[i * 2] = rsLastL;
                out[i * 2 + 1] = rsLastR;
                continue;
            }
            const float frac = static_cast<float>(clampdLocal(rsPhase, 0.0, 1.0));
            const float l = rsCurL + (rsNextL - rsCurL) * frac;
            const float r = rsCurR + (rsNextR - rsCurR) * frac;
            out[i * 2] = l;
            out[i * 2 + 1] = r;
            rsLastL = l; rsLastR = r;
            rsPhase += step;
        }
        if (underran) fifoUnderruns.fetch_add(1, std::memory_order_relaxed);
    }

    bool openAndStartUnitLocked() {
        AudioComponentDescription desc{};
        desc.componentType = kAudioUnitType_Output;
        desc.componentSubType = kAudioUnitSubType_RemoteIO;
        desc.componentManufacturer = kAudioUnitManufacturer_Apple;

        AudioComponent comp = AudioComponentFindNext(nullptr, &desc);
        if (!comp) return false;
        if (AudioComponentInstanceNew(comp, &audioUnit) != noErr || !audioUnit) {
            audioUnit = nullptr;
            return false;
        }

        const int outRate = actualOutRate.load(std::memory_order_acquire);
        AudioStreamBasicDescription asbd{};
        asbd.mSampleRate = static_cast<Float64>(outRate);
        asbd.mFormatID = kAudioFormatLinearPCM;
        asbd.mFormatFlags = kAudioFormatFlagIsFloat | kAudioFormatFlagIsPacked;
        asbd.mBytesPerPacket = 8;
        asbd.mFramesPerPacket = 1;
        asbd.mBytesPerFrame = 8;
        asbd.mChannelsPerFrame = 2;
        asbd.mBitsPerChannel = 32;

        if (AudioUnitSetProperty(audioUnit, kAudioUnitProperty_StreamFormat,
                                 kAudioUnitScope_Input, 0, &asbd, sizeof(asbd)) != noErr) {
            closeUnitLocked();
            return false;
        }

        AURenderCallbackStruct cb{};
        cb.inputProc = renderCallbackStatic;
        cb.inputProcRefCon = this;
        if (AudioUnitSetProperty(audioUnit, kAudioUnitProperty_SetRenderCallback,
                                 kAudioUnitScope_Input, 0, &cb, sizeof(cb)) != noErr) {
            closeUnitLocked();
            return false;
        }

        if (AudioUnitInitialize(audioUnit) != noErr || AudioOutputUnitStart(audioUnit) != noErr) {
            closeUnitLocked();
            return false;
        }
        return true;
    }

    void closeUnitLocked() {
        if (audioUnit) {
            AudioOutputUnitStop(audioUnit);
            AudioUnitUninitialize(audioUnit);
            AudioComponentInstanceDispose(audioUnit);
            audioUnit = nullptr;
        }
    }

    void renderLoop() {
        pthread_set_qos_class_self_np(QOS_CLASS_USER_INTERACTIVE, 0);
        flushDenormalsAllArch();

        float blockBuf[512 * 2];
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
                if (cmdNeutral) { running->neutral(); cmdNeutral = false; cmdShift = 0; }
                else if (cmdShift != 0) { if (running->shift(cmdShift)) tooFastFlag.store(true); cmdShift = 0; }
                if (cmdIgnition) { running->toggleIgnition(); cmdIgnition = false; }
                if (cmdCold) { running->coldStart(); cmdCold = false; }
                if (cmdAuto) { cmdAuto = false; running->resetAuto(); if (!autoDrive.load()) running->neutral(); }

                const int rate = running->sampleRate();
                blockFrames = (rate <= 24000) ? 256 : 512;
                const double dt = static_cast<double>(blockFrames) / static_cast<double>(rate);
                if (autoDrive.load()) {
                    running->driveAuto(dt);
                } else {
                    running->setPedals(thrCmd.load(), brakeCmd.load(), clutchCmd.load());
                    running->setAutomatic(autoGear.load());
                }
                running->setTraction(traction.load());
                running->setMic(micPos.load());
                running->setVolume(baseVolume.load());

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
                const double usedSec = std::chrono::duration<double>(
                        std::chrono::steady_clock::now() - t0).count();
                cpuLoad.store(cpuLoad.load() * 0.94 + 0.06 * (dt > 0.0 ? usedSec / dt : 0.0));
                shown = running->telemetry();
            }

            playbackFifo.pushFrames(blockBuf, static_cast<size_t>(blockFrames));
            if (recording.load(std::memory_order_acquire)) {
                recRing.push(blockBuf, static_cast<size_t>(blockFrames) * 2);
            }
        }
    }

    void workerLoop() {
        while (true) {
            int buildIdx = -1;
            bool buildEco = false, doBuild = false;
            std::unique_ptr<ISimEngineInstance> dead;
            {
                std::lock_guard<std::mutex> l(stateMx);
                dead = std::move(outgoing);
            }
            dead.reset();

            {
                std::unique_lock<std::mutex> w(workerMx);
                workerCv.wait(w, [&] { return workerStop || pendingBuildReq; });
                if (workerStop) break;
                if (pendingBuildReq) {
                    doBuild = true;
                    buildIdx = pendingBuildIdx;
                    buildEco = pendingBuildEco;
                    pendingBuildReq = false;
                }
            }

            if (doBuild) {
                ISimBackend* backend = buildEco ? ecoBackend.get() : hqBackend.get();
                if (!backend) continue;
                auto built = backend->createEngine(buildIdx);
                if (!built) continue;
                built->setMic(micPos.load());
                built->setVolume(baseVolume.load());

                bool installed = false;
                while (!installed) {
                    {
                        std::lock_guard<std::mutex> w(workerMx);
                        if (workerStop) break;
                        if (pendingBuildReq && (pendingBuildIdx != buildIdx || pendingBuildEco != buildEco)) {
                            installed = true;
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
                    if (!installed) std::this_thread::sleep_for(std::chrono::milliseconds(5));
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

@implementation FiringOrderBridge {
    AppleSim _sim;
    id _interruptionObserver;
    id _routeObserver;
}

+ (instancetype)shared {
    static FiringOrderBridge* inst = nil;
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        inst = [[FiringOrderBridge alloc] init];
    });
    return inst;
}

- (void)initializeEngine {
    _sim.init();
    if (!_interruptionObserver) {
        NSNotificationCenter* nc = [NSNotificationCenter defaultCenter];
        __weak FiringOrderBridge * weakSelf = self;
        _interruptionObserver = [nc addObserverForName:AVAudioSessionInterruptionNotification
                                                object:nil
                                                 queue:[NSOperationQueue mainQueue]
                                            usingBlock:^(NSNotification* note) {
            FiringOrderBridge * strongSelf = weakSelf;
            if (!strongSelf) return;
            NSNumber* typeVal = note.userInfo[AVAudioSessionInterruptionTypeKey];
            if (!typeVal) return;
            if (typeVal.unsignedIntegerValue == AVAudioSessionInterruptionTypeBegan) {
                [strongSelf stopAudio];
            } else if (typeVal.unsignedIntegerValue == AVAudioSessionInterruptionTypeEnded) {
                NSNumber* opt = note.userInfo[AVAudioSessionInterruptionOptionKey];
                if (opt && (opt.unsignedIntegerValue & AVAudioSessionInterruptionOptionShouldResume)) {
                    [strongSelf startAudio];
                }
            }
        }];
        _routeObserver = [nc addObserverForName:AVAudioSessionRouteChangeNotification
                                         object:nil
                                          queue:[NSOperationQueue mainQueue]
                                     usingBlock:^(NSNotification* /*note*/) {
            FiringOrderBridge * strongSelf = weakSelf;
            if (!strongSelf) return;
            strongSelf->_sim.restartAudioIfRunning();
        }];
    }
}

- (void)releaseEngine {
    if (_interruptionObserver) {
        [[NSNotificationCenter defaultCenter] removeObserver:_interruptionObserver];
        _interruptionObserver = nil;
    }
    if (_routeObserver) {
        [[NSNotificationCenter defaultCenter] removeObserver:_routeObserver];
        _routeObserver = nil;
    }
    _sim.release();
}

- (BOOL)startAudio { return _sim.startAudio() ? YES : NO; }
- (void)stopAudio { _sim.stopAudio(); }
- (int)engineCount { return _sim.engineCount(); }

- (NSString *)engineInfoAtIndex:(int)index {
    const std::string s = _sim.engineInfo(index);
    return [NSString stringWithUTF8String:s.c_str()] ?: @"";
}

- (void)selectEngine:(int)index { _sim.selectEngine(index); }
- (void)setEcoMode:(BOOL)enabled { _sim.setEcoMode(enabled ? true : false); }
- (void)setThrottle:(double)throttle brake:(double)brake clutch:(double)clutch {
    _sim.setPedals(throttle, brake, clutch);
}
- (void)shift:(int)dir { _sim.shift(dir); }
- (void)toggleIgnition { _sim.toggleIgnition(); }
- (void)coldStart { _sim.coldStart(); }
- (void)setAutoDrive:(BOOL)enabled { _sim.setAutoDrive(enabled ? true : false); }
- (void)setAutoGearbox:(BOOL)enabled { _sim.setAutoGearbox(enabled ? true : false); }
- (void)setTractionControl:(BOOL)enabled { _sim.setTractionControl(enabled ? true : false); }
- (void)setMic:(int)mic { _sim.setMic(mic); }
- (void)setVolume:(double)volume { _sim.setVolume(volume); }

- (BOOL)startRecordingToPath:(NSString *)path {
    const char* utf = path.UTF8String;
    if (!utf) return NO;
    return _sim.startRecording(std::string(utf)) ? YES : NO;
}

- (BOOL)stopRecording { return _sim.stopRecording() ? YES : NO; }

- (void)pollTelemetryDoubles:(double *)outDoubles count:(int)dCount ints:(int32_t *)outInts count:(int)iCount {
    _sim.pollTelemetry(outDoubles, dCount, outInts, iCount);
}

@end
