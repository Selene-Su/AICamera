'use strict';

// A frontend prototype: camera parameters are explicit simulation inputs.
// Captured photographs and edited copies are rendered to real image files.
const $ = (s, root = document) => root.querySelector(s);
const $$ = (s, root = document) => [...root.querySelectorAll(s)];
const esc = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const clamp = (n, lo, hi) => Math.max(lo, Math.min(hi, n));
const clone = value => JSON.parse(JSON.stringify(value));
const icon = name => `<img class="icon" src="assets/icons/${name}.svg" alt="" draggable="false">`;
const corners = '<i></i><i></i><i></i><i></i>';
const button = (action, text, cls = '', image = '', disabled = false) => `<button data-action="${action}" class="${cls}" ${disabled?'disabled':''}>${image?icon(image):''}${text}</button>`;
const ib = (action, label, image, disabled = false, cls = '') => `<button data-action="${action}" class="icon-button ${cls}" aria-label="${esc(label)}" ${disabled?'disabled':''}>${icon(image)}</button>`;
const row = (label, control, note = '') => `<div class="setting-row"><div><strong>${label}</strong>${note?`<small>${note}</small>`:''}</div>${control}</div>`;
const toggle = (key, label, enabled, disabled = false) => `<button class="toggle ${enabled?'on':''}" data-toggle="${key}" role="switch" aria-label="${label}" aria-checked="${!!enabled}" ${disabled?'disabled':''}><span></span></button>`;
const setting = (key, label, value) => row(label, `<button class="value-button" data-option="${key}">${esc(value)}${icon('caret-right')}</button>`);
const linkRow = (action, label, note, image) => `<button class="setting-link" data-action="${action}">${icon(image)}<div><strong>${label}</strong><small>${note}</small></div>${icon('caret-right')}</button>`;
const range = (key, label, min, max, step, value, suffix = '') => `<label class="range-row"><span>${label}<output data-output="${key}">${value}${suffix}</output></span><input type="range" aria-label="${label}" data-range="${key}" min="${min}" max="${max}" step="${step}" value="${value}"></label>`;
const choices = (key, values, selected, labels = {}) => `<div class="choices">${values.map(value=>`<button data-choice="${key}" data-value="${esc(value)}" class="${String(value)===String(selected)?'selected':''}" aria-pressed="${String(value)===String(selected)}">${esc(labels[value]??value)}</button>`).join('')}</div>`;
const fmt = seconds => `${Math.floor(seconds/60).toString().padStart(2,'0')}:${Math.floor(seconds%60).toString().padStart(2,'0')}`;
const zoomLabel = n => `${Number(n.toFixed(1))}×`;
const signed = n => `${n>0?'+':''}${Number(n).toFixed(1)}`;
const app = $('#camera-app');
const query = new URLSearchParams(location.search);
if (query.get('view') === 'phone') document.body.classList.add('phone');

const SCENES = {
  person:{src:'assets/scene.png',title:'露台人像',kind:'person',subject:TERRACE_PERSON,zoom:2.4,panX:-.20,panY:.14},
  still:{src:'assets/still-life.png',title:'窗边静物',kind:'object',subject:COFFEE_CUP,zoom:1.1,panX:-.035,panY:-.015},
  multi:{src:'assets/scene.png',title:'露台 · 选择主体',kind:'person',subject:TERRACE_PERSON,zoom:1.2,panX:-.055,panY:0},
  document:{src:'assets/document-scene.png',title:'随手记录',kind:'document',subject:{x:.5,y:.5,w:.7,h:.76},zoom:1,panX:0,panY:0}
};
const WIDE_ZOOM = .7;
const MODES = {
  '照片':{icon:'camera',ai:true,beauty:true,front:true,zoom:[WIDE_ZOOM,60]},
  '人像':{icon:'person-simple',ai:true,beauty:true,front:true,zoom:[1,4]},
  '视频':{icon:'video-camera',video:true,front:true,zoom:[1,6],pause:true,snapshot:true},
  '夜景':{icon:'moon',ai:true,front:false,zoom:[1,4]},
  '专业':{icon:'sliders-horizontal',front:false,zoom:[WIDE_ZOOM,60]},
  '全景':{icon:'arrows-left-right',front:false,zoom:[1,1]},
  '慢动作':{icon:'film-strip',video:true,front:false,zoom:[1,3]},
  '延时摄影':{icon:'timer',video:true,front:true,zoom:[1,4]},
  '微距':{icon:'scan',front:false,zoom:[1,2]},
  '高像素':{icon:'grid-nine',front:false,zoom:[1,1]},
  '长曝光':{icon:'sun',front:false,zoom:[1,4]},
  '双景录像':{icon:'device-mobile',video:true,front:false,zoom:[1,3]},
  '文档':{icon:'crop',front:false,zoom:[1,3]}
};
const MAIN_MODES = ['专业','视频','照片','人像','文档'];
const modeLabel = name => ({'照片':'拍照','视频':'录像'})[name] || name;
const EXTRA_MODES = Object.keys(MODES).filter(mode=>!MAIN_MODES.includes(mode));
const FILTER_LOOKS = {
  '原片': {label:'原图'},
  '正片': {family:'FILM', tones:{sepia:.09, saturate:1.18, contrast:1.14}},
  '负片': {family:'FILM', tones:{sepia:.22, saturate:.88, contrast:.9, brightness:1.07}},
  '鲜艳': {family:'LEICA', tones:{saturate:1.38, contrast:1.12}},
  '自然': {family:'LEICA', tones:{saturate:.9, contrast:.96, brightness:1.02}},
  '黑白': {family:'MONO', tones:{grayscale:1}},
  '柔和': {tones:{saturate:.75, contrast:.88}},
  '胶片': {family:'FILM', tones:{sepia:.3, saturate:.8}},
  '清透': {tones:{saturate:.88, brightness:1.04}}
};
const FILTERS = Object.keys(FILTER_LOOKS);
const PREF_DEFAULTS = {sound:true,haptic:true,grid:false,watermark:false,mirror:false,rememberMode:false,rememberAI:false,defaultRatio:'3:4',lastMode:'照片',aiDefault:false,voice:false};
let prefs = {...PREF_DEFAULTS};
try { prefs = {...prefs,...JSON.parse(localStorage.getItem('aicamera-settings')||'{}')}; } catch (_) {}
const cameraDefaults = () => ({mode:'照片',front:false,zoom:1,ratio:prefs.defaultRatio,timer:'关',flash:'关',torch:false,ev:0,filter:'原片',strength:100,colorStyle:'生动',beauty:0,blur:4,hdr:'自动',motion:false,resolution:'12.5 MP',intervalBurst:'关',macro:false,format:'JPEG',quality:'4K',fps:'30',audio:true,stabilize:true,videoRatio:'9:16',slowFps:'120',speed:'10×',night:'自动',longTime:'3s',longStyle:'车流',panoDirection:'右',dualLayout:'画中画',documentTone:'原色',iso:'自动',shutter:'自动',wb:'自动',mf:'自动',meter:'矩阵',raw:false,histogram:false,peaking:false});
let cam = cameraDefaults();
if (prefs.rememberMode && MODES[prefs.lastMode]) cam.mode = prefs.lastMode;
let env = {scene:'person',panX:0,panY:0,roll:0,lost:false,network:true,saveFail:false,poseOkay:false};
let ai = {enabled:false,mode:'device',phase:'off',paused:false,target:null,subject:null,pose:false,refId:null,refPaused:false,refOpen:false,usePrefs:false,preferences:{space:'适中',size:'环境',position:'自然'},version:0,action:null};
let ui = {page:'camera',aiEntry:null,history:[],sheets:[],toolbarOption:null,adjust:null,adjustOpener:null,zoomOpen:false,locked:false,albumTab:'最近',toolsTab:'常用',settingsTab:'拍摄',selected:1,compareIds:[],compareChoice:null,refDraft:null,preferenceDraft:null,edit:null,editTab:'裁剪',detailZoom:1,detailPan:{x:0,y:0},capture:'idle',countdown:0,remaining:0,progress:0,recordPaused:false,recordSeconds:0,burstCount:0,toast:null,documentPages:[],docDraft:null,docCorners:[{x:.14,y:.12},{x:.86,y:.12},{x:.86,y:.88},{x:.14,y:.88}]};
let library = [
  {id:1,src:'assets/scene.png',name:'露台 · 01',scene:'person',ratio:'3:4',zoom:1,type:'photo',mode:'照片',group:'露台随拍',favorite:false,time:'今天 16:42',format:'JPEG',filter:'原片'},
  {id:2,src:'assets/scene.png',name:'露台 · 02',scene:'person',ratio:'3:4',zoom:1.2,type:'photo',mode:'照片',group:'露台随拍',favorite:true,time:'今天 16:42',format:'JPEG',filter:'原片'},
  {id:3,src:'assets/still-life.png',name:'窗边 · 01',scene:'still',ratio:'3:4',zoom:1,type:'photo',mode:'照片',group:'窗边静物',favorite:false,time:'今天 09:15',format:'JPEG',filter:'原片'},
  {id:4,src:'assets/still-life.png',name:'窗边 · 02',scene:'still',ratio:'3:4',zoom:1.1,type:'photo',mode:'照片',group:'窗边静物',favorite:false,time:'今天 09:15',format:'JPEG',filter:'原片'}
];
let references = [{id:'r1',src:'assets/scene.png',name:'环境人像',note:'保留环境，人物靠右',zoom:1.15,panX:-.035},{id:'r2',src:'assets/still-life.png',name:'窗边留白',note:'安静留白，突出主体',zoom:1.05,panX:-.015}];
let pending = [], deleted = [], nextId = 5, manual = {}, modeMemory = {}, images = new Map();
let timers = {}, recorder = null, recordCanvas = null, recordStream = null, recordFrames = null, recordChunks = [], burst = [], navState = 'photo', suppressClick = false;
const scene = () => SCENES[cam.mode==='文档'?'document':env.scene];
const mode = () => MODES[cam.mode];
const isVideo = () => !!mode().video;
const busy = () => ui.capture !== 'idle';
const supported = () => mode().ai && !cam.front;
const activeTarget = () => ai.enabled && supported() && ai.target && ['guiding','ready'].includes(ai.phase) && !ai.paused;
const picked = () => library.find(p=>p.id===ui.selected);
const selectedReference = () => references.find(r=>r.id===ai.refId);
const ratio = () => isVideo()?cam.videoRatio:cam.mode==='全景'?'3:4':cam.ratio;
const ratioNumber = value => {const [w,h]=value.split(':').map(Number);return w/h;};
const zoomLimits = () => cam.front?[1,3]:mode().zoom;
// Pan and AI aim points are stored in fractions of the 1× viewfinder.
function zoomFactor(value, camera=cam){
  const macro=camera.mode==='照片'&&camera.macro&&!camera.front;
  return value/WIDE_ZOOM*(macro?1.5:1);
}
function frameTransform(camera, position){
  return {
    x:position.panX*camera.zoom,
    y:position.panY*camera.zoom,
    scale:zoomFactor(camera.zoom,camera)+Math.abs(position.roll)*.018*camera.zoom
  };
}
function panLimit(zoom){
  return (zoomFactor(zoom)-1)/(2*zoom);
}
const delay = (key, fn, ms) => {clearTimeout(timers[key]);timers[key]=setTimeout(fn,ms);};
const stopTimer = key => {clearTimeout(timers[key]);clearInterval(timers[key]);delete timers[key];};
const announce = message => {$('#event-log').textContent=message;const live=$('.live-announcement',app);if(live)live.textContent=message;};
function toast(message, undo=false) {ui.toast={message,undo};renderToast();announce(message);delay('toast',()=>{ui.toast=null;$('.toast',app)?.remove();},2600);}
function renderToast(){ $('.toast',app)?.remove();if(ui.toast)app.insertAdjacentHTML('beforeend',`<div class="toast" role="status">${esc(ui.toast.message)}${ui.toast.undo?button('undo-delete','撤销'):''}</div>`);}
function persist(){try{localStorage.setItem('aicamera-settings',JSON.stringify(prefs));}catch(_){} }
function preload(src){if(images.has(src))return Promise.resolve(images.get(src));return new Promise((resolve,reject)=>{const img=new Image();img.onload=()=>{images.set(src,img);resolve(img);};img.onerror=()=>reject(new Error('图片暂时无法读取'));img.src=src;});}
function cssFilter(filter=cam.filter,strength=cam.strength,ev=cam.ev,contrast=0){
  const mix=clamp(strength,0,100)/100;
  const tones=FILTER_LOOKS[filter]?.tones;
  const effects=[];
  if(mix&&tones){
    for(const [key,amount] of Object.entries(tones)){
      const base=key==='grayscale'||key==='sepia'?0:1;
      effects.push(`${key}(${base+(amount-base)*mix})`);
    }
  }
  effects.push(`brightness(${Math.max(.35,1+ev*.14)})`,`contrast(${1+contrast*.01})`);
  return effects.join(' ');
}

// AI lifecycle is independent from capture. Geometry and input changes invalidate old tasks.
function invalidateAI(phase='standby'){
  ai.version++;
  for(const key of ['analysis','ready','calibration','cloud-filters','after-shot','zoom-analysis'])stopTimer(key);
  ai.target=null;ai.action=null;ai.phase=ai.enabled?phase:'off';
}
function endAI(){ui.aiEntry=null;invalidateAI('off');ai.enabled=false;ai.mode='device';ai.paused=false;ai.subject=null;ai.pose=false;ui.sheets=[];prefs.aiDefault=false;persist();render();announce('已结束辅助，拍摄设置保持不变。');}
function startAI(mode=ai.mode){
  if(!supported())return toast('此镜头或模式暂不提供 AI 构图');
  ui.aiEntry=null;
  if(!ai.enabled){ai.subject=null;ai.pose=false;}
  ai.mode=mode;ai.enabled=true;ai.paused=false;prefs.aiDefault=true;persist();
  analyze();
}
function analyze(){
  invalidateAI();if(!ai.enabled||ai.paused||!supported()||ui.page!=='camera'||busy())return render();
  if(env.lost){ai.phase='lost';render();return;}
  if(!ai.subject){ai.phase='awaiting-subject';render();announce('点一下画面中的人物或物体，选为拍摄主体');return;}
  if(ai.mode==='cloud'&&!env.network){ai.phase='plan-offline';render();return;}
  ai.phase='analyzing';const version=ai.version;render();announce(guideText());
  delay('analysis',()=>{
    if(version!==ai.version||!ai.enabled||ai.paused||busy()||ui.page!=='camera')return;
    const ref=!ai.refPaused&&selectedReference();const pref=ai.usePrefs?ai.preferences:null;
    let z=ref?ref.zoom:scene().zoom;
    if(pref&&!ref){z+=(pref.space==='更多'?-.15:pref.space==='紧凑'?.2:0)+(pref.size==='近景'?.35:pref.size==='半身'?.2:0);}
    z=Math.round(clamp(z,...zoomLimits())*10)/10;
    ai.target={zoom:z,x:ref?ref.panX:scene().panX,y:scene().panY};
    if(!ref&&pref?.position==='居中')ai.target.x=-.11;
    if(!ref&&pref?.position==='靠右')ai.target.x=-.025;
    if(ai.subject.name!==scene().subject.name){
      const aspect=ratioNumber(ratio());
      const horizontalPreference=ai.target.x-scene().panX;
      ai.target.x=(.5-ai.subject.x)*zoomFactor(1)*Math.max(1,.75/aspect)+horizontalPreference;
      ai.target.y=(.5-ai.subject.y)*zoomFactor(1)*Math.max(1,aspect/.75);
    }
    if(ai.mode==='cloud'&&z<=cam.zoom){
      ai.target={zoom:cam.zoom,x:env.panX,y:env.panY};
    }
    // Bound the sample's pan so the camera can align before applying the absolute zoom.
    const reach=panLimit(ai.mode==='cloud'?Math.min(cam.zoom,ai.target.zoom):z);
    ai.target.x=clamp(ai.target.x,-reach,reach);ai.target.y=clamp(ai.target.y,-reach,reach);
    ai.phase='guiding';evaluateGuidance();syncPreview();renderChrome();announce('构图建议已就绪，当前只突出一个动作。');
  },780);
}
function guidanceMetrics(){if(!ai.target)return null;return {dx:env.panX-ai.target.x,dy:env.panY-ai.target.y,roll:env.roll,scale:Math.log(cam.zoom/ai.target.zoom),pose:ai.pose&&ai.subject?.kind==='person'&&!env.poseOkay};}
function evaluateGuidance(){
  if(!ai.target||!ai.enabled||ai.paused||!supported()||busy())return;
  if(env.lost){invalidateAI('lost');return;}
  const m=guidanceMetrics();
  const reach=panLimit(cam.zoom);
  const needsZoomToMove=Math.max(Math.abs(ai.target.x),Math.abs(ai.target.y))>reach;
  const positionNeeded=Math.hypot(m.dx,m.dy)>.014,zoomNeeded=Math.abs(m.scale)>.035;
  const action=Math.abs(m.roll)>1.6?'level':zoomNeeded&&needsZoomToMove?'zoom':positionNeeded?'position':zoomNeeded?'zoom':m.pose?'pose':null;
  if(action){
    stopTimer('ready');stopTimer('cloud-filters');
    ai.phase='guiding';
    if(ai.mode==='cloud'&&action==='zoom'&&ai.action!=='zoom'){
      ai.action='calibrating';
      const version=ai.version;
      if(!timers.calibration)delay('calibration',()=>{
        stopTimer('calibration');
        if(version!==ai.version||!activeTarget()||ai.action!=='calibrating')return;
        ai.action='zoom';syncPreview();renderChrome();
      },450);
    }else{
      stopTimer('calibration');ai.action=action;
    }
    return;
  }
  stopTimer('calibration');
  if(ai.phase==='ready'||ai.action==='filtering'||ai.action==='filter-offline')return;
  ai.action='steady';ai.phase='guiding';
  const version=ai.version;
  if(!timers.ready)delay('ready',()=>{
    stopTimer('ready');
    if(version!==ai.version||!activeTarget())return;
    if(ai.mode==='cloud')compareCloudFilters();
    else finishGuidance();
  },450);
}
function finishGuidance(){
  ai.phase='ready';ai.action=null;syncPreview();renderChrome();announce('已对齐，可以拍摄。');
}
function compareCloudFilters(){
  stopTimer('cloud-filters');
  ai.action=env.network?'filtering':'filter-offline';
  syncPreview();renderChrome();announce(guideText());
  if(!env.network)return;
  const version=ai.version;
  delay('cloud-filters',()=>{
    stopTimer('cloud-filters');
    if(version===ai.version&&activeTarget()&&ai.action==='filtering')finishGuidance();
  },780);
}
function toggleNetwork(){
  env.network=!env.network;
  if(ai.mode==='cloud'&&ai.enabled&&!ai.paused){
    if(ai.phase==='analyzing'||ai.phase==='plan-offline')analyze();
    else if(ai.action==='filtering'||ai.action==='filter-offline')compareCloudFilters();
  }
  if(env.network)announce('已模拟恢复连接。');
  else if(!ai.enabled)announce('已模拟断网，仍可正常拍摄。');
  else if(ai.mode==='device')announce('已模拟断网，端侧构图可继续使用。');
  else if(ai.phase==='plan-offline'||ai.action==='filter-offline')announce(guideText());
  else announce(ai.target?'已模拟断网，当前取景方案可继续使用。':'已模拟断网，仍可正常拍摄。');
}
function guideText(){
  if(ui.aiEntry==='choose')return '选择 AI 模式';
  if(aiFilmOpen())return '';
  if(ui.capture==='countdown')return '准备拍摄，再点快门取消';
  if(ui.capture==='recording')return `${ui.recordPaused?'已暂停 · ':''}${fmt(ui.recordSeconds)}`;
  if(['exposure','pano','burst','saving'].includes(ui.capture))return '';
  if(!ai.enabled||!supported())return cam.mode==='微距'?'靠近主体，点按对焦':cam.mode==='文档'?'对准纸张，保留完整四角':'';
  if(ai.paused)return '辅助已暂停';
  if(ai.phase==='awaiting-subject')return '点一下人物或物体，选为拍摄主体';
  if(ai.phase==='subject-missed')return '这里没有识别到主体，请再点一下';
  if(ai.phase==='plan-offline')return '等待网络恢复后规划取景，可直接拍摄';
  if(ai.phase==='analyzing')return ai.mode==='cloud'?'正在比较云端取景方案，可直接拍摄':'已识别'+ai.subject.name+'，正在计算构图';
  if(ai.phase==='lost')return '暂时跟丢主体，重新对准后再试';
  if(ai.phase==='basic')return '基础构图 · 九宫格';
  if(ai.phase==='ready'){
    const [look]=aiFilmCandidates(filmSceneForSubject(env.scene,ai.subject?.kind),cam.mode);
    return cam.filter==='原片'?`已对齐，推荐「${look}」滤镜`:`已对齐，使用「${cam.filter}」拍摄`;
  }
  if(!ai.target)return '准备构图';
  const m=guidanceMetrics();
  if(ai.action==='level')return `手机稍向${m.roll>0?'左':'右'}转正`;
  if(ai.action==='position')return '请对准彩色圆环';
  if(ai.action==='zoom')return `调至 ${zoomLabel(ai.target.zoom)}，让取景范围吻合`;
  if(ai.action==='calibrating')return '保持一下，正在确认取景中心';
  if(ai.action==='filtering')return '正在比较滤镜效果，可直接拍摄';
  if(ai.action==='filter-offline')return '构图已就绪，等待网络恢复后推荐滤镜';
  if(ai.action==='pose')return '肩膀稍放松，头部轻轻侧转';
  return '保持一下，正在确认构图';
}
// Reusable view geometry: the same values drive the image, overlays and saved pixels.
function photoBox(){const w=app.clientWidth,h=$('.viewfinder',app)?.clientHeight||526,r=ratioNumber(ratio());const pw=Math.min(w,h*r),ph=pw/r;return {x:(w-pw)/2,y:(h-ph)/2,w:pw,h:ph};}
function transformedSubject(subject){
  const aspect=ratioNumber(ratio());
  const frame=frameTransform(cam,env);
  const scaleX=Math.max(1,.75/aspect)*frame.scale;
  const scaleY=Math.max(1,aspect/.75)*frame.scale;
  const dx=(cam.front ? .5-subject.x : subject.x-.5)*scaleX,dy=(subject.y-.5)*scaleY;
  const radians=env.roll*Math.PI/180,cos=Math.cos(radians),sin=Math.sin(radians);
  const w=subject.w*scaleX,h=subject.h*scaleY;
  return {
    x:.5+frame.x+dx*cos-dy*sin/aspect, y:.5+frame.y+dx*sin*aspect+dy*cos,
    w:Math.abs(w*cos)+Math.abs(h*sin/aspect), h:Math.abs(w*sin*aspect)+Math.abs(h*cos)
  };
}
function boxStyle(s){return `left:${(s.x-s.w/2)*100}%;top:${(s.y-s.h/2)*100}%;width:${s.w*100}%;height:${s.h*100}%`;}
function guidesMarkup(){
  let html='';const valid=activeTarget();
  if(prefs.grid||ai.phase==='basic')html+=`<div class="grid-lines" aria-label="九宫格">${corners}</div>`;
  if(ai.phase==='analyzing'&&ai.subject){
    const subject=transformedSubject(ai.subject);
    html+=`<div class="subject-frame" aria-label="已识别${esc(ai.subject.name)}" style="${boxStyle(subject)}">${corners}</div>`;
  }
  if(valid&&ai.action==='pose')html+='<div class="pose-line" aria-label="肩线引导"></div><div class="pose-point" aria-label="头部提示"></div>';
  return html;
}
const DIAL_ANGLE_PER_LOG_ZOOM = .473;
const DIAL_APEX = 2;
const DIAL_TICK_INSET = 3.5;
// Equal ratios occupy equal angles, so the same scale works from wide to telephoto.
const angleForZoom = value => DIAL_ANGLE_PER_LOG_ZOOM*Math.log(value);
const zoomForAngle = angle => Math.exp(angle/DIAL_ANGLE_PER_LOG_ZOOM);

function dialRadius(width,height){
  const rise=Math.max(1,height-DIAL_APEX);
  return (width**2/4+rise**2)/(2*rise);
}

function zoomPresets(){
  const [min,max]=zoomLimits();
  const outer=Math.min(max,10);
  return [...new Set([min,1,2,5,outer])].filter(value=>value>=min&&value<=outer);
}
function zoomDialStops(){
  const [min,max]=zoomLimits();
  return [...new Set([...zoomPresets(),30,60,max])].filter(value=>value>=min&&value<=max).sort((a,b)=>a-b);
}

function zoomDeckMarkup(){
  return '<div class="zoom-deck-slot" hidden></div>';
}

function zoomMarkup(){
  const [min,max]=zoomLimits();
  if(min===max)return `<div class="zoom-overlay"><span class="fixed-zoom">${zoomLabel(cam.zoom)}</span></div>`;
  const presets=zoomPresets();
  return `<div class="zoom-overlay">
    <div class="zoom-control">
      <div class="zoom-dial" role="slider" id="zoom-dial" tabindex="0" aria-label="变焦滚轮" aria-valuemin="${min}" aria-valuemax="${max}" hidden>
        <canvas class="dial-surface" aria-hidden="true"></canvas><span class="dial-readout" aria-hidden="true"></span>
      </div>
      <div class="zoom-presets" style="--preset-count:${presets.length}" role="group" aria-label="快捷倍率，点当前倍率或上滑展开变焦滚轮">
        ${presets.map(value=>`<button class="preset" data-zoom-preset="${value}" aria-controls="zoom-dial">${zoomLabel(value)}</button>`).join('')}
      </div>
    </div>
  </div>`;
}

function drawZoomDial(canvas, target){
  const width=canvas.clientWidth,height=canvas.clientHeight;
  if(!width||!height)return;
  const pixels=clamp(devicePixelRatio,2,3), unit=width/390;
  const frame=[width,height,pixels,cam.zoom,target].join('/');
  if(canvas.dataset.frame===frame)return;
  const ctx=canvas.getContext('2d');
  if(!ctx)return;
  canvas.dataset.frame=frame;
  const bitmapWidth=Math.round(width*pixels), bitmapHeight=Math.round(height*pixels);
  if(canvas.width!==bitmapWidth||canvas.height!==bitmapHeight){
    canvas.width=bitmapWidth;
    canvas.height=bitmapHeight;
  }
  ctx.setTransform(pixels,0,0,pixels,0,0);
  ctx.clearRect(0,0,width,height);

  const centerX=width/2, radius=dialRadius(width,height), centerY=radius+DIAL_APEX;
  const track=radius-DIAL_TICK_INSET*unit, tickLength=15.4*unit;
  const point=(distance,angle)=>[centerX+Math.sin(angle)*distance,centerY-Math.cos(angle)*distance];
  // The glass and the engraved scale use the same circular edge.
  canvas.parentElement.style.setProperty('--dial-clip',`circle(${radius}px at 50% ${centerY}px)`);
  const arcStroke=(distance,weight,color)=>{
    ctx.beginPath();
    ctx.arc(centerX,centerY,distance,-Math.PI,0);
    ctx.strokeStyle=color;
    ctx.lineWidth=weight;
    ctx.stroke();
  };
  const centerAngle=angleForZoom(cam.zoom), angleAt=value=>angleForZoom(value)-centerAngle;
  const bandX=value=>point(track,clamp(angleAt(value),-Math.PI/2,Math.PI/2))[0];
  const band=ctx.createLinearGradient(bandX(2),0,bandX(8),0);
  band.addColorStop(0,'rgba(213,212,208,.04)');
  band.addColorStop(1,'rgba(213,212,208,.29)');
  arcStroke(radius-unit,2*unit,'rgba(44,41,38,.60)');
  arcStroke(track-tickLength/2,tickLength+unit,band);

  const [min,max]=zoomLimits(), stops=zoomDialStops();
  const accent=getComputedStyle(canvas).getPropertyValue('--zoom-accent').trim()||'#ffc247';
  const viewAngle=Math.acos(clamp((centerY-height)/radius,-1,1));
  const drawTick=(angle,color,weight)=>{
    ctx.beginPath();
    ctx.moveTo(...point(track,angle));
    ctx.lineTo(...point(track-tickLength,angle));
    ctx.strokeStyle=color;
    ctx.lineWidth=weight*unit;
    ctx.stroke();
  };
  ctx.lineCap='round';
  for(let tenth=Math.round(min*10);tenth<Math.min(100,Math.round(max*10));tenth++){
    const value=tenth/10, angle=angleAt(value);
    if(stops.includes(value)||Math.abs(angle)>viewAngle)continue;
    const pitch=(angleForZoom(value+.1)-angleForZoom(value))*track/unit;
    const focalMark=tenth===12||tenth===15;
    const weight=focalMark?1.55:clamp(pitch*.48,.46,1.6);
    const opacity=focalMark ? .93 : clamp(.20+pitch*.065,.23,.53);
    drawTick(angle,`rgba(244,242,237,${opacity})`,weight);
  }
  // The unnumbered rim continues past the last engraved lens stop.
  const rimEnd=max===60?100:max;
  for(let value=15;value<=rimEnd;value+=5){
    const angle=angleAt(value);
    if(stops.includes(value)||Math.abs(angle)>viewAngle)continue;
    const opacity=value<=max ? .96 : clamp(1-(value-max)/95-(cam.zoom/max)**4*.55,.16,.90);
    drawTick(angle,`rgba(255,255,253,${opacity})`,1.55);
  }
  ctx.font=`${12.5*unit}px Arial, sans-serif`;
  ctx.textAlign='center';
  ctx.textBaseline='middle';
  for(const value of stops){
    const angle=angleAt(value);
    if(Math.abs(angle)>viewAngle)continue;
    if(Math.abs(angle)*track>unit)drawTick(angle,'#fffefa',1.7);
    const labelRadius=Math.max(track-32*unit,(centerY-height+10*unit)/Math.cos(angle));
    if(labelRadius>track-23*unit)continue;
    const [x,y]=point(labelRadius,angle);
    if(Math.abs(x-centerX)<26*unit||x<12*unit||x>width-12*unit)continue;
    ctx.save();
    ctx.translate(x,y);
    ctx.rotate(angle);
    ctx.fillStyle='#fffefa';
    ctx.fillText(String(value),0,0);
    if(value===5&&y+14*unit<height){
      ctx.font=`${7*unit}px Arial, sans-serif`;
      ctx.fillStyle='rgba(248,246,241,.70)';
      ctx.fillText('115mm',0,10.5*unit);
    }
    ctx.restore();
  }
  if(target!==null){
    const angle=angleAt(target);
    if(Math.abs(angle)>.035&&Math.abs(angle)<viewAngle){
      ctx.beginPath();
      ctx.arc(...point(track-tickLength-6*unit,angle),2*unit,0,2*Math.PI);
      ctx.fillStyle=accent;
      ctx.fill();
    }
  }
  drawTick(0,accent,2.1);
}

function syncZoom(){
  const control=$('.zoom-control',app);
  if(!control)return;
  const dial=$('.zoom-dial',control), presetsRow=$('.zoom-presets',app), slot=$('.zoom-deck-slot',app);
  const open=ui.zoomOpen;
  control.closest('.viewfinder').classList.toggle('wheel-open',open);
  dial.hidden=!open;
  if(slot){
    slot.hidden=!open;
    const destination=open?slot:control;
    if(presetsRow.parentElement!==destination)destination.append(presetsRow);
  }
  presetsRow.setAttribute('aria-label',open?'滚轮快捷倍率':'快捷倍率，点当前倍率或上滑展开变焦滚轮');
  const label=zoomLabel(cam.zoom), presets=zoomPresets();
  const nearest=presets.reduce((a,b)=>Math.abs(Math.log(a/cam.zoom))<=Math.abs(Math.log(b/cam.zoom))?a:b);
  for(const preset of $$('.preset',presetsRow)){
    const value=Number(preset.dataset.zoomPreset);
    const selected=open?value===cam.zoom:value===nearest;
    preset.textContent=!open&&selected?label:String(value);
    preset.setAttribute('aria-pressed',String(selected));
    const description=!open&&selected?'当前倍率 '+label+'，展开变焦滚轮':'切换到 '+zoomLabel(value);
    preset.setAttribute('aria-label',description);
    preset.title=description;
  }
  const target=activeTarget()&&(ai.mode==='device'||ai.action==='zoom')?ai.target.zoom:null;
  if(ui.zoomOpen){
    dial.setAttribute('aria-valuenow',cam.zoom);
    dial.setAttribute('aria-valuetext',label);
    $('.dial-readout',dial).textContent=label;
    drawZoomDial($('.dial-surface',dial),target);
  }
}

function setZoomOpen(open){
  const dial=$('.zoom-dial',app);
  if(ui.sheets.length||(open&&!dial))return;
  if(ui.zoomOpen===open)return;
  const active=document.activeElement;
  const restore=!open&&(active===dial||active?.closest('.zoom-deck-slot'));
  const focusDial=open&&active?.matches('[data-zoom-preset]');
  ui.zoomOpen=open;
  syncPreview();
  if(focusDial)dial.focus({preventScroll:true});
  if(restore)$('.zoom-presets [aria-pressed="true"]',app)?.focus({preventScroll:true});
}

const CAMERA_RULERS={
  ev:{label:'曝光补偿',min:-4,max:4,step:.1,markStep:1/3,resetAction:'reset-exposure'},
  beauty:{label:'美颜强度',min:0,max:100,step:1,markStep:5,resetAction:'reset-beauty'},
  strength:{label:'滤镜强度',min:0,max:100,step:1,markStep:5}
};
const rulerReadout=(key,value)=>key==='ev'&&value!==0?signed(value):String(value);

function cameraRulerMarkup(){
  const key=ui.adjust==='filters'?'strength':ui.adjust;
  const spec=CAMERA_RULERS[key];
  if(!spec)return '';
  const value=cam[key],ticks=[],labels=[];
  for(let position=Math.round(spec.min/spec.markStep);position<=Math.round(spec.max/spec.markStep);position++){
    const major=key==='ev'?position%6===0:position%4===0;
    ticks.push(`<i class="ruler-tick${major?' major':''}" style="--mark:${position}"></i>`);
    if(key==='ev'&&major)labels.push(`<span style="--mark:${position}">${rulerReadout(key,position*spec.markStep)}</span>`);
  }
  return `<div class="camera-ruler ${key}-ruler" ${key==='strength'&&cam.filter==='原片'?'hidden':''}>
    <div class="ruler-input" data-camera-ruler="${key}" role="slider" tabindex="0" aria-label="${spec.label}" aria-valuemin="${spec.min}" aria-valuemax="${spec.max}" aria-valuenow="${value}" aria-valuetext="${rulerReadout(key,value)}${key==='ev'?' EV':'%'}" style="--ruler-offset:${-value/spec.markStep}">
      <div class="ruler-window" aria-hidden="true"><div class="ruler-labels"><div class="ruler-tape">${labels.join('')}</div></div><div class="ruler-tape">${ticks.join('')}</div></div>
      <span class="ruler-readout" aria-hidden="true">${rulerReadout(key,value)}</span><i class="ruler-index" aria-hidden="true"></i>
    </div>
    ${spec.resetAction?`<button class="ruler-reset" data-action="${spec.resetAction}" aria-label="重置${spec.label}" title="重置${spec.label}" ${value===0?'disabled':''}><svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M4.3 12a8 8 0 1 1 3.8 6.8" stroke="currentColor" stroke-width="2" stroke-linecap="round"/><path d="m1.1 11.2 3.4 4.3 3.2-4.3z" fill="currentColor"/></svg></button>`:''}
  </div>`;
}

function syncCameraRuler(){
  const slider=$('[data-camera-ruler]',app);
  if(!slider)return;
  const key=slider.dataset.cameraRuler,value=cam[key],text=rulerReadout(key,value);
  slider.parentElement.hidden=key==='strength'&&cam.filter==='原片';
  slider.style.setProperty('--ruler-offset',-value/CAMERA_RULERS[key].markStep);
  slider.setAttribute('aria-valuenow',String(value));
  slider.setAttribute('aria-valuetext',text+(key==='ev'?' EV':'%'));
  $('.ruler-readout',slider).textContent=text;
  const reset=$('.ruler-reset',slider.parentElement);
  if(reset)reset.disabled=value===0;
}

function setCameraRulerValue(key,value){
  if(busy()||ui.sheets.length||!(ui.adjust===key||ui.adjust==='filters'&&key==='strength'))return;
  const spec=CAMERA_RULERS[key];
  const next=Number((Math.round(clamp(value,spec.min,spec.max)/spec.step)*spec.step).toFixed(1));
  if(next===cam[key])return;
  cam[key]=next;
  if(key==='ev'){
    const label=$('[data-parameter="ev"] strong',app);
    if(label)label.textContent=parameterText('ev');
  }
  syncCameraRuler();
  syncPreview();
  if(aiFilmOpen()&&!matchMedia('(prefers-reduced-motion: reduce)').matches){
    const before=$('.film-before',app),boundary=$('.film-boundary',app);
    before.getAnimations().forEach(animation=>animation.cancel());
    boundary.getAnimations().forEach(animation=>animation.cancel());
    before.animate([{clipPath:'inset(0 0 0 0)'},{clipPath:getComputedStyle(before).clipPath}],{duration:420,easing:'ease-out'});
    boundary.animate([{left:'100%'},{left:getComputedStyle(boundary).left}],{duration:420,easing:'ease-out'});
  }
}

const PARAMETERS={
  blur:{name:'背景虚化',values:[1.4,1.8,2,2.8,4,5.6,8,11,16],initial:4},
  iso:{name:'感光度 ISO',values:['50','100','200','400','800','1600','3200'],initial:'400',auto:true},
  shutter:{name:'快门速度',values:['1/8000','1/4000','1/2000','1/1000','1/500','1/250','1/125','1/60','1/30','1/15','1/4','1s','2s'],initial:'1/125',auto:true},
  wb:{name:'白平衡',values:Array.from({length:61},(_,i)=>(2000+i*100)+'K'),initial:'5000K',auto:true},
  mf:{name:'手动对焦',values:Array.from({length:101},(_,i)=>i),initial:50,auto:true}
};
const parameterText = k => cam[k]==='自动'?'自动':k==='blur'?'f / '+cam[k]:k==='ev'?signed(cam[k]):k==='mf'?cam[k]+'%':cam[k];
function parameterMarkup(){const p=PARAMETERS[ui.adjust];if(!p)return '';const value=cam[ui.adjust]==='自动'?(manual[ui.adjust]??p.initial):cam[ui.adjust],index=Math.max(0,p.values.map(String).indexOf(String(value)));return `<section class="precision-panel" aria-label="${p.name}调节"><header><h2>${p.name}</h2>${ib('close-adjust','完成调节','check')}</header><div class="parameter-value"><output data-param-output>${parameterText(ui.adjust)}</output>${button(p.auto?'param-auto':'param-reset',p.auto?'自动':'还原',cam[ui.adjust]==='自动'?'active':'')}</div><input type="range" aria-label="${p.name}" data-range="parameter" min="0" max="${p.values.length-1}" step="1" value="${index}" aria-valuetext="${parameterText(ui.adjust)}"><div class="parameter-ends"><span>${p.values[0]}</span><span>${p.values.at(-1)}</span></div></section>`;}
function cameraIcon(name, slashed=false){
  return `<svg class="camera-icon" viewBox="0 0 24 24" aria-hidden="true" focusable="false"><use href="assets/camera-controls.svg?v=20261121-hdr-wordmark#${name}"></use>${slashed?'<path class="slash-edge" d="m3 3 18 18"/><path d="m3 3 18 18"/>':''}</svg>`;
}
function cameraButton(action,label,glyph,{selected=false,disabled=false,slashed=false,extra=''}={}){
  return `<button class="camera-button ${extra} ${selected?'selected':''}" data-action="${action}" aria-label="${esc(label)}" title="${esc(label)}" ${disabled?'disabled':''}>${cameraIcon(glyph,slashed)}</button>`;
}
function cameraFilterMarkup(){
  const options=FILTERS.map(name=>{
    const {label=name,family}=FILTER_LOOKS[name],selected=name===cam.filter;
    const ribbon=family?`<span class="film-ribbon" data-family="${family}">${family}</span>`:'';
    return `<button class="film-option" data-filter="${name}" aria-label="${label}" aria-pressed="${selected}" tabindex="${selected?0:-1}">
      <span class="film-thumb"><img alt="" draggable="false" src="${scene().src}" style="filter:${cssFilter(name,100,0)}">${ribbon}</span>
      <span class="film-name">${label}</span></button>`;
  }).join('');
  return `<section class="camera-films" aria-label="相机滤镜"><h2>${aiFilmOpen()?`胶卷对比 ${ib('close-adjust','完成胶卷对比','check')}`:'滤镜'}</h2><div class="film-reel" role="group" aria-label="选择滤镜">${options}</div></section>`;
}
function centerCameraFilter(button){
  const reel=button.parentElement;
  reel.scrollLeft=button.offsetLeft+(button.offsetWidth-reel.clientWidth)/2;
}
function selectCameraFilter(button,center=false){
  const reel=button.parentElement;
  if(!reel.isConnected||ui.adjust!=='filters')return;
  if(center)centerCameraFilter(button);
  const name=button.dataset.filter;
  if(cam.filter===name)return;
  cam.filter=name;
  for(const option of reel.children){
    const selected=option===button;
    option.setAttribute('aria-pressed',String(selected));
    option.tabIndex=selected?0:-1;
  }
  syncCameraRuler();
  syncPreview();
}
function cameraFilterSample(width){
  const sample=document.createElement('canvas');
  sample.width=width;
  sample.height=Math.round(sample.width/ratioNumber(ratio()));
  return renderFrame(sample,{cam:{...cam,filter:'原片'},env},true)
    ? sample.toDataURL('image/jpeg',.86) : scene().src;
}
function mountCameraFilters(){
  const reel=$('.film-reel',app);
  if(!reel)return;
  const options=[...reel.children],active=()=>options.find(o=>o.dataset.filter===cam.filter);
  const nearest=()=>{
    const middle=reel.scrollLeft+reel.clientWidth/2;
    const distance=o=>Math.abs(o.offsetLeft+o.offsetWidth/2-middle);
    return options.reduce((a,b)=>distance(a)<=distance(b)?a:b);
  };
  centerCameraFilter(active());
  // Each sample uses this lens and framing, then displays its own look at full strength.
  const src=cameraFilterSample(128);
  options.forEach(option=>$('img',option).src=src);
  reel.addEventListener('scroll',()=>selectCameraFilter(nearest()),{passive:true});
  reel.addEventListener('keydown',event=>{
    if(!['ArrowLeft','ArrowRight','Home','End'].includes(event.key))return;
    event.preventDefault();
    let index=options.indexOf(active());
    if(event.key==='Home')index=0;
    else if(event.key==='End')index=options.length-1;
    else index=clamp(index+(event.key==='ArrowLeft'?-1:1),0,options.length-1);
    selectCameraFilter(options[index],true);
    options[index].focus({preventScroll:true});
  });

  // Native scroll and snap handle touch and trackpads. Add drag-to-scroll for a mouse.
  let drag=null,skipClick=false;
  reel.addEventListener('pointerdown',event=>{
    skipClick=false;
    if(event.pointerType!=='mouse'||event.button!==0)return;
    drag={x:event.clientX,start:reel.scrollLeft,scale:reel.clientWidth/reel.getBoundingClientRect().width,moved:false};
    (event.target.closest('button')||reel).setPointerCapture(event.pointerId);
  });
  reel.addEventListener('pointermove',event=>{
    if(!drag)return;
    const delta=(event.clientX-drag.x)*drag.scale;
    if(!drag.moved&&Math.abs(delta)<5)return;
    drag.moved=true;
    reel.classList.add('dragging');
    reel.scrollLeft=drag.start-delta;
  });
  function finishDrag(){
    if(drag?.moved){
      const target=nearest();
      skipClick=true;
      reel.classList.remove('dragging');
      selectCameraFilter(target,true);
    }
    drag=null;
  }
  reel.addEventListener('pointerup',finishDrag);
  reel.addEventListener('pointercancel',finishDrag);
  reel.addEventListener('click',event=>{if(skipClick&&event.detail)event.stopPropagation();});
}
window.addEventListener('resize',()=>{
  const active=$('.film-option[aria-pressed="true"]',app);
  if(active)centerCameraFilter(active);
});
function modeBarMarkup(block){
  const modes=MAIN_MODES.includes(cam.mode)?MAIN_MODES:[...MAIN_MODES,cam.mode];
  return `<nav class="mode-bar" aria-label="拍摄模式" style="--mode-index:${modes.indexOf(cam.mode)}">
    <div class="mode-track">${modes.map(m=>{
      const active=m===cam.mode;
      return `<button data-mode="${m}" class="${active?'active':''}" aria-label="${modeLabel(m)}${active?'，展开更多模式':''}" aria-pressed="${active}" ${active?'aria-haspopup="dialog"':'tabindex="-1"'} ${block?'disabled':''}><span>${modeLabel(m)}</span></button>`;
    }).join('')}</div></nav>`;
}
function contextMarkup(){
  if(ui.capture==='recording')return `<span class="muted-copy">${cam.quality} · ${cam.mode==='慢动作'?cam.slowFps:cam.fps} FPS</span>${mode().pause?ib('pause-record',ui.recordPaused?'继续录制':'暂停录制',ui.recordPaused?'play':'pause'):''}${mode().snapshot?ib('snapshot','录制中拍照','camera'):''}`;
  if(busy())return '';
  if(cam.mode==='文档'&&ui.documentPages.length)return button('document-pages',`${ui.documentPages.length} 页`,'','images');
  if(cam.mode!=='专业')return '';
  const labels={iso:'ISO',shutter:'S',ev:'EV',wb:'WB',mf:'AF / MF'};
  return Object.entries(labels).map(([key,label])=>{
    const value=key==='ev'&&cam.iso!=='自动'&&cam.shutter!=='自动'?'测光':parameterText(key);
    return `<button data-parameter="${key}"><small>${label}</small><strong>${value}</strong></button>`;
  }).join('');
}
const HDR_LABELS={'关':'关闭','自动':'自动','开':'开启'};
const FLASH_GLYPHS={'关':'flash-off','自动':'flash-auto','开':'flash-on','常亮':'flash-torch'};
function hdrWordmark(value){
  return `<span class="hdr-mark${value==='关'?' is-off':''}" aria-hidden="true">HDR${value==='自动'?'<small>A</small>':''}</span>`;
}
function cameraToolbarMarkup(){
  const key=ui.toolbarOption;
  if(key){
    const {name,values}=OPTIONS[key];
    const buttons=values.map(value=>{
      const label=name+'：'+(key==='hdr'?HDR_LABELS[value]:value);
      const mark=key==='hdr'?hdrWordmark(value):cameraIcon(FLASH_GLYPHS[value]);
      return `<button type="button" class="camera-top-option" data-toolbar-value="${value}" aria-label="${label}" title="${label}" aria-pressed="${cam[key]===value}">${mark}</button>`;
    });
    return `<header class="toolbar camera-option-strip" role="group" aria-label="${name}模式">${buttons.join('')}</header>`;
  }
  const block=busy(),toolsOpen=ui.sheets[0]==='tools';
  const flashAvailable=!['夜景','长曝光','全景'].includes(cam.mode);
  const flashState=isVideo()?(cam.torch?'开':'关'):cam.flash;
  const hdrAvailable=!isVideo()&&cam.mode!=='高像素';
  const hdrLabel='HDR：'+(hdrAvailable?HDR_LABELS[cam.hdr]:'当前模式不可用');
  return `<header class="toolbar" aria-label="相机工具栏">
      ${cameraButton('flash',`${isVideo()?'补光灯':'闪光灯'}：${flashState}`,FLASH_GLYPHS[isVideo()&&cam.torch?'常亮':flashState],{selected:flashState!=='关',disabled:!flashAvailable||(block&&ui.capture!=='recording')})}
      ${isVideo()?ib('audio',cam.audio?'关闭录音':'开启录音',cam.audio?'microphone':'microphone-slash',block):cameraButton('motion',`动态照片：${cam.motion?'开':'关'}`,'motion',{selected:cam.motion,slashed:!cam.motion,disabled:block||cam.mode!=='照片'})}
      <button class="camera-button tools-chevron" data-action="tools" aria-controls="camera-quick-tools" aria-expanded="${toolsOpen}" aria-haspopup="dialog" aria-label="${toolsOpen?'收起':'展开'}快捷设置" title="快捷设置" ${block?'disabled':''}>${cameraIcon('chevron')}</button>
      <button type="button" class="camera-button hdr-control${hdrAvailable&&cam.hdr!=='关'?' selected':''}" data-action="hdr" aria-label="${hdrLabel}" title="${hdrLabel}" ${block||!hdrAvailable?'disabled':''}>
        ${hdrWordmark(hdrAvailable?cam.hdr:null)}
      </button>
      <button class="color-style" data-action="color-style" aria-label="色彩风格：${cam.colorStyle}，点按切换" title="切换色彩风格" ${block?'disabled':''}><small>COLOR</small><strong>${cam.colorStyle}</strong></button>
    </header>`;
}
function openToolbarOption(key){
  ui.sheets=[];
  ui.sheetFocus=[];
  ui.zoomOpen=false;
  ui.adjust=null;
  ui.toolbarOption=key;
  render();
  $('.camera-top-option[aria-pressed="true"]',app).focus({preventScroll:true});
}
function closeToolbarOption(restoreFocus=true){
  const key=ui.toolbarOption;
  ui.toolbarOption=null;
  // Preserve the viewfinder and shutter nodes during an outside tap or gesture.
  $('.camera-option-strip',app).outerHTML=cameraToolbarMarkup();
  if(restoreFocus)$(`.toolbar [data-action="${key}"]`,app).focus({preventScroll:true});
}
function aiModePicker(){
  if(!ui.aiEntry)return '';
  const cloudIcon='<svg class="camera-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" aria-hidden="true"><path d="M6.8 18.3a4.6 4.6 0 0 1-.9-9.1 6.3 6.3 0 0 1 12.1.2 4.5 4.5 0 0 1-.4 8.9Z"/></svg>';
  return `<div class="ai-mode-picker" role="group" aria-label="选择 AI 模式">
    <button class="ai-mode-option" data-action="ai-device">${icon('device-mobile')}<span>端侧模式</span></button>
    <button class="ai-mode-option" data-action="ai-cloud">${cloudIcon}<span>云端模式</span></button>
  </div>`;
}
function cameraMarkup(){
  const block=busy(),recording=ui.capture==='recording',text=guideText(),last=library[0],hasAux=ai.enabled&&supported()&&!block;
  const toolsOpen=ui.sheets[0]==='tools',interval=ui.capture==='interval-burst';
  const duration=ui.capture==='exposure'?`${ui.remaining.toFixed(1)}s`:ui.capture==='pano'?`${Math.round(ui.progress)}%`:interval?`${ui.burstCount} / ${cam.intervalBurst}`:ui.capture==='burst'?`${ui.burstCount}`:'';
  const adjustLabel=ui.adjust==='filters'?'滤镜':CAMERA_RULERS[ui.adjust]?.label;
  const inlineAdjust=!block&&Boolean(adjustLabel);
  const footerTools=inlineAdjust?'':contextMarkup();
  const aiInterface=supported()&&(ui.aiEntry||ai.enabled);
  return `<div class="camera ${aiInterface?'ai-interface':''} ${aiFilmOpen()?'ai-film-open':''} ${toolsOpen?'tools-open':''}">
    ${cameraToolbarMarkup()}
    <div class="viewfinder ${isVideo()?'video-viewfinder':''} ${ui.zoomOpen?'wheel-open':''} ${ui.adjust?'adjusting':''}">
      <div class="photo-window" ${inlineAdjust?'inert':''}><img class="scene-image" src="${scene().src}" alt="${scene().title}" draggable="false"><div class="scene-hit" tabindex="0" role="button" aria-label="取景画面：${hasAux&&!ai.paused&&ai.phase!=='basic'?'点按选择拍摄主体':'点按对焦'}，长按锁定，拖动移动镜头"></div><div class="guidance-plane"></div><div class="live-composition" aria-hidden="true"><i class="guide-trail"></i><i class="guide-center"></i><i class="guide-outline"></i></div>${aiFilmOpen()?'<div class="film-before"><img class="scene-image" alt=""></div><i class="film-boundary"></i>':''}${cam.mode==='文档'?`<div class="doc-frame">${corners}</div>`:''}${cam.mode==='双景录像'?`<button class="dual-preview ${cam.dualLayout==='分屏'?'split':''}" data-action="swap-dual" aria-label="交换双景画面"><img src="assets/still-life.png" alt="副画面"><small>副画面</small></button>`:''}</div>
      ${text?`<div class="hint ${ai.phase==='ready'?'ready':''} ${recording?'recording':''} ${ui.recordPaused?'paused':''}" role="status">${ai.phase==='ready'&&!recording?icon('check'):''}${esc(text)}</div>`:''}
      ${aiFilmOpen()?`<input class="film-split-input" type="range" min="0" max="100" value="${ui.filmSplit??56}" aria-label="拖动比较原图与胶卷">`:''}
      ${hasAux&&!inlineAdjust?'<div class="ai-dock" role="group" aria-label="构图辅助" hidden></div>':''}
      ${aiModePicker()}
      ${pending.length?button('pending',`${pending.length} 张待保存`,'pending-badge'):''}
      ${hasAux&&ai.refId?`<button class="reference-peek ${ai.refOpen?'':'collapsed'}" data-action="reference-peek" aria-label="${ai.refOpen?'收起参考图':'展开参考图'}">${ai.refOpen?`<img src="${esc(selectedReference()?.src)}" alt="当前参考"><small>${ai.refPaused?'参考已暂停':'本次参考'}</small>`:icon('image')+'参考'+(ai.refPaused?' · 暂停':'')}</button>`:''}
      ${!block&&!ui.adjust?`<div class="finder-actions">
        ${cameraButton('adjust-ev','调节曝光补偿','exposure',{selected:cam.ev!==0,extra:'finder-exposure'})}
        ${mode().beauty?cameraButton('adjust-beauty',`美颜，当前 ${cam.beauty}%`,'portrait',{selected:cam.beauty>0,extra:'finder-beauty'}):''}
        ${supported()?`<button class="camera-button finder-ai ${aiInterface?'selected':''}" data-action="toggle-ai" aria-label="${aiInterface?'退出 AI 模式':'开启 AI 构图模式'}" aria-pressed="${Boolean(aiInterface)}">AI</button>`:''}
        ${cameraButton('filters','滤镜与画面效果','filters',{selected:cam.filter!=='原片',extra:'finder-filters'})}
      </div>`:''}
      ${footerTools?`<div class="context-tools${cam.mode==='专业'?' pro':''}${recording?' recording-controls':''}">${footerTools}</div>`:''}
      ${inlineAdjust?`<button class="dismiss-camera-adjustment" data-action="close-adjust" aria-label="完成${adjustLabel}调整，返回取景"></button>${ui.adjust==='filters'?cameraFilterMarkup():''}${ui.adjust==='beauty'?'<span class="beauty-heading">美颜</span>':''}`:
        (!block||recording)?(ui.adjust?parameterMarkup():zoomMarkup()):''}
      ${duration?`<div class="capture-progress" role="status"><span>${ui.capture==='exposure'?'保持稳定':ui.capture==='pano'?'向'+cam.panoDirection+'缓慢移动':interval?'定时连拍':'连拍中'}</span><strong>${duration}</strong>${ui.capture==='pano'?`<progress max="100" value="${ui.progress}"></progress>`:''}<small>${ui.capture==='exposure'?'再次点快门取消':ui.capture==='pano'?'再次点快门完成':interval?'再次点快门结束':'松开快门结束'}</small></div>`:''}
      ${ui.countdown?`<div class="countdown" role="status">${ui.countdown}</div>`:''}
    </div>
    <footer class="deck">${inlineAdjust?cameraRulerMarkup():modeBarMarkup(block)}${zoomDeckMarkup()}
    <div class="shutter-row"><button data-action="recent" class="thumbnail" aria-label="查看最近成片" ${block?'disabled':''}>${last?`<img src="${esc(last.thumbnail||last.src)}" alt="最近拍摄">`:icon('images')}</button><button data-action="capture" class="shutter ${isVideo()?'video':''} ${recording||interval||['exposure','pano'].includes(ui.capture)?'stop':''} ${ui.capture==='saving'?'busy':''} ${ui.countdown?'cancel':''}" aria-label="${ui.capture==='saving'?'正在保存':ui.countdown?'取消定时':ui.capture==='exposure'?'取消曝光':ui.capture==='pano'?'完成全景':interval?'结束定时连拍':recording?'结束录制':isVideo()?'开始录制':'拍照'}" ${ui.capture==='saving'?'disabled':''}></button>${cameraButton('flip','切换前后摄像头','flip',{disabled:block||!mode().front,extra:'flip-camera'})}</div></footer></div>`;
}

// One sheet stack provides consistent child-panel navigation and modal focus.
const OPTIONS={ratio:{name:'照片画幅',values:['3:4','1:1','9:16']},timer:{name:'倒计时',values:['关','3','5','10']},intervalBurst:{name:'定时连拍',values:['关','3','5']},flash:{name:'闪光灯',values:['关','自动','开','常亮']},hdr:{name:'HDR',values:Object.keys(HDR_LABELS)},resolution:{name:'照片像素',values:['12.5 MP','24 MP']},format:{name:'照片格式',values:['JPEG','PNG']},quality:{name:'视频画质',values:['1080P','4K']},fps:{name:'视频帧率',values:['24','30','60']},slowFps:{name:'慢动作帧率',values:['120','240']},speed:{name:'延时速度',values:['5×','10×','30×','60×']},night:{name:'夜景曝光',values:['自动','1s','3s','5s']},longTime:{name:'长曝光时长',values:['3s','5s','10s']},longStyle:{name:'长曝光效果',values:['车流','流水','光绘']},panoDirection:{name:'全景方向',values:['右','左']},dualLayout:{name:'双景布局',values:['画中画','分屏']},documentTone:{name:'文档色彩',values:['原色','灰度','黑白']},meter:{name:'测光方式',values:['矩阵','中央','点测光']},videoRatio:{name:'视频画幅',values:['9:16','16:9']},defaultRatio:{name:'默认照片画幅',values:['3:4','1:1','9:16']}};
const quickPaths={
  timer:'<circle cx="16" cy="18" r="10.8"/><path d="M12 3h8m-4 4V4m8.5 5.5 2-2"/>',
  intervalBurst:'<path d="M5 5h15v15H5zm4 19h15V9m-11 19h15V13"/>',
  watermark:'<rect x="6" y="3.5" width="20" height="25" rx="2.4"/><path d="M11 22h8"/>',
  macro:'<path d="M16 28c-7 0-11.5-6.2-10.6-15.5 4.2.3 8.4 2.6 10.6 6.3 2.2-3.7 6.4-6 10.6-6.3.9 9.3-3.6 15.5-10.6 15.5Zm-5.3-16.7A18.7 18.7 0 0 1 16 5a18.7 18.7 0 0 1 5.3 6.3M16 19v9"/>',
  settings:'<path d="M16 3.5 26.5 9.6v12.8L16 28.5 5.5 22.4V9.6Z"/><circle cx="16" cy="16" r="4"/>'
};
function quickSymbol(key, crossed=false){
  const slash=crossed?'<path d="m4 4 24 24" stroke="var(--slash-edge)" stroke-width="5.5"/><path d="m4 4 24 24"/>':'';
  return `<svg class="quick-symbol" viewBox="0 0 32 32" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${quickPaths[key]}${slash}</svg>`;
}
function quickTile(type,key,label,graphic,state='',active=false){
  const attrs=type==='toggle'?`role="switch" aria-checked="${active}"`:type==='option'?'aria-haspopup="dialog"':'';
  return `<button class="quick-tile${active?' is-active':''}" data-${type}="${key}" aria-label="${esc(label+(state?'，'+state:''))}" ${attrs}><span class="quick-face" aria-hidden="true">${graphic}</span><span>${label}</span></button>`;
}
function quickTools(){
  const opt=(key,label,value=cam[key],graphic=esc(value),active=false)=>quickTile('option',key,label,graphic,value,active);
  const sw=(key,label,on,graphic)=>quickTile('toggle',key,label,graphic,on?'已开启':'已关闭',on);
  const ratioTile=(key)=>opt(key,'画幅',cam[key],`<span class="quick-ratio">${cam[key]}</span>`);
  const timerTile=()=>opt('timer','倒计时',cam.timer==='关'?'关闭':cam.timer+' 秒',cam.timer==='关'?quickSymbol('timer',true):cam.timer+'s',cam.timer!=='关');
  const watermark=sw('watermark','水印',prefs.watermark,quickSymbol('watermark',!prefs.watermark));
  const grid=sw('grid','九宫格',prefs.grid,icon('grid-nine'));
  const settings=quickTile('action','settings','设置',quickSymbol('settings'));
  let tiles;
  if(cam.mode==='照片'){
    const shots=cam.intervalBurst;
    tiles=[quickTile('action','hdr','HDR',hdrWordmark(cam.hdr),HDR_LABELS[cam.hdr],cam.hdr!=='关'),
      opt('resolution','照片像素',cam.resolution,cam.resolution.replace(' MP','M')),ratioTile('ratio'),
      timerTile(),opt('intervalBurst','定时连拍',shots==='关'?'关闭':shots+' 张',shots==='关'?quickSymbol('intervalBurst',true):shots+'张',shots!=='关'),watermark,
      cam.front?sw('mirror','前置镜像',prefs.mirror,icon('arrows-left-right')):sw('macro','超级微距',cam.macro,quickSymbol('macro',!cam.macro)),settings];
  }else if(isVideo()){
    const rate=cam.mode==='延时摄影'?opt('speed','延时速度'):cam.mode==='慢动作'?opt('slowFps','采集帧率'):opt('fps','帧率');
    tiles=[opt('quality','视频画质'),rate,ratioTile('videoRatio'),sw('stabilize','防抖',cam.stabilize,icon('scan')),
      sw('audio','录音',cam.audio,icon(cam.audio?'microphone':'microphone-slash')),watermark,cam.mode==='双景录像'?opt('dualLayout','双景布局'):grid,settings];
  }else{
    const parameters={
      '人像':()=>[quickTile('parameter','blur','背景虚化','ƒ '+cam.blur),quickTile('parameter','beauty','美颜',cam.beauty+'%')],
      '专业':()=>[opt('meter','测光方式'),sw('histogram','直方图',cam.histogram,icon('sliders-horizontal')),sw('peaking','峰值对焦',cam.peaking,icon('crosshair'))],
      '文档':()=>[opt('documentTone','文档色彩')],
      '夜景':()=>[opt('night','曝光时长')],
      '全景':()=>[opt('panoDirection','扫描方向')],
      '长曝光':()=>[opt('longTime','曝光时长'),opt('longStyle','曝光效果')],
      '微距':()=>[quickTile('parameter','mf','对焦距离',icon('crosshair'))]
    };
    tiles=parameters[cam.mode]?.()||[opt('resolution','照片像素',cam.resolution,cam.resolution.replace(' MP','M'))];
    if(!['文档','全景'].includes(cam.mode))tiles.push(ratioTile('ratio'),timerTile());
    tiles.push(watermark,grid,settings);
  }
  return `<div class="quick-grid">${tiles.join('')}</div>`;
}
function toolRows(){
  if(ui.toolsTab==='画面')return row('九宫格',toggle('grid','九宫格',prefs.grid))+linkRow('adjust-ev','曝光补偿',signed(cam.ev),'sun')+(cam.mode==='专业'?row('直方图',toggle('histogram','直方图',cam.histogram))+row('峰值对焦',toggle('peaking','峰值对焦',cam.peaking)):linkRow('filters','滤镜',FILTER_LOOKS[cam.filter]?.label||cam.filter,'sliders-horizontal'));
  if(ui.toolsTab==='保存')return (isVideo()?row('录音',toggle('audio','录音',cam.audio))+row('视频容器','<span class="muted-copy">WebM</span>','示例画面生成的视频可在成片中播放'):setting('resolution','分辨率',cam.mode==='高像素'?'50 MP':cam.resolution)+setting('format','照片格式',cam.format)+(cam.mode==='专业'?row('RAW + JPEG',toggle('raw','RAW + JPEG',cam.raw),'仅模拟设备能力；示例导出使用 JPEG'):''))+row('水印',toggle('watermark','水印',prefs.watermark))+linkRow('settings','更多设置','记忆、保存与辅助使用','gear-six');
  let specific='';
  if(isVideo())specific=setting('quality','画质',cam.mode==='慢动作'?'1080P':cam.quality)+(cam.mode==='慢动作'?setting('slowFps','采集帧率',cam.slowFps+' FPS'):cam.mode==='延时摄影'?setting('speed','延时速度',cam.speed):setting('fps','帧率',cam.fps+' FPS'))+row('防抖',toggle('stabilize','防抖',cam.stabilize))+setting('videoRatio','画幅',cam.videoRatio);
  else if(cam.mode==='照片')specific=row('HDR',`<div role="group" aria-label="HDR模式">${choices('hdr',OPTIONS.hdr.values,cam.hdr,HDR_LABELS)}</div>`)+row('动态照片',toggle('motion','动态照片',cam.motion),'记录拍摄前后的短片段（状态演示）');
  else if(cam.mode==='人像')specific=linkRow('adjust-blur','背景虚化','f / '+cam.blur,'aperture')+linkRow('adjust-beauty','美颜',cam.beauty===0?'关闭':cam.beauty+'%','person-simple');
  else if(cam.mode==='夜景')specific=setting('night','曝光时长',cam.night);
  else if(cam.mode==='专业')specific=setting('meter','测光',cam.meter);
  else if(cam.mode==='全景')specific=setting('panoDirection','扫描方向',cam.panoDirection);
  else if(cam.mode==='长曝光')specific=setting('longTime','曝光时长',cam.longTime)+setting('longStyle','效果',cam.longStyle);
  else if(cam.mode==='文档')specific=setting('documentTone','文档色彩',cam.documentTone);
  else if(cam.mode==='高像素')specific=row('分辨率','<span class="muted-copy">50 MP</span>','高像素模式不使用动态照片');
  else specific=linkRow('adjust-mf','对焦距离',parameterText('mf'),'crosshair');
  return specific+(!isVideo()&&!['全景','文档'].includes(cam.mode)?setting('ratio','画幅',cam.ratio)+setting('timer','定时',cam.timer==='关'?'关闭':cam.timer+' 秒'):'');
}
function sheetContent(sheet){
  if(sheet==='document-unsaved')return ['保留这页文档吗？',`${button('confirm-document','校正并保留','primary-button')}${button('discard-document','放弃此页','outline-button')}${button('close-sheet','继续调整','text-button')}`];
  if(sheet==='remove-doc-page')return ['移除这页文档？',`<p class="sheet-note">只移除本次文档中的页面，不影响相册里已保存的图片。</p>${button('confirm-remove-doc','移除此页','outline-button')}${button('close-sheet','保留','primary-button')}`];
  if(sheet.startsWith('option:')){const key=sheet.slice(7),def=OPTIONS[key];if(!def)return ['选项',''];let values=def.values;if(key==='quality'&&['慢动作','双景录像'].includes(cam.mode))values=['1080P'];if(key==='fps'&&cam.quality==='4K')values=['24','30'];if(key==='resolution'&&cam.mode==='高像素')values=['50 MP'];const selected=key==='defaultRatio'?prefs.defaultRatio:cam[key];return [def.name,`<div class="choice-list">${values.map(v=>`<button data-option-value="${key}" data-value="${v}" aria-pressed="${v===selected}"><span>${key==='timer'&&v!=='关'?v+' 秒':key==='intervalBurst'&&v!=='关'?v+' 张':v}</span>${v===selected?icon('check'):''}</button>`).join('')}</div>${key==='intervalBurst'?'<p class="sheet-note">每隔 2 秒拍摄一张，再次轻点快门可提前结束。</p>':key==='resolution'?'<p class="sheet-note">示例图按所选档位缩小导出。</p>':key==='ratio'?'<p class="sheet-note">改变画幅后，会重新确认当前构图。</p>':key==='defaultRatio'?'<p class="sheet-note">用于下次打开相机，当前拍摄设置不变。</p>':''}`];}
  if(sheet==='tools')return ['快捷设置',quickTools()];
  if(sheet==='all-tools')return ['当前模式工具',`<nav class="sheet-tabs" aria-label="工具分类">${['常用','画面','保存'].map(t=>`<button data-tools-tab="${t}" class="${ui.toolsTab===t?'active':''}">${t}</button>`).join('')}</nav>${toolRows()}`];
  if(sheet==='more')return ['拍摄模式',`<div class="mode-grid">${[...MAIN_MODES,...EXTRA_MODES].map(m=>`<button data-mode="${m}" class="${cam.mode===m?'active':''}">${icon(MODES[m].icon)}<span>${modeLabel(m)}</span></button>`).join('')}</div>`];
  if(sheet==='help')return ['读懂构图指引',`<div class="help-legend"><strong>点选拍摄主体</strong><p>选好 AI 模式后，点画面中的人物或物体。识别成功后会给出构图指引，再点其他物体即可更换主体。</p></div><div class="help-legend"><strong>白点与彩环：移动镜头</strong><p>拖动取景画面，让彩环靠近中央白点。虚线越短，表示离建议位置越近。</p></div><div class="help-legend"><strong>彩色取景框：确认范围</strong><p>到达建议位置后，彩色取景框会标出建议范围。在下方点选建议倍率，即可预览实际取景。</p></div><div class="help-legend"><strong>AI 滤镜推荐</strong><p>对齐后可点胶片卡预览当前取景，或选原图直接拍摄。拍完还能在成片上比较滤镜。</p></div><div class="help-legend"><strong>由你决定何时拍摄</strong><p>辅助会检查位置、倍率和水平；不必等待对齐，也可以直接按快门。</p></div>${button('close-sheet','知道了','primary-button')}`];
  if(sheet==='save-error'){const p=pending[0];return ['有成片尚未保存',p?`<img class="save-preview" src="${esc(p.thumbnail||p.src)}" alt="待保存成片"><p class="sheet-note">${pending.length} 项仍保留在本次会话中。关闭此面板不会丢弃它们。</p>${button('retry-save','重试保存','primary-button')}${button('close-sheet','稍后处理','outline-button')}${button('discard-dialog','放弃这张','text-button danger')}`:'<p class="sheet-note">所有成片均已保存。</p>'];}
  if(sheet==='discard')return ['放弃这张成片？',`<p class="sheet-note">这张尚未保存的成片将从本次会话移除。</p>${button('discard-pending','放弃这张','outline-button')}${button('close-sheet','继续保留','primary-button')}`];
  if(sheet==='unsaved')return ['保留这次修改吗？',`<p class="sheet-note">原片还在。你可以保存副本，或继续调整。</p>${button('save-edit','保存副本','primary-button')}${button('discard-edit','放弃修改','outline-button')}${button('close-sheet','继续编辑','text-button')}`];
  if(sheet==='preference-unsaved')return ['偏好尚未应用',`${button('apply-preferences','应用到本次拍摄','primary-button')}${button('discard-preferences','放弃修改','outline-button')}${button('close-sheet','继续调整','text-button')}`];
  if(sheet==='leave-capture')return [ui.capture==='recording'?'正在录像':'正在采集',`<p class="sheet-note">${ui.capture==='recording'?'结束后会保留已录制的片段。':'离开将结束本次采集。'}</p>${button('stop-and-leave',ui.capture==='recording'?'停止并保存':'结束本次采集','primary-button')}${button('close-sheet','继续拍摄','outline-button')}`];
  if(sheet==='delete')return ['删除这张成片？',`<p class="sheet-note">删除后可从相册的“最近删除”恢复。</p>${button('confirm-delete','删除','outline-button')}${button('close-sheet','保留','primary-button')}`];
  if(sheet==='share'){const p=picked();return ['分享成片',`<p class="sheet-note">${p?.type==='video'?'导出本次录制的 WebM 视频。':'下载当前成片，编辑副本会保留实际裁剪与画面调整。'}</p>${button('download','下载文件','primary-button','download-simple')}${navigator.share?button('native-share','系统分享','outline-button','share-network'):''}${button('close-sheet','返回成片','text-button')}`];}
  if(sheet==='info'){const p=picked();return ['成片信息',`<dl class="info-list">${Object.entries({'名称':p?.name,'时间':p?.time,'模式':p?.mode,'画幅':p?.ratio,'倍率':zoomLabel(p?.zoom||1),'格式':p?.format||'JPEG',...(p?.resolution?{'像素档位':p.resolution}:{}),'尺寸':p?.width?`${p.width} × ${p.height}`:'示例原图','曝光补偿':signed(p?.ev||0),...(p?.type==='video'?{'时长':fmt(p.duration)}:{}),...(p?.aiUsed?{'AI 辅助':p.aligned?'构图到位后拍摄':'由用户自主拍摄'}:{}),...(p?.parentId?{'来源':'保留原片的编辑副本'}:{})}).map(([k,v])=>`<div><dt>${k}</dt><dd>${esc(v)}</dd></div>`).join('')}</dl>`];}
  if(sheet==='feedback')return ['哪里还可以改进？',`<p class="sheet-note">可以选择一个原因，也可以跳过。不会影响继续拍摄。</p><div class="choice-list">${['方向不够清楚','取景不符合喜好','提示变化太快','主体识别不准'].map(t=>button('feedback-reason:'+t,t)).join('')}</div>${button('close-sheet','跳过','text-button')}`];
  if(sheet==='reset-settings')return ['恢复拍摄设置？',`<p class="sheet-note">恢复默认拍摄参数和操作偏好。不会删除照片、参考图或已保存的个人偏好。</p>${button('confirm-reset','恢复拍摄设置','primary-button')}${button('close-sheet','取消','text-button')}`];
  if(sheet==='permissions')return ['权限与数据说明',`<div class="help-legend"><strong>相机与麦克风</strong><p>当前使用示例画面，不请求设备权限。正式 App 将在首次拍摄、录音时分别请求。</p></div><div class="help-legend"><strong>参考图片</strong><p>只读取你主动选择的图片，在当前浏览器会话中使用。</p></div><div class="help-legend"><strong>本地设置</strong><p>操作偏好保存在此浏览器。成片、导入参考和实时目标不会自动上传；刷新后重置会话内容。</p></div>`];
  if(sheet==='compare-candidates'){const p=picked(),list=library.filter(q=>q.type==='photo'&&q.id!==p?.id);return ['选择要比较的照片',`<p class="sheet-note">优先选择同一拍摄组。比较不会自动删除照片。</p><div class="photo-grid">${list.map(q=>`<button class="photo-cell" data-compare-candidate="${q.id}" aria-label="与${q.name}比较"><img src="${esc(q.src)}" alt="${esc(q.name)}"><small class="cell-tag">${q.group===p?.group?'同组':'其他组'}</small></button>`).join('')}</div>${!list.length?'<p class="sheet-note">还没有其他照片，先多拍一张。</p>':''}`];}
  if(sheet==='empty-compare')return ['暂时没有可比较的照片',`<p class="sheet-note">拍摄或导入另一张照片后，可以在这里比较。</p>${button('close-sheet','知道了','primary-button')}`];
  if(sheet==='doc-export')return ['导出文档',`<p class="sheet-note">${ui.documentPages.length} 页文档。每页可单独保存为图片，也可导出为一份 PDF。</p>${button('export-pdf','导出 PDF','primary-button')}${button('save-doc-pages','保存页面图片','outline-button')}`];
  return ['提示',''];
}
function sheetMarkup(){
  if(!ui.sheets.length)return '';
  const name=ui.sheets.at(-1),[title,body]=sheetContent(name);
  if(name==='tools')return `<div class="overlay quick-overlay"><button class="scrim" data-action="close-sheet" tabindex="-1" aria-label="收起快捷设置"></button><section class="sheet quick-sheet" id="camera-quick-tools" role="dialog" aria-modal="true" aria-label="${title}" tabindex="-1"><div class="sheet-body">${body}</div><button class="quick-key-close" data-action="close-sheet">收起快捷设置</button></section></div>`;
  const quick=ui.sheets[0]==='tools';
  return `<div class="overlay${quick?' quick-overlay':''}"><button class="scrim" data-action="${quick?'tools':'close-sheet'}" tabindex="-1" aria-label="收起面板"></button><section class="sheet${quick?' quick-options':''}" role="dialog" aria-modal="true" aria-label="${title}" tabindex="-1"><div class="sheet-handle"></div><header class="sheet-header"><div class="header-start">${ui.sheets.length>1?ib('sheet-back','返回上一级','caret-left'):''}<h2>${title}</h2></div>${ib(quick?'tools':'close-sheet',quick?'收起快捷设置':'关闭面板','x')}</header><div class="sheet-body">${body}</div></section></div>`;
}
const header = (title, action='') => `<header class="page-header">${ib('back','返回','caret-left')}<h1>${title}</h1>${action||'<span class="spacer"></span>'}</header>`;
const empty = (title,copy,action='camera',label='去拍一张') => `<div class="empty-state">${icon('images')}<h2>${title}</h2><p>${copy}</p>${button(action,label,'outline-button')}</div>`;
function albumMarkup(){const list=ui.albumTab==='收藏'?library.filter(p=>p.favorite):ui.albumTab==='最近删除'?deleted:library;let content='';const groups=ui.albumTab==='拍摄组'?[...new Set(list.map(p=>p.group))]:[ui.albumTab==='最近删除'?'最近删除':'今天'];for(const group of groups){const items=ui.albumTab==='拍摄组'?list.filter(p=>p.group===group):list;content+=`<div class="album-label"><span>${group}</span><span>${items.length} 项</span></div><div class="photo-grid">${items.map(p=>`<button class="photo-cell" data-photo="${p.id}" aria-label="${ui.albumTab==='最近删除'?'恢复':'查看'}${esc(p.name)}"><img src="${esc(p.thumbnail||p.src)}" alt="${esc(p.name)}" loading="lazy">${p.favorite?'<img class="cell-heart" src="assets/icons/heart.svg" alt="已收藏">':''}${p.type==='video'?`<small class="cell-tag">${fmt(p.duration)}</small>`:p.burst?'<small class="cell-tag">连拍</small>':''}</button>`).join('')}</div>`;}
  return `<section class="full-page">${header('相册',ib('trash-view','最近删除','trash'))}<nav class="album-tabs">${['最近','拍摄组','收藏'].map(t=>`<button data-album-tab="${t}" class="${ui.albumTab===t?'active':''}">${t}</button>`).join('')}</nav><div class="page-body padded">${list.length?content:empty(ui.albumTab==='收藏'?'还没有收藏':ui.albumTab==='最近删除'?'没有已删除成片':'第一张，从这里开始',ui.albumTab==='收藏'?'在成片中点爱心，留下喜欢的画面。':'拍下的照片与视频会显示在这里。')}${ui.albumTab==='最近删除'?'<p class="sheet-note">点选可恢复；这些项目保留到本次体验结束。</p>':''}</div><footer class="page-footer">${button('camera','返回拍摄','outline-button','camera')}</footer></section>`;
}
function detailMarkup(){
  const photo=picked();
  if(!photo)return albumMarkup();
  const hasFilms=photo.filmSource&&!photo.parentId;
  if(!hasFilms)ui.reviewFilms=null;
  else if(ui.reviewFilms?.id!==photo.id){
    ui.reviewFilms={id:photo.id,selected:photo.filter,collapsed:false,saving:false};
  }
  const review=hasFilms?ui.reviewFilms:null;
  const changed=review&&review.selected!==photo.filter;
  const source=changed?photo.filmSource:photo.src;
  const filter=changed?cssFilter(review.selected,100,0):'none';
  const height=Math.min(app.clientHeight*(hasFilms ? .48 : .56),(app.clientWidth-32)/ratioNumber(photo.ratio));
  const media=photo.type==='video'
    ? `<video src="${esc(photo.src)}" poster="${esc(photo.thumbnail)}" controls playsinline preload="metadata" aria-label="成片视频"></video>`
    : `<img src="${esc(source)}" alt="${changed?'滤镜预览 · '+esc(review.selected):'当前成片'}" draggable="false" style="filter:${filter};transform:translate(${ui.detailPan.x}px,${ui.detailPan.y}px) scale(${ui.detailZoom})">`;
  const tray=review?aiFilmTrayMarkup({scene:photo.filmScene||photo.scene,mode:photo.mode,selected:review.selected,captureFilter:photo.filter,src:photo.filmThumb,collapsed:review.collapsed}):'';
  const actions=[['favorite',photo.favorite?'已收藏':'收藏','heart'],['edit','编辑','pencil-simple'],['compare','比较','images'],['share','分享','share-network'],['delete','删除','trash']];
  const tools=changed?'':`<div class="detail-actions">${actions.map(([action,title,img])=>`<button data-action="${action}" class="${action==='favorite'&&photo.favorite?'chosen':''}" ${action==='edit'&&photo.type==='video'?'disabled':''} aria-label="${title}">${icon(img)}<span>${title}</span></button>`).join('')}</div>`;
  const feedback=photo.aiUsed&&!changed?`<div class="feedback-row"><span>${photo.feedback?'已记录你的反馈':'这次构图有帮助吗？'}</span><div><button data-feedback="helpful" class="${photo.feedback==='helpful'?'selected':''}" aria-label="有帮助">${icon('thumbs-up')}</button><button data-feedback="unhelpful" class="${photo.feedback==='unhelpful'?'selected':''}" aria-label="没帮助">${icon('thumbs-down')}</button>${button('skip-feedback','跳过')}</div></div>`:'';
  const save=changed?`<button data-save-film-copy ${busy()||review.saving?'disabled':''}>保存副本</button>`:button('album','全部照片');
  return `<section class="full-page">${header(photo.name,ib('info','成片信息','info'))}<div class="page-body"><p class="detail-meta">${photo.time} · ${photo.ratio} · ${zoomLabel(photo.zoom||1)}</p><div class="detail-view" style="height:${height}px">${media}</div>${tray}${tools}${feedback}${photo.type==='video'?'<p class="detail-meta">片段可播放或下载 · 视频编辑暂未开放</p>':''}</div><footer class="detail-footer">${save}${button('camera','继续拍摄')}</footer></section>`;
}

async function saveReviewFilm(){
  const photo=picked(),review=ui.reviewFilms;
  if(!photo?.filmSource||review?.id!==photo.id||review.saving||busy()||review.selected===photo.filter)return;
  const look=review.selected;
  const failed=pending.find(item=>item.filmCopy&&item.parentId===photo.id&&item.filter===look);
  if(failed)return saveItem(failed,true);
  const image=$('.detail-view img',app);
  review.saving=true;
  $('[data-save-film-copy]',app).disabled=true;
  try{
    await image.decode();
    if(ui.reviewFilms!==review||ui.page!=='detail'||picked()!==photo||review.selected!==look)return;
    const canvas=document.createElement('canvas');
    canvas.width=photo.width;canvas.height=photo.height;
    const ctx=canvas.getContext('2d');
    ctx.filter=cssFilter(look,100,0);
    ctx.drawImage(image,0,0,canvas.width,canvas.height);
    const format=photo.format==='PNG'?'image/png':'image/jpeg';
    const copy={...photo,id:nextId++,name:photo.name+' · '+(FILTER_LOOKS[look].label||look),parentId:photo.id,src:canvas.toDataURL(format,.91),filter:look,favorite:false,time:'刚刚',filmCopy:true};
    delete copy.filmSource;delete copy.filmThumb;
    saveItem(copy);
  }catch{toast('暂时无法保存这张滤镜副本，请重试');}
  finally{
    review.saving=false;
    const save=$('[data-save-film-copy]',app);
    if(save)save.disabled=busy();
  }
}

app.addEventListener('click',event=>{
  if(ui.page!=='detail'||ui.sheets.length||busy())return;
  const button=event.target.closest('button'),photo=picked(),review=ui.reviewFilms;
  if(!button||!photo?.filmSource||photo.parentId||review?.id!==photo.id)return;
  if(button.hasAttribute('data-save-film-copy'))return saveReviewFilm();
  if(button.dataset.action==='toggle-ai-films')review.collapsed=!review.collapsed;
  else if(Object.hasOwn(FILTER_LOOKS,button.dataset.aiFilter))review.selected=button.dataset.aiFilter;
  else return;
  render();
  const selector=button.dataset.aiFilter?`[data-ai-filter="${CSS.escape(review.selected)}"]`:'[data-action="toggle-ai-films"]';
  $(selector,app)?.focus({preventScroll:true});
});

function editorMarkup(){const e=ui.edit;if(!e)return detailMarkup();let controls='';if(ui.editTab==='裁剪')controls=choices('edit-ratio',['3:4','1:1','9:16','4:3'],e.ratio)+`<div class="button-pair">${button('rotate-edit','旋转 90°','outline-button','arrow-counter-clockwise')}${button('center-crop','居中裁剪','outline-button','crop')}</div><p class="edit-info">拖动画面调整裁切位置</p>`;if(ui.editTab==='调整')controls=range('edit-ev','曝光',-2,2,.1,e.ev)+range('edit-contrast','对比度',-40,40,1,e.contrast);if(ui.editTab==='滤镜')controls=`<div class="filter-list">${FILTERS.map(f=>`<button data-edit-filter="${f}" class="filter-item ${e.filter===f?'active':''}"><img src="${esc(picked()?.src)}" alt="${f}" style="filter:${cssFilter(f,100,0)}">${f}</button>`).join('')}</div>`;
  return `<section class="full-page">${header('编辑照片',button('save-edit',e.saving?'保存中':'保存副本','header-action','',e.saving))}<div class="page-body"><div class="editor-image" style="height:${Math.max(220,app.clientHeight-365)}px"><canvas id="edit-canvas" aria-label="编辑预览，拖动调整裁剪"></canvas></div><div class="editor-tools"><nav class="segmented">${['裁剪','调整','滤镜'].map(t=>`<button data-edit-tab="${t}" class="${ui.editTab===t?'active':''}">${t}</button>`).join('')}</nav>${controls}${button('reset-edit','重置本次修改','text-button')}</div></div></section>`;
}
function referencesMarkup(){return `<section class="full-page">${header('本次参考')}<div class="page-body padded"><p class="page-intro">借鉴画面里的留白和主体比例。<br>选好后，再应用到这次拍摄。</p><label class="outline-button" for="reference-file">${icon('plus')}从相册选择</label><input id="reference-file" type="file" accept="image/jpeg,image/png,image/webp" hidden><div class="reference-grid">${references.map(r=>`<button class="reference-card ${ui.refDraft===r.id?'selected':''}" data-reference="${r.id}" aria-pressed="${ui.refDraft===r.id}"><img src="${esc(r.src)}" alt="${esc(r.name)}">${ui.refDraft===r.id?`<span class="selected-tag">${icon('check')}</span>`:''}<strong>${esc(r.name)}</strong><small>${r.note||'本次导入'}</small></button>`).join('')}</div>${ai.refId?button('end-reference','结束当前参考','text-button'):''}</div><footer class="page-footer">${button('apply-reference','用于本次拍摄','primary-button','',!ui.refDraft)}</footer></section>`;}
function preferenceMarkup(){const p=ui.preferenceDraft||ai.preferences;return `<section class="full-page">${header('构图偏好')}<div class="page-body padded"><div class="page-intro"><h2>拍成你喜欢的样子。</h2>这些偏好影响取景建议，不改变照片滤镜。</div>${row('使用个人偏好',toggle('draftPrefs','使用个人偏好',p.use??ai.usePrefs))}<section class="preference-group"><h2>画面留白</h2>${choices('pref-space',['紧凑','适中','更多'],p.space)}</section><section class="preference-group"><h2>主体尺度</h2>${choices('pref-size',['环境','半身','近景'],p.size)}</section><section class="preference-group"><h2>主体位置</h2>${choices('pref-position',['自然','居中','靠右'],p.position)}<p>本次参考优先表达拍摄意图，偏好补充其他部分。现场可达性始终优先。</p></section>${button('save-preferences','保存为默认偏好','outline-button')}</div><footer class="page-footer">${button('apply-preferences','应用到本次拍摄','primary-button')}</footer></section>`;}
function compareMarkup(){const a=library.find(p=>p.id===ui.compareIds[0]),b=library.find(p=>p.id===ui.compareIds[1]);if(!a||!b)return detailMarkup();return `<section class="full-page">${header('比较照片',ib('compare-candidates','更换比较照片','images'))}<div class="page-body"><p class="detail-meta">${a.group===b.group?'同一拍摄组':'手动选择的两张照片'}</p><div class="compare-pair">${[a,b].map((p,i)=>`<button data-compare-choice="${p.id}" class="${ui.compareChoice===p.id?'selected':''}" aria-pressed="${ui.compareChoice===p.id}"><img src="${esc(p.src)}" alt="${i?'B':'A'}：${esc(p.name)}"><strong>${i?'B':'A'}</strong><small>${zoomLabel(p.zoom||1)} · ${p.filter||'原片'}</small></button>`).join('')}</div><p class="sheet-note" style="padding:20px">选一张更喜欢的画面加入收藏，两张原片都会保留。</p></div><footer class="page-footer">${button('keep-comparison','收藏所选照片','primary-button','',!ui.compareChoice)}${button('keep-both','都保留','outline-button')}${button('back','跳过','text-button')}</footer></section>`;}
function sessionAISettings(){
  if(!ai.enabled||!supported())return '';
  return row(ai.mode==='cloud'?'云端构图辅助':'端侧构图辅助',button('pause-ai',ai.paused?'继续':'暂停','value-button'))+
    row('姿势提示',toggle('pose','姿势提示',ai.pose,ai.subject?.kind!=='person'),'点选人物后可开启')+
    (ai.refId?row('当前参考',button('pause-reference',ai.refPaused?'恢复参考':'暂停参考','value-button'),selectedReference()?.name):'');
}
function settingsMarkup(){let body='';if(ui.settingsTab==='拍摄')body=linkRow('all-tools','当前模式工具',cam.mode+' · 取景与保存参数','sliders-horizontal')+setting('defaultRatio','默认照片画幅',prefs.defaultRatio)+row('记忆上次拍摄模式',toggle('rememberMode','记忆上次拍摄模式',prefs.rememberMode))+row('九宫格',toggle('grid','九宫格',prefs.grid))+row('前置照片镜像',toggle('mirror','前置照片镜像',prefs.mirror))+row('照片水印',toggle('watermark','照片水印',prefs.watermark));else if(ui.settingsTab==='操作')body=row('快门声音',toggle('sound','快门声音',prefs.sound))+row('触感反馈',toggle('haptic','触感反馈',prefs.haptic))+row('照片长按快门','<span class="muted-copy">连拍</span>','持续按住拍摄，松开结束')+linkRow('help','指引说明','推荐框、主体与线点','info');else body=sessionAISettings()+row('记忆 AI 开关',toggle('rememberAI','记忆 AI 开关',prefs.rememberAI),'上次使用过 AI 时，再次打开相机可直接选择模式')+linkRow('preferences','默认构图偏好',ai.usePrefs?'已启用':'未启用','heart')+linkRow('references','参考图片',`${references.length} 张可选参考`,'images')+linkRow('permissions','权限与数据说明','了解本原型如何使用数据','lock-key');return `<section class="full-page">${header('设置')}<div class="page-body padded"><nav class="segmented">${['拍摄','操作','AI 与数据'].map(t=>`<button data-settings-tab="${t}" class="${ui.settingsTab===t?'active':''}">${t}</button>`).join('')}</nav>${body}${button('reset-settings','恢复拍摄设置','text-button')}</div></section>`;}
function documentMarkup(){if(ui.page==='document-review')return `<section class="full-page">${header('调整文档边缘',button('confirm-document','保留此页','header-action'))}<div class="page-body"><p class="detail-meta">拖动四个角，贴合纸张边缘</p><div class="document-editor"><img src="${esc(ui.docDraft?.src||'assets/document-scene.png')}" alt="待校正文档"><div class="document-quad" style="inset:0;clip-path:polygon(${ui.docCorners.map(p=>`${p.x*100}% ${p.y*100}%`).join(',')})"></div>${ui.docCorners.map((p,i)=>`<button class="quad-handle" data-corner="${i}" aria-label="文档第 ${i+1} 个角" style="left:${p.x*100}%;top:${p.y*100}%"></button>`).join('')}</div>${button('retake-document','重新拍摄','text-button')}</div></section>`;return `<section class="full-page">${header('文档 · '+ui.documentPages.length+' 页')}<div class="page-body padded"><div class="photo-grid">${ui.documentPages.map((p,i)=>`<button class="photo-cell" data-doc-page="${i}" aria-label="删除第 ${i+1} 页"><img src="${p.src}" alt="第 ${i+1} 页"><small class="cell-tag">${i+1}</small></button>`).join('')}</div><p class="sheet-note">点选页面可移除。继续拍摄可添加下一页。</p></div><footer class="page-footer">${button('camera','继续添加','outline-button')}${button('doc-export','导出文档','primary-button','',!ui.documentPages.length)}</footer></section>`;}
function pageMarkup(){return ({camera:cameraMarkup,album:albumMarkup,detail:detailMarkup,editor:editorMarkup,references:referencesMarkup,preferences:preferenceMarkup,compare:compareMarkup,settings:settingsMarkup,'document-review':documentMarkup,'document-pages':documentMarkup}[ui.page]||cameraMarkup)();}

function focusKey(el){
  if(!el||!app.contains(el))return null;
  if(el.dataset.choice)return `[data-choice="${CSS.escape(el.dataset.choice)}"][data-value="${CSS.escape(el.dataset.value)}"]`;
  for(const key of ['action','toolbarValue','aiFilter','parameter','mode','toggle','range','option','toolsTab','settingsTab','editTab','optionValue','zoomPreset'])if(el.dataset?.[key]!==undefined)return `[data-${key.replace(/[A-Z]/g,m=>'-'+m.toLowerCase())}="${CSS.escape(el.dataset[key])}"]`;return el.getAttribute('aria-label')?`[aria-label="${CSS.escape(el.getAttribute('aria-label'))}"]`:null;}
function render(){
  if(ui.page!=='camera'||busy()||ui.sheets.length)ui.toolbarOption=null;
  if(ui.page!=='camera'||busy()||ui.sheets.length||ui.adjust||!supported())ui.aiEntry=null;
  const previousCamera=$('.camera',app);
  const focus=focusKey(document.activeElement),oldSheet=app.dataset.sheet,scrolls={};$$('.page-body,.sheet-body',app).forEach(el=>scrolls[el.className]=el.scrollTop);
  app.innerHTML=`<div class="surface" ${ui.sheets.length?'inert':''}>${pageMarkup()}</div>${sheetMarkup()}<div class="live-announcement" role="status" aria-live="polite"></div>`;
  const camera=$('.camera',app);
  if(camera){
    const assist=camera.classList.contains('ai-interface');
    if(previousCamera&&previousCamera.classList.contains('ai-interface')!==assist){
      camera.classList.add(assist?'ai-entering':'ai-leaving');
    }
    if(assist){
      for(const control of $$('.finder-actions button:not(.finder-ai), .zoom-overlay',camera))control.inert=true;
    }
  }
  app.dataset.sheet=ui.sheets.at(-1)||'';app.dataset.page=ui.page;
  $$('.page-body,.sheet-body',app).forEach(el=>{el.scrollTop=scrolls[el.className]||0;});
  if(ui.page==='camera')syncPreview();if(ui.page==='editor')renderEditCanvas();renderToast();renderChrome();fitWorkspace();mountCameraFilters();
  if(ui.sheets.length){const dialog=$('.sheet',app);if(oldSheet!==app.dataset.sheet)dialog?.focus({preventScroll:true});else if(focus)$(focus,dialog)?.focus({preventScroll:true});}
  else if(focus)$(focus,app)?.focus({preventScroll:true});
}
function syncLiveComposition(box){
  const overlay=$('.live-composition',app);
  const visible=activeTarget()&&!ui.adjust&&!ui.sheets.length&&!busy();
  const aligning=visible&&ai.action==='position';
  const framing=visible&&(['zoom','steady','calibrating','filtering','filter-offline'].includes(ai.action)||ai.phase==='ready');
  overlay.hidden=!aligning&&!framing;
  if(overlay.hidden)return;
  overlay.dataset.cue=aligning?'align':'frame';
  overlay.dataset.guideAction=ai.action||'';
  overlay.classList.toggle('confirmed',ai.phase==='ready');
  const metrics=guidanceMetrics(),outline=$('.guide-outline',overlay);
  if(aligning){
    const offsetX=clamp(metrics.dx*cam.zoom,-.4,.4)*box.w,offsetY=clamp(metrics.dy*cam.zoom,-.38,.38)*box.h;
    Object.assign(outline.style,{left:(box.w/2+offsetX)+'px',top:(box.h/2+offsetY)+'px',width:'8.2%',height:box.w*.082+'px'});
    Object.assign($('.guide-trail',overlay).style,{width:Math.max(0,Math.hypot(offsetX,offsetY)-box.w*.041)+'px',transform:`rotate(${Math.atan2(offsetY,offsetX)}rad)`});
  }else{
    const size=Math.min(1,cam.zoom/ai.target.zoom)*100+'%';
    Object.assign(outline.style,{left:'50%',top:'50%',width:size,height:size});
  }
}
function cameraFilmRecommendationVisible(){
  return ui.page==='camera'&&ai.phase==='ready'&&activeTarget()&&!busy()&&
    !ui.adjust&&!ui.zoomOpen&&!ui.sheets.length;
}
function aiFilterChoicesMarkup(sample){
  const candidates=aiFilmCandidates(filmSceneForSubject(env.scene,ai.subject?.kind),cam.mode);
  const names=new Set(['原片',...candidates,cam.filter]);
  const choices=Array.from(names,name=>{
    const original=name==='原片',recommended=name===candidates[0],label=original?'原图':name;
    const thumb=original?'<i class="ai-filter-original" aria-hidden="true"></i>':
      `<img class="ai-filter-thumb" src="${esc(sample)}" alt="" draggable="false" style="filter:${cssFilter(name,100,0)}">`;
    return `<button class="ai-filter-choice" data-ai-filter="${esc(name)}" aria-pressed="${cam.filter===name}" aria-label="${recommended?'推荐滤镜，':''}${esc(label)}">${thumb}<span>${esc(label)}</span></button>`;
  });
  return `<div class="ai-filter-options" role="group" aria-label="选择推荐滤镜">${choices.join('')}</div>`;
}
function syncAIDock(){
  const dock=$('.ai-dock',app);
  if(!dock)return;
  if(ui.adjust||ui.sheets.length||busy()){
    dock.hidden=true;
    return;
  }
  let state='',key='',markup='';
  if(ai.paused||ai.phase==='lost'){
    state=key=ai.paused?'paused':'retry';
    markup=ai.paused?button('pause-ai','继续构图','ai-dock-action'):
      button('reanalyze','重新识别','ai-dock-action')+button('basic','基础构图','ai-dock-action');
  }else if(activeTarget()&&ai.action==='zoom'){
    state='zoom';
    const label=zoomLabel(ai.target.zoom);
    key=state+'/'+label;
    markup=`<button class="ai-dock-action ai-zoom-recommendation" data-action="adopt-zoom" aria-label="采用推荐倍率 ${label}"><small>推荐</small><span>${label}</span></button>`;
  }else if(cameraFilmRecommendationVisible()){
    state='films';
    const sampleKey=JSON.stringify([env.scene,env.panX,env.panY,env.roll,cam.mode,ratio(),cam.zoom,
      cam.beauty,cam.blur,cam.ev,cam.flash,cam.hdr,cam.colorStyle,cam.macro,prefs.watermark,images.has(scene().src)]);
    if(dock.sampleKey!==sampleKey){
      dock.filmSample=cameraFilterSample(96);
      dock.sampleKey=sampleKey;
    }
    key=[state,sampleKey,ai.subject?.kind,cam.filter].join('/');
    if(key!==dock.renderKey)markup=aiFilterChoicesMarkup(dock.filmSample);
  }
  const focused=dock.contains(document.activeElement)?focusKey(document.activeElement):null;
  dock.hidden=!state;
  if(key===dock.renderKey)return;
  dock.dataset.state=state;
  dock.innerHTML=markup;
  dock.renderKey=key;
  if(focused)($(focused,dock)||$('.scene-hit',app))?.focus({preventScroll:true});
}
function aiFilmOpen(){return ui.page==='camera'&&ui.adjust==='filters'&&ai.enabled&&supported()&&!ai.paused&&!busy();}
function syncFilmBefore(image,box){
  const before=$('.film-before img',app),slider=$('.film-split-input',app);
  if(!before||!slider)return;
  const plain={...cam,filter:'原片'};
  if(cam.mode==='人像'&&images.has(scene().src)){
    const canvas=document.createElement('canvas');canvas.width=540;canvas.height=Math.round(540/ratioNumber(ratio()));
    renderFrame(canvas,{cam:plain,env},true);before.src=canvas.toDataURL('image/jpeg',.88);before.style.filter='none';
  }else{before.src=scene().src;before.style.filter=frameFilter(plain);}
  before.style.transform=image.style.transform;
  Object.assign(slider.style,{left:box.x+'px',top:box.y+'px',width:box.w+'px',height:box.h+'px'});
}
function syncPreview(){
  if(ui.page!=='camera')return;const box=photoBox(),win=$('.photo-window',app);if(!win)return;
  Object.assign(win.style,{left:box.x+'px',top:box.y+'px',width:box.w+'px',height:box.h+'px'});
  if(isVideo()){
    win.parentElement.style.setProperty('--video-frame-x',box.x+'px');
    win.parentElement.style.setProperty('--video-frame-y',box.y+'px');
  }
  const frame=frameTransform(cam,env);
  const image=$('.scene-image',app);image.style.transform=`translate(${frame.x*100}%,${frame.y*100}%) rotate(${env.roll}deg) scale(${frame.scale}) scaleX(${cam.front?-1:1})`;image.style.filter=frameFilter(cam)+(cam.mode==='文档'&&cam.documentTone!=='原色'?' grayscale(1)'+(cam.documentTone==='黑白'?' contrast(1.7)':''):'');
  if(cam.mode==='人像'&&images.has(scene().src)){const canvas=document.createElement('canvas');canvas.width=540;canvas.height=Math.round(540/ratioNumber(ratio()));renderFrame(canvas,null,true);image.src=canvas.toDataURL('image/jpeg',.88);image.style.transform='none';image.style.filter='none';}
  syncLiveComposition(box);
  syncAIDock();
  if(aiFilmOpen())syncFilmBefore(image,box);
  $('.guidance-plane',app).innerHTML=ui.adjust?'':guidesMarkup();
  const hint=$('.hint',app),text=guideText();
  if(text){
    const content=(ai.phase==='ready'&&!busy()?icon('check'):'')+esc(text);
    if(!hint)$('.viewfinder',app).insertAdjacentHTML('beforeend',`<div class="hint" role="status">${content}</div>`);
    else{
      hint.classList.toggle('ready',ai.phase==='ready');
      if(hint.textContent!==text)hint.innerHTML=content;
    }
  }else if(hint)hint.remove();
  syncZoom();
  drawProOverlays();
}

// Media results are real browser-generated files; acquisition remains a scene simulation.
function frameFilter(c){let ev=c.ev,extra=c.colorStyle==='经典'?' saturate(.82) contrast(1.07)':' saturate(1.06)';if(c.mode==='专业'){if(c.iso!=='自动')ev+=Math.log2(Number(c.iso)/400)*.35;if(c.shutter!=='自动'){const v=c.shutter.endsWith('s')?parseFloat(c.shutter):1/Number(c.shutter.split('/')[1]);ev+=Math.log2(v*125)*.12;}if(c.wb!=='自动'){const warm=(parseInt(c.wb)-5000)/3000;extra+=warm>0?` sepia(${warm*.35}) saturate(${1+warm*.15})`:` sepia(${-warm*.3}) hue-rotate(175deg)`;}if(c.mf!=='自动')extra+=` blur(${Math.abs(c.mf-50)*.04}px)`;}if(c.flash==='常亮')extra+=' brightness(1.12)';if(c.mode==='照片'&&c.hdr!=='关')extra+=c.hdr==='开'?' contrast(.91) brightness(1.045)':' contrast(.98) brightness(1.01)';return cssFilter(c.filter,c.strength,ev)+(c.beauty?` saturate(${1-c.beauty*.001}) brightness(${1+c.beauty*.0003})`:'')+extra;}
function renderFrame(target, snapshot = null, preview=false){
  const c=snapshot?.cam||cam,e=snapshot?.env||env,s=SCENES[c.mode==='文档'?'document':e.scene],img=images.get(s.src);
  if(!img)return false;const ctx=target.getContext('2d'),w=target.width,h=target.height;
  ctx.save();ctx.fillStyle='#101010';ctx.fillRect(0,0,w,h);ctx.filter=frameFilter(c);
  if(c.mode==='文档'&&c.documentTone!=='原色')ctx.filter+=' grayscale(1)'+(c.documentTone==='黑白'?' contrast(1.7)':'');
  const cover=Math.max(w/img.naturalWidth,h/img.naturalHeight),dw=img.naturalWidth*cover,dh=img.naturalHeight*cover;
  const frame=frameTransform(c,e);
  ctx.translate(w/2+frame.x*w,h/2+frame.y*h);ctx.rotate(e.roll*Math.PI/180);ctx.scale(c.front&&(preview||prefs.mirror)?-frame.scale:frame.scale,frame.scale);ctx.drawImage(img,-dw/2,-dh/2,dw,dh);ctx.restore();
  if(c.mode==='人像'&&s.kind==='person'&&c.blur<16){const sharp=document.createElement('canvas');sharp.width=w;sharp.height=h;sharp.getContext('2d').drawImage(target,0,0);ctx.save();ctx.filter=`blur(${(16-c.blur)*w/1800}px)`;ctx.drawImage(sharp,-5,-5,w+10,h+10);ctx.restore();const sc=sharp.getContext('2d'),subject=transformedSubject(s.subject),mask=document.createElement('canvas');mask.width=w;mask.height=h;const mc=mask.getContext('2d');mc.translate(subject.x*w,subject.y*h);mc.scale(subject.w*w*.68,subject.h*h*.6);const gradient=mc.createRadialGradient(0,0,0,0,0,1);gradient.addColorStop(.7,'white');gradient.addColorStop(1,'transparent');mc.fillStyle=gradient;mc.fillRect(-1,-1,2,2);sc.globalCompositeOperation='destination-in';sc.drawImage(mask,0,0);ctx.drawImage(sharp,0,0);}
  if(prefs.watermark){ctx.save();ctx.fillStyle='#ffffffbd';ctx.font=`${Math.round(w*.025)}px Segoe UI`;ctx.textAlign='right';ctx.fillText('AICamera',w-22,h-22);ctx.restore();}
  if(c.mode==='双景录像'){const sub=images.get('assets/still-life.png');if(sub){const box=c.dualLayout==='分屏'?{x:0,y:h/2,w,h:h/2}:{x:w*.7,y:h*.08,w:w*.24,h:h*.28};ctx.save();ctx.beginPath();ctx.rect(box.x,box.y,box.w,box.h);ctx.clip();const scale=Math.max(box.w/sub.width,box.h/sub.height);ctx.drawImage(sub,box.x+(box.w-sub.width*scale)/2,box.y+(box.h-sub.height*scale)/2,sub.width*scale,sub.height*scale);ctx.restore();}}
  return true;
}
function drawProOverlays(){
  $$('.histogram,.peaking-canvas',app).forEach(el=>el.remove());if(cam.mode!=='专业'||!cam.histogram&&!cam.peaking||!images.has(scene().src))return;
  const canvas=document.createElement('canvas');canvas.width=120;canvas.height=Math.round(120/ratioNumber(ratio()));renderFrame(canvas);const pixels=canvas.getContext('2d').getImageData(0,0,canvas.width,canvas.height).data,bins=new Array(48).fill(0),luma=[];
  for(let i=0;i<pixels.length;i+=4){const value=pixels[i]*.2126+pixels[i+1]*.7152+pixels[i+2]*.0722;luma.push(value);bins[Math.min(47,Math.floor(value/256*48))]++;}
  if(cam.histogram){const out=document.createElement('canvas');out.className='histogram';out.width=144;out.height=60;out.setAttribute('aria-label','当前画面亮度直方图');const ctx=out.getContext('2d');ctx.fillStyle='#111b';ctx.fillRect(0,0,144,60);ctx.fillStyle='#eee9';const max=Math.max(...bins);bins.forEach((n,i)=>ctx.fillRect(i*3,58-n/max*48,2,n/max*48));$('.viewfinder',app).append(out);}
  if(cam.peaking){const out=document.createElement('canvas');out.className='peaking-canvas';out.width=canvas.width;out.height=canvas.height;out.setAttribute('aria-label','当前画面边缘峰值提示');const ctx=out.getContext('2d');ctx.fillStyle='#ffffffc0';for(let y=1;y<canvas.height-1;y++)for(let x=1;x<canvas.width-1;x++){const i=y*canvas.width+x;if(Math.abs(luma[i+1]-luma[i-1])+Math.abs(luma[i+canvas.width]-luma[i-canvas.width])>105)ctx.fillRect(x,y,1,1);}$('.photo-window',app).append(out);}
}
function makePhoto(overrides={}){
  const outputRatio=overrides.ratio||ratio(),canvas=document.createElement('canvas');canvas.width=Math.round(720*Math.sqrt(parseFloat(cam.resolution)/12.5));canvas.height=Math.round(canvas.width/ratioNumber(outputRatio));
  if(!renderFrame(canvas,overrides.snapshot))return null;
  const format=cam.format==='PNG'?'PNG':'JPEG',mime=format==='PNG'?'image/png':'image/jpeg',id=nextId++;
  const item={id,src:canvas.toDataURL(mime,.91),name:`${cam.mode} · ${String(id).padStart(2,'0')}`,type:'photo',mode:cam.mode,scene:env.scene,ratio:outputRatio,resolution:cam.resolution,zoom:cam.zoom,ev:cam.ev,filter:cam.filter,format,width:canvas.width,height:canvas.height,time:'刚刚',favorite:false,group:scene().title,aiUsed:ui.shotAI?.used??(ai.enabled&&!!ai.target),aligned:ui.shotAI?.aligned??(ai.phase==='ready'),...overrides};
  if(item.aiUsed&&item.aligned&&!item.burst&&supported()){
    item.filmScene=filmSceneForSubject(item.scene,ai.subject?.kind);
    item.filmSource=item.src;
    if(item.filter!=='原片'){
      const neutral={cam:{...cam,filter:'原片'},env};
      renderFrame(canvas,neutral);
      item.filmSource=canvas.toDataURL(mime,.94);
    }
    const thumb=document.createElement('canvas');
    thumb.width=144;thumb.height=Math.round(144/ratioNumber(outputRatio));
    thumb.getContext('2d').drawImage(canvas,0,0,thumb.width,thumb.height);
    item.filmThumb=thumb.toDataURL('image/jpeg',.87);
  }
  return item;
}
function flash(){app.insertAdjacentHTML('beforeend','<div class="camera-flash"></div>');delay('flash',()=>$('.camera-flash',app)?.remove(),260);if(prefs.haptic&&navigator.vibrate)navigator.vibrate(16);}
function afterShot(reviewPhoto=false){
  ui.shotAI=null;ui.capture='idle';ui.zoomOpen=false;ui.adjust=null;invalidateAI();
  if(reviewPhoto&&ui.page==='camera')return goPage('detail');
  render();
  if(ai.enabled&&!ai.paused&&supported()&&ui.page==='camera'&&!ui.sheets.length)delay('after-shot',analyze,1000);
}
function commitItem(item){if(!library.some(p=>p.id===item.id))library.unshift(item);ui.selected=item.id;pending=pending.filter(p=>p.id!==item.id);if(item.fromEdit){ui.edit=null;ui.page='detail';ui.history=ui.history.filter(p=>p.page!=='editor');}announce('成片已保存，可继续拍摄。');}
function saveItem(item,retry=false){
  if(!item)return toast('画面还未就绪，请稍后再拍');ui.capture='saving';ui.sheets=[];invalidateAI();render();if(!retry&&ui.page==='camera')flash();
  delay('save',()=>{
    ui.capture='idle';
    if(env.saveFail){
      if(!pending.some(p=>p.id===item.id))pending.push(item);
      if(ui.edit)ui.edit.saving=false;
      ui.sheets=['save-error'];render();announce('保存失败，成片仍保留，可重试。');
      return;
    }
    const reviewPhoto=!!item.filmSource&&!item.parentId;
    commitItem(item);
    ui.sheets=[];
    afterShot(reviewPhoto);
    if(item.filmCopy)toast('滤镜副本已保存');
    else if(!reviewPhoto)toast('已保存 · 可以继续拍摄');
  },420);
}
function cancelCountdown(){stopTimer('countdown');ui.countdown=0;if(ui.capture==='countdown')ui.capture='idle';announce('已取消定时拍摄');}
function capture(){
  if(ui.sheets.length||ui.capture==='saving')return;
  if(ui.capture==='recording')return stopRecording();
  if(ui.capture==='exposure'){stopTimer('exposure');ui.capture='idle';afterShot();return toast('已取消曝光，没有新增照片');}
  if(ui.capture==='pano')return finishPanorama();
  if(ui.capture==='interval-burst')return finishBurst();
  if(ui.countdown){cancelCountdown();afterShot();return;}
  if(busy())return;
  ui.adjust=null;ui.zoomOpen=false;ui.shotAI={used:ai.enabled&&!!ai.target,aligned:ai.phase==='ready'};
  if(isVideo())return startRecording();
  if(cam.timer!=='关'&&!['全景','文档'].includes(cam.mode)){
    ui.capture='countdown';ui.countdown=Number(cam.timer);invalidateAI('paused');render();timers.countdown=setInterval(()=>{ui.countdown--;const n=$('.countdown',app);if(n)n.textContent=ui.countdown;if(ui.countdown<=0){stopTimer('countdown');ui.capture='idle';beginPhoto();}},1000);return;
  }
  beginPhoto();
}
function beginPhoto(){
  if(cam.mode==='照片'&&cam.intervalBurst!=='关')return startBurst(true);
  const item=makePhoto();if(!item)return toast('画面加载中，请稍后重试');
  if(cam.mode==='文档'){ui.docDraft=item;ui.docCorners=[{x:.14,y:.12},{x:.86,y:.12},{x:.86,y:.88},{x:.14,y:.88}];invalidateAI();goPage('document-review');return;}
  if(cam.mode==='全景'){ui.capture='pano';ui.progress=0;invalidateAI();render();timers.pano=setInterval(()=>{ui.progress=clamp(ui.progress+2,0,100);const prog=$('.capture-progress',app);if(prog){$('strong',prog).textContent=Math.round(ui.progress)+'%';$('progress',prog).value=ui.progress;}if(ui.progress>=100)finishPanorama();},160);return;}
  const exposure=cam.mode==='夜景'?(cam.night==='自动'?3:parseFloat(cam.night)):cam.mode==='长曝光'?parseFloat(cam.longTime):cam.mode==='专业'&&['1s','2s'].includes(cam.shutter)?parseFloat(cam.shutter):0;
  if(exposure){ui.capture='exposure';ui.remaining=exposure;invalidateAI();render();const started=performance.now();timers.exposure=setInterval(()=>{ui.remaining=Math.max(0,exposure-(performance.now()-started)/1000);const strong=$('.capture-progress strong',app);if(strong)strong.textContent=ui.remaining.toFixed(1)+'s';if(ui.remaining<=0){stopTimer('exposure');item.exposure=exposure;saveItem(item);}},100);return;}
  saveItem(item);
}
function finishPanorama(){stopTimer('pano');if(ui.progress<12){ui.capture='idle';afterShot();return toast('画面不足，未保存全景');}const item=makePhoto({ratio:'16:9',name:'全景 · '+nextId});saveItem(item);}
function startBurst(timed=false){
  if(busy()||cam.mode!=='照片'||ui.sheets.length)return;
  ui.zoomOpen=false;
  if(!timed)ui.shotAI={used:ai.enabled&&!!ai.target,aligned:ai.phase==='ready'};
  ui.capture=timed?'interval-burst':'burst';ui.burstCount=0;burst=[];invalidateAI();
  const limit=timed?Number(cam.intervalBurst):30;
  function takeFrame(){
    const item=makePhoto({burst:true});
    if(!item){if(burst.length)return finishBurst();stopTimer('burst');afterShot();return toast('画面加载中，请稍后重试');}
    burst.push(item);ui.burstCount=burst.length;
    if(burst.length>=limit)return finishBurst();
    if(burst.length===1)render();
    else{const count=$('.capture-progress strong',app);if(count)count.textContent=timed?`${burst.length} / ${limit}`:burst.length;}
  }
  timers.burst=setInterval(takeFrame,timed?2000:220);
  takeFrame();
}
function finishBurst(){
  const timed=ui.capture==='interval-burst';
  if(!timed&&ui.capture!=='burst')return;
  stopTimer('burst');
  const group=(timed?'定时连拍':'连拍')+' · '+new Date().toLocaleTimeString('zh-CN');
  burst.forEach(p=>p.group=group);
  if(env.saveFail){pending.push(...burst);ui.capture='idle';ui.sheets=['save-error'];render();}
  else{library.unshift(...burst.reverse());ui.selected=library[0]?.id;afterShot();toast(`已保存 ${burst.length} 张连拍`);}
  burst=[];
  if(!timed){suppressClick=true;delay('suppress',()=>suppressClick=false,200);}
}
function startRecording(){
  if(!window.MediaRecorder||!HTMLCanvasElement.prototype.captureStream)return toast('当前浏览器无法生成视频，请使用较新的浏览器');
  const canvas=document.createElement('canvas');canvas.width=540;canvas.height=Math.round(540/ratioNumber(ratio()));if(!renderFrame(canvas))return toast('画面加载中，请稍后重试');
  try{recordCanvas=canvas;recordStream=canvas.captureStream(24);const mime=['video/webm;codecs=vp9','video/webm;codecs=vp8','video/webm'].find(t=>MediaRecorder.isTypeSupported(t));recorder=new MediaRecorder(recordStream,mime?{mimeType:mime}:{});recordChunks=[];recorder.ondataavailable=e=>{if(e.data.size)recordChunks.push(e.data);};recorder.onerror=()=>{stopTimer('record');clearInterval(recordFrames);recordStream?.getTracks().forEach(t=>t.stop());ui.capture='idle';render();toast('视频生成失败，请重新录制');};
    ui.capture='recording';ui.recordSeconds=0;ui.recordPaused=false;invalidateAI();recorder.start(150);
    renderFrame(canvas);
    recordStream.getVideoTracks()[0]?.requestFrame?.();
    recordFrames=setInterval(()=>{if(!ui.recordPaused)renderFrame(recordCanvas);},1000/24);timers.record=setInterval(()=>{if(!ui.recordPaused){ui.recordSeconds+=.2;const h=$('.hint',app);if(h)h.textContent=fmt(ui.recordSeconds);}},200);render();announce('录制已开始。');
  }catch(error){recordStream?.getTracks().forEach(t=>t.stop());ui.capture='idle';render();toast('当前浏览器无法开始录制');}
}
function pauseRecording(){if(ui.capture!=='recording'||!mode().pause)return;ui.recordPaused=!ui.recordPaused;if(ui.recordPaused&&recorder.state==='recording')recorder.pause();else if(!ui.recordPaused&&recorder.state==='paused')recorder.resume();render();}
function stopRecording(){
  if(!recorder||ui.capture!=='recording')return;
  const duration=Math.max(.2,ui.recordSeconds),snapshot=clone({cam,env});
  const thumbnail=recordCanvas.toDataURL('image/jpeg',.85),{width,height}=recordCanvas;
  ui.capture='saving';stopTimer('record');clearInterval(recordFrames);ui.recordPaused=false;render();
  recorder.onstop=()=>{
    const blob=new Blob(recordChunks,{type:recorder.mimeType||'video/webm'});
    recordStream.getTracks().forEach(track=>track.stop());
    recordChunks=[];recordStream=null;recordCanvas=null;recorder=null;
    if(!blob.size){afterShot();toast('片段过短，请重新录制');return;}
    const id=nextId++;
    saveItem({id,name:snapshot.cam.mode+' · '+String(id).padStart(2,'0'),src:URL.createObjectURL(blob),blob,thumbnail,type:'video',mode:snapshot.cam.mode,scene:snapshot.env.scene,ratio:snapshot.cam.videoRatio,zoom:snapshot.cam.zoom,duration,format:'WebM',width,height,time:'刚刚',favorite:false,group:scene().title});
  };
  recorder.stop();
}
function videoSnapshot(){if(ui.capture!=='recording'||!mode().snapshot)return;const item=makePhoto({type:'photo',name:'录像抓拍 · '+nextId,mode:'照片'});if(!item)return;if(env.saveFail){pending.push(item);toast('抓拍未保存，录像继续进行');}else{library.unshift(item);toast('已保存抓拍，录像继续进行');}}

function initEdit(){const p=picked();if(!p||p.type!=='photo')return;ui.edit={source:p.src,ratio:p.ratio,rotation:0,ev:0,contrast:0,filter:'原片',x:0,y:0,saving:false};ui.edit.initial=JSON.stringify(editValues());ui.editTab='裁剪';preload(p.src).then(()=>{if(ui.page==='editor')renderEditCanvas();}).catch(()=>toast('暂时无法读取这张照片'));}
function editValues(){if(!ui.edit)return {};const {ratio,rotation,ev,contrast,filter,x,y}=ui.edit;return {ratio,rotation,ev,contrast,filter,x,y};}
const editDirty = () => ui.edit&&JSON.stringify(editValues())!==ui.edit.initial;
function editedCanvas(){const e=ui.edit,img=images.get(e?.source);if(!e||!img)return null;const rotated=document.createElement('canvas'),quarter=e.rotation%180!==0;rotated.width=quarter?img.naturalHeight:img.naturalWidth;rotated.height=quarter?img.naturalWidth:img.naturalHeight;const rc=rotated.getContext('2d');rc.translate(rotated.width/2,rotated.height/2);rc.rotate(e.rotation*Math.PI/180);rc.drawImage(img,-img.naturalWidth/2,-img.naturalHeight/2);const r=ratioNumber(e.ratio),cw=Math.min(rotated.width,rotated.height*r),ch=cw/r,sx=(rotated.width-cw)*(.5+e.x*.5),sy=(rotated.height-ch)*(.5+e.y*.5);const canvas=document.createElement('canvas');canvas.width=720;canvas.height=Math.round(720/r);const ctx=canvas.getContext('2d');ctx.filter=cssFilter(e.filter,100,e.ev,e.contrast);ctx.drawImage(rotated,sx,sy,cw,ch,0,0,canvas.width,canvas.height);return canvas;}
function renderEditCanvas(){const target=$('#edit-canvas',app),canvas=editedCanvas();if(target&&canvas){target.width=canvas.width;target.height=canvas.height;target.getContext('2d').drawImage(canvas,0,0);}}
function saveEdit(){if(!ui.edit||ui.edit.saving)return;const canvas=editedCanvas(),base=picked();if(!canvas)return toast('照片还未加载完成');ui.edit.saving=true;const id=nextId++;const item={...base,id,src:canvas.toDataURL('image/jpeg',.92),name:base.name+' · 副本',type:'photo',ratio:ui.edit.ratio,filter:ui.edit.filter,width:canvas.width,height:canvas.height,format:'JPEG',parentId:base.id,time:'刚刚',favorite:false,fromEdit:true};saveItem(item);}
async function correctDocument(){
  ui.sheets=[];
  const draft=ui.docDraft;if(!draft)return;const image=await preload(draft.src),src=document.createElement('canvas');src.width=image.width;src.height=image.height;const sc=src.getContext('2d',{willReadFrequently:true});sc.drawImage(image,0,0);const pixels=sc.getImageData(0,0,src.width,src.height).data;
  const output=document.createElement('canvas');output.width=720;output.height=960;const oc=output.getContext('2d'),data=oc.createImageData(output.width,output.height),p=ui.docCorners;
  for(let y=0;y<output.height;y++){const v=y/(output.height-1),lx=p[0].x*(1-v)+p[3].x*v,ly=p[0].y*(1-v)+p[3].y*v,rx=p[1].x*(1-v)+p[2].x*v,ry=p[1].y*(1-v)+p[2].y*v;for(let x=0;x<output.width;x++){const u=x/(output.width-1),sx=Math.round(clamp(lx*(1-u)+rx*u,0,1)*(src.width-1)),sy=Math.round(clamp(ly*(1-u)+ry*u,0,1)*(src.height-1)),at=(sy*src.width+sx)*4,to=(y*output.width+x)*4;data.data[to]=pixels[at];data.data[to+1]=pixels[at+1];data.data[to+2]=pixels[at+2];data.data[to+3]=255;}}
  oc.putImageData(data,0,0);ui.documentPages.push({...draft,src:output.toDataURL('image/jpeg',.92),width:720,height:960,name:'文档 · 第 '+(ui.documentPages.length+1)+' 页'});ui.docDraft=null;ui.page='document-pages';ui.history=[{page:'camera'}];render();toast('已校正文档边缘，保留此页');
}
function downloadBlob(blob,filename){const url=URL.createObjectURL(blob),a=document.createElement('a');a.href=url;a.download=filename;document.body.append(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(url),30000);}
function dataUrlBlob(url){const [prefix,data]=url.split(','),bytes=Uint8Array.from(atob(data),x=>x.charCodeAt(0));return new Blob([bytes],{type:prefix.match(/:(.*?);/)[1]});}
async function itemBlob(p){if(p.blob)return p.blob;if(p.src.startsWith('data:'))return dataUrlBlob(p.src);const img=await preload(p.src),canvas=document.createElement('canvas');canvas.width=img.width;canvas.height=img.height;canvas.getContext('2d').drawImage(img,0,0);return dataUrlBlob(canvas.toDataURL('image/jpeg',.93));}
async function downloadItem(p=picked()){if(!p)return;try{const blob=await itemBlob(p);downloadBlob(blob,p.name+(p.type==='video'?'.webm':blob.type==='image/png'?'.png':'.jpg'));toast('已开始下载');}catch(_){toast('无法导出，请在本地预览服务中打开原型');}}
async function exportPDF(){
  if(!ui.documentPages.length)return;const encoder=new TextEncoder(),chunks=[],offsets=[0];let length=0;const push=value=>{const bytes=typeof value==='string'?encoder.encode(value):value;chunks.push(bytes);length+=bytes.length;};const object=(n,value)=>{offsets[n]=length;push(n+' 0 obj\n');push(value);push('\nendobj\n');};
  push('%PDF-1.4\n');const pages=ui.documentPages,n=pages.length;object(1,'<< /Type /Catalog /Pages 2 0 R >>');object(2,'<< /Type /Pages /Count '+n+' /Kids ['+pages.map((_,i)=>(3+i*3)+' 0 R').join(' ')+'] >>');
  for(let i=0;i<n;i++){const p=pages[i],index=3+i*3,imgBytes=new Uint8Array(await dataUrlBlob(p.src).arrayBuffer()),content='q\n555 0 0 740 20 51 cm\n/Im0 Do\nQ\n';object(index,`<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /XObject << /Im0 ${index+1} 0 R >> >> /Contents ${index+2} 0 R >>`);offsets[index+1]=length;push(`${index+1} 0 obj\n<< /Type /XObject /Subtype /Image /Width ${p.width} /Height ${p.height} /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${imgBytes.length} >>\nstream\n`);push(imgBytes);push('\nendstream\nendobj\n');object(index+2,`<< /Length ${encoder.encode(content).length} >>\nstream\n${content}endstream`);}
  const xref=length;push(`xref\n0 ${3+n*3}\n0000000000 65535 f \n`);for(let i=1;i<3+n*3;i++)push(String(offsets[i]).padStart(10,'0')+' 00000 n \n');push(`trailer\n<< /Size ${3+n*3} /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF`);downloadBlob(new Blob(chunks,{type:'application/pdf'}),'AICamera-文档.pdf');toast('已导出 '+n+' 页 PDF');
}

// Navigation and transactions: returning, cancelling and committing are separate actions.
function openSheet(name){if(!ui.sheets.length){ui.zoomOpen=false;ui.adjust=null;ui.sheetFocus=[];}if(ui.sheets.at(-1)!==name){(ui.sheetFocus??=[]).push(focusKey(document.activeElement));ui.sheets.push(name);}render();}
function closeSheet(all=false){const returnFocus=all?ui.sheetFocus?.[0]:ui.sheetFocus?.pop();if(all){ui.sheets=[];ui.sheetFocus=[];}else ui.sheets.pop();render();if(returnFocus)$(returnFocus,ui.sheets.length?$('.sheet',app):app)?.focus({preventScroll:true});if(!ui.sheets.length&&ui.page==='camera'&&ai.enabled&&!ai.paused&&ai.phase==='standby'&&!busy())analyze();}
function goPage(page,push=true){
  if(busy()){if(ui.countdown)cancelCountdown();else return openSheet('leave-capture');}
  if(push&&ui.page!==page)ui.history.push({page:ui.page,selected:ui.selected,albumTab:ui.albumTab,scroll:$('.page-body',app)?.scrollTop||0});
  if(ui.page==='camera'){invalidateAI('paused');ui.locked=false;}
  if(ui.page==='detail'&&page!=='detail')ui.reviewFilms=null;
  ui.page=page;ui.sheets=[];ui.adjust=null;ui.zoomOpen=false;ui.detailZoom=1;ui.detailPan={x:0,y:0};
  if(page==='editor')initEdit();
  if(page==='references')ui.refDraft=ai.refId;
  if(page==='preferences')ui.preferenceDraft={...clone(ai.preferences),use:ai.usePrefs};
  if(page==='camera'){ui.locked=false;invalidateAI();}
  render();if(page==='camera'&&ai.enabled&&!ai.paused&&supported())analyze();
}
function goCamera(){ui.history=[];goPage('camera',false);}
function back(){
  if(ui.toolbarOption)return closeToolbarOption();
  if(ui.sheets.length)return closeSheet();
  if(ui.zoomOpen)return setZoomOpen(false);
  if(ui.aiEntry)return toggleAIEntry();
  if(ui.adjust)return closeParameter();
  if(ui.page==='editor'&&editDirty())return openSheet('unsaved');
  if(ui.page==='document-review'&&ui.docDraft)return openSheet('document-unsaved');
  if(ui.page==='preferences'&&ui.preferenceDraft&&JSON.stringify(ui.preferenceDraft)!==JSON.stringify({...ai.preferences,use:ai.usePrefs}))return openSheet('preference-unsaved');
  if(ui.countdown){cancelCountdown();return afterShot();}
  if(busy())return openSheet('leave-capture');
  const previous=ui.history.pop();ui.edit=null;ui.preferenceDraft=null;
  if(!previous)return goCamera();ui.selected=previous.selected??ui.selected;ui.albumTab=previous.albumTab??ui.albumTab;goPage(previous.page,false);const body=$('.page-body',app);if(body)body.scrollTop=previous.scroll||0;
}
function setMode(next){
  if(!MODES[next])return openSheet('more');if(busy())return toast('请先结束当前拍摄');
  ui.aiEntry=null;
  if(!supported()){ai.subject=null;ai.pose=false;}
  modeMemory[cam.mode+':'+cam.front]=clone(cam);const front=MODES[next].front?cam.front:false,remembered=modeMemory[next+':'+front];cam={...(remembered||cameraDefaults()),mode:next,front};
  if(['慢动作','双景录像'].includes(next))cam.quality='1080P';cam.zoom=clamp(cam.zoom,...zoomLimits());clampPreviewPan();if(next==='高像素'){cam.resolution='50 MP';cam.motion=false;cam.hdr='关';}
  ui.sheets=[];ui.toolbarOption=null;ui.adjust=null;ui.zoomOpen=false;ui.locked=false;ui.page='camera';invalidateAI();prefs.lastMode=next;persist();render();if(ai.enabled&&!ai.paused&&supported())analyze();announce('已切换到'+next+'，显示本模式可用参数。');
}
function clampPreviewPan(){
  const margin=panLimit(cam.zoom);
  env.panX=clamp(env.panX,-margin,margin);
  env.panY=clamp(env.panY,-margin,margin);
}
function setZoom(value){
  if(busy()&&ui.capture!=='recording')return;
  const next=Math.round(clamp(value,...zoomLimits())*10)/10;
  if(next===cam.zoom)return;
  cam.zoom=next;
  clampPreviewPan();
  if(ai.phase==='analyzing'){
    invalidateAI();
    const resumeAnalysis=()=>{
      if(gesture?.kind==='zoom')return delay('zoom-analysis',resumeAnalysis,450);
      stopTimer('zoom-analysis');
      if(ai.enabled&&!ai.paused&&ai.phase==='standby'&&!ui.sheets.length&&ui.page==='camera')analyze();
    };
    delay('zoom-analysis',resumeAnalysis,450);
  }else evaluateGuidance();
  syncPreview();
  renderChrome();
}
function openParameter(key){
  if(busy())return;
  if(key==='ev'&&cam.mode==='专业'&&cam.iso!=='自动'&&cam.shutter!=='自动')return toast('ISO 与快门均已手动设置，EV 显示测光参考');
  const opener=focusKey(document.activeElement);
  if(ui.page==='settings'&&ui.sheets[0]==='all-tools')goCamera();
  if(key==='filters'){ui.filmSplit=56;app.style.setProperty('--film-split','56%');}
  ui.sheets=[];ui.sheetFocus=[];ui.adjust=key;ui.adjustOpener=opener;
  ui.zoomOpen=false;
  render();
  const control=key==='filters'?'[data-filter][aria-pressed="true"]':CAMERA_RULERS[key]?`[data-camera-ruler="${key}"]`:'.precision-panel input';
  $(control,app)?.focus({preventScroll:true});
}
function closeParameter(){
  const shortcut={filters:'.finder-filters',ev:'.finder-exposure',beauty:'.finder-beauty'}[ui.adjust];
  const fallback=shortcut||`[data-parameter="${CSS.escape(ui.adjust||'')}"]`;
  const opener=ui.adjustOpener;
  ui.adjust=null;ui.adjustOpener=null;
  render();
  ((opener&&$(opener,app))||$(fallback,app))?.focus({preventScroll:true});
}
function setOption(key,value){
  if(ui.countdown)cancelCountdown();
  if(busy())return;
  if(key==='defaultRatio'){
    prefs.defaultRatio=value;
    persist();
  }else{
    cam[key]=value;
    if(key==='quality'&&value==='4K'&&cam.fps==='60'){
      cam.fps='30';
      announce('4K 使用 30 FPS，已更新帧率。');
    }
    if(key==='hdr'&&value==='开')cam.motion=false;
    if(['ratio','resolution','videoRatio'].includes(key))invalidateAI();
  }
  if(ui.toolbarOption===key){
    closeToolbarOption();
    syncPreview();
  }else if(ui.sheets.at(-1)==='option:'+key){
    closeSheet();
  }else{
    render();
  }
  announce((OPTIONS[key]?.name||key)+'已设为 '+(key==='hdr'?HDR_LABELS[value]:value));
}
function toggleSetting(key){
  if(key==='draftPrefs'){ui.preferenceDraft.use=!ui.preferenceDraft.use;return render();}
  if(key==='pose'){if(ai.subject?.kind!=='person')return;ai.pose=!ai.pose;env.poseOkay=false;evaluateGuidance();render();return;}
  if(key in prefs){prefs[key]=!prefs[key];persist();}
  else if(key in cam){cam[key]=!cam[key];if(key==='macro'){ui.locked=false;clampPreviewPan();invalidateAI();}if(key==='raw'&&cam.raw){cam.format='JPEG';cam.filter='原片';cam.motion=false;}if(key==='motion'&&cam.motion)cam.hdr='自动';}
  render();
}
function pauseAI(){ai.paused=!ai.paused;if(ai.paused){invalidateAI('paused');render();announce('辅助已暂停，可继续普通拍摄。');}else{ui.sheets=[];analyze();}}
function applyPreferences(saveDefault=false){if(!ui.preferenceDraft)return;const {use,...values}=ui.preferenceDraft;ai.preferences=clone(values);ai.usePrefs=use;if(saveDefault){prefs.composition={...values,use};persist();toast('已保存为默认构图偏好');return;}ui.preferenceDraft=null;goCamera();if(!ai.enabled)startAI();else analyze();announce('偏好已应用，正在重新判断取景。');}
function selectCompare(){const p=picked();if(!p||p.type!=='photo')return openSheet('empty-compare');const q=library.find(q=>q.type==='photo'&&q.id!==p.id&&q.group===p.group);if(q){ui.compareIds=[p.id,q.id];ui.compareChoice=null;goPage('compare');}else openSheet('compare-candidates');}
function toggleAIEntry(){
  if(!supported()||busy())return;
  if(ai.enabled){
    endAI();
    return;
  }
  ui.zoomOpen=false;
  ui.aiEntry=ui.aiEntry?null:'choose';
  render();
  $(ui.aiEntry?'[data-action="ai-device"]':'.finder-ai',app)?.focus({preventScroll:true});
}
function onAction(action){
  if(ui.countdown&&!['capture','close-sheet','sheet-back'].includes(action)){cancelCountdown();invalidateAI();}
  const allowedBusy=['capture','pause-record','snapshot','flash','close-sheet','sheet-back','stop-and-leave'];
  if(busy()&&!allowedBusy.includes(action))return toast(ui.capture==='recording'?'请先结束录制':'请等待当前拍摄完成');
  if(action.startsWith('adjust-'))return openParameter(action.slice(7));
  if(action.startsWith('feedback-reason:')){if(picked())picked().feedbackReason=action.slice(16);ui.sheets=[];render();return toast('已记录，感谢反馈');}
  switch(action){
    case 'discard-document':ui.docDraft=null;ui.sheets=[];back();break;
    case 'confirm-remove-doc':ui.documentPages.splice(ui.removeDocIndex,1);ui.sheets=[];render();toast('已移除此页');break;
    case 'toggle-ai':toggleAIEntry();break;
    case 'ai-device':
    case 'ai-cloud':
      if(!ui.aiEntry)return;
      startAI(action==='ai-cloud'?'cloud':'device');
      $('.scene-hit',app)?.focus({preventScroll:true});
      break;
    case 'pause-ai':pauseAI();break;
    case 'reanalyze':ui.sheets=[];env.lost=false;ai.paused=false;analyze();break;
    case 'basic':invalidateAI('basic');render();break;
    case 'adopt-zoom':if(activeTarget()){
      const image=$('.photo-window > .scene-image',app),start=image.style.transform;
      setZoom(ai.target.zoom);
      if(start!==image.style.transform&&!matchMedia('(prefers-reduced-motion: reduce)').matches)image.animate([{transform:start},{transform:image.style.transform}],{duration:420,easing:'ease-in-out'});
      announce('已采用建议倍率，正在检查其他构图条件。');
    }break;
    case 'close-adjust':closeParameter();break;
    case 'reset-exposure':
    case 'reset-beauty':
      setCameraRulerValue(ui.adjust,0);
      $('[data-camera-ruler]',app)?.focus({preventScroll:true});
      break;
    case 'param-auto':if(PARAMETERS[ui.adjust]?.auto){cam[ui.adjust]='自动';render();}break;
    case 'param-reset':cam[ui.adjust]=PARAMETERS[ui.adjust]?.initial||0;render();break;
    case 'flash':if(isVideo()){cam.torch=!cam.torch;render();}else openToolbarOption('flash');break;
    case 'audio':cam.audio=!cam.audio;render();break;
    case 'flip':if(!mode().front)return;ui.aiEntry=null;ui.adjust=null;modeMemory[cam.mode+':'+cam.front]=clone(cam);cam.front=!cam.front;cam.zoom=clamp(modeMemory[cam.mode+':'+cam.front]?.zoom||1,...zoomLimits());clampPreviewPan();ui.locked=false;ui.zoomOpen=false;ai.subject=null;invalidateAI();render();if(ai.enabled&&!ai.paused&&supported())analyze();announce(cam.front?'已切换前置镜头，AI 构图暂挂':'已切换后置镜头');break;
    case 'capture':capture();break;
    case 'pause-record':pauseRecording();break;
    case 'snapshot':videoSnapshot();break;
    case 'swap-dual':cam.dualLayout=cam.dualLayout==='画中画'?'分屏':'画中画';render();break;
    case 'all-tools':ui.toolsTab='常用';openSheet('all-tools');break;
    case 'tools':if(ui.sheets[0]==='tools')closeSheet(true);else openSheet('tools');break;
    case 'motion':if(cam.mode==='照片'){toggleSetting('motion');announce('动态照片已'+(cam.motion?'开启':'关闭'));}break;
    case 'hdr':openToolbarOption('hdr');break;
    case 'color-style':cam.colorStyle=cam.colorStyle==='生动'?'经典':'生动';render();announce('色彩风格已切换为'+cam.colorStyle);break;
    case 'filters':openParameter('filters');break;
    case 'help':openSheet('help');break;
    case 'settings':goPage('settings');break;
    case 'recent':if(library.length){ui.selected=library[0].id;goPage('detail');}else goPage('album');break;
    case 'camera':goCamera();break;
    case 'album':goPage('album');break;
    case 'back':back();break;
    case 'close-sheet':case 'sheet-back':closeSheet();break;
    case 'stop-and-leave':ui.sheets=[];if(ui.capture==='recording')stopRecording();else if(ui.capture==='pano')finishPanorama();else if(['burst','interval-burst'].includes(ui.capture))finishBurst();else{stopTimer('exposure');afterShot();}break;
    case 'references':goPage('references');break;
    case 'apply-reference':if(ui.refDraft){ai.refId=ui.refDraft;ai.refPaused=false;ai.refOpen=false;goCamera();ai.paused=false;startAI();announce('已选择本次参考，其他拍摄设置保留。');}break;
    case 'reference-peek':ai.refOpen=!ai.refOpen;ui.sheets=[];render();break;
    case 'pause-reference':ai.refPaused=!ai.refPaused;invalidateAI();closeSheet(true);if(ai.enabled&&!ai.paused)analyze();break;
    case 'end-reference':ai.refId=null;ai.refPaused=false;ai.refOpen=false;ui.refDraft=null;invalidateAI();if(ui.page==='camera'){ui.sheets=[];analyze();}else render();announce('已结束本次参考，仍可使用通用构图。');break;
    case 'preferences':goPage('preferences');break;
    case 'apply-preferences':applyPreferences();break;
    case 'save-preferences':applyPreferences(true);break;
    case 'discard-preferences':ui.preferenceDraft=null;ui.sheets=[];back();break;
    case 'favorite':if(picked()){picked().favorite=!picked().favorite;render();announce(picked().favorite?'已收藏这张成片':'已取消收藏');}break;
    case 'edit':if(picked()?.type==='photo')goPage('editor');break;
    case 'save-edit':ui.sheets=[];saveEdit();break;
    case 'discard-edit':ui.edit=null;ui.sheets=[];back();break;
    case 'rotate-edit':ui.edit.rotation=(ui.edit.rotation+90)%360;ui.edit.x=0;ui.edit.y=0;renderEditCanvas();break;
    case 'center-crop':ui.edit.x=0;ui.edit.y=0;renderEditCanvas();break;
    case 'reset-edit':if(ui.edit){Object.assign(ui.edit,JSON.parse(ui.edit.initial));render();}break;
    case 'share':openSheet('share');break;
    case 'download':downloadItem();break;
    case 'native-share':(async()=>{try{const p=picked(),blob=await itemBlob(p),file=new File([blob],p.name+(p.type==='video'?'.webm':'.jpg'),{type:blob.type});if(navigator.canShare?.({files:[file]}))await navigator.share({files:[file],title:p.name});else return downloadItem();announce('分享操作已完成');}catch(error){if(error.name!=='AbortError')toast('分享未完成，可以下载后分享');}})();break;
    case 'info':openSheet('info');break;
    case 'delete':openSheet('delete');break;
    case 'confirm-delete':{const p=picked();if(p){library=library.filter(q=>q.id!==p.id);deleted.unshift(p);}ui.sheets=[];ui.page='album';ui.albumTab='最近';ui.history=[{page:'camera'}];render();toast('已移到最近删除',true);break;}
    case 'undo-delete':if(deleted.length){const p=deleted.shift();library.unshift(p);ui.albumTab='最近';render();toast('成片已恢复');}break;
    case 'trash-view':ui.albumTab=ui.albumTab==='最近删除'?'最近':'最近删除';render();break;
    case 'compare':selectCompare();break;
    case 'compare-candidates':openSheet('compare-candidates');break;
    case 'keep-comparison':{const p=library.find(p=>p.id===ui.compareChoice);if(p)p.favorite=true;back();toast('已收藏所选照片，两张原片都保留');break;}
    case 'keep-both':back();toast('两张照片都已保留');break;
    case 'skip-feedback':if(picked())picked().feedback='skipped';render();break;
    case 'pending':openSheet('save-error');break;
    case 'retry-save':if(pending[0])saveItem(pending[0],true);break;
    case 'discard-dialog':openSheet('discard');break;
    case 'discard-pending':pending.shift();ui.sheets=pending.length?['save-error']:[];render();announce('已放弃这张未保存成片');break;
    case 'reset-settings':openSheet('reset-settings');break;
    case 'confirm-reset':{const composition=prefs.composition;prefs={...PREF_DEFAULTS,composition};cam=cameraDefaults();modeMemory={};persist();invalidateAI('off');ai.enabled=false;ai.mode='device';ui.sheets=[];render();toast('拍摄设置已恢复，成片与参考仍保留');break;}
    case 'permissions':openSheet('permissions');break;
    case 'document-pages':goPage('document-pages');break;
    case 'confirm-document':correctDocument().catch(()=>toast('校正失败，可重新调整四角'));break;
    case 'retake-document':ui.docDraft=null;goCamera();break;
    case 'doc-export':openSheet('doc-export');break;
    case 'export-pdf':exportPDF().catch(()=>toast('导出失败，请重试'));break;
    case 'save-doc-pages':ui.documentPages.forEach(p=>{if(!library.some(q=>q.id===p.id))library.unshift({...p,type:'photo',ratio:'3:4',mode:'文档',format:'JPEG'});});ui.sheets=[];toast('文档页面已保存到相册');render();break;
  }
}

app.addEventListener('click',event=>{
  if(suppressClick)return;
  if(event.detail===0&&event.target.matches('.scene-hit')&&!busy()&&!ui.sheets.length)return tapViewfinder({x:.5,y:.5});
  const b=event.target.closest('button');if(!b||b.disabled)return;
  if(handledPointerTap===b&&event.detail>0){handledPointerTap=null;return;}
  if(cameraFilmRecommendationVisible()&&b.dataset.aiFilter){
    cam.filter=b.dataset.aiFilter;
    cam.strength=100;
    syncPreview();
    announce(cam.filter==='原片'?'已切换到原图':'已预览'+cam.filter+'滤镜');
    return;
  }
  if(b.dataset.toolbarValue&&ui.toolbarOption)return setOption(ui.toolbarOption,b.dataset.toolbarValue);
  if(b.dataset.action)return onAction(b.dataset.action);
  if(b.dataset.mode){if(b.closest('.mode-bar')&&b.dataset.mode===cam.mode)return openSheet('more');return setMode(b.dataset.mode);}
  if(b.dataset.option){if(ui.countdown)cancelCountdown();if(!busy())openSheet('option:'+b.dataset.option);return;}
  if(b.dataset.optionValue)return setOption(b.dataset.optionValue,b.dataset.value);
  if(b.dataset.toggle)return toggleSetting(b.dataset.toggle);
  if(b.dataset.parameter)return openParameter(b.dataset.parameter);
  if(b.dataset.zoomPreset)return selectZoomPreset(b);
  if(b.dataset.toolsTab){ui.toolsTab=b.dataset.toolsTab;render();return;}
  if(b.dataset.settingsTab){ui.settingsTab=b.dataset.settingsTab;render();return;}
  if(b.dataset.filter)return selectCameraFilter(b,true);
  if(b.dataset.albumTab){ui.albumTab=b.dataset.albumTab;render();return;}
  if(b.dataset.photo){const id=Number(b.dataset.photo);if(ui.albumTab==='最近删除'){const p=deleted.find(p=>p.id===id);deleted=deleted.filter(p=>p.id!==id);if(p)library.unshift(p);render();toast('已恢复这张成片');}else{ui.selected=id;goPage('detail');}return;}
  if(b.dataset.editTab){ui.editTab=b.dataset.editTab;render();return;}
  if(b.dataset.editFilter){ui.edit.filter=b.dataset.editFilter;render();return;}
  if(b.dataset.reference){ui.refDraft=b.dataset.reference;render();return;}
  if(b.dataset.choice){const k=b.dataset.choice,v=b.dataset.value;if(k==='hdr')return setOption(k,v);if(k==='edit-ratio'){ui.edit.ratio=v;ui.edit.x=0;ui.edit.y=0;}else if(k.startsWith('pref-'))ui.preferenceDraft[k.slice(5)]=v;render();return;}
  if(b.dataset.compareCandidate){ui.compareIds=[ui.selected,Number(b.dataset.compareCandidate)];ui.compareChoice=null;ui.sheets=[];goPage('compare');return;}
  if(b.dataset.compareChoice){ui.compareChoice=Number(b.dataset.compareChoice);render();return;}
  if(b.dataset.feedback){if(picked()){picked().feedback=b.dataset.feedback;if(b.dataset.feedback==='unhelpful')openSheet('feedback');else{render();toast('已记录这次反馈');}}return;}
  if(b.dataset.docPage!==undefined){ui.removeDocIndex=Number(b.dataset.docPage);openSheet('remove-doc-page');}
});
app.addEventListener('input',event=>{
  if(event.target.matches('.film-split-input')){
    for(const layer of $$('.film-before,.film-boundary',app))layer.getAnimations().forEach(animation=>animation.cancel());
    ui.filmSplit=event.target.valueAsNumber;app.style.setProperty('--film-split',`${ui.filmSplit}%`);return;
  }
  const key=event.target.dataset.range;if(!key)return;const value=Number(event.target.value);
  if(key==='parameter'){const p=PARAMETERS[ui.adjust];cam[ui.adjust]=p.values[value];manual[ui.adjust]=cam[ui.adjust];const o=$('[data-param-output]',app);if(o)o.textContent=parameterText(ui.adjust);event.target.setAttribute('aria-valuetext',parameterText(ui.adjust));const a=$('[data-action="param-auto"]',app);a?.classList.remove('active');const context=$('.context-tools',app);if(context)context.innerHTML=contextMarkup();}
  else if(key.startsWith('edit-')){ui.edit[key.slice(5)]=value;renderEditCanvas();}
  else cam[key]=value;
  const output=$(`[data-output="${CSS.escape(key)}"]`,app);if(output)output.textContent=value;syncPreview();
});
app.addEventListener('change',event=>{if(event.target.dataset.range&&ui.page!=='editor')syncPreview();if(event.target.id==='reference-file'){const file=event.target.files?.[0];if(!file)return;if(!['image/jpeg','image/png','image/webp'].includes(file.type))return toast('请选择 JPEG、PNG 或 WebP 图片');if(file.size>12*1024*1024)return toast('图片过大，请选择 12 MB 以内的图片');const src=URL.createObjectURL(file);preload(src).then(img=>{if(img.width<100||img.height<100){URL.revokeObjectURL(src);return toast('图片太小，请选择更清晰的参考');}const id='r'+Date.now();references.unshift({id,src,name:file.name.replace(/\.[^.]+$/,''),note:'本次导入 · 尚未应用',zoom:1.15,panX:-.035});ui.refDraft=id;render();toast('参考已导入，确认后用于拍摄');}).catch(()=>{URL.revokeObjectURL(src);toast('无法读取这张图片，请重新选择');});}});

// A tap on the image dismisses the options. Other controls still receive the same tap.
document.addEventListener('pointerdown',event=>{
  if(!ui.toolbarOption||event.target.closest('.camera-option-strip'))return;
  closeToolbarOption(false);
  if(event.target.closest('.scene-hit')){
    event.preventDefault();
    event.stopPropagation();
  }
},true);
document.addEventListener('focusin',event=>{
  if(ui.toolbarOption&&!event.target.closest('.camera-option-strip'))closeToolbarOption(false);
});

// Pointer gestures share the same zoom and capture state as visible controls.
let gesture=null, pointers=new Map(), handledPointerTap=null;
function localPoint(event,element){const r=element.getBoundingClientRect();return {x:clamp((event.clientX-r.left)/r.width,0,1),y:clamp((event.clientY-r.top)/r.height,0,1)};}
function focusViewfinder(lock=false){
  if(busy()||ui.locked&&!lock)return;
  ui.locked=lock&&!ui.locked;
  if(ui.adjust)closeParameter();
  announce(ui.locked?'AE/AF 已锁定':lock?'已解除 AE/AF 锁定':'已对焦');
}
function updatePan(x,y){env.panX=x;env.panY=y;clampPreviewPan();evaluateGuidance();syncPreview();renderChrome();}
app.addEventListener('pointerdown',event=>{
  if(event.button!==0||ui.sheets.length||gesture?.kind==='zoom')return;const el=event.target;
  handledPointerTap=null;
  const aiChoice=el.closest('.ai-dock button, .ai-mode-option');
  if(aiChoice&&event.pointerType==='touch'&&!gesture){
    gesture={kind:'ai-choice',id:event.pointerId,button:aiChoice,x:event.clientX,y:event.clientY,moved:false};
    return;
  }
  const ruler=el.closest('[data-camera-ruler]');
  if(ruler){
    if(gesture||busy())return;
    event.preventDefault();
    ruler.focus({preventScroll:true});
    ruler.setPointerCapture(event.pointerId);
    const key=ruler.dataset.cameraRuler,rect=ruler.getBoundingClientRect();
    // The tape spans 33 tick intervals across the displayed camera width.
    gesture={kind:'ruler',id:event.pointerId,ruler,key,x:event.clientX,y:event.clientY,value:cam[key],
      center:rect.left+rect.width/2,unitsPerPixel:CAMERA_RULERS[key].markStep*33/rect.width,moved:false};
    return;
  }
  const bar=el.closest('.mode-bar');
  if(bar&&!busy()&&!gesture){
    gesture={kind:'mode',id:event.pointerId,bar,x:event.clientX,y:event.clientY,
      scale:bar.getBoundingClientRect().width/bar.clientWidth,button:el.closest('[data-mode]'),moved:false};
    (gesture.button||bar).setPointerCapture(event.pointerId);
    return;
  }
  const shutter=el.closest('[data-action="capture"]:not(:disabled)');
  if(shutter){
    const canBurst=!busy()&&cam.mode==='照片'&&cam.timer==='关'&&cam.intervalBurst==='关';
    const tapTarget=ui.zoomOpen&&event.pointerType==='touch'?shutter:null;
    if(canBurst||tapTarget){
      gesture={kind:'shutter',id:event.pointerId,tapTarget,x:event.clientX,y:event.clientY,moved:false};
      if(canBurst)delay('hold-shutter',()=>{if(gesture?.kind==='shutter')startBurst();},460);
    }
    return;
  }
  const dial=el.closest('.zoom-dial'),preset=el.closest('[data-zoom-preset]');
  if(preset||dial){
    if(gesture)return;
    if(dial)event.preventDefault();
    const g={kind:'zoom',id:event.pointerId,preset,x:event.clientX,y:event.clientY,z:cam.zoom,
      scale:app.getBoundingClientRect().width/app.clientWidth,phase:ui.zoomOpen?'ready':'opening',moved:false};
    gesture=g;
    // The preset row changes parent when the dial opens. Keep the gesture on the camera.
    app.setPointerCapture(event.pointerId);
    if(preset&&!ui.zoomOpen){
      delay('hold-zoom',()=>{
        if(gesture!==g||g.moved)return;
        setZoomOpen(true);
        g.phase='ready';
        g.moved=true;
      },380);
    }
    return;
  }
  const hit=el.closest('.scene-hit'),corner=el.closest('[data-corner]'),detail=el.closest('.detail-view'),editor=el.closest('.editor-image');
  if(ui.zoomOpen&&(hit||el.matches('.viewfinder'))){event.preventDefault();return setZoomOpen(false);}
  if(corner){event.preventDefault();gesture={kind:'corner',id:event.pointerId,index:Number(corner.dataset.corner)};corner.setPointerCapture?.(event.pointerId);return;}
  if(editor&&ui.edit&&ui.editTab==='裁剪'){gesture={kind:'crop',id:event.pointerId,x:event.clientX,y:event.clientY,px:ui.edit.x,py:ui.edit.y};editor.setPointerCapture?.(event.pointerId);return;}
  if(detail&&picked()?.type==='photo'){gesture={kind:'detail',id:event.pointerId,x:event.clientX,y:event.clientY,px:ui.detailPan.x,py:ui.detailPan.y,moved:false};detail.setPointerCapture?.(event.pointerId);return;}
  if(!hit||busy())return;event.preventDefault();pointers.set(event.pointerId,{x:event.clientX,y:event.clientY});hit.setPointerCapture?.(event.pointerId);
  if(pointers.size===2){stopTimer('hold-focus');const p=[...pointers.values()];gesture={kind:'pinch',distance:Math.hypot(p[0].x-p[1].x,p[0].y-p[1].y),z:cam.zoom};return;}
  const point=localPoint(event,hit);gesture={kind:'scene',id:event.pointerId,x:event.clientX,y:event.clientY,px:env.panX,py:env.panY,point,moved:false,element:hit};
  delay('hold-focus',()=>{if(gesture?.kind==='scene'&&!gesture.moved){gesture=null;pointers.clear();focusViewfinder(true);}},560);
});
app.addEventListener('pointermove',event=>{
  if(!gesture)return;if(pointers.has(event.pointerId))pointers.set(event.pointerId,{x:event.clientX,y:event.clientY});
  if(gesture.kind==='pinch'){if(pointers.size===2){const p=[...pointers.values()];setZoom(gesture.z*Math.hypot(p[0].x-p[1].x,p[0].y-p[1].y)/gesture.distance);}return;}
  if(event.pointerId!==gesture.id)return;
  if(gesture.kind==='ruler'){
    if(!app.contains(gesture.ruler))return;
    const dx=event.clientX-gesture.x;
    if(Math.hypot(dx,event.clientY-gesture.y)>3)gesture.moved=true;
    if(gesture.moved)setCameraRulerValue(gesture.key,gesture.value-dx*gesture.unitsPerPixel);
    return;
  }
  if(gesture.kind==='mode'){
    const dx=(event.clientX-gesture.x)/gesture.scale;
    const dy=(event.clientY-gesture.y)/gesture.scale;
    if(Math.max(Math.abs(dx),Math.abs(dy))>7)gesture.moved=true;
    if(Math.abs(dx)>Math.abs(dy)){
      const step=gesture.bar.querySelector('button').offsetWidth;
      gesture.bar.style.setProperty('--mode-drag',clamp(dx,-step,step)+'px');
    }
    return;
  }
  if(gesture.kind==='shutter'&&Math.hypot(event.clientX-gesture.x,event.clientY-gesture.y)>12){
    gesture.moved=true;
    stopTimer('hold-shutter');
    return;
  }
  if(gesture.kind==='zoom'){
    moveZoomGesture(event,gesture);
    return;
  }
  if(gesture.kind==='corner'){const p=localPoint(event,$('.document-editor',app)),i=gesture.index;ui.docCorners[i]={x:clamp(p.x,i%3===0?.02:.52,i%3===0?.48:.98),y:clamp(p.y,i<2?.02:.52,i<2?.48:.98)};const handle=$(`[data-corner="${i}"]`,app);handle.style.left=ui.docCorners[i].x*100+'%';handle.style.top=ui.docCorners[i].y*100+'%';$('.document-quad',app).style.clipPath=`polygon(${ui.docCorners.map(p=>`${p.x*100}% ${p.y*100}%`).join(',')})`;return;}
  if(gesture.kind==='crop'){ui.edit.x=clamp(gesture.px-(event.clientX-gesture.x)/120,-1,1);ui.edit.y=clamp(gesture.py-(event.clientY-gesture.y)/120,-1,1);renderEditCanvas();return;}
  const dx=event.clientX-gesture.x,dy=event.clientY-gesture.y;if(Math.hypot(dx,dy)>5){gesture.moved=true;stopTimer('hold-focus');}
  if(gesture.kind==='detail'&&ui.detailZoom>1){const r=$('.detail-view',app).getBoundingClientRect();ui.detailPan={x:clamp(gesture.px+dx,-r.width/2,r.width/2),y:clamp(gesture.py+dy,-r.height/2,r.height/2)};$('.detail-view img',app).style.transform=`translate(${ui.detailPan.x}px,${ui.detailPan.y}px) scale(${ui.detailZoom})`;return;}
  if(gesture.kind==='scene'&&gesture.moved){const r=gesture.element.getBoundingClientRect();updatePan(gesture.px+dx/r.width/cam.zoom,gesture.py+dy/r.height/cam.zoom);}
});
function selectZoomPreset(preset){
  if(!ui.zoomOpen&&preset.getAttribute('aria-pressed')==='true')return setZoomOpen(true);
  setZoom(Number(preset.dataset.zoomPreset));
}
function moveZoomGesture(event,g){
  const dx=(event.clientX-g.x)/g.scale,dy=(event.clientY-g.y)/g.scale;
  if(Math.hypot(dx,dy)>8)g.moved=true;
  if(g.phase==='opening'){
    if(dy<=-16&&-dy>Math.abs(dx)*1.15){
      setZoomOpen(true);
      Object.assign(g,{phase:'ready',x:event.clientX,y:event.clientY,z:cam.zoom});
    }
    return;
  }
  if(g.phase==='dismissed')return;
  if(g.phase==='ready'){
    if(dy>=22&&dy>Math.abs(dx)*1.15){
      setZoomOpen(false);
      g.phase='dismissed';
      return;
    }
    if(Math.abs(dx)<8||Math.abs(dx)<Math.abs(dy))return;
    g.phase='adjusting';
  }
  const dial=$('.zoom-dial',app);
  if(!dial||dial.hidden)return;
  const rect=dial.getBoundingClientRect();
  const center=rect.left+rect.width/2;
  const radius=dialRadius(dial.clientWidth,dial.clientHeight)-DIAL_TICK_INSET*dial.clientWidth/390;
  const pointerAngle=x=>Math.asin(clamp((x-center)/(radius*g.scale),-.96,.96));
  const angle=angleForZoom(g.z)+pointerAngle(g.x)-pointerAngle(event.clientX);
  // A major mark within one dial pixel of the index should read as that mark.
  const aligned=zoomDialStops().find(value=>Math.abs(angleForZoom(value)-angle)*radius<=1);
  setZoom(aligned??zoomForAngle(angle));
}
// Undo the preview's pan, rotation, zoom and object-fit crop before testing the sample image.
function sourcePointFromPreview(point){
  const frame=frameTransform(cam,env),aspect=ratioNumber(ratio());
  const radians=env.roll*Math.PI/180;
  const dx=(point.x-.5-frame.x)*aspect,dy=point.y-.5-frame.y;
  const x=(dx*Math.cos(radians)+dy*Math.sin(radians))/(Math.max(aspect,.75)*frame.scale);
  const y=(dy*Math.cos(radians)-dx*Math.sin(radians))/(Math.max(aspect/.75,1)*frame.scale);
  return {x:.5+(cam.front?-x:x),y:.5+y};
}
function tapViewfinder(point){
  if(!ai.enabled||ai.paused||!supported()||ai.phase==='basic')return focusViewfinder();
  const subject=sceneSubjectAt(env.scene,sourcePointFromPreview(point));
  if(!subject){
    if(ai.subject)return toast('这里没有识别到主体，仍以'+ai.subject.name+'构图');
    if(!env.lost)ai.phase='subject-missed';
    syncPreview();
    announce('这里没有识别到主体，请点人物或物体');
    return;
  }
  ai.subject=subject;
  if(subject.kind!=='person')ai.pose=false;
  ui.locked=false;env.lost=false;
  analyze();
}
function endGesture(event,cancel=false){
  if(gesture?.kind==='zoom'&&gesture.id===event.pointerId)stopTimer('hold-zoom');
  stopTimer('hold-shutter');stopTimer('hold-focus');pointers.delete(event.pointerId);if(!gesture)return;const g=gesture;
  if(g.kind==='pinch'){if(pointers.size<2){gesture=null;render();}return;}
  if(g.id!==event.pointerId)return;gesture=null;
  if(g.kind==='ai-choice'){
    // Some touch browsers omit the first click immediately after a viewfinder drag.
    handledPointerTap=g.button;
    if(!cancel&&!g.moved&&g.button.contains(document.elementFromPoint(event.clientX,event.clientY))){
      g.button.click();
    }
    return;
  }
  if(g.kind==='ruler'){
    if(cancel||!app.contains(g.ruler))return;
    const offset=g.moved?g.x-event.clientX:event.clientX-g.center;
    setCameraRulerValue(g.key,g.value+offset*g.unitsPerPixel);
    return;
  }
  if(g.kind==='mode'){
    g.bar.style.removeProperty('--mode-drag');
    if(cancel||!g.moved)return;
    handledPointerTap=g.button;
    const dx=(event.clientX-g.x)/g.scale,dy=(event.clientY-g.y)/g.scale;
    if(dy < -28 && -dy>Math.abs(dx))return openSheet('more');
    if(Math.abs(dx)>24 && Math.abs(dx)>Math.abs(dy)){
      const modes=$$('[data-mode]',g.bar).map(b=>b.dataset.mode);
      const next=modes[clamp(modes.indexOf(cam.mode)-Math.sign(dx),0,modes.length-1)];
      if(cam.mode!==next)setMode(next);
    }
    return;
  }
  if(g.kind==='shutter'){
    if(ui.capture==='burst')finishBurst();
    else if(g.tapTarget&&!cancel){
      handledPointerTap=g.tapTarget;
      if(!g.moved&&g.tapTarget.contains(document.elementFromPoint(event.clientX,event.clientY)))capture();
    }
    return;
  }
  if(g.kind==='zoom'){
    if(!g.preset||cancel||!app.contains(g.preset))return;
    // A touch tap can arrive without a synthetic click after a swipe.
    handledPointerTap=g.preset;
    if(!g.moved&&Math.hypot(event.clientX-g.x,event.clientY-g.y)<=8*g.scale)selectZoomPreset(g.preset);
    return;
  }
  if(cancel)return;
  if(g.kind==='scene'&&!g.moved)tapViewfinder(g.point);
  if(g.kind==='detail'&&!g.moved&&ui.detailZoom>1){ui.detailZoom=1;ui.detailPan={x:0,y:0};render();}
}
document.addEventListener('pointerup',e=>endGesture(e));document.addEventListener('pointercancel',e=>endGesture(e,true));
app.addEventListener('wheel',event=>{if(ui.sheets.length)return;if(event.target.closest('.scene-hit,.zoom-control,.zoom-deck-slot')){event.preventDefault();setZoom(cam.zoom+(event.deltaY>0?-.1:.1));}else if(event.target.closest('.detail-view')&&picked()?.type==='photo'){event.preventDefault();ui.detailZoom=clamp(ui.detailZoom+(event.deltaY>0?-.2:.2),1,3);if(ui.detailZoom===1)ui.detailPan={x:0,y:0};$('.detail-view img',app).style.transform=`translate(${ui.detailPan.x}px,${ui.detailPan.y}px) scale(${ui.detailZoom})`; }},{passive:false});
app.addEventListener('dblclick',event=>{if(event.target.closest('.detail-view')&&picked()?.type==='photo'){ui.detailZoom=ui.detailZoom===1?2:1;ui.detailPan={x:0,y:0};render();}});
document.addEventListener('keydown',event=>{
  if(event.key==='Escape'){event.preventDefault();back();return;}
  if(event.target.matches('[data-toolbar-value]')&&['ArrowLeft','ArrowRight','Home','End'].includes(event.key)){
    event.preventDefault();
    const buttons=$$('.camera-top-option',app),index=buttons.indexOf(event.target);
    const next=event.key==='Home'?0:event.key==='End'?buttons.length-1:(index+(event.key==='ArrowLeft'?-1:1)+buttons.length)%buttons.length;
    buttons[next].focus({preventScroll:true});
    return;
  }
  const dialog=$('.sheet',app);if(dialog&&event.key==='Tab'){const all=$$('button:not(:disabled):not([tabindex="-1"]),input,select,[tabindex="0"]',dialog);if(!all.length)return;const first=all[0],last=all.at(-1);if(event.shiftKey&&(document.activeElement===first||document.activeElement===dialog)){event.preventDefault();last.focus();}else if(!event.shiftKey&&(document.activeElement===last||document.activeElement===dialog)){event.preventDefault();first.focus();}return;}
  if(event.target.closest('.mode-bar')&&!busy()&&['ArrowLeft','ArrowRight','ArrowUp'].includes(event.key)){
    event.preventDefault();
    if(event.key==='ArrowUp')return openSheet('more');
    const modes=$$('.mode-track [data-mode]',app).map(b=>b.dataset.mode);
    const next=modes[clamp(modes.indexOf(cam.mode)+(event.key==='ArrowLeft'?-1:1),0,modes.length-1)];
    if(next!==cam.mode)setMode(next);
    $('.mode-track .active',app)?.focus({preventScroll:true});
    return;
  }
  if(event.target.matches('[data-camera-ruler]')){
    const key=event.target.dataset.cameraRuler,spec=CAMERA_RULERS[key],value=cam[key];
    const next={Home:spec.min,End:spec.max,ArrowRight:value+spec.step,ArrowUp:value+spec.step,
      ArrowLeft:value-spec.step,ArrowDown:value-spec.step,PageUp:value+spec.step*10,PageDown:value-spec.step*10};
    if(event.key in next){event.preventDefault();setCameraRulerValue(key,next[event.key]);}
    return;
  }
  if(event.target.matches('[data-zoom-preset]')&&event.key==='ArrowUp'){event.preventDefault();setZoomOpen(true);$('.zoom-dial',app)?.focus({preventScroll:true});return;}
  if(event.target.matches('.zoom-dial')){if(['ArrowLeft','ArrowRight','ArrowUp','ArrowDown','Home','End'].includes(event.key)){event.preventDefault();setZoom(event.key==='Home'?zoomLimits()[0]:event.key==='End'?zoomLimits()[1]:cam.zoom+(['ArrowRight','ArrowUp'].includes(event.key)?.1:-.1));}return;}
  if(event.target.matches('.scene-hit')&&!busy()){if(['Enter',' '].includes(event.key)){event.preventDefault();if(event.shiftKey)focusViewfinder(true);else tapViewfinder({x:.5,y:.5});}else if(['ArrowLeft','ArrowRight','ArrowUp','ArrowDown'].includes(event.key)){event.preventDefault();updatePan(env.panX+(event.key==='ArrowLeft'?-.01:event.key==='ArrowRight'?.01:0)/cam.zoom,env.panY+(event.key==='ArrowUp'?-.01:event.key==='ArrowDown'?.01:0)/cam.zoom);}}
  if(event.target.matches('[data-corner]')&&event.key.startsWith('Arrow')){event.preventDefault();const i=Number(event.target.dataset.corner),p=ui.docCorners[i];p.x=clamp(p.x+(event.key==='ArrowLeft'?-.01:event.key==='ArrowRight'?.01:0),.02,.98);p.y=clamp(p.y+(event.key==='ArrowUp'?-.01:event.key==='ArrowDown'?.01:0),.02,.98);render();$(`[data-corner="${i}"]`,app)?.focus();}
});

// Review controls remain outside the camera product interface.
const DEMOS=[['拍摄',['photo','普通拍摄'],['tools','快捷设置'],['guiding','构图引导'],['ready','AI 滤镜推荐'],['exposure','曝光补偿'],['filters','滤镜'],['dial','变焦滚轮'],['video','视频与更多']],['成片',['album','浏览相册'],['edit','编辑副本'],['compare','比较成片']],['辅助输入',['reference','参考图片'],['preferences','构图偏好'],['settings','相机设置']]];
function renderChrome(){
  $('#phone-link').href=ui.page==='camera'&&ui.aiEntry?'?view=phone&state=ai-mode':ui.page==='camera'&&ai.enabled&&supported()?('?view=phone&state='+(ai.phase==='ready'?'ready':'guiding')+(ai.mode==='cloud'?'&ai=cloud':'')):'?view=phone';
  if(document.body.classList.contains('phone'))return;
  $('#stage-title').textContent=ui.page==='camera'?'相机 · '+cam.mode:({album:'成片 · 相册',detail:'成片 · 回看',editor:'成片 · 编辑',references:'辅助 · 参考',preferences:'辅助 · 偏好',compare:'成片 · 比较',settings:'相机 · 设置','document-review':'文档 · 四角校正','document-pages':'文档 · 页面管理'})[ui.page]||'AICamera';
  const camera=ui.page==='camera',title=camera?(ai.enabled&&supported()?(ai.phase==='ready'?'到位，再按快门。':'一次，只给一个动作。'):(isVideo()?'熟悉的录制方式。':'打开，就能拍。')):({album:'回看有条理。',detail:'这一张，值得留下。',editor:'原片始终保留。',compare:'并排看，再做选择。',references:'带着参考，回到现场。',preferences:'你的偏好，可以随时改。',settings:'把常用设置放对位置。','document-review':'对准边缘，保留一页。','document-pages':'多页记录，一次导出。'})[ui.page];
  $('#inspector-title').textContent=title||'AICamera';$('#inspector-description').textContent=camera?(ai.enabled&&supported()?'线、点和文字共同指向当前动作。采用建议倍率后，还会检查位置、水平与主体状态。':'点顶部箭头调整画幅、倒计时和拍摄参数。点倍率切换镜头，从倍率上滑后左右拖动可精细变焦。横滑底部切换模式，点当前模式可查看更多。'):'所有页面都保留明确的返回路径。未完成的编辑会提示保存，删除的成片可以撤销或从最近删除恢复。';
  if(camera&&ui.adjust==='ev')$('#inspector-description').textContent='横滑快门上方的刻度调节曝光，点左侧箭头可回到 0 EV。点取景画面收起，或直接按快门。';
  if(camera&&ui.adjust==='filters')$('#inspector-description').textContent='横滑缩略图选择滤镜，快门上方的刻度调节强度。点取景画面收起，拍摄会使用当前效果。';
  $('#scene-select').value=env.scene;$('#scene-select').disabled=busy();
  $('#simulation-controls').innerHTML=`<div class="sim-grid">${ai.enabled&&supported()?`<button data-sim="position" ${activeTarget()?'':'disabled'}>移动至建议位置</button><button data-sim="level">${Math.abs(env.roll)>1?'放平手机':'模拟倾斜'}</button>${ai.pose?'<button data-sim="pose">调整人物姿态</button>':''}<button data-sim="lost">${env.lost?'找回主体':'主体离开画面'}</button><button data-sim="network">${env.network?'模拟断网':'恢复连接'}</button>`:''}<button class="wide" data-sim="save">${env.saveFail?'恢复正常保存':'模拟保存失败'}</button></div>`;
  $$('#navigation [data-demo]').forEach(b=>b.classList.toggle('active',b.dataset.demo===navState));
  if(camera&&ui.aiEntry)$('#inspector-description').textContent='两种模式都使用示例照片。云端模式演示规划取景、校准和滤镜推荐。';
  if(camera&&ai.enabled&&supported()&&!ui.adjust)$('#inspector-description').textContent='点选画面中的人物或物体，跟随上方提示调整取景。遇到倍率或滤镜选项时，在画面下方选择。';
  if(camera&&ai.enabled&&ai.mode==='cloud'&&supported()&&!ui.adjust)$('#inspector-description').textContent='云端模式演示。点选主体并对准彩环，按建议调整倍率，画面稳定后可试选滤镜。';
  if(cameraFilmRecommendationVisible())$('#inspector-description').textContent='在取景画面下方选择原图或推荐滤镜，预览效果后即可拍摄。';
  if(aiFilmOpen())$('#inspector-description').textContent='左侧保留原图，右侧预览所选胶卷。拖动分界线比较，拍摄时使用整张滤镜效果。';
}
function fitWorkspace(){
  if(!document.body.classList.contains('phone')&&innerWidth>620){const stage=$('.device-stage'),scale=clamp(Math.min((innerHeight-168)/844,(stage.clientWidth-64)/390),.52,1);stage.style.setProperty('--stage-width',390*scale+'px');stage.style.setProperty('--stage-height',844*scale+'px');stage.style.setProperty('--phone-scale',scale);}
  $$('.mini-slot').forEach(slot=>slot.style.setProperty('--mini-scale',slot.clientWidth/390));
}
function applyDemo(name){
  if(busy())return toast('请先结束当前拍摄，再切换体验路径');
  if(ui.page==='editor'&&editDirty())return openSheet('unsaved');
  Object.keys(timers).forEach(stopTimer);ui.aiEntry=null;navState=name;ui.page='camera';ui.history=[];ui.sheets=[];ui.toolbarOption=null;ui.adjust=null;ui.adjustOpener=null;ui.zoomOpen=false;ui.edit=null;ui.locked=false;ui.toast=null;ui.detailZoom=1;ui.detailPan={x:0,y:0};ui.capture='idle';ui.countdown=0;
  cam=cameraDefaults();env={scene:'person',panX:0,panY:0,roll:0,lost:false,network:true,saveFail:false,poseOkay:false};invalidateAI('off');ai.enabled=false;ai.mode='device';ai.paused=false;ai.subject=null;ai.refId=null;ai.refPaused=false;ai.refOpen=false;ai.pose=false;ai.usePrefs=false;
  if(['guiding','ready'].includes(name)&&query.get('ai')==='cloud')ai.mode='cloud';
  if(name==='ai-mode')ui.aiEntry='choose';
  else if(name==='guiding'){ai.enabled=true;analyze();return;}
  else if(['scale','ready','pose'].includes(name)){ai.enabled=true;ai.subject={...scene().subject,kind:'person',name:'人物'};ai.phase='guiding';ai.target={zoom:1.2,x:-.055,y:0};ai.pose=name==='pose';if(name==='ready'){
    const {zoom,panX,panY}=scene();
    Object.assign(ai.target,{zoom,x:panX,y:panY});
    cam.zoom=zoom;env.panX=panX;env.panY=panY;ai.phase='ready';
  }else {if(name==='scale'){env.panX=ai.target.x;env.panY=ai.target.y;}evaluateGuidance();}}
  else if(name==='dial'){
    const zoom=Number(query.get('zoom')||10.3);
    cam.zoom=Math.round(clamp(Number.isFinite(zoom)?zoom:10.3,...zoomLimits())*10)/10;
    ui.zoomOpen=true;
  }
  else if(name==='hdr')ui.toolbarOption='hdr';
  else if(name==='exposure')ui.adjust='ev';
  else if(name==='filters'){ui.adjust='filters';cam.filter='负片';cam.strength=100;}
  else if(name==='tools')ui.sheets=['tools'];
  else if(name==='video')cam.mode='视频';
  else if(name==='album')ui.page='album';
  else if(name==='edit'){ui.selected=1;ui.page='editor';ui.history=[{page:'detail',selected:1}];initEdit();}
  else if(name==='compare'){ui.page='compare';ui.compareIds=[1,2];ui.compareChoice=null;}
  else if(name==='reference'){ui.page='references';ui.refDraft=null;}
  else if(name==='preferences'){ui.page='preferences';ui.preferenceDraft={...ai.preferences,use:false};}
  else if(name==='settings')ui.page='settings';
  render();announce('已进入'+(DEMO_LABELS[name]||'普通拍摄')+'体验。');
}
const DEMO_LABELS=Object.fromEntries(DEMOS.flatMap(group=>group.slice(1)));
function changeView(next){['experience','overview','architecture'].forEach(id=>$('#'+id).hidden=id!==next);$$('[data-view]').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.view===next)));if(next==='overview'&&!$('#overview').children.length){const cards=[['photo','普通拍摄','切换拍摄模式、镜头与快门'],['tools','快捷设置','点顶部箭头调整画幅、倒计时与水印'],['guiding','构图引导','一次突出一个动作，随现场变化更新'],['ready','AI 滤镜推荐','对齐后预览同一画面的滤镜效果'],['exposure','曝光补偿','滑动刻度调亮或调暗取景'],['filters','滤镜','横滑选择滤镜，调节效果强度'],['dial','变焦滚轮','从倍率上滑展开，左右滑动微调'],['video','视频录制','暂停、继续与录制中抓拍'],['album','成片相册','最近、拍摄组与收藏'],['edit','编辑副本','调整画面，原片保留'],['reference','参考图片','确认后应用，随时暂停'],['settings','相机设置','拍摄、操作、AI 与数据']];$('#overview').innerHTML=`<h1>一条完整的拍摄路径。</h1><p>点选任一页面进入交互。常规拍摄为主线，AI 在需要时加入。</p><div class="overview-grid">${cards.map(([state,title,note])=>`<button class="overview-card" data-demo="${state}"><div class="mini-slot"><iframe src="?view=phone&state=${state}" title="${title}页面" tabindex="-1" loading="lazy"></iframe></div><h2>${title}</h2><p>${note}</p></button>`).join('')}</div>`;}
  if(next==='architecture'&&!$('#architecture').children.length)$('#architecture').innerHTML=`<h1>简单界面，清楚的层级。</h1><p>以拍摄为起点，参数就地调整；完整页面负责需要持续注意力的任务。</p><div class="architecture-grid"><section><h2>01 / 相机</h2><ul><li>顶部：闪光灯、动态照片、快捷设置、HDR 与色彩</li><li>取景：对焦曝光、构图引导、变焦</li><li>模式：专业、录像、拍照、人像、文档，点当前模式展开更多</li><li>快门区：最近成片、拍摄、切换镜头</li></ul></section><section><h2>02 / 辅助</h2><ul><li>AI 入口：选择端侧或云端模式，点选拍摄主体</li><li>构图提示：上方查看方向，下方选择倍率或滤镜</li><li>参考图片：导入、确认、暂停与结束</li><li>构图偏好：本次应用或存为默认</li></ul></section><section><h2>03 / 成片</h2><ul><li>相册：最近、拍摄组、收藏、最近删除</li><li>回看：编辑、比较、收藏、分享、删除</li><li>编辑：裁剪、旋转、滤镜与光线</li><li>保存副本：保留原片与未完成草稿</li></ul></section></div><p class="architecture-rule">点线指引表示动作，微光框表示建议取景。采用倍率只完成倍率调整，位置与水平仍需检查。换主体、换画幅或返回相机时，重新判断现场。</p><p>更多模式包含夜景、全景、慢动作、延时、微距、高像素、长曝光与双景。硬件成像效果以真实设备实现为准，本原型验证入口、状态与操作流程。</p>`;
  requestAnimationFrame(fitWorkspace);
}
$('#navigation').innerHTML=DEMOS.map(group=>`<p class="nav-group">${group[0]}</p>${group.slice(1).map(([id,label],i)=>`<button class="navigation-button" data-demo="${id}"><small>0${i+1}</small>${label}</button>`).join('')}`).join('');
document.addEventListener('click',event=>{if(app.contains(event.target))return;const b=event.target.closest('button');if(!b)return;if(b.dataset.view)return changeView(b.dataset.view);if(b.dataset.demo){changeView('experience');return applyDemo(b.dataset.demo==='restart'?'photo':b.dataset.demo);}if(b.dataset.sim){if(busy())return toast('当前拍摄完成后再改变现场');switch(b.dataset.sim){case 'position':if(ai.target)return updatePan(ai.target.x,ai.target.y);break;case 'level':env.roll=Math.abs(env.roll)>1?0:5;evaluateGuidance();break;case 'pose':env.poseOkay=true;evaluateGuidance();break;case 'lost':env.lost=!env.lost;if(env.lost)invalidateAI('lost');else analyze();break;case 'network':toggleNetwork();break;case 'save':env.saveFail=!env.saveFail;announce(env.saveFail?'已模拟保存失败，下一张将保留为待保存。':'保存已恢复，可重试待保存成片。');break;}render();}});
$('#scene-select').addEventListener('change',event=>{if(busy())return;env.scene=event.target.value;env.panX=0;env.panY=0;env.roll=0;env.lost=false;env.poseOkay=false;cam.zoom=1;ai.subject=null;ai.pose=false;invalidateAI();if(ai.enabled&&!ai.paused)analyze();else render();announce('场景已切换，旧构图已清除。');});
window.addEventListener('resize',()=>{fitWorkspace();syncPreview();});
document.addEventListener('visibilitychange',()=>{if(!document.hidden)return;if(ui.countdown){cancelCountdown();afterShot();}if(ui.capture==='exposure'){stopTimer('exposure');afterShot();}if(['burst','interval-burst'].includes(ui.capture))finishBurst();if(ui.capture==='recording')stopRecording();invalidateAI('standby');if(ui.page==='camera')syncPreview();});
window.addEventListener('focus',()=>{if(ui.page==='camera'&&ai.enabled&&!ai.paused&&ai.phase==='standby'&&!busy()&&!ui.sheets.length)analyze();});
render();
Promise.allSettled([...new Set(Object.values(SCENES).map(s=>s.src))].map(preload)).then(results=>{
  if(results.some(r=>r.status==='rejected'))toast('部分场景未加载，请刷新本地预览');
  for(const item of library){const canvas=document.createElement('canvas');canvas.width=720;canvas.height=960;const c={...cameraDefaults(),zoom:item.zoom};if(renderFrame(canvas,{cam:c,env:{...env,scene:item.scene,panX:item.id===2?-.055:0,panY:0,roll:0}})){item.src=canvas.toDataURL('image/jpeg',.9);item.width=720;item.height=960;preload(item.src);}}
  if(prefs.composition){const {use,...values}=prefs.composition;ai.preferences={...ai.preferences,...values};ai.usePrefs=!!use;}
  const state=query.get('state');if(state)applyDemo(state);else{render();if(prefs.rememberAI&&prefs.aiDefault&&supported()&&!ui.aiEntry&&!ai.enabled)toggleAIEntry();}
});
