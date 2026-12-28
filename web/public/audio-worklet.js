class RevLabProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.core = new globalThis.RevLabSimCore((payload, transfer) => {
      this.port.postMessage(payload, transfer || []);
    });
    this.port.onmessage = (e) => {
      const msg = e.data;
      if (!msg) return;
      if (msg.type === 'init') {
        this.core.init(msg, sampleRate).catch((err) => {
          this.port.postMessage({
            type: 'error',
            message: String(err && err.message ? err.message : err),
          });
        });
      } else {
        this.core.handleCommand(msg, sampleRate);
      }
    };
  }

  process(_inputs, outputs) {
    const output = outputs[0];
    if (!output || output.length === 0) return true;
    const outL = output[0];
    const outR = output.length > 1 ? output[1] : null;
    this.core.process(outL, outR, sampleRate);
    return true;
  }
}

registerProcessor('revlab-processor', RevLabProcessor);
