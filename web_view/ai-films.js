'use strict';

// Recommendations pair the prototype's sample scenes with its existing filter recipes.
const AI_FILM_SCENES = {
  person: {subject:'日光人像', looks:['负片','自然'], reason:'柔化日光下的肤色反差'},
  still:  {subject:'窗边静物', looks:['正片','清透'], reason:'让物体的色彩和轮廓更鲜明'},
  multi:  {subject:'环境人像', looks:['自然','正片'], reason:'保留人物与背景的色彩层次'},
  foliage:{subject:'露台绿植', looks:['正片','自然'], reason:'让枝叶的色彩更鲜明'},
  night:  {subject:'夜景', looks:['黑白','胶片'], reason:'突出灯光与暗部的对比'}
};
const AI_FILM_TONES = {
  '正片':'鲜明色彩', '负片':'柔暖低反差', '鲜艳':'浓郁高对比', '自然':'自然色调',
  '黑白':'黑白光影', '柔和':'低饱和', '胶片':'暖调复古', '清透':'明亮轻盈'
};

function filmSceneForSubject(scene, kind){
  return kind==='object'&&(scene==='person'||scene==='multi')?'foliage':scene;
}
function aiFilmScene(scene, mode){
  return AI_FILM_SCENES[mode==='夜景'?'night':scene] || AI_FILM_SCENES.person;
}
function aiFilmCandidates(scene, mode){
  return aiFilmScene(scene, mode).looks.slice();
}
function aiFilmReason(scene, mode){
  const {subject, looks, reason}=aiFilmScene(scene,mode);
  return `${subject}推荐<strong>${looks[0]}</strong>，${reason}。`;
}
function aiFilmTrayMarkup({scene, mode, selected='原片', src, collapsed=false, captureFilter}){
  const candidates=aiFilmCandidates(scene,mode);
  const names=[...candidates];
  for(const name of [captureFilter, selected]){
    if(name!=='原片' && FILTER_LOOKS[name] && !names.includes(name))names.unshift(name);
  }
  const heading='AI 滤镜推荐';
  const header=`<button type="button" class="ai-film-header" data-action="toggle-ai-films" aria-expanded="${!collapsed}" aria-label="${collapsed?'展开':'收起'}${heading}">
    ${icon('film-strip')}<span>${heading}</span>${icon('caret-down')}
  </button>`;
  const classes=`ai-film-tray review ${collapsed?'is-collapsed':'is-open'}`;
  if(collapsed)return `<section class="${classes}" aria-label="${heading}">${header}</section>`;
  const original=`<button type="button" class="ai-film-original" data-ai-filter="原片" aria-pressed="${selected==='原片'}" aria-label="原图">
    <i aria-hidden="true"></i><span>原图</span></button>`;
  const cards=names.map(name=>{
    const first=name===candidates[0], active=selected===name;
    const description=AI_FILM_TONES[name];
    return `<button type="button" class="ai-film-card" data-ai-filter="${esc(name)}" data-primary="${first}" aria-pressed="${active}" aria-label="${first?'首选，':''}${esc(name)}，${description}">
      <span class="ai-film-frame"><img src="${esc(src)}" alt="" draggable="false" style="filter:${cssFilter(name,100,0)}"></span>
      <span class="ai-film-caption"><b>${esc(name)}</b><small>${description}</small></span>
      ${active?'<span class="ai-film-check" aria-hidden="true">'+icon('check')+'</span>':''}
    </button>`;
  }).join('');
  return `<section class="${classes}" data-scene="${esc(scene)}" aria-label="${heading}">${header}
    <p class="ai-film-reason">${aiFilmReason(scene,mode)}</p>
    <div class="ai-film-cards" role="group" aria-label="选择推荐滤镜">${original}${cards}</div>
  </section>`;
}
