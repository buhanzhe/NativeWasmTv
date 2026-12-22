// Only map explicit commands to the same actions the remote already exposes.
(function (root) {
  "use strict";
  const digits = "零一二三四五六七八九";
  function number(s) {
    s = s.replace(/[〇洞]/g, "零").replace(/两/g, "二").replace(/幺/g, "一");
    if (!/[十百]/.test(s)) return s.replace(/[零一二三四五六七八九]/g, c => digits.indexOf(c));
    let n = 0, unit = 0;
    for (const c of s) {
      if (c === "十" || c === "百") { n += (unit || 1) * (c === "十" ? 10 : 100); unit = 0; }
      else unit = digits.indexOf(c);
    }
    return String(n + unit);
  }
  function clean(s) {
    return String(s || "").toLowerCase().replace(/[０-９]/g, c => String.fromCharCode(c.charCodeAt(0) - 65248))
      .replace(/[\s，。！？、,!?._·:：\-—]/g, "").replace(/＋/g, "+");
  }
  function canonical(s) {
    return clean(s).replace(/(高清|超清|卫星频道|直播|hd|sd|标清)$/g, "")
      .replace(/^(中国中央电视台|中央电视台|中央台|央视|中央|cctv)/, "cctv")
      .replace(/[一二三四五六七八九十百零〇两幺]+/g, number)
      .replace(/^cctv第(?=\d+(?:套|台|频道|$))/, "cctv")
      .replace(/^cctv第?([0-9]+)(加|plus)/, "cctv$1+")
      .replace(/^(cctv\d+\+?)(?:套|台|频道)/, "$1")
      .replace(/频道$/, "");
  }
  const commands = [
    [/^(?:下一个频道|下个台|下一台|下一个台|换台|换个台|下个频道)$/, "next", "下一台"],
    [/^(?:上一个频道|上个台|上一台|上一个台|上个频道)$/, "previous", "上一台"],
    [/^(?:换源|换线路|切换线路|下一条线路|下一个源)$/, "sourceNext", "切换线路"],
    [/^(?:暂停|暂停播放|停止播放)$/, "pause", "暂停播放"],
    [/^(?:继续|继续播放|恢复播放|播放)$/, "play", "继续播放"],
    [/^(?:音量加|调大音量|声音大一点|大声点|大一点|音量加一|音量调大)$/, "volume", "调大音量", 1],
    [/^(?:音量减|调小音量|声音小一点|小声点|小一点|音量减一|音量调小)$/, "volume", "调小音量", -1]
  ];
  // Only retry short control-like utterances. Leave free-form station names to the full model.
  function retryGrammar(text) {
    const s = clean(text);
    if (s.length > 8) return null;
    if (/(?:音量|声音)|^[调条挑掉][大小打]/.test(s))
      return ["调 大 音量", "调 小 音量", "音量 调 大", "音量 调 小", "声音 大 一 点", "声音 小 一 点"];
    if (/^.[一1]台$/.test(s)) return ["上 一 台", "下 一 台"];
    return null;
  }
  function intent(text, state) {
    let s = clean(text).replace(/^(?:请|麻烦)?(?:帮我|给我)?/, "");
    for (const [pattern, action, label, direction] of commands) {
      if (!pattern.test(s)) continue;
      return {path: action === "play" || action === "pause" ? "/api/media/control" : "/api/control",
              body: direction ? {action, direction} : {action}, label};
    }
    const request = s.replace(/^(?:切换到|切换至|切到|换到|调到|转到|收看|我想看|我要看|播放|切换|打开|看)/, "");
    const target = canonical(request);
    if (!target) return {error: "没听清，请再说一次"};
    const byNumber = /^(?:第)?(\d{1,4})(?:台|套|频道)?$/.exec(target);
    const cctv = /^cctv(\d{1,2}\+?)$/.exec(target);
    let high = 0, hits = [];
    (state.groups || []).forEach((g, group) => {
      (g.channels || []).forEach((channel, index) => {
        const name = canonical(channel.name);
        // CCTV第一剧场, CCTV4K and CCTV8K have their own channel identities.
        const id = /^cctv(\d+\+?)(?![\d+k])/.exec(name);
        let score = clean(channel.name) === request ? 4 : name === target ? 3 :
          cctv && id && id[1] === cctv[1] ? (/[（(](?:4|8)k[）)]/.test(name) ? 1 : 2) :
          byNumber && Number(channel.number) === Number(byNumber[1]) ? 2 :
          target.length >= 2 && target.indexOf("cctv") !== 0 && name.indexOf(target) === 0 ? 1 : 0;
        if (!score || score < high) return;
        if (score > high) { hits = []; high = score; }
        hits.push({path: "/api/control", body: {action: "play", group, channel: index},
          label: channel.name, groupName: g.name});
      });
    });
    if (!hits.length) return {error: "没有匹配的频道或指令，请说完整频道名"};
    if (hits.length === 1) return hits[0];
    const same = hits.filter(h => h.body.group === (state.current || {}).groupIndex);
    if (same.length === 1 && high >= 2) return same[0];
    return {choices: hits};
  }
  root.voiceIntent = intent;
  root.retryGrammar = retryGrammar;
})(typeof module === "object" ? module.exports : window);
