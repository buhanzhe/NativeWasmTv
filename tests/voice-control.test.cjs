const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const path = require("node:path");
const assets = path.resolve(__dirname, "../app/src/main/assets/control/js");
const {voiceIntent, retryGrammar} = require(path.join(assets, "voice-intent.js"));
const names = ["CCTV-10 科教", "CCTV-1 综合", "CCTV-5+ 体育赛事", "CCTV5 体育", "湖南卫视", "CCTV-11 戏曲"];
const state = {groups: [{channels: []}, {name:"直播", channels:names.map((name,i)=>({name,number:20+i}))}]};
for (const [phrase, channel] of [
  ["切 换到 央视 一 套。",1],["切换到央视1套",1],["请帮我播放中央电视台第一套",1],
  ["中央十台",0],["央视十一套",5],["中央五加",2],["央视频道",undefined],
  ["央视五套",3],["打开湖南卫视",4],["第二十四台",4],["CCTV-1 综合",1]
]) {
  const result = voiceIntent(phrase,state);
  if (channel === undefined) assert(result.error);
  else assert.deepEqual(result.body,{action:"play",channel,group:1},phrase);
}
for (const [text, action, direction] of [["下一台","next"],["上一台","previous"],["暂停播放","pause"],
  ["继续播放","play"],["换线路","sourceNext"],["调大音量","volume",1],["声音小一点","volume",-1]]) {
  const cmd=voiceIntent(text,state);
  assert.equal(cmd.body.action,action);
  assert.equal(cmd.body.direction,direction);
  assert.equal(cmd.path,["pause","play"].includes(action)?"/api/media/control":"/api/control");
}
assert(voiceIntent("央视一套",{groups:[{channels:[{name:"CCTV-10"}]}]}).error);
assert(voiceIntent("央视五套",{groups:[{channels:[{name:"CCTV-5+"}]}]}).error);
const actual = {groups:[{channels:["CCTV-1 综合","CCTV第一剧场频道","CCTV-8 电视剧",
  "CCTV8K","CCTV4K","CCTV-16 奥林匹克","CCTV16（4K）"].map(name=>({name}))}]};
assert.equal(voiceIntent("切换到央视一套",actual).body.channel,0);
assert.equal(voiceIntent("央视第一剧场",actual).body.channel,1);
assert.equal(voiceIntent("央视八套",actual).body.channel,2);
assert.equal(voiceIntent("央视8K",actual).body.channel,3);
assert(voiceIntent("央视四套",actual).error);
assert.equal(voiceIntent("中央十六台",actual).body.channel,5);
assert(voiceIntent("央视一套",{groups:[state.groups[1],state.groups[1]]}).choices.length===2);
assert(voiceIntent("请帮我关机",state).error);
assert(voiceIntent("删除所有频道",state).error);
assert.equal(retryGrammar("湖南卫视"),null);
assert(retryGrammar("条打音量").includes("调 大 音量"));
for (const sampleRate of [44100,48000]) {
  let processor;
  const scope={sampleRate,currentTime:0,AudioWorkletProcessor:class {},
    registerProcessor(name,klass){assert.equal(name,"ntv-capture");processor=new klass();}};
  vm.runInNewContext(fs.readFileSync(path.join(assets,"voice-processor.js"),"utf8"),scope);
  const sent=[];
  processor.port={postMessage(e){sent.push(...e.samples); assert.equal(e.samples.length,sampleRate/100);}};
  const pcm=Float32Array.from({length:sampleRate},(_,i)=>Math.sin(i));
  for(let i=0;i<pcm.length;i+=128)processor.process([[pcm.subarray(i,i+128)]]);
  assert.deepEqual(sent,Array.from(pcm));
}
console.log("PASS voice intent, exact numbering, ambiguity, command restrictions, 10 ms capture");
