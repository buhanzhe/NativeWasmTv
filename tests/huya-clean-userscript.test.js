// Exercise scope, startup timing, idempotence and reinsertion without replacing media APIs.
const fs = require('fs'), vm = require('vm'), assert = require('assert');
const code = fs.readFileSync('app/src/main/assets/userscripts/ntv-huya-clean.user.js', 'utf8');
function page(host, lite, early) {
  let style, callback, ready, schedules = [], creates = 0;
  const parent = {appendChild(value) { style = value; creates++; }};
  const doc = {
    head: early ? null : parent, documentElement: early ? null : parent,
    getElementById(id) { return style && style.id === id ? style : null; },
    createElement(tag) { assert.equal(tag, 'style'); return {}; },
    addEventListener(event, fn) { assert.equal(event, 'DOMContentLoaded'); ready = fn; }
  };
  const mediaSource = function () {}, fetch = () => {}, player = {};
  const context = {document: doc, location: {hostname: host}, MediaSource: mediaSource,
    fetch, player, setTimeout(fn) { schedules.push(fn); },
    MutationObserver: class {constructor(fn) { callback = fn; } observe(target, options) { assert.equal(target, doc); assert(options.childList && options.subtree); }}
  };
  if (lite) context.__host = () => ({headless:false});
  vm.createContext(context); vm.runInContext(code, context);
  assert.equal(context.MediaSource, mediaSource); assert.equal(context.fetch, fetch); assert.equal(context.player, player);
  return {context, doc, parent, created:()=>creates, style:()=>style,
    rerun(){vm.runInContext(code, context);}, start(){doc.head=parent;doc.documentElement=parent;ready();},
    remove(){style=null;callback();callback();assert.equal(schedules.length,1);schedules.shift()();}};
}
for (const host of ['example.org', 'www.huya.com.evil.invalid', 'huya.com']) assert.equal(page(host,true,false).created(),0);
assert.equal(page('www.huya.com',false,false).created(),0);
let p=page('www.huya.com',true,false);
assert.equal(p.created(),1); p.rerun(); assert.equal(p.created(),1);
assert(p.style().textContent.includes('#player-gift-wrap'));
assert(p.style().textContent.includes('#player-ext-wrap'));
assert(!/(^|,)video[,{]|#player-wrap[,{]|#videoContainer[,{]/.test(p.style().textContent));
p.remove(); assert.equal(p.created(),2);
p=page('www.huya.com',true,true); assert.equal(p.created(),0);p.start();assert.equal(p.created(),1);
console.log('PASS Huya light-only scope, original media APIs, early documents, one stylesheet and bounded repair');
