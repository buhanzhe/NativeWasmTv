(function () {
  "use strict";
  const $ = id => document.getElementById(id);
  const talk = $("talk"), wave = $("wave"), result = $("result"), vocal = $("vocal");
  const Audio = window.AudioContext || window.webkitAudioContext;
  const available = window.isSecureContext && navigator.mediaDevices && navigator.mediaDevices.getUserMedia && Audio;
  let mic = false, live = null, busy = false, ready = false, revision = 0;
  for (let i = 0; i < 31; i++) wave.appendChild(document.createElement("i"));
  function message(text, error) {
    result.textContent = text;
    result.className = error ? "error" : "";
  }
  function label(text) {
    $("action").textContent = text;
    talk.setAttribute("aria-label", text);
  }
  function reset() {
    talk.classList.remove("active");
    talk.disabled = !available || busy && !mic;
    $("progress").hidden = true;
    $("pack").disabled = busy || !!live;
    $("choices").textContent = "";
    $("voiceMode").setAttribute("aria-pressed", String(!mic));
    $("micMode").setAttribute("aria-pressed", String(mic));
    $("commands").hidden = mic;
    $("karaoke").hidden = !mic;
    $("stage").hidden = !window.isSecureContext;
    for (const bar of wave.children) bar.style.height = "4px";
    vocal.checked = false;
    vocal.disabled = true;
    $("support").textContent = "开启话筒后可用，需 IJK 播放立体声节目。";
    label(mic ? "开启话筒" : ready ? "点按说话" : busy ? "正在准备离线语音" : "准备离线语音");
    message(!available ? "当前浏览器无法使用麦克风，请用新版浏览器打开" :
      mic ? "点按后，电视会播放你的声音" : ready ? "试着说“切换到央视一套”" :
      busy ? "正在加载中文模型…" : "首次使用请先加载中文语音包");
  }

  async function api(path, body) {
    const r = await fetch(path, body ? {method: "POST", headers: {"Content-Type": "application/json"},
      body: JSON.stringify(body)} : {cache: "no-store"});
    const data = await r.json();
    if (!r.ok || data.ok === false) throw Error(data.message || "电视未能执行指令");
    return data;
  }
  async function state() {
    const data = await api("/api/state?view=home");
    $("channel").textContent = (data.current || {}).name || "电视已连接";
    return data;
  }
  async function execute(intent, id) {
    if (id !== revision || document.hidden) return;
    $("choices").textContent = "";
    try {
      await api(intent.path, intent.body);
      if (id === revision) message("已发送 · " + intent.label);
      setTimeout(() => state().catch(() => {}), 800);
    } catch (e) { if (id === revision) message(e.message, true); }
  }
  async function command(text, audio) {
    if (live || busy || mic) return;
    const id = ++revision;
    $("choices").textContent = "";
    $("manual").elements[0].value = text;
    message("正在匹配“" + text + "”…");
    try {
      const data = await state();
      if (id !== revision || document.hidden) return;
      let intent = voiceIntent(text, data);
      const grammar = audio && intent.error && retryGrammar(text);
      if (grammar) {
        const retry = await refine(audio, grammar);
        if (id !== revision || document.hidden) return;
        const candidate = voiceIntent(retry, data);
        if (candidate.body && ["volume", "previous", "next"].includes(candidate.body.action)) {
          intent = candidate;
          $("manual").elements[0].value = retry;
        }
      }
      if (intent.error) return message(intent.error, true);
      if (!intent.choices) return execute(intent, id);
      message("找到多个频道，请选择");
      for (const item of intent.choices.slice(0, 12)) {
        const button = document.createElement("button");
        button.textContent = item.groupName + " · " + item.label;
        button.onclick = () => execute(item, id);
        $("choices").appendChild(button);
      }
    } catch (_) { if (id === revision) message("无法读取电视频道，请检查局域网连接", true); }
  }

  function stop(reason, error) {
    revision++;
    const s = live;
    live = null;
    if (s) {
      clearTimeout(s.timer);
      clearInterval(s.heartbeat);
      if (s.stream) s.stream.getTracks().forEach(t => t.stop());
      if (s.node) {
        if (s.node.port) s.node.port.onmessage = null;
        else s.node.onaudioprocess = null;
        s.node.disconnect();
      }
      if (s.context) s.context.close().catch(() => {});
      if (s.rec) s.rec.remove();
      if (s.socket) s.socket.close();
    }
    reset();
    if (reason) message(reason, error);
  }
  async function prepare(file) {
    if (busy || live || !window.isSecureContext) return;
    busy = true;
    reset();
    label("正在准备离线语音");
    message(file ? "校验本地语音包…" : "正在读取语音引擎…");
    $("progress").hidden = false;
    $("progress").removeAttribute("value");
    let failure;
    try {
      await voiceModel(file, percent => {
        if (mic) return;
        if (percent < 0) return message("正在读取中文模型…");
        $("progress").value = percent / 100;
        message(percent < 100 ? "下载中文模型 " + percent + "%" : "正在初始化中文模型…");
      });
      ready = true;
      try { localStorage.setItem("ntv-voice-zh-v1", "ready"); } catch (_) {}
      $("modelNote").textContent = "中文模型已就绪，语音在本机识别，只发送控制指令。";
      $("importLabel").hidden = true;
    } catch (e) { failure = e.message || "无法加载离线模型"; }
    finally {
      busy = false;
      if (!mic) { reset(); if (failure) message(failure, true); }
    }
  }
  async function refine(audio, grammar) {
    const model = await voiceModel();
    const rec = new model.KaldiRecognizer(16000, JSON.stringify(grammar));
    return new Promise(resolve => {
      const timer = setTimeout(() => end(""), 2500);
      function end(text) {
        clearTimeout(timer);
        rec.remove();
        resolve(text.replace(/\s/g, ""));
      }
      rec.on("result", e => end(e.result.text || ""));
      rec.on("error", () => end(""));
      rec.acceptWaveformFloat(audio, 16000);
      rec.retrieveFinalResult();
    });
  }
  function finish(s) {
    if (live !== s || s.finishing) return;
    s.finishing = true;
    if (s.stream) s.stream.getTracks().forEach(t => t.stop());
    clearTimeout(s.timer);
    label("正在识别");
    s.rec.retrieveFinalResult();
    s.timer = setTimeout(() => { if (s === live) stop("识别超时，请重试", true); }, 5000);
  }
  async function recognize(s) {
    const model = await voiceModel();
    if (s !== live) return;
    s.audio = new Float32Array(8 * 16000);
    s.used = 0;
    s.rec = new model.KaldiRecognizer(16000);
    s.rec.on("partialresult", e => {
      if (s === live && e.result.partial) message(e.result.partial.replace(/\s/g, ""));
    });
    s.rec.on("error", () => { if (s === live) stop("识别失败，请重试", true); });
    s.rec.on("result", e => {
      if (s !== live) return;
      const text = (e.result.text || "").replace(/\s/g, "");
      if (!text && !s.finishing) return;
      stop();
      if (text) command(text, s.audio.subarray(0, s.used));
      else message("没听清，请再说一次", true);
    });
    label("点按结束");
    message("正在聆听，请说指令…");
    s.timer = setTimeout(() => finish(s), 8000);
  }
  function vocalState(mode) {
    vocal.disabled = !mode;
    vocal.checked = mode === 2;
    $("support").textContent = mode === 0 ? "当前没有可处理的立体声，请使用 IJK 播放双声道节目。" :
      mode === 2 ? "正在削弱中央人声，部分伴奏也会减弱。" : "适用于人声居中的立体声节目。";
  }
  function connect(s) {
    label("正在连接电视");
    const socket = s.socket = new WebSocket((location.protocol === "https:" ? "wss://" : "ws://") + location.host + "/api/voice/mic");
    s.timer = setTimeout(() => { if (live === s) stop("话筒连接超时", true); }, 7000);
    socket.onclose = () => { if (live === s) stop("话筒连接已断开，请检查网络或是否有其他话筒在用", true); };
    socket.onmessage = e => {
      if (s !== live) return;
      const [type, arg, mode] = e.data.split(" ");
      if (type === "error") return stop("电视音频输出失败，请检查播放设备", true);
      if (type === "ready") {
        clearTimeout(s.timer);
        s.streaming = true;
        label("关闭话筒");
        message("正在传音");
        const ping = () => {
          if (live !== s || socket.readyState !== 1) return;
          if (s.ping && performance.now() - s.ping > 4000) return stop("话筒网络超时", true);
          if (!s.ping) { s.ping = performance.now(); socket.send("ping"); }
        };
        ping();
        s.heartbeat = setInterval(ping, 1500);
      } else if (type === "pong") {
        const ms = Math.round(performance.now() - s.ping);
        s.ping = 0;
        message("传音中 · 网络往返 " + ms + " ms · 丢弃 " + (+arg + s.dropped) + " 帧");
        vocalState(+mode);
      } else if (type === "vocal") vocalState(+arg);
    };
  }

  function capture(s) {
    const rate = s.context.sampleRate, target = mic ? 48000 : 16000;
    const block = new Float32Array(mic ? 480 : 800);
    let n = 0, phase = 0, sum = 0, count = 0, peak = 0, last = 0;
    const packet = new DataView(new ArrayBuffer(964));
    function emit() {
      const now = performance.now();
      if (now - last > 60) {
        last = now;
        for (let i = 0; i < 30; i++) wave.children[i].style.height = wave.children[i+1].style.height || "4px";
        wave.lastChild.style.height = (4 + Math.min(31, peak * 88)) + "px";
        peak = 0;
      }
      if (s.rec) {
        if (s.used + block.length <= s.audio.length) {
          s.audio.set(block, s.used);
          s.used += block.length;
        }
        return s.rec.acceptWaveformFloat(block, target);
      }
      if (!s.streaming || s.socket.readyState !== 1) return;
      if (s.socket.bufferedAmount > 2 * packet.byteLength) { s.dropped++; return; }
      const scale = +$("gain").value * 327.67;
      packet.setUint32(0, now, true);
      for (let i = 0; i < block.length; i++)
        packet.setInt16(4 + i * 2, Math.max(-32768, Math.min(32767, block[i] * scale)), true);
      s.socket.send(packet.buffer);
    }
    return samples => {
      if (s !== live || s.finishing) return;
      for (let i = 0; i < samples.length; i++) {
        const value = samples[i];
        peak = Math.max(peak, Math.abs(value));
        sum += value; count++; phase += target;
        while (phase >= rate) {
          phase -= rate;
          block[n++] = count ? sum / count : value;
          count = sum = 0;
          if (n === block.length) { n = 0; emit(); }
        }
      }
    };
  }
  async function start() {
    if ((busy && !mic) || !available) return;
    if (live) return live.rec && !live.finishing ? finish(live) : stop();
    if (!mic && !ready) return prepare();
    revision++;
    const s = live = {dropped: 0};
    reset();
    talk.classList.add("active");
    label("取消");
    message("请允许浏览器使用麦克风");
    try {
      s.context = new Audio({latencyHint: "interactive"});
      await s.context.resume();
      if (live !== s) return;
      const stream = await navigator.mediaDevices.getUserMedia({audio: {
        channelCount: 1, echoCancellation: !mic, noiseSuppression: !mic, autoGainControl: !mic
      }, video: false});
      if (live !== s || document.hidden) { stream.getTracks().forEach(t => t.stop()); return; }
      s.stream = stream;
      stream.getAudioTracks()[0].onended = () => { if (live === s) stop("麦克风已断开", true); };
      const source = s.context.createMediaStreamSource(stream);
      const push = capture(s);
      if (s.context.audioWorklet) {
        try {
          await s.context.audioWorklet.addModule("/js/voice-processor.js");
          if (s !== live) return;
          s.node = new AudioWorkletNode(s.context, "ntv-capture");
          s.node.port.onmessage = e => {
            // A stalled UI can queue worklet messages before the WebSocket even sees them.
            if (s.streaming && s.context.currentTime - e.data.at > 0.06) { s.dropped++; return; }
            push(e.data.samples);
          };
        } catch (_) { /* older WebKit can only use ScriptProcessor */ }
      }
      if (s !== live) return;
      if (!s.node) {
        s.node = s.context.createScriptProcessor(512, 1, 1);
        s.node.onaudioprocess = e => push(e.inputBuffer.getChannelData(0));
      }
      if (mic) connect(s); else await recognize(s);
      if (s !== live) return;
      source.connect(s.node);
      s.node.connect(s.context.destination);
    } catch (e) {
      if (s === live) stop(e.name === "NotAllowedError" ? "麦克风权限被拒绝，请在浏览器的网站设置中允许" :
        "无法启用麦克风，请检查设备、浏览器权限和安全连接", true);
    }
  }

  async function secureLink() {
    $("secure").hidden = false;
    $("importLabel").hidden = true;
    // Text controls are still usable over HTTP. Keep their feedback and
    // disambiguation buttons with the form when the recording panel is hidden.
    $("manual").after(result, $("choices"));
    result.textContent = "";
    try {
      const data = await api("/api/voice/secure", {});
      const url = new URL(location.href);
      url.protocol = "https:";
      url.port = data.port;
      url.search = "";
      url.hash = mic ? "mic" : "";
      $("fingerprint").textContent = data.fingerprint;
      $("identity").hidden = false;
      $("secureText").textContent = "电视使用本机证书。首次访问请核对设备地址和证书指纹，确认可信后再授权麦克风。";
      $("secureLink").href = url.href;
      $("secureLink").hidden = false;
    } catch (e) { $("secureText").textContent = e.message + "，仍可输入文字指令。"; }
  }
  function switchMode(next) {
    if (mic === next) return;
    mic = next;
    stop();
    if (!window.isSecureContext) result.textContent = "";
    if (!$("secureLink").hidden) $("secureLink").hash = mic ? "mic" : "";
  }
  $("voiceMode").onclick = () => switchMode(false);
  $("micMode").onclick = () => switchMode(true);
  $("manual").onsubmit = e => { e.preventDefault(); command(e.target.elements[0].value); };
  $("examples").onclick = e => { if (e.target.tagName === "BUTTON") command(e.target.textContent); };
  $("gain").oninput = e => { $("volume").textContent = e.target.value + "%"; };
  vocal.onchange = () => {
    if (live && live.streaming && live.socket.readyState === 1) live.socket.send("vocal:" + (vocal.checked ? "1" : "0"));
  };
  $("pack").onchange = e => { const file = e.target.files[0]; e.target.value = ""; if (file) prepare(file); };
  talk.onclick = start;
  function leave() { revision++; if (live) stop("已关闭麦克风"); }
  window.addEventListener("pagehide", leave);
  document.addEventListener("visibilitychange", () => { if (document.hidden) leave(); });
  mic = location.hash === "#mic";
  reset();
  try {
    if (available && !mic && localStorage.getItem("ntv-voice-zh-v1") === "ready") prepare();
  } catch (_) {}
  if (!window.isSecureContext) secureLink();
  if (location.protocol === "https:" && +location.port >= 9976 && +location.port <= 9985)
    $("back").href = "http://" + location.hostname + ":" + (+location.port - 10) + "/index.html";
  state().catch(() => { $("channel").textContent = "电视未连接"; });
})();
