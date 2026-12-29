// Shared with the static GitHub Pages microphone. Keep the local transport
// usable by the ES5 file recorder even when the main page cannot be parsed.
(function (win) {
  "use strict";
  var pages = "https://buhanzhe.github.io/NativeWasmTv/voice/";
  var here = win.location;
  var hosted = document.documentElement.hasAttribute("data-voice-pages");
  var token = /^ntv\.[0-9a-f]{32}$/;
  var remote = "", grant = "";
  function lan(host) {
    if (!/^(?:10\.\d+|192\.168|172\.(?:1[6-9]|2\d|3[01]))\.\d+\.\d+:(?:996[6-9]|997[0-5])$/.test(host)) return false;
    var parts = host.split(":")[0].split(".");
    for (var i = 0; i < 4; i++) if (+parts[i] > 255 || String(+parts[i]) !== parts[i]) return false;
    return true;
  }
  function candidate(ua) {
    // Chromium 147 added local-network permission for HTTPS -> LAN ws://.
    // Embedded browsers can report the Chrome version without its permission UI.
    if (/; wv\)|Version\/4\.0|iPhone|iPad|iPod|MicroMessenger|QQBrowser|UCBrowser|SamsungBrowser|MiuiBrowser|OPR\//i.test(ua)) return false;
    var version = /(?:^|\s)Chrome\/(\d+)\./.exec(ua);
    return !!version && +version[1] >= 147;
  }
  if (hosted) {
    var fields = here.hash.slice(1).split("/");
    win.history.replaceState(null, "", here.pathname);
    if (here.origin + here.pathname === pages && fields.length === 2 && lan(fields[0]) && token.test(fields[1])) {
      remote = fields[0];
      grant = fields[1];
    }
  }
  var local = !hosted && here.protocol === "http:" && lan(here.host);
  function pair(kind, callback) {
    if (!local) return callback("请从电视的局域网管理页打开");
    var xhr = new XMLHttpRequest();
    xhr.open("POST", "/api/voice/pair/" + kind);
    xhr.timeout = 4500;
    xhr.onload = function () {
      var data;
      try { data = JSON.parse(xhr.responseText); } catch (_) {}
      if (xhr.status !== 200 || !data || !token.test(data.protocol))
        return callback(data && data.message || "配对失败，请更新电视端或使用本机 HTTPS");
      callback(null, data.protocol);
    };
    xhr.ontimeout = xhr.onerror = function () { callback("电视未响应，请检查 Wi-Fi 连接"); };
    xhr.send();
  }
  function openOnline(active, fail) {
    // Do not leave the local page on blocked networks or before Pages is deployed.
    // No TV address or pairing information is included in this availability check.
    var check = new XMLHttpRequest();
    check.open("GET", pages + "version.txt");
    check.timeout = 3500;
    check.ontimeout = check.onerror = function () { if (active()) fail("在线页暂不可用，请使用下方的本机 HTTPS 或短录音。"); };
    check.onload = function () {
      if (!active()) return;
      if (check.status !== 200 || check.responseText.trim() !== "ntv-mic-1" ||
          (check.responseURL && check.responseURL !== pages + "version.txt")) return check.onerror();
      pair("pages", function (error, protocol) {
        if (!active()) return;
        if (error) return fail(error);
        // Fragments aren't sent in the HTTP request. The page removes it on arrival.
        here.assign(pages + "#" + here.host + "/" + protocol);
      });
    };
    check.send();
  }
  function connect(callback, active) {
    function open(error, protocol) {
      if (active && !active()) return;
      if (error) return callback(error);
      var socket;
      try {
        socket = protocol ? new WebSocket("ws://" + (remote || here.host) + "/api/voice/paired", protocol)
          : new WebSocket((here.protocol === "https:" ? "wss://" : "ws://") + here.host + "/api/voice/mic");
      } catch (_) { return callback("浏览器不允许连接电视，请使用电视本机 HTTPS"); }
      callback(null, socket);
    }
    if (hosted) {
      var current = grant;
      grant = "";
      if (!current) return callback("请返回电视管理页重新配对");
      return open(null, current);
    }
    if (local) return pair("local", open);
    if (here.protocol === "https:" || /^(localhost|127\.0\.0\.1|\[::1\])$/.test(here.hostname)) return open();
    callback("请使用电视本机 HTTPS");
  }
  win.ntvLink = {
    hosted: hosted, remote: remote, local: local, connect: connect, openOnline: openOnline,
    online: !!(local && win.WebSocket && (win.AudioContext || win.webkitAudioContext) && candidate(navigator.userAgent)),
    warning: "声音直达电视，局域网内未加密。请仅在可信 Wi-Fi 下使用。"
  };
})(window);
