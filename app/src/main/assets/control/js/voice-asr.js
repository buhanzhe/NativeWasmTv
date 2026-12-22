// @lichess-org/vosk-browser 0.0.3 and the Chinese Vosk small model, on the controller only.
(function () {
  "use strict";
  const files = [
    ["vosk.wasm.js", 10290, "aed4ff5ffd57d5c8ecf46104abbaf878e17df015723b14bd5c75832ae0b64a19"],
    ["vosk.worker.js", 197103, "24c215a4e2ab2288541596f43c8fd789b4c23c9a1ebe8e09e16da871176a82eb"],
    ["vosk.wasm", 2992690, "e2a33196eacd6cd7d863392f877b9360664d7614ce97cddf9de5b5e637e2ccf9"],
    ["vosk-model-small-cn-0.3.tar.gz", 33235437, "22cfe38dd2a9f5a8791c8dcd6442d44db68f8bf15ca10ca4150fea6e0946b119"]
  ];
  const modelUrl = "https://ccoreilly.github.io/vosk-browser/models/" + files[3][0];
  const mirrors = ["https://cdn.jsdelivr.net/npm/", "https://unpkg.com/"];
  let client, flight;

  async function verify(data, spec) {
    if (data.byteLength === spec[1]) {
      const hash = await crypto.subtle.digest("SHA-256", data);
      const hex = Array.from(new Uint8Array(hash), b => b.toString(16).padStart(2, "0")).join("");
      if (hex === spec[2]) return data;
    }
    throw new Error("语音包校验失败，请重新下载");
  }

  function cache() {
    return new Promise((resolve, reject) => {
      const request = indexedDB.open("ntv-voice", 1);
      request.onupgradeneeded = () => request.result.createObjectStore("runtime");
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(new Error("请允许浏览器使用本地存储"));
    });
  }

  async function runtime(db, spec, imported) {
    const data = imported || await new Promise(resolve => {
      const get = db.transaction("runtime").objectStore("runtime").get(spec[2]);
      get.onsuccess = () => resolve(get.result);
      get.onerror = () => resolve(null);
    });
    if (data && !imported) {
      try { return await verify(data, spec); } catch (_) { /* replace damaged cache */ }
    }
    let bytes = imported;
    if (!bytes) for (const base of mirrors) {
      const cancel = new AbortController(), timer = setTimeout(() => cancel.abort(), 90000);
      try {
        const r = await fetch(base + "@lichess-org/vosk-browser@0.0.3/dist/" + spec[0],
          {credentials: "omit", signal: cancel.signal});
        if (r.ok) { bytes = await verify(await r.arrayBuffer(), spec); break; }
      } catch (_) { /* try the second CDN */ }
      finally { clearTimeout(timer); }
    }
    if (!bytes) throw new Error("语音引擎下载失败，可导入离线语音包");
    await new Promise((resolve, reject) => {
      const tx = db.transaction("runtime", "readwrite");
      tx.objectStore("runtime").put(bytes, spec[2]);
      tx.oncomplete = resolve;
      tx.onabort = () => reject(new Error("浏览器缓存空间不足"));
    });
    return bytes;
  }

  // Vosk persists the extracted model under the model URL. Keep this key stable
  // even when the bytes came from a local file. Only the isolated worker sees this fetch.
  function modelLoader(url, local, spec, check) {
    const original = self.fetch.bind(self);
    self.fetch = async function (input, options) {
      if (input !== url) return original(input, options);
      const response = await original(local || url, {credentials: "omit"});
      if (!response.ok) throw Error("model download");
      const reader = response.body.getReader(), data = new Uint8Array(spec[1]);
      let length = 0, last = -1;
      while (true) {
        const {done, value} = await reader.read();
        if (done) break;
        data.set(value, length);
        length += value.length;
        const percent = Math.floor(100 * length / spec[1]);
        if (percent !== last) self.postMessage({event: "progress", percent});
        last = percent;
      }
      if (length !== spec[1]) throw Error("incomplete model");
      await check(data, spec);
      return new Response(data, {headers: {"Content-Length": String(length)}});
    };
  }

  async function load(pack, progress) {
    const urls = [];
    function url(parts, type) {
      const result = URL.createObjectURL(new Blob(parts, {type}));
      urls.push(result);
      return result;
    }
    const imported = [];
    if (pack) {
      if (pack.size !== files.reduce((sum, f) => sum + f[1], 0)) throw Error("请使用完整的 .ntvasr 中文语音包");
      let start = 0;
      for (const spec of files) {
        imported.push(await verify(await pack.slice(start, start + spec[1]).arrayBuffer(), spec));
        start += spec[1];
      }
    }
    const db = await cache();
    let model;
    try {
      const [js, worker, wasm] = await Promise.all(files.slice(0, 3).map((f, i) => runtime(db, f, imported[i])));
      const local = pack ? url([imported[3]], "application/gzip") : "";
      const prelude = "(" + modelLoader + ")(" + JSON.stringify(modelUrl) + "," +
        JSON.stringify(local) + "," + JSON.stringify(files[3]) + "," + verify + ");\n";
      const {VoskClient} = await import(url([js], "text/javascript"));
      progress(-1);
      model = new VoskClient({modelUrl, wasmUrl: url([wasm], "application/wasm"),
        workerUrl: url([prelude, worker], "text/javascript"), logLevel: -1});
      await new Promise((resolve, reject) => {
        const fail = () => reject(Error("模型加载失败，请检查网络与可用空间，或导入离线语音包"));
        let timer;
        function reset() { clearTimeout(timer); timer = setTimeout(fail, 90000); }
        reset();
        model.on("progress", e => { reset(); progress(e.percent); });
        model.on("error", () => { clearTimeout(timer); fail(); });
        model.worker.addEventListener("error", () => { clearTimeout(timer); fail(); });
        model.on("load", e => { clearTimeout(timer); e.result ? resolve() : fail(); });
      });
      client = model;
      return model;
    } catch (error) {
      if (model) model.worker.terminate();
      throw error;
    } finally {
      db.close();
      urls.forEach(u => URL.revokeObjectURL(u));
    }
  }
  window.voiceModel = (pack, progress) => {
    if (client) return Promise.resolve(client);
    if (!flight) flight = load(pack, progress).finally(() => { flight = null; });
    return flight;
  };
})();
