const assert=require('node:assert/strict'),fs=require('node:fs'),vm=require('node:vm');
const nodes=new Map(),requests=[];function el(tag='div'){return {tagName:tag.toUpperCase(),children:[],style:{},value:'',textContent:'',setAttribute(){},focus(){},appendChild(n){n.parentNode=this;this.children.push(n)},querySelectorAll(){return []},querySelector(sel){return this.children.find(n=>n.tagName===sel.toUpperCase())}}}
const context={window:{},state:{apkTransferMaxBytes:8*1024*1024},refresh(){},NtvDialogs:{confirm(m,cb){cb(true)}},api(){},document:{body:el(),createElement:el,getElementById(id){if(!nodes.has(id))nodes.set(id,el());return nodes.get(id)}},XMLHttpRequest:function(){this.upload={};this.open=(method,url)=>this.url=url;this.send=file=>{requests.push({url:this.url,file});this.status=200;this.responseText='{"ok":true}';this.onload()}}};
vm.runInNewContext(fs.readFileSync('app/src/main/assets/control/js/quick-add.js','utf8'),context);
const picker=nodes.get('quickAddPicker'),results=context.document.getElementById('quickAddResults');
let resultText='';Object.defineProperty(results,'textContent',{get(){return resultText},set(v){resultText=v;this.children=[]}});
const cases=[['中文.JPG','投送图片','/api/quick/media'],['p.png','投送图片','/api/quick/media'],['p.WEBP','投送图片','/api/quick/media'],['p.bmp','投送图片','/api/quick/media'],['v.mp4','直接播放媒体','/api/quick/media'],['v.mkv','直接播放媒体','/api/quick/media'],['v.webm','直接播放媒体','/api/quick/media'],['v.flv','直接播放媒体','/api/quick/media'],['a.mp3','直接播放媒体','/api/quick/media'],['a.wav','直接播放媒体','/api/quick/media'],['a.flac','直接播放媒体','/api/quick/media'],['list.m3u','添加并刷新频道','/api/playlist/upload'],['bookmarks.html','添加并刷新频道','/api/playlist/upload'],['app.apk','推送并安装 APK','/api/apk/upload'],['user.js','保存到 Ku9 js 目录','/api/ku9/script/upload'],['bus.jar','安装 TVBus JAR 插件（含可执行代码）','/api/tvbus/plugin']];
for(const [name,title,path] of cases){results.children=[];picker.files=[{name,size:123}];picker.onchange();const row=results.children[0];assert(row,name);assert.equal(row.children[1].children[0].textContent,title);if(!name.endsWith('.m3u')&&!name.endsWith('.html')){row.querySelector('button').onclick();assert(requests.at(-1).url.startsWith(path+'?name='));assert.equal(requests.at(-1).file.name,name)}}
for(const f of [{name:'file.exe',size:1},{name:'empty.png',size:0},{name:'huge.jpg',size:9*1024*1024}]){const count=requests.length;picker.files=[f];picker.onchange();assert.equal(requests.length,count);assert.equal(results.children.length,0,'Rejected file clears stale executable action');assert(/不支持|为空|上限/.test(nodes.get('quickAddStatus').textContent))}
picker.files=[{name:'相册图片',type:'image/jpeg',size:123}];results.children=[];picker.onchange();results.children[0].querySelector('button').onclick();assert(requests.at(-1).url.endsWith('name='+encodeURIComponent('相册图片.jpg')));
console.log('PASS 16 upload classifications/routes, Chinese names, case-insensitive suffixes, unsupported/empty/oversized rejection');

const playbackRequests = [];
context.api = (path, body, done) => {
  playbackRequests.push({path, ...body});
  done(null, {ok:true});
};
const rtmpUrls = [
  'rtmp://stream.example.com/live/Key?token=a%2Bb&x=1,2',
  'rtmpt://stream.example.com/live/channel.m3u8',
  'rtmps://stream.example.com:443/live/Key'
];
const uploadCount = requests.length;
context.document.getElementById('quickAddText').value = '直播地址\n' + rtmpUrls.join('\n');
nodes.get('quickAddDetect').onclick();
assert.equal(results.children.length, rtmpUrls.length);
for (const [index, row] of results.children.entries()) {
  const select = row.children[1];
  assert.deepEqual(select.children.map(option => option.value), ['play']);
  assert.equal(select.value, 'play');
  row.querySelector('button').onclick();
  assert.deepEqual(playbackRequests[index], {
    path:'/api/control', action:'quickPlay', url:rtmpUrls[index], web:false
  });
}
assert.equal(requests.length, uploadCount, 'RTMP must skip HTTP playlist probing');
console.log('PASS RTMP URL extraction and direct playback routing');
