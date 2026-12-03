// ==UserScript==
// @name 虎牙播放器推广与礼物栏清理（轻量内核）
// @version 1.0.0
// @match *://www.huya.com/*
// @run-at document-start
// @grant none
// ==/UserScript==
(function () {
'use strict';
if (location.hostname !== 'www.huya.com' || typeof __host !== 'function') return;
// Cosmetic rules only. Keep the original video, SDK, authentication, audio,
// playback controls and reconnect logic attached and running.
var id = '__ntv_huya_clean';
var selectors = [
 '#player-gift-wrap', '#gift-show-btn', '.room-player-gift-placeholder',
 '#player-ext-wrap', '#J_roomGamePromote', '.room-gamePromote', '.room-business-game',
 '#player-subscribe', '#player-subscribe-wap', '#pc-watch-download-tips', '#download-pc-btn'
];
function install() {
 var parent = document.head || document.documentElement;
 if (!parent || document.getElementById(id)) return;
 var style = document.createElement('style');
 style.id = id;
 style.textContent = selectors.join(',') + '{display:none!important;visibility:hidden!important;pointer-events:none!important}';
 parent.appendChild(style);
}
install();
if (typeof MutationObserver === 'function') {
 var queued = false;
 var observer = new MutationObserver(function () {
  if (queued || document.getElementById(id)) return;
  queued = true;
  setTimeout(function () { queued = false; install(); }, 0);
 });
 observer.observe(document, {childList:true, subtree:true});
}
document.addEventListener('DOMContentLoaded', install, {once:true});
})();
