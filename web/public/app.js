const $ = (id) => document.getElementById(id);

const state = {
  audioCtx: null,
  worklet: null,
  scriptNode: null,
  fallbackCore: null,
  transport: null,
  ready: false,
  hasStartedOnce: false,
  pendingReadyResolve: null,
  pendingReadyReject: null,
  mode: 'hq',
  engines: [],
  selectedIndex: 0,
  autoDrive: false,
  autoGear: true,
  traction: true,
  mic: 0,
  volume: 0.85,
  latchedThrottle: 0,
  touchGas: 0,
  touchBrake: 0,
  touchClutch: 0,
  keyGas: false,
  keyBrake: false,
  keyClutch: false,
  blipUntil: 0,
  recording: false,
  recChunksL: [],
  recChunksR: [],
  recRate: 48000,
  peakPosG: 0,
  peakNegG: 0,
  peakPosAt: 0,
  peakNegAt: 0,
  bannerTimer: null,
};

const MIC_LABELS = ['OUTSIDE', 'ENGINE BAY', 'CABIN'];
const wasmCache = { hq: null, eco: null };
const loadedScripts = new Set();

// Build 32 LED RPM segments once
const rpmBar = $('rpmBar');
const rpmSegs = [];
for (let i = 0; i < 32; i++) {
  const el = document.createElement('div');
  el.className = 'rpm-seg';
  rpmBar.appendChild(el);
  rpmSegs.push(el);
}

function setStartStatus(text, isError = false) {
  const el = $('startStatus');
  if (!el) return;
  el.textContent = text || '';
  el.classList.toggle('error', Boolean(isError));
}

function showBanner(text, isError = false) {
  const b = $('banner');
  b.textContent = text;
  b.classList.toggle('error', isError);
  b.classList.add('show');
  clearTimeout(state.bannerTimer);
  state.bannerTimer = setTimeout(() => b.classList.remove('show'), 3500);
}

function parseEngine(index, raw) {
  const p = raw.split('\t');
  if (p.length < 9) return null;
  return {
    index,
    name: p[0],
    blurb: p[1],
    redline: Number(p[2]),
    idle: Number(p[3]),
    gears: Number(p[4]),
    propeller: Number(p[5]) !== 0,
    litres: Number(p[6]),
    blown: Number(p[7]),
    cylCount: Number(p[8]),
  };
}

function dispLabel(e) {
  return e.litres >= 1 ? `${e.litres.toFixed(1)} L` : `${Math.round(e.litres * 1000)} cc`;
}

function currentEngine() {
  return state.engines[state.selectedIndex] || null;
}

function renderEngineLists() {
  renderOneList($('sidebarList'), $('sidebarSearch').value);
  renderOneList($('modalList'), $('modalSearch').value);
}

function renderOneList(container, query) {
  const q = (query || '').trim().toLowerCase();
  const list = q
    ? state.engines.filter((e) => e.name.toLowerCase().includes(q) || e.blurb.toLowerCase().includes(q))
    : state.engines;
  container.innerHTML = '';
  for (const e of list) {
    const btn = document.createElement('button');
    btn.className = 'engine-item' + (e.index === state.selectedIndex ? ' selected' : '');
    const blownTag = e.blown === 1 ? '<span class="spec-chip blown">TURBO</span>'
      : e.blown === 2 ? '<span class="spec-chip blown">SC</span>' : '';
    const propTag = e.propeller ? '<span class="spec-chip prop">PROP</span>' : '';
    btn.innerHTML = `
      <span class="engine-idx">${String(e.index + 1).padStart(2, '0')}</span>
      <span style="min-width:0;flex:1;">
        <div class="engine-item-name">${e.name}</div>
        <div class="engine-item-blurb">${e.blurb}</div>
        <div class="spec-chips">
          <span class="spec-chip">${dispLabel(e)}</span>
          <span class="spec-chip rpm">${Math.round(e.redline)} rpm</span>
          ${blownTag}${propTag}
        </div>
      </span>`;
    btn.addEventListener('click', () => {
      selectEngine(e.index);
      $('garageModal').classList.remove('open');
    });
    container.appendChild(btn);
  }
}

function syncEngineHeader() {
  const e = currentEngine();
  if (!e) return;
  $('engineName').textContent = `${e.index + 1}. ${e.name}`;
  $('engineBlurb').textContent = e.blurb;
  const prop = e.propeller;
  $('pedalsGrid').classList.toggle('prop', prop);
  $('shifterCol').style.display = prop ? 'none' : 'flex';
  $('clutchPedal').style.display = prop ? 'none' : 'flex';
  $('gbxBtn').style.display = prop ? 'none' : 'inline-flex';
  $('tcBtn').style.display = prop ? 'none' : 'inline-flex';
}

function post(msg) {
  if (state.transport === 'worklet' && state.worklet) {
    state.worklet.port.postMessage(msg);
  } else if (state.transport === 'script' && state.fallbackCore) {
    state.fallbackCore.handleCommand(msg, state.audioCtx ? state.audioCtx.sampleRate : 48000);
  }
}

function pushPedals() {
  if (state.autoDrive) return;
  const blip = performance.now() < state.blipUntil ? 0.85 : 0;
  const gas = Math.max(state.touchGas, state.keyGas ? 1 : 0, state.latchedThrottle, blip);
  const brake = Math.max(state.touchBrake, state.keyBrake ? 0.85 : 0);
  const clutch = Math.max(state.touchClutch, state.keyClutch ? 1 : 0);
  post({ type: 'pedals', throttle: gas, brake, clutch });
}

function selectEngine(index) {
  if (!state.engines.length) return;
  const wrapped = ((index % state.engines.length) + state.engines.length) % state.engines.length;
  state.selectedIndex = wrapped;
  state.latchedThrottle = 0;
  $('holdSlider').value = '0';
  $('holdLbl').textContent = 'HOLD 0%';
  state.peakPosG = 0;
  state.peakNegG = 0;
  post({ type: 'selectEngine', index: wrapped });
  syncEngineHeader();
  renderEngineLists();
}

function loadScriptOnce(src) {
  if (loadedScripts.has(src)) return Promise.resolve();
  return new Promise((resolve, reject) => {
    const s = document.createElement('script');
    s.src = src;
    s.async = true;
    s.onload = () => {
      loadedScripts.add(src);
      resolve();
    };
    s.onerror = () => reject(new Error(`Failed to load ${src}`));
    document.head.appendChild(s);
  });
}

function cleanupWorklet() {
  if (state.worklet) {
    try { state.worklet.disconnect(); } catch {}
    state.worklet = null;
  }
  if (state.pendingReadyReject) {
    state.pendingReadyReject(new Error('Worklet cancelled'));
    state.pendingReadyResolve = null;
    state.pendingReadyReject = null;
  }
}

function waitForWorkletReady(timeoutMs = 5000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      if (state.pendingReadyReject) {
        state.pendingReadyResolve = null;
        state.pendingReadyReject = null;
        reject(new Error(`AudioWorklet init timed out after ${timeoutMs} ms`));
      }
    }, timeoutMs);
    state.pendingReadyResolve = (val) => {
      clearTimeout(timer);
      state.pendingReadyResolve = null;
      state.pendingReadyReject = null;
      resolve(val);
    };
    state.pendingReadyReject = (err) => {
      clearTimeout(timer);
      state.pendingReadyResolve = null;
      state.pendingReadyReject = null;
      reject(err);
    };
  });
}

async function fetchWasm(mode) {
  if (wasmCache[mode]) return wasmCache[mode];
  const url = mode === 'eco' ? 'wasm/firing_order_eco.wasm' : 'wasm/firing_order_hq.wasm';
  const res = await fetch(url);
  if (!res.ok) throw new Error(`Failed to load ${url}: HTTP ${res.status}`);
  wasmCache[mode] = await res.arrayBuffer();
  return wasmCache[mode];
}

async function initMode(mode) {
  const bytes = await fetchWasm(mode);
  const copy = bytes.slice(0);
  state.ready = false;
  const payload = {
    type: 'init',
    mode,
    wasmBinary: copy,
    engineIndex: state.selectedIndex,
    volume: state.volume,
    mic: state.mic,
    autoGear: state.autoGear,
    traction: state.traction,
    autoDrive: state.autoDrive,
  };
  if (state.transport === 'worklet' && state.worklet) {
    const readyP = waitForWorkletReady(5000);
    state.worklet.port.postMessage(payload);
    await readyP;
  } else if (state.transport === 'script' && state.fallbackCore) {
    await state.fallbackCore.init(payload, state.audioCtx.sampleRate);
  } else {
    throw new Error('No audio engine transport initialized');
  }
}

async function startWithWorklet(mode) {
  if (!state.audioCtx.audioWorklet) {
    throw new Error('AudioWorklet unavailable in this browser context');
  }
  if (!state.worklet) {
    await state.audioCtx.audioWorklet.addModule('wasm/worklet-processor.js');
    state.worklet = new AudioWorkletNode(state.audioCtx, 'revlab-processor', {
      numberOfInputs: 0,
      numberOfOutputs: 1,
      outputChannelCount: [2],
    });
    state.worklet.port.onmessage = (e) => onWorkletMessage(e.data);
    state.worklet.onprocessorerror = (ev) => {
      const msg = ev && ev.message ? ev.message : 'AudioWorklet processor error';
      if (state.pendingReadyReject) {
        state.pendingReadyReject(new Error(msg));
      } else {
        showBanner(msg, true);
      }
    };
    state.worklet.connect(state.audioCtx.destination);
  }
  state.transport = 'worklet';
  await initMode(mode);
}

async function startWithScriptProcessor(mode) {
  if (typeof state.audioCtx.createScriptProcessor !== 'function') {
    throw new Error('ScriptProcessorNode fallback is unavailable');
  }
  if (typeof globalThis.RevLabSimCore !== 'function') {
    throw new Error('RevLabSimCore failed to load');
  }
  await Promise.all([
    loadScriptOnce('wasm/firing_order_hq.js'),
    loadScriptOnce('wasm/firing_order_eco.js'),
  ]);
  if (!state.fallbackCore) {
    state.fallbackCore = new globalThis.RevLabSimCore((msg) => onWorkletMessage(msg));
  }
  if (!state.scriptNode) {
    state.scriptNode = state.audioCtx.createScriptProcessor(1024, 0, 2);
    state.scriptNode.onaudioprocess = (ev) => {
      const outL = ev.outputBuffer.getChannelData(0);
      const outR = ev.outputBuffer.getChannelData(1);
      state.fallbackCore.process(outL, outR, state.audioCtx.sampleRate);
    };
    state.scriptNode.connect(state.audioCtx.destination);
  }
  state.transport = 'script';
  await initMode(mode);
}

async function startAudio() {
  const btn = $('startAudioBtn');
  btn.disabled = true;
  btn.textContent = 'Loading WebAssembly…';
  setStartStatus('Initializing audio…');
  try {
    try {
      if (navigator.audioSession) navigator.audioSession.type = 'playback';
    } catch {}

    const AudioCtx = window.AudioContext || window.webkitAudioContext;
    if (!AudioCtx) throw new Error('Web Audio API is not supported in this browser');
    if (!state.audioCtx) {
      try {
        state.audioCtx = new AudioCtx({ sampleRate: 48000, latencyHint: 'playback' });
      } catch {
        state.audioCtx = new AudioCtx();
      }
    }

    // Unlock iOS Safari audio synchronously inside the user gesture before any await
    const resumeP = state.audioCtx.resume();
    try {
      const silent = state.audioCtx.createBuffer(1, 1, state.audioCtx.sampleRate);
      const src = state.audioCtx.createBufferSource();
      src.buffer = silent;
      src.connect(state.audioCtx.destination);
      src.start(0);
    } catch {}
    await resumeP;

    setStartStatus('Fetching WebAssembly engine…');
    await fetchWasm(state.mode);

    let usedFallback = false;
    try {
      setStartStatus('Starting AudioWorklet engine…');
      await startWithWorklet(state.mode);
    } catch (workletErr) {
      console.warn('AudioWorklet failed, falling back to ScriptProcessorNode:', workletErr);
      cleanupWorklet();
      usedFallback = true;
      setStartStatus('AudioWorklet unavailable — using compatibility mode…');
      await startWithScriptProcessor(state.mode);
    }

    if (state.audioCtx.state !== 'running') {
      await state.audioCtx.resume();
    }
    if (usedFallback) {
      showBanner(`Running in compatibility mode (${state.audioCtx.sampleRate} Hz out)`);
    }
  } catch (err) {
    console.error('Rev Lab start error:', err);
    btn.disabled = false;
    btn.textContent = 'Retry Engine Audio';
    const message = err && err.message ? err.message : String(err);
    setStartStatus(`Error: ${message}`, true);
    showBanner(`Audio init error: ${message}`, true);
  }
}

function onWorkletMessage(msg) {
  if (!msg) return;
  if (msg.type === 'ready') {
    state.ready = true;
    state.mode = msg.mode;
    state.engines = msg.engines.map((raw, i) => parseEngine(i, raw)).filter(Boolean);
    syncEngineHeader();
    renderEngineLists();
    updateChips();
    $('startOverlay').classList.add('hidden');
    setStartStatus('');
    if (!state.hasStartedOnce) {
      state.hasStartedOnce = true;
      state.blipUntil = performance.now() + 350;
      pushPedals();
      setTimeout(pushPedals, 370);
    } else {
      pushPedals();
    }
    if (state.pendingReadyResolve) state.pendingReadyResolve(msg);
    showBanner(msg.mode === 'eco' ? `ECO 48 kHz ready (${msg.outRate} Hz out)` : `HQ 96 kHz ready (${msg.outRate} Hz out)`);
  } else if (msg.type === 'error') {
    if (state.pendingReadyReject) {
      state.pendingReadyReject(new Error(msg.message));
    } else {
      setStartStatus(`WASM error: ${msg.message}`, true);
      showBanner(`WASM error: ${msg.message}`, true);
      $('startAudioBtn').disabled = false;
      $('startAudioBtn').textContent = 'Retry Engine Audio';
    }
  } else if (msg.type === 'telemetry') {
    updateCluster(msg);
  } else if (msg.type === 'recChunk') {
    state.recRate = msg.sampleRate || 48000;
    state.recChunksL.push(msg.left);
    state.recChunksR.push(msg.right);
    if (!state.recording) finalizeWav();
  }
}

function updateCluster(t) {
  const e = currentEngine();
  const redline = e ? e.redline : 7000;
  const scale = redline * 1.08;
  const isProp = e ? e.propeller : false;
  const shiftZone = (redline * 0.93) / scale;
  const redZone = redline / scale;
  const rpmFrac = Math.min(Math.max(t.rpm / scale, 0), 1);
  const shiftNow = !isProp && t.gear > 0 && e && t.gear < e.gears && t.rpm > redline * 0.93;

  if (t.tooFast) showBanner('Too fast for that gear: would over-rev');

  const rpmEl = $('rpmVal');
  rpmEl.textContent = String(Math.round(t.rpm)).padStart(5, ' ');
  rpmEl.style.color = t.limiter ? 'var(--red)' : shiftNow ? 'var(--amber)' : 'var(--text)';

  const badge = $('stateBadge');
  if (t.limiter) { badge.textContent = 'LIMIT'; badge.className = 'badge danger'; }
  else if (shiftNow) { badge.textContent = '▲ SHIFT'; badge.className = 'badge'; }
  else if (t.running) { badge.textContent = 'RUNNING'; badge.className = 'badge'; }
  else { badge.textContent = 'OFF'; badge.className = 'badge warn'; }

  const gBox = $('gearBox');
  gBox.classList.toggle('limit', t.limiter);
  gBox.classList.toggle('shift', !t.limiter && shiftNow);
  $('gearVal').textContent = isProp ? 'PROP' : t.gear <= 0 ? 'N' : String(t.gear);
  $('gearVal').style.color = (!isProp && t.gear <= 0) ? 'var(--cyan)' : 'var(--text)';

  $('kmhVal').textContent = String(Math.round(t.kmh)).padStart(3, ' ');
  const cpuPct = Math.round(t.cpuLoad * 100);
  const cpuEl = $('cpuLine');
  cpuEl.className = 'cpu-line' + (cpuPct > 85 ? ' hot' : t.xruns > 0 ? ' xrun' : '');
  cpuEl.innerHTML = (t.ecoMode ? '<span class="eco-tag">ECO</span>' : '') +
    (t.xruns > 0 ? `CPU ${cpuPct}% · ${t.xruns} xrun` : `CPU ${cpuPct}%`);

  const lit = Math.floor(rpmFrac * 32);
  for (let i = 0; i < 32; i++) {
    const pos = (i + 0.5) / 32;
    const col = pos >= redZone ? '#ef4444' : pos >= shiftZone ? '#f59e0b' : pos >= 0.65 ? '#84cc16' : '#22c55e';
    const on = i < lit || (t.limiter && pos >= redZone);
    rpmSegs[i].style.background = col;
    rpmSegs[i].style.opacity = on ? '1' : '0.14';
  }

  // Peak G-meter
  const now = performance.now();
  if (t.g >= state.peakPosG) { state.peakPosG = t.g; state.peakPosAt = now; }
  else if (now - state.peakPosAt > 1500) state.peakPosG = Math.max(t.g, state.peakPosG * 0.94);
  if (t.g <= state.peakNegG) { state.peakNegG = t.g; state.peakNegAt = now; }
  else if (now - state.peakNegAt > 1500) state.peakNegG = Math.min(t.g, state.peakNegG * 0.94);
  if (Math.abs(state.peakPosG) < 0.01) state.peakPosG = 0;
  if (Math.abs(state.peakNegG) < 0.01) state.peakNegG = 0;

  const dg = Math.abs(t.g) < 0.005 ? 0 : t.g;
  const gVal = $('gVal');
  gVal.textContent = `${dg >= 0 ? '+' : ''}${dg.toFixed(2)} g`;
  gVal.style.color = dg > 0.05 ? 'var(--green)' : dg < -0.05 ? 'var(--red)' : 'var(--text-sec)';
  const clamped = Math.max(-1, Math.min(1, dg / 1.6));
  const fill = $('gFill');
  if (clamped >= 0) {
    fill.style.left = '50%';
    fill.style.width = `${clamped * 50}%`;
    fill.style.background = 'var(--green)';
  } else {
    fill.style.left = `${50 + clamped * 50}%`;
    fill.style.width = `${-clamped * 50}%`;
    fill.style.background = 'var(--red)';
  }
  const pp = $('gPeakPos');
  if (state.peakPosG > 0.03) {
    pp.style.display = 'block';
    pp.style.left = `calc(${50 + Math.min(1, state.peakPosG / 1.6) * 50}% - 1.5px)`;
  } else pp.style.display = 'none';
  const pn = $('gPeakNeg');
  if (state.peakNegG < -0.03) {
    pn.style.display = 'block';
    pn.style.left = `calc(${50 + Math.max(-1, state.peakNegG / 1.6) * 50}% - 1.5px)`;
  } else pn.style.display = 'none';
  $('gPk').textContent = `PK ${Math.max(Math.abs(state.peakPosG), Math.abs(state.peakNegG)).toFixed(2)}`;

  $('kwVal').textContent = `${Math.round(t.kw)} kW`;
  $('nmVal').textContent = `${Math.round(t.nm)} Nm`;
  const isBlown = e && e.blown > 0;
  $('pressLbl').textContent = isBlown ? 'BOOST' : 'MAP';
  const pEl = $('pressVal');
  pEl.textContent = isBlown ? `${t.boost >= 0 ? '+' : ''}${t.boost.toFixed(2)} bar` : `${(t.map * 1.013).toFixed(2)} bar`;
  pEl.classList.toggle('boost', t.boost > 0.05);
  $('gasVal').textContent = `${Math.round(t.throttle * 100)}%`;
  $('brkVal').textContent = `${Math.round(t.brake * 100)}%`;

  const ign = $('ignBtn');
  ign.className = 'chip' + (t.running ? ' active-green' : '');
  $('ignLbl').textContent = t.running ? 'IGN ON' : 'START';

  const ev = $('eventStrip');
  if (t.launchControl) { ev.textContent = 'LAUNCH CONTROL — RELEASE BRAKE'; ev.className = 'event-strip show'; }
  else if (Math.abs(t.slip) > 0.3 && t.kmh > 1) {
    ev.textContent = t.slip > 0 ? 'WHEELSPIN' : 'WHEELS LOCKING';
    ev.className = 'event-strip show red';
  } else if (t.tractionActive) { ev.textContent = 'TRACTION CONTROL'; ev.className = 'event-strip show'; }
  else if (t.clutchSlip) { ev.textContent = 'CLUTCH SLIPPING'; ev.className = 'event-strip show'; }
  else ev.className = 'event-strip';
}

function updateChips() {
  $('autoBtn').className = 'chip' + (state.autoDrive ? ' active-amber' : '');
  $('gbxBtn').className = 'chip' + (state.autoGear ? ' active-cyan' : '');
  $('gbxBtn').innerHTML = `<span class="dot"></span>${state.autoGear ? 'AUTO GBX' : 'MANUAL GBX'}`;
  $('tcBtn').className = 'chip' + (state.traction ? ' active-green' : '');
  $('tcBtn').innerHTML = `<span class="dot"></span>${state.traction ? 'TC ON' : 'TC OFF'}`;
  $('ecoBtn').className = 'chip' + (state.mode === 'eco' ? ' active-cyan' : '');
  $('ecoBtn').innerHTML = `<span class="dot"></span>${state.mode === 'eco' ? 'ECO 48k' : 'HQ 96k'}`;
  $('sidebarModeTag').textContent = state.mode === 'eco' ? 'ECO 48kHz' : 'HQ 96kHz';
  $('micBtn').className = 'chip' + (state.mic !== 0 ? ' active-cyan' : '');
  $('micBtn').innerHTML = `<span class="dot"></span>${MIC_LABELS[state.mic]}`;
}

function bindPedal(el, minPress, proportional, onValue) {
  const fill = el.querySelector('.pedal-fill');
  const pct = el.querySelector('.pedal-pct');
  const pointers = new Map();

  function yToVal(clientY) {
    if (!proportional) return 1;
    const rect = el.getBoundingClientRect();
    const frac = Math.min(1, Math.max(0, 1 - (clientY - rect.top) / rect.height));
    return Math.min(1, Math.max(0, minPress + frac * (1 - minPress)));
  }
  function emit() {
    let val = 0;
    for (const v of pointers.values()) if (v > val) val = v;
    fill.style.height = `${val * 100}%`;
    pct.textContent = `${Math.round(val * 100)}%`;
    el.classList.toggle('active', val > 0.02);
    onValue(val);
  }
  el.addEventListener('pointerdown', (e) => {
    e.preventDefault();
    el.setPointerCapture(e.pointerId);
    pointers.set(e.pointerId, yToVal(e.clientY));
    emit();
  });
  el.addEventListener('pointermove', (e) => {
    if (!pointers.has(e.pointerId)) return;
    pointers.set(e.pointerId, yToVal(e.clientY));
    emit();
  });
  const end = (e) => {
    if (pointers.delete(e.pointerId)) emit();
  };
  el.addEventListener('pointerup', end);
  el.addEventListener('pointercancel', end);
}

bindPedal($('gasPedal'), 0.18, true, (v) => {
  state.touchGas = v;
  if (v > 0 && state.autoDrive) { state.autoDrive = false; post({ type: 'autoDrive', enabled: false }); updateChips(); }
  if (v > 0 && state.latchedThrottle > 0) { state.latchedThrottle = 0; $('holdSlider').value = '0'; $('holdLbl').textContent = 'HOLD 0%'; }
  pushPedals();
});
bindPedal($('brakePedal'), 0.55, true, (v) => {
  state.touchBrake = v;
  if (v > 0 && state.autoDrive) { state.autoDrive = false; post({ type: 'autoDrive', enabled: false }); updateChips(); }
  if (v > 0 && state.latchedThrottle > 0) { state.latchedThrottle = 0; $('holdSlider').value = '0'; $('holdLbl').textContent = 'HOLD 0%'; }
  pushPedals();
});
bindPedal($('clutchPedal'), 1.0, false, (v) => {
  state.touchClutch = v;
  pushPedals();
});

function finalizeWav() {
  let len = 0;
  for (const c of state.recChunksL) len += c.length;
  if (len === 0) return;
  const sr = state.recRate;
  const buf = new ArrayBuffer(44 + len * 4);
  const view = new DataView(buf);
  const ws = (off, s) => { for (let i = 0; i < s.length; i++) view.setUint8(off + i, s.charCodeAt(i)); };
  ws(0, 'RIFF'); view.setUint32(4, 36 + len * 4, true); ws(8, 'WAVEfmt ');
  view.setUint32(16, 16, true); view.setUint16(20, 1, true); view.setUint16(22, 2, true);
  view.setUint32(24, sr, true); view.setUint32(28, sr * 4, true);
  view.setUint16(32, 4, true); view.setUint16(34, 16, true);
  ws(36, 'data'); view.setUint32(40, len * 4, true);
  let off = 44;
  for (let i = 0; i < state.recChunksL.length; i++) {
    const l = state.recChunksL[i], r = state.recChunksR[i];
    for (let j = 0; j < l.length; j++) {
      const vl = Math.max(-1, Math.min(1, l[j]));
      const vr = Math.max(-1, Math.min(1, r[j]));
      view.setInt16(off, Math.round(vl * 32767), true); off += 2;
      view.setInt16(off, Math.round(vr * 32767), true); off += 2;
    }
  }
  state.recChunksL = [];
  state.recChunksR = [];
  const blob = new Blob([buf], { type: 'audio/wav' });
  const a = document.createElement('a');
  const slug = (currentEngine()?.name || 'engine').toLowerCase().replace(/[^a-z0-9]+/g, '_');
  a.href = URL.createObjectURL(blob);
  a.download = `revlab_${slug}.wav`;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 5000);
  showBanner(`Saved ${a.download}`);
}

function toggleRecording() {
  if (!state.ready) return;
  state.recording = !state.recording;
  if (state.recording) {
    state.recChunksL = [];
    state.recChunksR = [];
    showBanner('Recording WAV…');
  }
  $('recBtn').classList.toggle('rec-active', state.recording);
  post({ type: 'setRecording', enabled: state.recording });
}

// Wire controls
$('startAudioBtn').addEventListener('click', startAudio);
$('prevBtn').addEventListener('click', () => selectEngine(state.selectedIndex - 1));
$('nextBtn').addEventListener('click', () => selectEngine(state.selectedIndex + 1));
$('openGarageBtn').addEventListener('click', () => $('garageModal').classList.add('open'));
$('engineTitleBtn').addEventListener('click', () => {
  if (window.innerWidth < 1024) $('garageModal').classList.add('open');
});
$('closeGarageBtn').addEventListener('click', () => $('garageModal').classList.remove('open'));
$('garageModal').addEventListener('click', (e) => {
  if (e.target === $('garageModal')) $('garageModal').classList.remove('open');
});
$('sidebarSearch').addEventListener('input', renderEngineLists);
$('modalSearch').addEventListener('input', renderEngineLists);
$('recBtn').addEventListener('click', toggleRecording);

$('ignBtn').addEventListener('click', () => post({ type: 'toggleIgnition' }));
$('coldBtn').addEventListener('click', () => {
  state.autoDrive = false;
  state.latchedThrottle = 0;
  $('holdSlider').value = '0';
  $('holdLbl').textContent = 'HOLD 0%';
  post({ type: 'autoDrive', enabled: false });
  post({ type: 'coldStart' });
  updateChips();
  showBanner('Cold start: the engine stops first');
});
$('autoBtn').addEventListener('click', () => {
  state.autoDrive = !state.autoDrive;
  post({ type: 'autoDrive', enabled: state.autoDrive });
  updateChips();
  showBanner(state.autoDrive ? 'Auto-drive on' : 'Auto-drive off');
});
$('gbxBtn').addEventListener('click', () => {
  state.autoGear = !state.autoGear;
  post({ type: 'autoGear', enabled: state.autoGear });
  updateChips();
});
$('tcBtn').addEventListener('click', () => {
  state.traction = !state.traction;
  post({ type: 'traction', enabled: state.traction });
  updateChips();
});
$('ecoBtn').addEventListener('click', async () => {
  if (!state.ready) return;
  const next = state.mode === 'eco' ? 'hq' : 'eco';
  showBanner(`Switching to ${next === 'eco' ? 'ECO 48 kHz' : 'HQ 96 kHz'}…`);
  try {
    await initMode(next);
  } catch (err) {
    showBanner(`Switch failed: ${err.message}`, true);
  }
});
$('micBtn').addEventListener('click', () => {
  state.mic = (state.mic + 1) % 3;
  post({ type: 'mic', mic: state.mic });
  updateChips();
});
$('volSlider').addEventListener('input', (e) => {
  state.volume = Number(e.target.value);
  $('volVal').textContent = `${Math.round(state.volume * 100)}%`;
  post({ type: 'volume', volume: state.volume });
});
$('holdSlider').addEventListener('input', (e) => {
  state.latchedThrottle = Number(e.target.value);
  $('holdLbl').textContent = `HOLD ${Math.round(state.latchedThrottle * 100)}%`;
  if (state.latchedThrottle > 0 && state.autoDrive) {
    state.autoDrive = false;
    post({ type: 'autoDrive', enabled: false });
    updateChips();
  }
  pushPedals();
});
$('blipBtn').addEventListener('click', () => {
  state.blipUntil = performance.now() + 220;
  if (state.autoDrive) { state.autoDrive = false; post({ type: 'autoDrive', enabled: false }); updateChips(); }
  pushPedals();
  setTimeout(pushPedals, 230);
});
$('shiftUpBtn').addEventListener('click', () => post({ type: 'shift', dir: 1 }));
$('shiftNBtn').addEventListener('click', () => post({ type: 'shift', dir: 0 }));
$('shiftDnBtn').addEventListener('click', () => post({ type: 'shift', dir: -1 }));

// Hardware keyboard controls matching the desktop terminal app
window.addEventListener('keydown', (e) => {
  if (!state.ready || e.target.tagName === 'INPUT') return;
  const k = e.key.toLowerCase();
  if (k === 'w' || e.key === 'ArrowUp') { state.keyGas = true; state.latchedThrottle = 0; state.autoDrive = false; post({ type: 'autoDrive', enabled: false }); pushPedals(); updateChips(); e.preventDefault(); }
  else if (k === 's' || e.key === 'ArrowDown') { state.keyBrake = true; state.latchedThrottle = 0; state.autoDrive = false; post({ type: 'autoDrive', enabled: false }); pushPedals(); updateChips(); e.preventDefault(); }
  else if (k === 'v') { state.keyClutch = true; pushPedals(); }
  else if (e.key === ' ' && !e.repeat) { $('blipBtn').click(); e.preventDefault(); }
  else if (k === 'x' && !e.repeat) post({ type: 'shift', dir: 1 });
  else if (k === 'z' && !e.repeat) post({ type: 'shift', dir: -1 });
  else if (k === 'g' && !e.repeat) $('gbxBtn').click();
  else if (k === 't' && !e.repeat) $('tcBtn').click();
  else if (k === 'e' && !e.repeat) $('ignBtn').click();
  else if (k === 'k' && !e.repeat) $('coldBtn').click();
  else if (k === 'a' && !e.repeat) $('autoBtn').click();
  else if (k === 'c' && !e.repeat) $('micBtn').click();
  else if (k === 'r' && !e.repeat) toggleRecording();
  else if ((e.key === 'ArrowRight' || k === 'n') && !e.repeat) selectEngine(state.selectedIndex + 1);
  else if ((e.key === 'ArrowLeft' || k === 'p') && !e.repeat) selectEngine(state.selectedIndex - 1);
  else if (k === '+' || k === '=') { state.volume = Math.min(1.5, state.volume + 0.1); $('volSlider').value = state.volume; $('volVal').textContent = `${Math.round(state.volume * 100)}%`; post({ type: 'volume', volume: state.volume }); }
  else if (k === '-') { state.volume = Math.max(0, state.volume - 0.1); $('volSlider').value = state.volume; $('volVal').textContent = `${Math.round(state.volume * 100)}%`; post({ type: 'volume', volume: state.volume }); }
  else if (k >= '0' && k <= '9') {
    state.latchedThrottle = k === '0' ? 0 : Number(k) / 9;
    $('holdSlider').value = state.latchedThrottle;
    $('holdLbl').textContent = `HOLD ${Math.round(state.latchedThrottle * 100)}%`;
    pushPedals();
  }
});
window.addEventListener('keyup', (e) => {
  const k = e.key.toLowerCase();
  if (k === 'w' || e.key === 'ArrowUp') { state.keyGas = false; pushPedals(); }
  else if (k === 's' || e.key === 'ArrowDown') { state.keyBrake = false; pushPedals(); }
  else if (k === 'v') { state.keyClutch = false; pushPedals(); }
});
