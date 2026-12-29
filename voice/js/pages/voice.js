(function () {
  "use strict";
  const $ = id => document.getElementById(id);
  const link = window.ntvLink;
  if (!link) {
    $("action").textContent = "话筒连接组件未加载，请刷新页面";
    return;
  }
  const hosted = link.hosted;
  const talk = $("talk"), wave = $("wave"), result = $("result"), vocal = $("vocal");
  const engine = $("engine"), echo = $("echo"), noise = $("noise");
  const Audio = window.AudioContext || window.webkitAudioContext;
  const OfflineAudio = window.OfflineAudioContext || window.webkitOfflineAudioContext;
  const legacyMic = navigator.getUserMedia || navigator.webkitGetUserMedia || navigator.mozGetUserMedia;
  const modernMic = navigator.mediaDevices && navigator.mediaDevices.getUserMedia;
  const direct = !!(Audio && (modernMic || legacyMic));
  // HTTP never sends speech to the TV recognizer. The LAN microphone has
  // a separate one-time pairing handshake and an explicit cleartext notice.
  const localOnly = location.protocol !== "https:" && !["localhost", "127.0.0.1", "[::1]"].includes(location.hostname);
  const available = direct || !!OfflineAudio;
  let preparingLink = false, useClip = !direct;
  let triedLocal = false, opening = 0, usedGrant = false;
  let mic = false, live = null, busy = false, ready = false, revision = 0;
  let television = false, phoneReady = false, tvReady = false, upgrade = false, loading = 0, loadText = "";
  function progress(text, percent) {
    loadText = text;
    if (mic) return;
    $("progress").hidden = false;
    if (percent >= 0) $("progress").value = percent / 100;
    else $("progress").removeAttribute("value");
    message(text);
  }
  for (let i = 0; i < 31; i++) wave.appendChild(document.createElement("i"));
  function message(text, error) {
    result.textContent = text;
    result.className = error ? "error" : "";
  }
  function label(text) {
    $("action").textContent = text;
    $("studioSwitch").textContent = text;
    talk.setAttribute("aria-label", text);
  }
  function studio(state) {
    $("stage").className = state ? "studio" : "";
    $("stage").setAttribute("data-mic", state);
    if (!state) return;
    const image = $("studioMic");
    if (!image.src) {
      image.onerror = () => { image.hidden = true; };
      image.src = (hosted ? "./" : "/") + "css/studio-mic.webp?v=condenser1";
    }
  }
  function reset() {
    const enabled = mic ? direct && !!window.WebSocket && (!localOnly || link.local && !triedLocal) : available;
    talk.classList.remove("active");
    talk.disabled = !enabled || busy && !mic || (hosted && usedGrant && !live);
    studio(!mic || !enabled ? "" : talk.disabled ? "ended" : "ready");
    $("action").hidden = mic && !talk.disabled;
    $("progress").hidden = mic || !busy;
    $("stage").setAttribute("aria-busy", String(!mic && busy));
    $("engineRow").hidden = mic || !direct || localOnly;
    engine.disabled = !!live;
    ready = television ? tvReady : phoneReady;
    $("importLabel").hidden = !available || ready && !(television && upgrade) || busy;
    $("pack").accept = television ? ".ntvps" : ".ntvasr";
    $("importText").textContent = television ? (upgrade ? "升级电视中文指令包" : "导入电视中文指令包") : "导入手机离线语音包";
    $("modelNote").textContent = television
      ? (ready ? (upgrade ? "旧指令包可用，导入新版可增加卫视和电台。" : "电视识别已就绪。") : "请导入约 14 MiB 的 .ntvps 指令包。") +
        "录音只发给局域网内的电视。识别后请确认。"
      : (ready ? "手机离线识别已就绪，只发送控制指令。" : "在手机本地识别。首次下载约 35 MB，之后复用缓存，录音不上传。");
    $("pack").disabled = busy || !!live;
    $("choices").textContent = "";
    $("voiceMode").setAttribute("aria-pressed", String(!mic));
    $("micMode").setAttribute("aria-pressed", String(mic));
    $("commands").hidden = mic;
    $("stage").hidden = !enabled && localOnly;
    $("karaoke").hidden = !mic || !enabled || hosted && usedGrant && !live;
    $("secure").hidden = !localOnly || enabled;
    $("online").hidden = !mic || !link.online || !!live || location.hash === "#mic-local";
    $("openOnline").disabled = false;
    $("recordPick").disabled = false;
    $("onlineStatus").textContent = "";
    $("pairAgain").hidden = !hosted || !usedGrant || !!live;
    $("recording").hidden = !mic || !link.local || enabled || !OfflineAudio || !window.WebSocket;
    $("transport").textContent = hosted || link.local ? link.warning : "声音通过加密连接直接传给电视。";
    $("offerSecure").hidden = !localOnly || !enabled || !!live;
    $("offerSecure").textContent = mic ? "改用加密传音" : useClip ? "使用 HTTPS 实时录音" : "用电视识别或开启 K 歌";
    if (!enabled && localOnly) secureLink();
    for (const bar of wave.children) bar.style.transform = "";
    vocal.checked = false;
    vocal.disabled = true;
    $("captureInfo").textContent = "优先使用设备音频处理，支持时合并双声道。";
    $("support").textContent = "开启话筒后可用，需 IJK 播放立体声节目。";
    if (hosted && usedGrant && !live) {
      label("本次配对已结束");
      message("请返回电视管理页重新打开话筒");
    } else if (!enabled) {
      label("当前浏览器不支持实时录音");
      message(localOnly ? "" : "请使用支持麦克风的浏览器打开");
    } else if (mic) {
      label("开启话筒");
      message(hosted ? "请在两分钟内开启，允许麦克风和本地网络访问。" : "点按后，电视会播放你的声音");
    } else if (busy) {
      label("正在准备离线语音");
      message(loadText);
    } else if (useClip) {
      label(ready ? "录音或选择语音" : "准备离线语音");
      message(ready ? "录制或选择 8 秒内的语音，在手机上识别，录音不上传。" :
        "浏览器限制实时录音。准备好语音包后，可用手机录音或选择音频。");
    } else {
      label(ready ? "点按说话" : television ? "导入电视指令包" : "准备离线语音");
      message(ready ? "试着说“切换到央视一套”" : television ? "请选择 .ntvps 文件，电视会在本地保存" : "首次使用请先加载中文语音包");
    }
  }

  async function api(path, body) {
    if (hosted) throw Error("在线话筒仅支持传音");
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
  async function command(text, audio, confirm, cached) {
    if (live || mic) return;
    if (busy) return message("正在准备语音，请稍候或切换识别设备");
    const id = ++revision;
    $("choices").textContent = "";
    $("manual").elements[0].value = text;
    message("正在匹配“" + text + "”…");
    try {
      const data = cached && await cached || await state();
      if (id !== revision || document.hidden) return;
      let intent = voiceIntent(text, data, !!audio || !!confirm);
      const grammar = audio && intent.error && retryGrammar(text);
      if (grammar) {
        const retry = await refine(audio, grammar);
        if (id !== revision || document.hidden) return;
        const candidate = voiceIntent(retry, data);
        if (candidate.body && ["volume", "previous", "next"].includes(candidate.body.action)) {
          intent = {choices:[candidate], suggest:true};
          $("manual").elements[0].value = retry;
        }
      }
      if (intent.error) return message(intent.error, true);
      if (!intent.choices && !confirm) return execute(intent, id);
      if (!intent.choices) intent.choices = [intent];
      message(intent.suggest ? "听到“" + text + "”，请选择想执行的操作" : confirm ? "听到“" + text + "”，请确认" : "找到多个频道，请选择");
      for (const item of intent.choices.slice(0, 12)) {
        const button = document.createElement("button");
        button.textContent = (item.groupName ? item.groupName + " · " : "确认 · ") + item.label;
        button.onclick = async () => {
          if (button.disabled || id !== revision) return;
          button.disabled = true;
          if (item.body.action === "play" && item.body.group != null) {
            try {
              const fresh = await state(), group = fresh.groups[item.body.group];
              if (!group || !group.channels[item.body.channel] || group.channels[item.body.channel].name !== item.label)
                return command(text, null, true);
            } catch (_) { button.disabled = false; return message("无法读取电视频道", true); }
          }
          execute(item, id);
        };
        $("choices").appendChild(button);
      }
    } catch (_) { if (id === revision) message("无法读取电视频道，请检查局域网连接", true); }
  }

  function stop(reason, error) {
    revision++;
    opening++;
    const s = live;
    live = null;
    if (s) {
      clearTimeout(s.timer);
      clearInterval(s.heartbeat);
      if (s.paint != null) cancelAnimationFrame(s.paint);
      if (s.request) s.request.abort();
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
  function tvRequest(action, data, s) {
    return new Promise((resolve, reject) => {
      const r = new XMLHttpRequest();
      if (s) s.request = r;
      r.open("POST", "/api/voice/asr/" + action);
      r.timeout = action === "install" ? 120000 : action === "decode" ? 12000 : 20000;
      r.setRequestHeader("Content-Type", "application/octet-stream");
      if (action === "install") r.upload.onprogress = e => {
        if (s.id !== loading || !e.lengthComputable) return;
        const percent = Math.floor(e.loaded * 100 / e.total);
        progress(percent === 100 ? "电视正在校验并加载指令包…" : "正在传送指令包 " + percent + "%", percent);
      };
      r.onload = () => {
        let reply;
        try { reply = JSON.parse(r.responseText); } catch (_) {}
        if (reply && reply.ok) resolve(reply);
        else reject(Error(reply && reply.message || "电视不支持此语音接口，请更新应用或切换到手机识别"));
      };
      r.onerror = r.ontimeout = r.onabort = () => reject(Error("电视语音连接失败，请检查网络后重试"));
      r.send(data || "{}");
    });
  }
  async function prepare(file) {
    if (busy || live || !available || television && localOnly) return;
    const id = ++loading, tv = television;
    busy = true;
    reset();
    progress(tv ? "正在检查电视指令包…" : "正在加载手机语音组件…");
    let failure;
    try {
      if (tv) {
        if (file) {
          if (!/\.ntvps$/i.test(file.name) || file.size > 16 * 1024 * 1024) throw Error("请选择电视中文指令包（.ntvps）");
          upgrade = !!(await tvRequest("install", file, {id})).upgrade;
        } else {
          const status = await tvRequest("status");
          if (id !== loading || !status.installed) return;
          upgrade = !!status.upgrade;
          if (!status.ready) { progress("正在启动电视识别引擎…"); await tvRequest("prepare"); }
        }
        tvReady = true;
        return;
      }
      await voiceModel(file, (percent, stage) => {
        if (id !== loading || !busy) return;
        if (percent < 0) return progress(stage || "正在读取中文模型…");
        progress(percent < 100 ? "下载中文模型 " + percent + "%" : "正在初始化中文模型…", percent);
      });
      phoneReady = true;
      try { localStorage.setItem("ntv-voice-zh-v1", "ready"); } catch (_) {}
    } catch (e) { failure = e.message || "无法加载离线模型"; }
    finally {
      if (id !== loading) return;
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
    if (s.tv) {
      if (!s.voiced || s.used < 3200) return stop("没听清，请再说一次", true);
      message("电视正在识别…");
      tvRequest("decode", s.audio.subarray(0, s.used), s).then(reply => {
        if (live !== s) return;
        stop();
        if (reply.text) command(reply.text, null, true, s.state);
        else message("没听清，请试试示例中的口令", true);
      }, e => { if (live === s) stop(e.message, true); });
      return;
    }
    s.rec.retrieveFinalResult();
    s.timer = setTimeout(() => { if (s === live) stop("识别超时，请重试", true); }, 5000);
  }
  async function recognize(s) {
    s.state = state().catch(() => null);
    if (s.tv) {
      s.audio = new Int16Array(80000);
      s.used = s.voiced = s.quiet = 0;
      label("点按结束");
      message("正在聆听，停顿后自动识别…");
      s.timer = setTimeout(() => finish(s), 5000);
      return;
    }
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
      if (text) command(text, s.audio.subarray(0, s.used), !!s.clip, s.state);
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
    if (hosted) {
      usedGrant = true;
      message("请允许访问本地网络，正在连接电视…");
    }
    s.timer = setTimeout(() => { if (live === s) stop("话筒连接超时，请检查 Wi-Fi 或切换本机 HTTPS", true); }, hosted ? 25000 : 7000);
    link.connect((error, socket) => {
      if (s !== live) { if (socket) socket.close(); return; }
      if (error) return stop(error, true);
      s.socket = socket;
      listen(s, socket);
    }, () => s === live);
  }
  function listen(s, socket) {
    socket.onclose = () => {
      if (live === s) stop(hosted && !s.streaming
        ? "无法连接电视。请检查本地网络权限，或返回使用本机 HTTPS 和短录音。"
        : "话筒连接已断开，请检查网络或是否有其他话筒在用", true);
    };
    socket.onmessage = e => {
      if (s !== live) return;
      const [type, arg, mode] = e.data.split(" ");
      if (type === "error") return stop("电视音频输出失败，请检查播放设备", true);
      if (type === "ready") {
        clearTimeout(s.timer);
        s.streaming = true;
        studio("live");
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
    // Keep layout and meter updates out of the audio send path, even if a
    // slow phone delivers several worklet messages in the same event loop.
    const bars = Array.from(wave.children);
    function paint() {
      s.paint = null;
      if (s !== live) return;
      for (let i = 0; i < bars.length - 1; i++) bars[i].style.transform = bars[i+1].style.transform;
      bars[bars.length - 1].style.transform = "scaleY(" + (4 + Math.min(31, Math.round(peak * 88))) / 4 + ")";
      peak = 0;
    }
    function emit() {
      const now = performance.now();
      if (now - last > 60 && s.paint == null) {
        last = now;
        if (window.requestAnimationFrame) s.paint = requestAnimationFrame(paint);
        else paint();
      }
      if (s.tv) {
        if (s.finishing) return;
        let energy = 0;
        for (let i = 0; i < block.length; i++) {
          energy += block[i]*block[i];
          s.audio[s.used++] = Math.max(-32768, Math.min(32767, block[i]*32767));
        }
        if (energy / block.length > 0.000055) { s.voiced++; s.quiet = 0; }
        else s.quiet++;
        if ((s.voiced >= 3 && s.quiet >= 10) || s.used >= s.audio.length) finish(s);
        return;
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
      s.filter.process(block, echo.checked, noise.checked, scale / 32767);
      packet.setUint32(0, now, true);
      for (let i = 0; i < block.length; i++)
        packet.setInt16(4 + i * 2, Math.max(-32768, Math.min(32767, block[i] * scale)), true);
      s.socket.send(packet.buffer);
    }
    let mixed;
    return (samples, right) => {
      if (s !== live || s.finishing) return;
      if (right && mic) {
        if (!mixed || mixed.length !== samples.length) mixed = new Float32Array(samples.length);
        samples = ntvMixMics(samples, right, mixed);
      }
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
  function constraints() {
    return {
      channelCount: {ideal: mic ? 2 : 1}, latency: {ideal: 0.01},
      echoCancellation: {ideal: !mic || echo.checked},
      noiseSuppression: {ideal: !mic || noise.checked},
      autoGainControl: {ideal: !mic}
    };
  }
  function captureInfo(s) {
    if (live !== s || !s.track || !mic) return;
    const settings = s.track.getSettings ? s.track.getSettings() : {};
    const effects = [];
    if (echo.checked) effects.push(settings.echoCancellation ? "设备与网页消回声" : "网页消回声");
    if (noise.checked) effects.push(settings.noiseSuppression ? "设备与网页降噪" : "网页降噪");
    $("captureInfo").textContent = [settings.channelCount > 1 ? "双声道合并" : "单声道输入", ...effects].join(" · ");
  }
  async function changeCapture() {
    const s = live;
    if (!mic || !s || !s.track) return;
    try {
      if (s.track.applyConstraints) await s.track.applyConstraints(constraints());
      captureInfo(s);
    } catch (_) {
      if (live === s) $("captureInfo").textContent = "网页处理已调整，设备降噪设置将在下次开启时生效。";
    }
  }
  async function readClip(file) {
    if (!file || mic || live || busy || !phoneReady || television || !OfflineAudio) return;
    if (!file.size || file.size > 1024 * 1024) return message("请选择 1 MB 以内的短录音", true);
    const s = live = {clip: true};
    revision++;
    reset();
    label("取消");
    message("正在读取录音…");
    try {
      const decoder = new OfflineAudio(1, 1, 16000);
      const data = file.arrayBuffer ? await file.arrayBuffer() : await new Promise((ok, fail) => {
        const reader = new FileReader();
        reader.onload = () => ok(reader.result);
        reader.onerror = fail;
        reader.readAsArrayBuffer(file);
      });
      if (s !== live) return;
      const audio = await new Promise((ok, fail) => decoder.decodeAudioData(data, ok, fail));
      if (s !== live) return;
      if (audio.duration > 8 || audio.duration < 0.2) return stop("请录制 0.2 到 8 秒的语音指令", true);
      await recognize(s);
      if (s !== live) return;
      s.used = audio.length;
      s.audio.set(audio.getChannelData(0));
      s.rec.acceptWaveformFloat(s.audio.slice(0, s.used), 16000);
      finish(s);
    } catch (_) { if (s === live) stop("无法识别这段录音，请换用短音频或输入文字", true); }
  }
  function requestMicrophone() {
    if (modernMic) return modernMic.call(navigator.mediaDevices, {audio: constraints(), video: false});
    return new Promise((ok, fail) => legacyMic.call(navigator, {audio: true, video: false}, ok, fail));
  }
  async function loadProcessor(context) {
    if (!context.audioWorklet) return false;
    try {
      await context.audioWorklet.addModule(hosted ? "./js/voice-processor.js" : "/js/voice-processor.js");
      return true;
    } catch (_) { return false; }
  }
  async function start() {
    if ((busy && !mic) || !available || talk.disabled && !live) return;
    if (live) return (live.rec || live.tv && live.audio) && !live.finishing ? finish(live) : stop();
    if (!mic && television && !ready) return $("pack").click();
    if (!mic && !ready) return prepare();
    if (!mic && useClip) return $("clip").click();
    revision++;
    const s = live = {dropped: 0, tv: !mic && television};
    reset();
    talk.classList.add("active");
    label("取消");
    message("正在准备音频…");
    try {
      s.context = new Audio({latencyHint: "interactive"});
      // Request permission in the tap handler, before any awaited work.
      const resumed = s.context.resume().then(() => true, () => false);
      const processor = loadProcessor(s.context);
      message("请允许浏览器使用麦克风");
      const stream = await requestMicrophone();
      if (live !== s || document.hidden) { stream.getTracks().forEach(t => t.stop()); return; }
      s.stream = stream;
      s.track = stream.getAudioTracks()[0];
      s.track.onended = () => { if (live === s) stop("麦克风已断开", true); };
      if (!await resumed) throw Error("AudioContext");
      if (live !== s) return;
      // A slow worklet fetch must not discard the start of a spoken command.
      message("正在加载音频处理组件…");
      const loaded = !s.context.createScriptProcessor ? await processor : await Promise.race([
        processor, new Promise(resolve => setTimeout(() => resolve(false), mic ? 1000 : 120))
      ]);
      if (live !== s) return;
      if (loaded) {
        try { s.node = new AudioWorkletNode(s.context, "ntv-capture"); }
        catch (_) { /* use ScriptProcessor below */ }
      }
      if (mic) { s.filter = new NtvVoiceFilter(); captureInfo(s); }
      const source = s.context.createMediaStreamSource(stream);
      const push = capture(s);
      if (s.node) {
        s.node.port.onmessage = e => {
          // A stalled UI can queue worklet messages before the WebSocket even sees them.
          if (s.streaming && s.context.currentTime - e.data.at > 0.06) { s.dropped++; return; }
          push(e.data.samples, e.data.right);
        };
      } else {
        const stereo = mic && s.track.getSettings && s.track.getSettings().channelCount > 1;
        s.node = s.context.createScriptProcessor(512, stereo ? 2 : 1, 1);
        s.node.onaudioprocess = e => push(e.inputBuffer.getChannelData(0), stereo && e.inputBuffer.getChannelData(1));
      }
      if (mic) connect(s); else await recognize(s);
      if (s !== live) return;
      source.connect(s.node);
      s.node.connect(s.context.destination);
    } catch (e) {
      if (s === live && mic && localOnly) {
        triedLocal = true;
        return stop("浏览器未允许实时传音，请改用本机 HTTPS 或短录音。", true);
      }
      if (s === live && localOnly && OfflineAudio && !s.stream &&
          ["NotAllowedError", "SecurityError", "PermissionDeniedError"].includes(e.name)) {
        useClip = true;
        return stop("浏览器未允许实时录音，可点按选择短录音或输入文字。");
      }
      if (s === live) stop(e.name === "NotAllowedError" ? "麦克风权限被拒绝，请在浏览器的网站设置中允许" :
        "无法启用麦克风，请检查设备、浏览器权限和安全连接", true);
    }
  }

  async function secureLink() {
    $("secure").hidden = false;
    $("secureTitle").textContent = mic ? "电视本机 HTTPS" : "实时录音与电视识别";
    if (preparingLink || !$("secureLink").hidden) return;
    preparingLink = true;
    $("secureText").textContent = "正在准备本机 HTTPS 地址…";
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
    } catch (e) {
      $("secureText").textContent = e.message + (mic ? "。请检查电视连接或使用其他传音方式。" : "，仍可输入文字指令。");
    }
    finally { preparingLink = false; }
  }
  function switchMode(next) {
    if (hosted || mic === next) return;
    if (link.cancelRecording) link.cancelRecording();
    mic = next;
    stop();
    if (!$("secureLink").hidden) $("secureLink").hash = mic ? "mic" : "";
    if (!mic && television && !ready && available) prepare();
  }
  echo.onchange = noise.onchange = changeCapture;
  engine.onchange = () => {
    if (live) return;
    television = !localOnly && direct && engine.value === "tv";
    loading++;
    busy = false;
    revision++;
    try { localStorage.setItem("ntv-speech-engine", engine.value); } catch (_) {}
    reset();
    if (television && !tvReady || !television && !phoneReady && cachedPhone()) prepare();
  };
  function cachedPhone() {
    try { return localStorage.getItem("ntv-voice-zh-v1") === "ready"; } catch (_) { return false; }
  }
  $("voiceMode").onclick = () => switchMode(false);
  $("micMode").onclick = () => switchMode(true);
  $("openOnline").onclick = () => {
    if (!link.online || !mic || live || $("openOnline").disabled) return;
    if (link.cancelRecording) link.cancelRecording();
    const id = ++opening;
    $("openOnline").disabled = true;
    $("recordPick").disabled = true;
    $("onlineStatus").textContent = "正在检查在线话筒并配对…";
    link.openOnline(() => id === opening && mic && !live && !document.hidden, error => {
      $("onlineStatus").textContent = error;
      $("openOnline").disabled = false;
      $("recordPick").disabled = false;
    });
  };
  $("manual").onsubmit = e => { e.preventDefault(); command(e.target.elements[0].value); };
  $("examples").onclick = e => { if (e.target.tagName === "BUTTON") command(e.target.textContent); };
  $("gain").oninput = e => {
    $("volume").textContent = e.target.value + "%";
    if (hosted) e.target.style.setProperty("--level", (100 * e.target.value / e.target.max) + "%");
  };
  vocal.onchange = () => {
    if (live && live.streaming && live.socket.readyState === 1) live.socket.send("vocal:" + (vocal.checked ? "1" : "0"));
  };
  $("pack").onchange = e => { const file = e.target.files[0]; e.target.value = ""; if (file) prepare(file); };
  $("clip").onchange = e => { const file = e.target.files[0]; e.target.value = ""; readClip(file); };
  $("offerSecure").onclick = () => { secureLink(); $("secure").scrollIntoView({block: "nearest"}); };
  talk.onclick = start;
  function leave() {
    revision++;
    opening++;
    $("openOnline").disabled = false;
    $("recordPick").disabled = false;
    $("onlineStatus").textContent = "";
    if (live) stop("已关闭麦克风");
  }
  window.addEventListener("pagehide", leave);
  document.addEventListener("visibilitychange", () => { if (document.hidden) leave(); });
  mic = hosted || location.hash === "#mic" || location.hash === "#mic-local";
  if (hosted) {
    $("voiceMode").parentNode.hidden = true;
    $("commands").hidden = true;
    $("back").hidden = !link.remote;
    $("channel").textContent = link.remote || "未配对";
    if (!link.remote) {
      studio("unpaired");
      label("请从电视管理页打开");
      $("pairSteps").hidden = false;
      return message("手机和电视连入同一 Wi-Fi 后，依次选择");
    }
    $("pairAgain").href = $("back").href = "http://" + link.remote + "/pages/voice.html#mic";
    $("back").setAttribute("aria-label", "返回电视本机话筒");
  }
  if (!available && localOnly) $("manual").after(result, $("choices"));
  try { television = !localOnly && direct && localStorage.getItem("ntv-speech-engine") === "tv"; } catch (_) {}
  engine.value = television ? "tv" : "phone";
  if (!window.NtvVoiceFilter || !hosted && (!window.voiceModel || !window.voiceIntent)) {
    label("语音组件加载失败");
    talk.disabled = true;
    message("请检查网络并刷新页面", true);
    return;
  }
  reset();
  link.initialized = true;
  if (hosted) return;
  if (available && !mic && (television || cachedPhone())) prepare();
  if (location.protocol === "https:" && +location.port >= 9976 && +location.port <= 9985)
    $("back").href = "http://" + location.hostname + ":" + (+location.port - 10) + "/index.html";
  state().catch(() => { $("channel").textContent = "电视未连接"; });
})();
