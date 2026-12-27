import createFiringOrderHq from './wasm/firing_order_hq.js';
import createFiringOrderEco from './wasm/firing_order_eco.js';

class FiringOrderProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.mod = null;
    this.ready = false;
    this.mode = 'hq';
    this.simRate = 48000;
    this.blockPtr = 0;
    this.blockCap = 512;

    // Small lock-free-style linear FIFO inside the worklet
    this.fifoCap = 8192;
    this.fifoL = new Float32Array(this.fifoCap);
    this.fifoR = new Float32Array(this.fifoCap);
    this.rIdx = 0;
    this.wIdx = 0;
    this.rsCurL = 0;
    this.rsCurR = 0;
    this.rsNextL = 0;
    this.rsNextR = 0;
    this.rsLastL = 0;
    this.rsLastR = 0;
    this.rsPhase = 0;
    this.rsPrimed = false;

    this.cpuLoad = 0;
    this.xruns = 0;
    this.telemetryAccum = 0;
    this.recording = false;
    this.recBufL = [];
    this.recBufR = [];
    this.recFlushCounter = 0;

    this.port.onmessage = (e) => this.handleMessage(e.data);
  }

  fifoAvail() {
    return this.wIdx - this.rIdx;
  }

  fifoReset() {
    this.rIdx = 0;
    this.wIdx = 0;
    this.rsPrimed = false;
    this.rsPhase = 0;
  }

  async handleMessage(msg) {
    if (!msg || !msg.type) return;

    if (msg.type === 'init') {
      try {
        this.ready = false;
        this.mode = msg.mode === 'eco' ? 'eco' : 'hq';
        const factory = this.mode === 'eco' ? createFiringOrderEco : createFiringOrderHq;
        this.mod = await factory({ wasmBinary: msg.wasmBinary });
        this.mod._fo_init();
        this.simRate = this.mod._fo_sample_rate();
        this.blockCap = this.simRate <= 24000 ? 256 : 512;
        this.blockPtr = this.mod._malloc(this.blockCap * 2 * 4);
        if (typeof msg.engineIndex === 'number') {
          this.mod._fo_select_engine(msg.engineIndex);
        }
        if (typeof msg.volume === 'number') this.mod._fo_set_volume(msg.volume);
        if (typeof msg.mic === 'number') this.mod._fo_set_mic(msg.mic);
        if (typeof msg.autoGear === 'boolean') this.mod._fo_set_auto_gearbox(msg.autoGear ? 1 : 0);
        if (typeof msg.traction === 'boolean') this.mod._fo_set_traction(msg.traction ? 1 : 0);
        if (typeof msg.autoDrive === 'boolean') this.mod._fo_set_auto_drive(msg.autoDrive ? 1 : 0);

        this.fifoReset();
        this.xruns = 0;
        this.ready = true;

        const count = this.mod._fo_engine_count();
        const engines = [];
        for (let i = 0; i < count; i++) {
          const ptr = this.mod._fo_engine_info(i);
          engines.push(this.mod.UTF8ToString(ptr));
        }
        this.port.postMessage({
          type: 'ready',
          mode: this.mode,
          simRate: this.simRate,
          outRate: sampleRate,
          engines,
        });
      } catch (err) {
        this.port.postMessage({ type: 'error', message: String(err && err.message ? err.message : err) });
      }
      return;
    }

    if (!this.ready || !this.mod) return;

    switch (msg.type) {
      case 'selectEngine':
        this.mod._fo_select_engine(msg.index | 0);
        break;
      case 'pedals':
        this.mod._fo_set_pedals(msg.throttle || 0, msg.brake || 0, msg.clutch || 0);
        break;
      case 'shift':
        this.mod._fo_shift(msg.dir | 0);
        break;
      case 'toggleIgnition':
        this.mod._fo_toggle_ignition();
        break;
      case 'coldStart':
        this.mod._fo_cold_start();
        break;
      case 'autoDrive':
        this.mod._fo_set_auto_drive(msg.enabled ? 1 : 0);
        break;
      case 'autoGear':
        this.mod._fo_set_auto_gearbox(msg.enabled ? 1 : 0);
        break;
      case 'traction':
        this.mod._fo_set_traction(msg.enabled ? 1 : 0);
        break;
      case 'mic':
        this.mod._fo_set_mic(msg.mic | 0);
        break;
      case 'volume':
        this.mod._fo_set_volume(msg.volume);
        break;
      case 'setRecording':
        this.recording = !!msg.enabled;
        if (!this.recording) {
          this.flushRecording();
        }
        break;
      default:
        break;
    }
  }

  flushRecording() {
    if (this.recBufL.length === 0) return;
    const total = this.recBufL.length;
    const outL = new Float32Array(total);
    const outR = new Float32Array(total);
    for (let i = 0; i < total; i++) {
      outL[i] = this.recBufL[i];
      outR[i] = this.recBufR[i];
    }
    this.recBufL = [];
    this.recBufR = [];
    this.port.postMessage({ type: 'recChunk', left: outL, right: outR, sampleRate }, [outL.buffer, outR.buffer]);
  }

  renderBlock() {
    const frames = this.blockCap;
    const t0 = typeof performance !== 'undefined' ? performance.now() : Date.now();
    this.mod._fo_render(this.blockPtr, frames);
    const t1 = typeof performance !== 'undefined' ? performance.now() : Date.now();
    const blockMs = (frames / this.simRate) * 1000;
    const load = blockMs > 0 ? (t1 - t0) / blockMs : 0;
    this.cpuLoad = this.cpuLoad * 0.9 + 0.1 * load;

    const base = this.blockPtr >> 2;
    const heap = this.mod.HEAPF32;
    for (let i = 0; i < frames; i++) {
      if (this.fifoAvail() >= this.fifoCap) break;
      const slot = this.wIdx & (this.fifoCap - 1);
      this.fifoL[slot] = heap[base + i * 2];
      this.fifoR[slot] = heap[base + i * 2 + 1];
      this.wIdx++;
    }
  }

  popFrame() {
    if (this.rIdx >= this.wIdx) return null;
    const slot = this.rIdx & (this.fifoCap - 1);
    this.rIdx++;
    return [this.fifoL[slot], this.fifoR[slot]];
  }

  process(_inputs, outputs) {
    const output = outputs[0];
    if (!output || output.length === 0) return true;
    const outL = output[0];
    const outR = output.length > 1 ? output[1] : null;
    const n = outL.length;

    if (!this.ready || !this.mod) {
      outL.fill(0);
      if (outR) outR.fill(0);
      return true;
    }

    // Ensure enough simulated frames are buffered for smooth playback.
    const minNeeded = Math.max(this.blockCap, Math.ceil((n * this.simRate) / sampleRate) + 32);
    while (this.fifoAvail() < minNeeded) {
      this.renderBlock();
    }

    if (this.simRate === sampleRate) {
      for (let i = 0; i < n; i++) {
        if (this.rIdx >= this.wIdx) {
          this.xruns++;
          this.rsLastL *= 0.96;
          this.rsLastR *= 0.96;
          outL[i] = this.rsLastL;
          if (outR) outR[i] = this.rsLastR;
        } else {
          const slot = this.rIdx & (this.fifoCap - 1);
          this.rIdx++;
          const l = this.fifoL[slot];
          const r = this.fifoR[slot];
          this.rsLastL = l;
          this.rsLastR = r;
          outL[i] = l;
          if (outR) outR[i] = r;
        }
      }
    } else {
      const step = this.simRate / sampleRate;
      let underran = false;
      for (let i = 0; i < n; i++) {
        if (!this.rsPrimed) {
          const a = this.popFrame();
          if (!a) { underran = true; }
          else {
            const b = this.popFrame() || a;
            this.rsCurL = a[0]; this.rsCurR = a[1];
            this.rsNextL = b[0]; this.rsNextR = b[1];
            this.rsPhase = 0;
            this.rsPrimed = true;
          }
        }
        if (this.rsPrimed) {
          while (this.rsPhase >= 1) {
            const nxt = this.popFrame();
            if (!nxt) { underran = true; break; }
            this.rsCurL = this.rsNextL; this.rsCurR = this.rsNextR;
            this.rsNextL = nxt[0]; this.rsNextR = nxt[1];
            this.rsPhase -= 1;
          }
        }
        if (underran || !this.rsPrimed) {
          this.rsLastL *= 0.96;
          this.rsLastR *= 0.96;
          outL[i] = this.rsLastL;
          if (outR) outR[i] = this.rsLastR;
          continue;
        }
        const f = this.rsPhase;
        const l = this.rsCurL + (this.rsNextL - this.rsCurL) * f;
        const r = this.rsCurR + (this.rsNextR - this.rsCurR) * f;
        this.rsLastL = l;
        this.rsLastR = r;
        outL[i] = l;
        if (outR) outR[i] = r;
        this.rsPhase += step;
      }
      if (underran) this.xruns++;
    }

    if (this.recording) {
      for (let i = 0; i < n; i++) {
        this.recBufL.push(outL[i]);
        this.recBufR.push(outR ? outR[i] : outL[i]);
      }
      if (++this.recFlushCounter >= 120) {
        this.recFlushCounter = 0;
        this.flushRecording();
      }
    }

    // Send telemetry at ~25 Hz
    this.telemetryAccum += n;
    if (this.telemetryAccum >= sampleRate / 25) {
      this.telemetryAccum = 0;
      const dPtr = this.mod._fo_get_telemetry_d() >> 3;
      const iPtr = this.mod._fo_get_telemetry_i() >> 2;
      const hd = this.mod.HEAPF64;
      const hi = this.mod.HEAP32;
      this.port.postMessage({
        type: 'telemetry',
        rpm: hd[dPtr + 0],
        throttle: hd[dPtr + 1],
        pedal: hd[dPtr + 2],
        brake: hd[dPtr + 3],
        clutch: hd[dPtr + 4],
        map: hd[dPtr + 5],
        boost: hd[dPtr + 6],
        kmh: hd[dPtr + 7],
        kw: hd[dPtr + 8],
        nm: hd[dPtr + 9],
        slip: hd[dPtr + 10],
        g: hd[dPtr + 11],
        cpuLoad: this.cpuLoad,
        volume: hd[dPtr + 13],
        gear: hi[iPtr + 0],
        running: hi[iPtr + 1] !== 0,
        limiter: hi[iPtr + 2] !== 0,
        shifting: hi[iPtr + 3] !== 0,
        clutchSlip: hi[iPtr + 4] !== 0,
        tractionActive: hi[iPtr + 5] !== 0,
        launchControl: hi[iPtr + 6] !== 0,
        automatic: hi[iPtr + 7] !== 0,
        tcOn: hi[iPtr + 8] !== 0,
        tooFast: hi[iPtr + 9] !== 0,
        engineIndex: hi[iPtr + 12],
        mic: hi[iPtr + 13],
        xruns: this.xruns,
        ecoMode: hi[iPtr + 15] !== 0,
      });
    }

    return true;
  }
}

registerProcessor('firing-order-processor', FiringOrderProcessor);
