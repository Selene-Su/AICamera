function pe(e, t = 0, a = 1) {
  return Math.min(a, Math.max(t, e));
}
const K = 1e-9, qt = 480;
function It(e) {
  return !!e && [e.x, e.y, e.width, e.height].every(Number.isFinite) && e.x >= 0 && e.y >= 0 && e.width > 0 && e.height > 0 && e.x + e.width <= 1 + K && e.y + e.height <= 1 + K;
}
function Et(e, t) {
  const a = Math.min(e.x + e.width, t.x + t.width) - Math.max(e.x, t.x), n = Math.min(e.y + e.height, t.y + t.height) - Math.max(e.y, t.y);
  return Math.max(0, a) * Math.max(0, n);
}
function Jt(e, t) {
  return pe(Et(e, t) / (t.width * t.height));
}
function Ze(e, t) {
  const a = Et(e, t);
  return a / (e.width * e.height + t.width * t.height - a);
}
function Qt(e) {
  if (!Number.isFinite(e) || e < 1) throw new Error("变焦倍率必须为至少 1 的有限数值。");
  const t = 1 / e;
  return { x: (1 - t) / 2, y: (1 - t) / 2, width: t, height: t };
}
function Rt(e, t) {
  if (!Number.isSafeInteger(e) || !Number.isSafeInteger(t) || e < 1 || t < 1)
    throw new RangeError("需要有效的原图像素尺寸。");
  let a = e, n = t;
  for (; n > 0; ) {
    const i = a % n;
    a = n, n = i;
  }
  return `${e / a}:${t / a}`;
}
const Le = (e) => Math.min(1, Math.max(0, e)), k = (e) => e.width * e.height;
function Zt(e, t) {
  const a = [t.x, t.y, 1 - t.x - t.width, 1 - t.y - t.height], n = [
    (t.x - e.x) / e.width,
    (t.y - e.y) / e.height,
    (e.x + e.width - t.x - t.width) / e.width,
    (e.y + e.height - t.y - t.height) / e.height
  ];
  return Math.min(...n.map((i, o) => a[o] < 8e-3 ? 1 : Le(i / Math.min(0.055, a[o]))));
}
function $t(e, t, a, n, i) {
  const o = Math.max(t.width / e.width, t.height / e.height), s = Zt(e, t);
  if (i) return 0.78 * Le(k(e) / n) + 0.22 * s;
  const d = Math.exp(-0.5 * ((o - (a ? 0.71 : 0.84)) / 0.145) ** 2), l = Le(Math.sqrt(k(e) / n) / 0.47);
  return 0.73 * d + 0.18 * s + 0.09 * l;
}
function ea(e, t, a) {
  const n = [];
  for (const i of e)
    if (n.every((o) => Ze(i.candidate.crop, o.candidate.crop) < a) && n.push(i), n.length >= t) break;
  return n;
}
function ta(e, t, a, n) {
  if (!e.length || t.length !== e.length || t.some((c) => !Number.isFinite(c))) throw Error("构图模型候选分数无效。");
  const i = e.reduce((c, h) => k(h.crop) > k(c.crop) ? h : c), o = Math.max(a.width / i.crop.width, a.height / i.crop.height), s = [a.x, a.y, 1 - a.x - a.width, 1 - a.y - a.height], r = o >= 0.8 || s.filter((c) => c <= 2e-3).length >= 2, d = Math.max(...t), l = Math.min(...t);
  return e.map((c, h) => {
    const u = 1 - (d - t[h]) / Math.max(0.65, d - l), p = $t(c.crop, a, n, k(i.crop), r), b = (r ? 0.84 : 0.69) * p + (r ? 0.16 : 0.31) * u;
    return { candidate: c, gaic: t[h], learned: u, intent: p, protect: r, prior: b };
  });
}
function aa(e, t, a, n = !1) {
  if (!Number.isFinite(a) || t.length !== e.length || t.some((m) => !Number.isFinite(m)))
    throw Error("美学模型返回了无效分数。");
  const i = e.map((m, S) => {
    const { candidate: g, gaic: w, intent: v, protect: y, prior: T } = m, E = t[S], R = E - a, C = 100 * Le(0.8 * T + 0.2 * (0.5 + 0.5 * Math.tanh(R / 0.4))), P = Math.round(100 * k(g.crop)), N = y ? "保留环境 · " + g.label : P <= 52 ? "突出主体 · " + g.label : g.label;
    return {
      ...g,
      label: N,
      score: Math.round(C * 100) / 100,
      modelScores: { gaic: w, aesthetic: E, originalAesthetic: a, framing: v },
      reason: N + "，主体完整，保留原图面积 " + P + "%。"
    };
  });
  if (!i.length) return [];
  const o = i.reduce((m, S) => S.score > m.score ? S : m);
  let s = !1;
  if (!e[0].protect) {
    const m = i.slice().sort((w, v) => k(v.crop) - k(w.crop)), S = k(m[0].crop), g = /* @__PURE__ */ new Map();
    for (const w of m) {
      const v = k(w.crop), y = g.get(v);
      y ? y.push(w) : g.set(v, [w]);
    }
    for (const [w, v] of g) {
      const y = v.reduce((C, P) => P.score > C.score ? P : C);
      if (y.modelScores.aesthetic >= a - 0.08) continue;
      const T = w <= S * 0.36, E = m.filter((C) => k(C.crop) >= 1.5 * w && (T || C.modelScores.framing >= y.modelScores.framing - 0.1) && C.modelScores.gaic >= y.modelScores.gaic + 0.35 && C.modelScores.aesthetic >= y.modelScores.aesthetic + 0.12);
      if (!E.length) continue;
      const R = Math.max(0, Math.max(...E.map((C) => C.score)) - 2);
      if (y.score > R) {
        const C = y.score - R;
        for (const P of v)
          P.score = Math.max(0, Math.round((P.score - C) * 100) / 100), P.reason += "GAIC 与 NIMA 对较宽的取景评价更高。";
        v.includes(o) && (s = !0);
      }
    }
  }
  i.sort((m, S) => S.score - m.score);
  const r = [], d = (m) => s && k(m.crop) >= 1.5 * k(o.crop) ? k(m.crop) : 0;
  for (let m = 0; m < i.length; ) {
    const S = i[m].score;
    let g = m + 1;
    for (; g < i.length && i[g].score >= S - 1; ) g++;
    const w = i.slice(m, g).sort((v, y) => d(y) - d(v) || Math.round(y.modelScores.framing * 1e3) - Math.round(v.modelScores.framing * 1e3) || y.modelScores.gaic - v.modelScores.gaic || v.crop.x - y.crop.x || v.crop.y - y.crop.y);
    r.push(...w.map((v) => ({ ...v, score: S }))), m = g;
  }
  if (n) return r;
  const l = ea(r.map((m) => ({ candidate: m })), 3, 0.9).map((m) => m.candidate), c = l[0];
  if (!c || e[0].protect) return l;
  s && d(c) > 0 && (c.label = "环境取景 · " + c.label.replace(/^突出主体 · /, ""), c.reason = c.label + "，主体完整，两种模型都支持保留更多周围环境。");
  const h = Math.max(...r.map((m) => k(m.crop))), u = r.find((m) => k(m.crop) >= 0.985 * h);
  if (k(u.crop) < 1.5 * k(c.crop)) {
    const m = r.find((S) => k(S.crop) * 1.8 <= k(c.crop));
    return !m || l.some((S) => k(S.crop) * 1.8 <= k(c.crop)) ? l : [...l.slice(0, 2), m];
  }
  const p = [c], b = l.slice(1).find((m) => Ze(m.crop, u.crop) < 0.86);
  b && p.push(b);
  const f = "环境取景 · " + u.label.replace(/^(?:突出主体|环境取景) · /, "");
  return p.push({ ...u, label: f, reason: f + "，主体完整，保留原图面积 " + Math.round(100 * k(u.crop)) + "%。" }), p;
}
const ct = {
  subjectRetention: 0.34,
  ruleOfThirds: 0.13,
  subjectOccupancy: 0.2,
  headroom: 0.12,
  visualBalance: 0.09,
  cropQuality: 0.12
};
function Lt(e, t) {
  return [(t.x + t.width / 2 - e.x) / e.width, (t.y + t.height / 2 - e.y) / e.height];
}
function na(e, t) {
  return Jt(e, t);
}
function ia(e, t) {
  const [a, n] = Lt(e, t), i = Math.min(Math.abs(a - 1 / 3), Math.abs(a - 2 / 3)), o = Math.min(Math.abs(n - 1 / 3), Math.abs(n - 2 / 3));
  return pe(1 - Math.hypot(i, o) / 0.47);
}
function oa(e, t, a) {
  const n = a === "person" ? t.height / e.height : Math.max(t.width / e.width, t.height / e.height), i = a === "person" ? 0.66 : a === "animal" ? 0.6 : 0.53;
  return pe(1 - Math.abs(n - i) / i);
}
function ra(e, t, a) {
  const n = (t.y - e.y) / e.height;
  return pe(1 - Math.abs(n - (a === "person" ? 0.12 : 0.2)) / 0.36);
}
function sa(e, t) {
  const [a, n] = Lt(e, t);
  return pe(1 - Math.hypot(a - 0.5, n - 0.48) / 0.7);
}
function ca(e) {
  return Math.sqrt(e.width * e.height);
}
function da(e, t, a) {
  const n = {
    subjectRetention: na(e, t),
    ruleOfThirds: ia(e, t),
    subjectOccupancy: oa(e, t, a),
    headroom: ra(e, t, a),
    visualBalance: sa(e, t),
    cropQuality: ca(e)
  }, i = Object.keys(ct).reduce(
    (o, s) => o + n[s] * ct[s],
    0
  );
  return { scoreBreakdown: n, score: Math.round(i * 1e3) / 10 };
}
const la = [1, 1.25, 1.5, 2, 3];
function Tt({ supportedZoomRatios: e, maxZoomRatio: t }) {
  return (e === void 0 || Array.isArray(e) && e.every((a) => Number.isFinite(a) && a > 0)) && (t === void 0 || Number.isFinite(t) && t >= 1);
}
function ha(e, t = {}) {
  const { width: a, height: n } = e.image, { bbox: i, label: o } = e.subject;
  if (!It(i) || !Tt(t) || e.image.zoomRatio !== 1)
    throw new Error("中心变焦需要有效的主体框、1× 原帧和设备倍率。");
  const s = Rt(a, n), r = Math.min(a, n), d = Math.min(qt, r), l = /* @__PURE__ */ new Set([1, ...t.supportedZoomRatios ?? la]), c = [];
  for (const h of [...l].sort((u, p) => u - p)) {
    if (h < 1 || h > (t.maxZoomRatio ?? 1 / 0) || r / h < d) continue;
    const u = Qt(h);
    if (u.x > i.x + K || u.y > i.y + K || u.x + u.width + K < i.x + i.width || u.y + u.height + K < i.y + i.height) continue;
    const { score: p, scoreBreakdown: b } = da(u, i, o), f = h + "× 中心取景";
    c.push({
      id: e.frameId + "/zoom/" + h,
      zoomRatio: h,
      label: f,
      aspectRatio: s,
      crop: u,
      coordinateSpace: "normalized-source-image",
      sourceFrameId: e.frameId,
      score: p,
      scoreBreakdown: b,
      subjectRetention: b.subjectRetention,
      canApply: !0,
      reason: f + "，主体完整，保留原画面面积 " + Math.round(100 * u.width * u.height) + "%。"
    });
  }
  return c;
}
const ua = [
  {
    id: "gpuimage-sepia",
    name: "棕褐旧照",
    englishName: "GPUImage Sepia",
    category: "Retro",
    description: "把画面转为棕褐色单色调，亮部带有旧相纸般的暖意。",
    source: "BradLarson/GPUImage",
    sourceName: "GPUImage",
    author: "Brad Larson and GPUImage contributors",
    sourceUrl: "https://github.com/BradLarson/GPUImage/blob/167b0389bc6e9dc4bb0121550f91d8d5d6412c53/framework/Source/GPUImageSepiaFilter.m",
    license: "BSD-3-Clause",
    licenseUrl: "https://github.com/BradLarson/GPUImage/blob/167b0389bc6e9dc4bb0121550f91d8d5d6412c53/License.txt",
    licenseFile: "licenses/gpuimage-bsd-3-clause.txt",
    revision: "167b0389bc6e9dc4bb0121550f91d8d5d6412c53",
    upstreamPath: "framework/Source/GPUImageSepiaFilter.m",
    upstreamSha256: "5b7ffc259a8cb6e5de37b93c10a8d851baa52f94775433df7fcaa6fc655acf37",
    processedSha256: "941f4bc37f37656a43c8a5d54305ab250d99b6a9eb9191e7cf52c5318d271ff5",
    assetFormat: "cube",
    assetPath: "data/gpuimage-sepia.cube",
    size: 33,
    defaultIntensity: 1,
    tags: [
      "棕褐",
      "老照片",
      "暖调单色"
    ],
    recommendedScenes: [
      "街景",
      "建筑",
      "静物"
    ],
    supportedColorSpaces: [
      "sRGB"
    ],
    previewImage: "/filter-previews/gpuimage-sepia.webp",
    modifications: "项目按原始 GPUImage 颜色矩阵生成 33³ sRGB .cube，红轴最快，节点限制在 SDR 输出范围。"
  }
], ma = /* @__PURE__ */ JSON.parse('[{"id":"t3-agfa-apx-100","name":"爱克发 APX 100 街头黑白","englishName":"AGFA APX 100","category":"Monochrome","description":"用黑白灰阶勾勒街头纹理和建筑线条。","source":"t3mujinpack","sourceName":"AGFA APX 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-agfa-apx-100.rgb","size":33,"defaultIntensity":0.98,"tags":["银盐街头","黑白负片"],"recommendedScenes":["建筑","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-agfa-apx-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Black%20and%20White%20-%20AGFA%20APX%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Black and White - AGFA APX 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"d8908ce4f610d45eb39451675d9108dd6154bf0b763d0413dda06639a26f89f9","processedSha256":"e6f1ce521191f59d76762e5fa460d0ceb1b287a6cefdb19cd8b0da8c1c35d49c"},{"id":"t3-fuji-neopan-acros-100","name":"富士 100 细腻灰阶","englishName":"Fuji Neopan Acros 100","category":"Monochrome","description":"灰阶过渡细腻，适合人像和静物。","source":"t3mujinpack","sourceName":"Fuji Neopan Acros 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-neopan-acros-100.rgb","size":33,"defaultIntensity":1,"tags":["细腻灰阶","黑白负片"],"recommendedScenes":["人像","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-neopan-acros-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Black%20and%20White%20-%20Fuji%20Neopan%20Acros%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Black and White - Fuji Neopan Acros 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"a71934edddbd42aff4bc7d4f70f093220f0755fb9464c943e3aa33211e000c71","processedSha256":"56061441be96c9134f03fa18bf404b5e95a80d2fbe19002a04e4fc91452075f7"},{"id":"t3-ilford-hp5-plus-400","name":"伊尔福 HP5+ 400 纪实黑白","englishName":"Ilford HP5 Plus 400","category":"Monochrome","description":"以明暗区分人物与环境，适合街头纪实。","source":"t3mujinpack","sourceName":"Ilford HP5 Plus 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-ilford-hp5-plus-400.rgb","size":33,"defaultIntensity":1,"tags":["黑白纪实","黑白负片"],"recommendedScenes":["人像","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-ilford-hp5-plus-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Black%20and%20White%20-%20Ilford%20HP5%20Plus%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Black and White - Ilford HP5 Plus 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"753f05a4e373d4cd196624daf472ad370894ca5659090c5c02606fd8805ec1d1","processedSha256":"867ea914e84dd0956d7a53361e2e37fa742bb5028fc00c2b6e31ddd691e14aaa"},{"id":"t3-kodak-tri-x-400","name":"柯达 400 街拍黑白","englishName":"Kodak Tri-X 400","category":"Monochrome","description":"让城市线条和人物神态在黑白画面中更突出。","source":"t3mujinpack","sourceName":"Kodak Tri-X 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-tri-x-400.rgb","size":33,"defaultIntensity":1,"tags":["街拍黑白","黑白负片"],"recommendedScenes":["街拍","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-tri-x-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Black%20and%20White%20-%20Kodak%20Tri-X%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Black and White - Kodak Tri-X 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"4982b8bb2267073168839adc3915901cbb57a23810a12e730049342b7b08bf32","processedSha256":"e5bfd2666ea916837e2694b57b6bca416926fcda914da9883f8d534c7d0c6417"},{"id":"t3-agfa-vista-100","name":"爱克发 100 日光负片","englishName":"Agfa Vista 100","category":"Retro","description":"用日光负片的色调记录户外草地、衣物与街景。","source":"t3mujinpack","sourceName":"Agfa Vista 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-agfa-vista-100.rgb","size":33,"defaultIntensity":0.82,"tags":["日光负片","彩色负片"],"recommendedScenes":["日常","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-agfa-vista-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Agfa%20Vista%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Agfa Vista 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"19b4565795ea783c873e916a96ea201223249778a1a3a8aa11bd34c04640cf45","processedSha256":"0a189a69d6c2a26e451cbbf3e08b6bea766546e9d717b3c37a42c443251b3843"},{"id":"t3-fuji-pro-400h","name":"富士 400H 柔调人像","englishName":"Fuji Pro 400H","category":"Korean","description":"肤色、浅色衣物和背景之间过渡柔和，适合自然光人像。","source":"t3mujinpack","sourceName":"Fuji Pro 400H","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-pro-400h.rgb","size":33,"defaultIntensity":0.82,"tags":["清柔人像","彩色负片"],"recommendedScenes":["人像","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-pro-400h.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Fuji%20Pro%20400H.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Fuji Pro 400H.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"ad0c45098635efacadb5772d0ab2250212306be372073e342b8af24991b296c8","processedSha256":"68c205458152e4823987c614238cba57748de3c5992f6dda6338262195da22b7"},{"id":"t3-fuji-superia-400","name":"富士 400 街头彩片","englishName":"Fuji Superia 400","category":"Japanese","description":"街景中的红绿和人物肤色兼顾，适合日常快照。","source":"t3mujinpack","sourceName":"Fuji Superia 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-superia-400.rgb","size":33,"defaultIntensity":0.83,"tags":["街头日常","彩色负片"],"recommendedScenes":["街拍","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-superia-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Fuji%20Superia%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Fuji Superia 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"95569521f2a08ac20e408e8fcaf6a41bf979bf1790a202507e48f27de60317f6","processedSha256":"b97f707bea44b03205b793dcaebd012b68393d7d312f4f0cfdf385cfeb3849c4"},{"id":"t3-kodak-colorplus-200","name":"柯达 200 旅行负片","englishName":"Kodak ColorPlus 200","category":"Retro","description":"适合晴天出游，以日光下的彩墙与衣着丰富画面。","source":"t3mujinpack","sourceName":"Kodak ColorPlus 200","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-colorplus-200.rgb","size":33,"defaultIntensity":0.82,"tags":["旅行负片","彩色负片"],"recommendedScenes":["街拍","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-colorplus-200.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20ColorPlus%20200.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak ColorPlus 200.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"33c3c74fded395c54b0e8042f94b5011117c0ef296fcf587066e85218a29e19a","processedSha256":"44147f4a71cf557ec81b16eaf1aac0b53f4036d4e31152c48d3bf0c03989fcee"},{"id":"t3-kodak-ektar-100","name":"柯达 100 鲜彩负片","englishName":"Kodak Ektar 100","category":"Film","description":"不同色块分得鲜明，适合风景、水果和彩色物件。","source":"t3mujinpack","sourceName":"Kodak Ektar 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-ektar-100.rgb","size":33,"defaultIntensity":0.8,"tags":["风景彩负","彩色负片"],"recommendedScenes":["风景","美食"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-ektar-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20Ektar%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak Ektar 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"7c9df98ea781e7164444f1dc4c4bb5f18c213b898ea6357db43b8bab0f8a2b13","processedSha256":"05f5cda0a4ff0fea7e0e6e0e13942a7382dd290e426995eb92eecaf236063384"},{"id":"t3-kodak-gold-200","name":"柯达金 200 暖调负片","englishName":"Kodak Gold 200","category":"Retro","description":"日光略带暖意，适合家庭合影与旅行街景。","source":"t3mujinpack","sourceName":"Kodak Gold 200","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-gold-200.rgb","size":33,"defaultIntensity":0.83,"tags":["经典彩负","彩色负片"],"recommendedScenes":["暖光","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-gold-200.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20Gold%20200.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak Gold 200.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"9c826805918965d7b2cb57e1035d63fd2e6dc154ba4de523b7e99c4cd640107c","processedSha256":"542166a7f7da71e8a3c419eefc9993f26086b12de77722d9bb3e67d92dd6844e"},{"id":"t3-kodak-portra-400","name":"柯达 400 人像负片","englishName":"Kodak Portra 400","category":"Korean","description":"柔和表现面部与浅色衣物之间的层次，适合环境人像。","source":"t3mujinpack","sourceName":"Kodak Portra 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-portra-400.rgb","size":33,"defaultIntensity":0.85,"tags":["柔和肤色","彩色负片"],"recommendedScenes":["人像","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-portra-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20Portra%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak Portra 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"bdcbda2dfa510a88436c6ac1488b4b9eec73971ec8d8eefec3210b7e1179032b","processedSha256":"8da4e1d5fd6c63f91d19f9bddbeeee4b927e3097acc6ed8c6f1e8962a9aeef93"},{"id":"t3-kodak-ultra-max-400","name":"柯达 400 旅行街景","englishName":"Kodak Ultra Max 400","category":"Film","description":"适合同时拍到天空、阴影和彩色招牌的城市街景。","source":"t3mujinpack","sourceName":"Kodak Ultra Max 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-ultra-max-400.rgb","size":33,"defaultIntensity":0.82,"tags":["全天候彩负","彩色负片"],"recommendedScenes":["街拍","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-ultra-max-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20Ultra%20Max%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak Ultra Max 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"55d49f6a779ffdd2018a74f6a05e3bffee5159559a41c61f79dfef50f8b7eeba","processedSha256":"c6b233e812d292c119ba0b58196706f84d50a40ddb0788ec1170bbdb566b206d"},{"id":"t3-fuji-astia-100f","name":"富士 100F 柔彩反转","englishName":"Fuji Astia 100F","category":"Korean","description":"以柔和的反转片色彩表现人像、服饰和花卉。","source":"t3mujinpack","sourceName":"Fuji Astia 100F","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-astia-100f.rgb","size":33,"defaultIntensity":0.86,"tags":["轻柔人像","彩色反转片"],"recommendedScenes":["人像","美食"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-astia-100f.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Astia%20100F.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Astia 100F.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"6c32ca40f5411fa0f7d407139136869d84ebfb3a75c0529c2fa7e1207f4906e0","processedSha256":"29bccaea86de648428979142966eaaab1144014cc5b1fc6cb5e15581dd423570"},{"id":"t3-fuji-fortia-sp-50","name":"富士 SP 50 浓彩反转","englishName":"Fuji Fortia SP 50","category":"Film","description":"浓郁的色彩适合表现户外日光下的花朵和绿叶。","source":"t3mujinpack","sourceName":"Fuji Fortia SP 50","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-fortia-sp-50.rgb","size":33,"defaultIntensity":0.74,"tags":["鲜彩反转","彩色反转片"],"recommendedScenes":["风景","绿植"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-fortia-sp-50.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Fortia%20SP%2050.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Fortia SP 50.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"18e0f86015820db8333e355274389df2c177bf78412aa7a2c6ef938be021ca2b","processedSha256":"f8e9b40fe4f69b21b4f61818dbeead5c3309768b96de36524355d76e73263bbc"},{"id":"t3-fuji-provia-100f","name":"富士 100F 自然反转","englishName":"Fuji Provia 100F","category":"Japanese","description":"均衡呈现蓝天、灰墙和街角色彩，适合自然光街景。","source":"t3mujinpack","sourceName":"Fuji Provia 100F","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-provia-100f.rgb","size":33,"defaultIntensity":0.82,"tags":["写实街景","彩色反转片"],"recommendedScenes":["街拍","蓝天与水面"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-provia-100f.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Provia%20100F.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Provia 100F.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"c21646e31f8e87f521c0e2a9c7d0f392ad02649c7b8f796ab5a49db8fd1a24cc","processedSha256":"1afab6393e9f5a3f13059160926494488b2bfdbfce681f9864aaa3505b67795d"},{"id":"t3-fuji-sensia-100","name":"富士 100 日常反转","englishName":"Fuji Sensia 100","category":"Japanese","description":"以平实的反转片色调记录日常街角、庭园与旅途。","source":"t3mujinpack","sourceName":"Fuji Sensia 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-sensia-100.rgb","size":33,"defaultIntensity":0.82,"tags":["日常反转","彩色反转片"],"recommendedScenes":["日常","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-sensia-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Sensia%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Sensia 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"8fcfe3abadf4f164f85b5ef5d3a41474ec279f0f94bed4e8486080fc7e03d1c9","processedSha256":"45500e53fad128cfcce8190e1036ff27379eac223dc7630d0be0c4131633c480"},{"id":"t3-fuji-velvia-50","name":"富士 50 鲜彩风光","englishName":"Fuji Velvia 50","category":"Film","description":"强调植被和天空的饱和色彩，适合明亮的风光照片。","source":"t3mujinpack","sourceName":"Fuji Velvia 50","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-velvia-50.rgb","size":33,"defaultIntensity":0.74,"tags":["风光反转","彩色反转片"],"recommendedScenes":["风景","绿植"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-velvia-50.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Velvia%2050.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Velvia 50.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"73dbff69fd948b0a268e660c4582f78d0b7da67f0c672d49f67acfc92cc38809","processedSha256":"71e3e2ba0f42d411fa95a7eb10a31395a27a4655a35adfe6eb6c5f4ca2ba6104"},{"id":"t3-kodak-ektachrome-100-gx","name":"柯达 E100GX 暖调反转","englishName":"Kodak Ektachrome 100 GX","category":"Editorial","description":"为服饰、室内陈设和肤色带来暖调反转片的色彩。","source":"t3mujinpack","sourceName":"Kodak Ektachrome 100 GX","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-ektachrome-100-gx.rgb","size":33,"defaultIntensity":0.82,"tags":["暖调反转","彩色反转片"],"recommendedScenes":["人像","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-ektachrome-100-gx.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Kodak%20Ektachrome%20100%20GX.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Kodak Ektachrome 100 GX.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"ad9c47d583882107f873a0862cc5b9f5e57341e5a235c8e03868dee62800d4ac","processedSha256":"a20960ebcba8070659666fb692cf4d8a68d3df07df72b1293aa446652bd52028"},{"id":"t3-kodak-elite-chrome-400","name":"柯达 400 城市反转","englishName":"Kodak Elite Chrome 400","category":"Film","description":"以彩色反转片的影调记录城市建筑和开阔风景。","source":"t3mujinpack","sourceName":"Kodak Elite Chrome 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-elite-chrome-400.rgb","size":33,"defaultIntensity":0.8,"tags":["彩色反转","彩色反转片"],"recommendedScenes":["街拍","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-elite-chrome-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Kodak%20Elite%20Chrome%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Kodak Elite Chrome 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"0c0d2d1eaba1cabcc1cdd14712e8ab5a5dff878c04b2357715ad0f50f18804c0","processedSha256":"ac19bd2a7b07ea4e502077e5fac1ad5e774a1568ef18978802c68e31931fdf65"},{"id":"t3-kodak-kodachrome-64","name":"柯达克罗姆 64 经典反转","englishName":"Kodak Kodachrome 64","category":"Retro","description":"用经典彩色幻灯片的影调呈现街景与织物。","source":"t3mujinpack","sourceName":"Kodak Kodakchrome 64","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-kodachrome-64.rgb","size":33,"defaultIntensity":0.84,"tags":["经典反转","彩色反转片"],"recommendedScenes":["街拍","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-kodachrome-64.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Kodak%20Kodakchrome%2064.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Kodak Kodakchrome 64.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"6f1fbabd6ca87e599b2302bddbf8488bc7ba10e01cf66695bdd3b57702a4978d","processedSha256":"b7648f94a179ff64484cb757317cc715857a21dbaa66a9e8842b4d065b6be2cf"},{"id":"pd-polaroid-px-70","name":"宝丽来 PX-70 即时彩片","englishName":"Polaroid PX-70","category":"Retro","description":"以即时彩片的显色表现蓝天、花朵和日光人像。","source":"Pat David · Film Emulation","sourceName":"Polaroid PX-70","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-px-70.rgb","size":33,"defaultIntensity":0.73,"tags":["即时彩片","即时成像"],"recommendedScenes":["日常","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-px-70.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_consumer/polaroid_px-70.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_consumer/polaroid_px-70.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"33c0ec3aa0b5a9c2e486e30c80bce72eba92d240003f09d36f488a1d26158fbd","processedSha256":"eba9cdf4ceaa71eaffcb0fc3d98256dbd03da8ba5a862dfd445407e7f944398f"},{"id":"pd-polaroid-px-100uv-cold","name":"宝丽来 PX-100UV+ 冷显影","englishName":"Polaroid PX-100UV+ Cold","category":"Mood","description":"模拟低温显影即时片的色调，适合浅背景人像和静物。","source":"Pat David · Film Emulation","sourceName":"Polaroid PX-100UV+ Cold","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-px-100uv-cold.rgb","size":33,"defaultIntensity":0.76,"tags":["低温显影","即时成像"],"recommendedScenes":["人像","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-px-100uv-cold.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_consumer/polaroid_px-100uv%2B_cold.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_consumer/polaroid_px-100uv+_cold.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"4487e5dfba0b4b4521ffecc4ae5922e25e8f82fd200948e58b96f6d1dde63b56","processedSha256":"c9884e9f6ccb536181f05d52f1761127795777caaa704e906593d5933deb28f0"},{"id":"pd-polaroid-px-680","name":"宝丽来 PX-680 旅行快照","englishName":"Polaroid PX-680","category":"Retro","description":"带有即时片色彩的旅行快照，适合桌上静物与随手拍。","source":"Pat David · Film Emulation","sourceName":"Polaroid PX-680","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-px-680.rgb","size":33,"defaultIntensity":0.75,"tags":["即时快照","即时成像"],"recommendedScenes":["日常","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-px-680.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_consumer/polaroid_px-680.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_consumer/polaroid_px-680.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"2f41b5725fa0897071fa70e7e3b49aa1cb04a6d00522715bfecf14a74b30ec18","processedSha256":"eb2b973567236503e3d72fd798fb892f2643487c0697aa3fe0c50188afa32c96"},{"id":"pd-polaroid-time-zero-expired","name":"宝丽来时光零号过期片","englishName":"Polaroid Time Zero (Expired)","category":"Mood","description":"褪色和偏色带来过期即时片的观感，适合旧物与夜色。","source":"Pat David · Film Emulation","sourceName":"Polaroid Time Zero (Expired)","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-time-zero-expired.rgb","size":33,"defaultIntensity":0.71,"tags":["过期即时","即时成像"],"recommendedScenes":["静物","夜景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-time-zero-expired.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_consumer/polaroid_time_zero_(expired).png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_consumer/polaroid_time_zero_(expired).png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"214c546be398c45898041f33cb6df2ab6855b996b9a0599c1fdadc086821335d","processedSha256":"6dfbc4c671043793cdae9cbbb1e32945fab626216906b95a41bcf19134145dbd"},{"id":"pd-fuji-fp-100c","name":"富士 FP-100C 彩色撕拉片","englishName":"Fuji FP-100C","category":"Japanese","description":"用彩色撕拉片的色调记录环境人像与旅行街景。","source":"Pat David · Film Emulation","sourceName":"Fuji FP-100C","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-fuji-fp-100c.rgb","size":33,"defaultIntensity":0.79,"tags":["旅行即时","即时成像"],"recommendedScenes":["人像","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-fuji-fp-100c.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/fuji_fp-100c.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/fuji_fp-100c.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"7e27b2e8966a64c08d212bdfa6758dacef20e2e31d8fb6b5447b923a0b115b70","processedSha256":"5bcb237e053b4dfc9d3d7b648d6ed05226a0b8347c4fcda0487292d8a44ca17b"},{"id":"pd-fuji-fp-3000b","name":"富士 FP-3000B 黑白撕拉片","englishName":"Fuji FP-3000B","category":"Monochrome","description":"用黑白撕拉片的灰阶表现低光人物的明暗层次。","source":"Pat David · Film Emulation","sourceName":"Fuji FP-3000B","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-fuji-fp-3000b.rgb","size":33,"defaultIntensity":1,"tags":["即影黑白","即时成像"],"recommendedScenes":["人像","夜景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-fuji-fp-3000b.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/fuji_fp-3000b.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/fuji_fp-3000b.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"9b913c19e133401f11222711d822b4746a421e6324a60994f36966d6a3726cad","processedSha256":"03e3e00980d82af4461dd4c32b4df61394895b4ad07fc8585095b5b6309c0741"},{"id":"pd-polaroid-665","name":"宝丽来 665 黑白即时片","englishName":"Polaroid 665","category":"Monochrome","description":"以黑白即时片的明暗衬托人物、静物与几何轮廓。","source":"Pat David · Film Emulation","sourceName":"Polaroid 665","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-665.rgb","size":33,"defaultIntensity":1,"tags":["即时灰阶","即时成像"],"recommendedScenes":["人像","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-665.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/polaroid_665.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/polaroid_665.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"907145984f712239fcc27a8a7614ee5b7dc72dca6adbbc37e852a3456278f208","processedSha256":"3de4da34ceb60e7974d00ff8fdf92a3c7f0842b2a9bb5ccf3d03252f92985aef"},{"id":"pd-polaroid-669","name":"宝丽来 669 经典即时彩片","englishName":"Polaroid 669","category":"Retro","description":"用复古即时片的色彩拍摄桌面静物与旅行人像。","source":"Pat David · Film Emulation","sourceName":"Polaroid 669","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-669.rgb","size":33,"defaultIntensity":0.79,"tags":["即时经典","即时成像"],"recommendedScenes":["人像","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-669.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/polaroid_669.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/polaroid_669.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"75850c511afa7879e924ae7b30dca2aa4bdd7c7376e4d7f9194442cdb4a3eeb5","processedSha256":"4378476d046a6a5fc594f472e925cd13dbb5037833fe22d5d07bd656266e4a91"},{"id":"pd-polaroid-690","name":"宝丽来 690 暮光即时片","englishName":"Polaroid 690","category":"Mood","description":"适合室内旧物与夕照，让即时片的色彩融入暖光。","source":"Pat David · Film Emulation","sourceName":"Polaroid 690","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-690.rgb","size":33,"defaultIntensity":0.76,"tags":["即时氛围","即时成像"],"recommendedScenes":["静物","暖光"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-690.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/polaroid_690.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/polaroid_690.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"dee45961789dfdbf5a97cb403e232f3c81eb93647834ed8d05b42c1f23c95a60","processedSha256":"f590b2e7b9535e21bcb216c4a6db2515c6ba4699f0810fed33400c1dfc11b68e"},{"id":"pd-polaroid-polachrome","name":"宝丽来即显幻灯片","englishName":"Polaroid Polachrome","category":"Editorial","description":"即时反转片的色彩适合轮廓简洁的街景与静物。","source":"Pat David · Film Emulation","sourceName":"Polaroid Polachrome","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-polachrome.rgb","size":33,"defaultIntensity":0.8,"tags":["即时幻灯","即时成像"],"recommendedScenes":["建筑","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-polachrome.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/colorslide/polaroid_polachrome.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"colorslide/polaroid_polachrome.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"73506919a5a005f20ad99807797e0b05c354a43395bd806b007603af40daeb7d","processedSha256":"ea637e9ec7121964526f2690da73f3ac55a87e9c19c0a9a47e1b3ba452053b0c"},{"id":"pd-lomography-x-pro-slide-200","name":"乐魔 200 交叉显影","englishName":"Lomography X-Pro Slide 200","category":"Cinematic","description":"色相偏移打破原有的冷暖关系，适合城市夜景与人物。","source":"Pat David · Film Emulation","sourceName":"Lomography X-Pro Slide 200","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-lomography-x-pro-slide-200.rgb","size":33,"defaultIntensity":0.72,"tags":["交叉显影","正片负冲"],"recommendedScenes":["夜景","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-lomography-x-pro-slide-200.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/colorslide/lomography_x-pro_slide_200.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"colorslide/lomography_x-pro_slide_200.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"dd5bc2dc1d32b1b7d90c846f7c74dbb5926458a7f1933a5bdd4c7c3b42163fd6","processedSha256":"b5021b69e8acce3f7611aee4a47e6d4283e772d9d39a71b39e16b6aebcc1653f"},{"id":"pd-agfa-precisa-100","name":"爱克发 100 风光反转","englishName":"Agfa Precisa 100","category":"Film","description":"适合日照下的户外风景，让天空、亮墙与红绿色块形成对照。","source":"Pat David · Film Emulation","sourceName":"Agfa Precisa 100","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-agfa-precisa-100.rgb","size":33,"defaultIntensity":0.82,"tags":["反转风景","彩色反转片"],"recommendedScenes":["风景","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-agfa-precisa-100.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/colorslide/agfa_precisa_100.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"colorslide/agfa_precisa_100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"db60a3882733319b9496d11493ced91585dbe462756543d95b478f326eb824cd","processedSha256":"accc48a5f71b5655fba6d6076268fdb8b41e3d680b902a77c2f047d796311ebb"},{"id":"pd-fuji-superia-reala-100","name":"富士 100 自然日光","englishName":"Fuji Superia Reala 100","category":"Japanese","description":"自然地呈现日光静物与街头人像的色彩层次。","source":"Pat David · Film Emulation","sourceName":"Fuji Superia Reala 100","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-fuji-superia-reala-100.rgb","size":33,"defaultIntensity":0.84,"tags":["清晰日常","彩色负片"],"recommendedScenes":["日常","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-fuji-superia-reala-100.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/negative_color/fuji_superia_reala_100.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"negative_color/fuji_superia_reala_100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"19050e927641288b6d0de753c68e6c1283a531b74d20edb51d3a3fb0786f8981","processedSha256":"7a51be39ee008ab9a83178bfe009276beff0942754f7201c34d83af88af90a9d"},{"id":"pd-kodak-elite-100-xpro","name":"柯达 100 正片负冲","englishName":"Kodak Elite 100 XPRO","category":"Cinematic","description":"用交叉显影的偏色处理霓虹招牌、街景与舞台灯光。","source":"Pat David · Film Emulation","sourceName":"Kodak Elite 100 XPRO","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-kodak-elite-100-xpro.rgb","size":33,"defaultIntensity":0.72,"tags":["交叉色调","交叉显影"],"recommendedScenes":["夜景","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-kodak-elite-100-xpro.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/negative_color/kodak_elite_100_xpro.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"negative_color/kodak_elite_100_xpro.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"b5d69a800d76cd1c92423f8126cc2dba9c5dc1e0a8d825934a8854be13ca7aa5","processedSha256":"64ef0657522fcee2f109a479ec04be6e62f82a179152db1caa5f2879b2773e4b"},{"id":"pd-agfa-ultra-color-100","name":"爱克发绚彩 100","englishName":"Agfa Ultra Color 100","category":"Editorial","description":"适合表现水果、服饰与产品上的大面积鲜明色块。","source":"Pat David · Film Emulation","sourceName":"Agfa Ultra Color 100","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-agfa-ultra-color-100.rgb","size":33,"defaultIntensity":0.74,"tags":["彩色物件","彩色负片"],"recommendedScenes":["美食","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-agfa-ultra-color-100.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/negative_color/agfa_ultra_color_100.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"negative_color/agfa_ultra_color_100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"e028bd17e9119bdb6eaf202b566a01b7456f0d7756a56187fa875b36f546a311","processedSha256":"126801a157cb5e9ac8da5c62d3ad23ae28b2b8a1009d187195bbb2425adbd4f4"},{"id":"pd-lomography-redscale-100","name":"乐魔红调 100","englishName":"Lomography Redscale 100","category":"Mood","description":"把整体色相推向红暖色，适合夕照、舞台灯光和剪影。","source":"Pat David · Film Emulation","sourceName":"Lomography Redscale 100","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-lomography-redscale-100.rgb","size":33,"defaultIntensity":0.66,"tags":["红调负片","彩色负片"],"recommendedScenes":["暖光","夜景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-lomography-redscale-100.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/negative_color/lomography_redscale_100.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"negative_color/lomography_redscale_100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"857902b54bd10888a28cb871fd1cf5380b63b1550146a8546d0f961b75283e7f","processedSha256":"50e78d503c003bcf3defbb3c71a66497ba86a435baa9ce174bc6040961d959b4"},{"id":"pd-rollei-ortho-25","name":"禄来 25 正色黑白","englishName":"Rollei Ortho 25","category":"Monochrome","description":"以正色黑白片的灰阶区分不同颜色，适合彩色静物与红色面料。","source":"Pat David · Film Emulation","sourceName":"Rollei Ortho 25","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-rollei-ortho-25.rgb","size":33,"defaultIntensity":1,"tags":["正色黑白","黑白负片"],"recommendedScenes":["建筑","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-rollei-ortho-25.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/bw/rollei_ortho_25.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"bw/rollei_ortho_25.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"b1adacf51d7c7f773ee25072626668f897dcc6516709e306311881d4d5446262","processedSha256":"2767cc416a86efb6daa7e367b81118ed89b3172ac1a0fb42823d84d27216601a"},{"id":"pd-kodak-hie-hs-infra","name":"柯达 HIE 红外风格黑白","englishName":"Kodak HIE (HS Infra)","category":"Monochrome","description":"用普通彩照模拟红外黑白的灰阶，适合天空与绿植同框的风景。","source":"Pat David · Film Emulation","sourceName":"Kodak HIE (HS Infra)","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-kodak-hie-hs-infra.rgb","size":33,"defaultIntensity":1,"tags":["红外风格","黑白负片"],"recommendedScenes":["绿植","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-kodak-hie-hs-infra.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/bw/kodak_hie_(hs_infra).png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"bw/kodak_hie_(hs_infra).png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"babe8e4e438734da32e891cb31653dac8963fec41c518c868edef2b725021063","processedSha256":"6c38a7a7f3732a6d25927e08bfa4ab8693b39ba349664fd864f3c0078e91469f"},{"id":"pd-kodak-bw-400-cn","name":"柯达 BW400CN 染料黑白","englishName":"Kodak BW 400 CN","category":"Monochrome","description":"把人像与街景的色彩转成灰阶，模拟染料型黑白负片的影调。","source":"Pat David · Film Emulation","sourceName":"Kodak BW 400 CN","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-kodak-bw-400-cn.rgb","size":33,"defaultIntensity":1,"tags":["染料黑白","黑白负片"],"recommendedScenes":["人像","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-kodak-bw-400-cn.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/bw/kodak_bw_400_cn.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"bw/kodak_bw_400_cn.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"f0a86dcf58188e0191d1c2e2230ca8133d9e8e459c4646f7a6c08884fe623830","processedSha256":"1107ca8462510e5b4c7663f2d29f574dce1ddd2d7487a23e96325d3db7b50713"},{"id":"slay-amber","name":"琥珀晚照","englishName":"slay Amber","category":"Cinematic","description":"暖亮部与温和的对比适合夕照下的风景和户外人像。","source":"slay camera LUTs","sourceName":"slay Amber","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-amber.rgb","size":33,"defaultIntensity":0.8,"tags":["金色时刻","电影调色"],"recommendedScenes":["暖光","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-amber.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-01-amber.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-01-amber.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"5912a5761bb9663901ae1a311add997055390e94972f77fe32407d88dca20b08","processedSha256":"1b295a72f9bb3b978a50c75563398bd7e31abc561eabea8d7e104ae78b847337"},{"id":"slay-fade","name":"哑光褪色","englishName":"slay Fade","category":"Mood","description":"抬高黑位、降低饱和度并柔化高光，让照片带上淡淡的褪色感。","source":"slay camera LUTs","sourceName":"slay Fade","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-fade.rgb","size":33,"defaultIntensity":0.82,"tags":["哑光褪色","低饱和"],"recommendedScenes":["日常","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-fade.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-02-fade.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-02-fade.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"0fc029d88a11c13abad35729c4a665ccd4bccfe8fb841d89874ab6c74651dc96","processedSha256":"6440ee86e28ffc43ddaba954cc84c19b90638be7838692b4a72e77a73386fbcd"},{"id":"slay-neon","name":"青紫霓虹","englishName":"slay Neon","category":"Cinematic","description":"用青色暗部与品红亮部表现城市招牌和夜间灯光。","source":"slay camera LUTs","sourceName":"slay Neon","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-neon.rgb","size":33,"defaultIntensity":0.75,"tags":["城市霓虹","冷暖分色"],"recommendedScenes":["夜景","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-neon.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-03-neon.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-03-neon.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"07ac89f666c74e638d79fb28f4de5a5e18ae47bfc9ba04bb5c50e005555e7141","processedSha256":"766df7fa10a6dd9ce911ef30936d08257c337b504d77a2651ea94c13b4dfe0d2"},{"id":"slay-film","name":"青影暖肤","englishName":"slay Film","category":"Cinematic","description":"青色阴影衬托偏暖的肤色，适合环境人像与城市夜景。","source":"slay camera LUTs","sourceName":"slay Film","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-film.rgb","size":33,"defaultIntensity":0.78,"tags":["电影对比","冷暖分色"],"recommendedScenes":["人像","夜景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-film.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-04-film.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-04-film.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"d846f24a0ce3affbeaa5f3969b0dde5b54018a9aedf7e46614bf963fffbf4738","processedSha256":"7e11ade757d77159d0210e59639648338727c7b7fefaa876b80d240bcd9868f1"},{"id":"slay-portrait","name":"柔光肖像","englishName":"slay Portrait","category":"Korean","description":"柔和的对比与高光过渡适合近景人像，突出面部的光影层次。","source":"slay camera LUTs","sourceName":"slay Portrait","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-portrait.rgb","size":33,"defaultIntensity":0.82,"tags":["柔光肖像","柔和对比"],"recommendedScenes":["人像","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-portrait.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-05-portrait.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-05-portrait.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"432898146d41e061db1d36d37f89130d1394fb9f4eb13e80630e18e10d2cc895","processedSha256":"c2036366359a40827d55177ce6156033044816fec79cc0009d6caf847bf00258"}]'), pa = `#HaldCLUT Presets

* **Black and White** (by [Pat David](http://blog.patdavid.net/2013/08/film-emulation-presets-in-gmic-gimp.html))
* **Instant (consumer)** (by [Pat David](http://blog.patdavid.net/2013/08/film-emulation-presets-in-gmic-gimp.html))
* **Instant (pro)** (by [Pat David](http://blog.patdavid.net/2013/08/film-emulation-presets-in-gmic-gimp.html))
* **Negative (color)** (by [Pat David](http://blog.patdavid.net/2013/08/film-emulation-presets-in-gmic-gimp.html))
* **Negative (new)** (by [Pat David](http://blog.patdavid.net/2013/08/film-emulation-presets-in-gmic-gimp.html))
* **Negative (old)** (by [Pat David](http://blog.patdavid.net/2013/08/film-emulation-presets-in-gmic-gimp.html))
* **PictureFX** (by [Marc Roovers](http://www.digicrea.be/haldclut-set-style-a-la-nik-software/))
* **Print films** (by [Juan Melara](http://juanmelara.com.au/print-film-emulation-luts-for-download))
* **Slide (color)** (by [Pat David](http://blog.patdavid.net/2013/08/film-emulation-presets-in-gmic-gimp.html))

<a rel="license" href="http://creativecommons.org/licenses/by-sa/4.0/"><img alt="Creative Commons License" style="border-width:0" src="https://i.creativecommons.org/l/by-sa/4.0/88x31.png" /></a><br />This work is licensed under a <a rel="license" href="http://creativecommons.org/licenses/by-sa/4.0/">Creative Commons Attribution-ShareAlike 4.0 International License</a>.

*The trademarked names which may appear in the filenames of the HaldCLUT images are there for informational purposes only. They serve only to inform the user which film stock the given HaldCLUT image is designed to approximate. As there is no way to convey this information other than by using the trademarked name, we believe this constitutes fair use. Neither the publisher nor the authors are affiliated with or endorsed by the companies that own the trademarks.*

`, fa = `Attribution-ShareAlike 4.0 International

=======================================================================

Creative Commons Corporation ("Creative Commons") is not a law firm and
does not provide legal services or legal advice. Distribution of
Creative Commons public licenses does not create a lawyer-client or
other relationship. Creative Commons makes its licenses and related
information available on an "as-is" basis. Creative Commons gives no
warranties regarding its licenses, any material licensed under their
terms and conditions, or any related information. Creative Commons
disclaims all liability for damages resulting from their use to the
fullest extent possible.

Using Creative Commons Public Licenses

Creative Commons public licenses provide a standard set of terms and
conditions that creators and other rights holders may use to share
original works of authorship and other material subject to copyright
and certain other rights specified in the public license below. The
following considerations are for informational purposes only, are not
exhaustive, and do not form part of our licenses.

     Considerations for licensors: Our public licenses are
     intended for use by those authorized to give the public
     permission to use material in ways otherwise restricted by
     copyright and certain other rights. Our licenses are
     irrevocable. Licensors should read and understand the terms
     and conditions of the license they choose before applying it.
     Licensors should also secure all rights necessary before
     applying our licenses so that the public can reuse the
     material as expected. Licensors should clearly mark any
     material not subject to the license. This includes other CC-
     licensed material, or material used under an exception or
     limitation to copyright. More considerations for licensors:
    wiki.creativecommons.org/Considerations_for_licensors

     Considerations for the public: By using one of our public
     licenses, a licensor grants the public permission to use the
     licensed material under specified terms and conditions. If
     the licensor's permission is not necessary for any reason--for
     example, because of any applicable exception or limitation to
     copyright--then that use is not regulated by the license. Our
     licenses grant only permissions under copyright and certain
     other rights that a licensor has authority to grant. Use of
     the licensed material may still be restricted for other
     reasons, including because others have copyright or other
     rights in the material. A licensor may make special requests,
     such as asking that all changes be marked or described.
     Although not required by our licenses, you are encouraged to
     respect those requests where reasonable. More considerations
     for the public:
    wiki.creativecommons.org/Considerations_for_licensees

=======================================================================

Creative Commons Attribution-ShareAlike 4.0 International Public
License

By exercising the Licensed Rights (defined below), You accept and agree
to be bound by the terms and conditions of this Creative Commons
Attribution-ShareAlike 4.0 International Public License ("Public
License"). To the extent this Public License may be interpreted as a
contract, You are granted the Licensed Rights in consideration of Your
acceptance of these terms and conditions, and the Licensor grants You
such rights in consideration of benefits the Licensor receives from
making the Licensed Material available under these terms and
conditions.


Section 1 -- Definitions.

  a. Adapted Material means material subject to Copyright and Similar
     Rights that is derived from or based upon the Licensed Material
     and in which the Licensed Material is translated, altered,
     arranged, transformed, or otherwise modified in a manner requiring
     permission under the Copyright and Similar Rights held by the
     Licensor. For purposes of this Public License, where the Licensed
     Material is a musical work, performance, or sound recording,
     Adapted Material is always produced where the Licensed Material is
     synched in timed relation with a moving image.

  b. Adapter's License means the license You apply to Your Copyright
     and Similar Rights in Your contributions to Adapted Material in
     accordance with the terms and conditions of this Public License.

  c. BY-SA Compatible License means a license listed at
     creativecommons.org/compatiblelicenses, approved by Creative
     Commons as essentially the equivalent of this Public License.

  d. Copyright and Similar Rights means copyright and/or similar rights
     closely related to copyright including, without limitation,
     performance, broadcast, sound recording, and Sui Generis Database
     Rights, without regard to how the rights are labeled or
     categorized. For purposes of this Public License, the rights
     specified in Section 2(b)(1)-(2) are not Copyright and Similar
     Rights.

  e. Effective Technological Measures means those measures that, in the
     absence of proper authority, may not be circumvented under laws
     fulfilling obligations under Article 11 of the WIPO Copyright
     Treaty adopted on December 20, 1996, and/or similar international
     agreements.

  f. Exceptions and Limitations means fair use, fair dealing, and/or
     any other exception or limitation to Copyright and Similar Rights
     that applies to Your use of the Licensed Material.

  g. License Elements means the license attributes listed in the name
     of a Creative Commons Public License. The License Elements of this
     Public License are Attribution and ShareAlike.

  h. Licensed Material means the artistic or literary work, database,
     or other material to which the Licensor applied this Public
     License.

  i. Licensed Rights means the rights granted to You subject to the
     terms and conditions of this Public License, which are limited to
     all Copyright and Similar Rights that apply to Your use of the
     Licensed Material and that the Licensor has authority to license.

  j. Licensor means the individual(s) or entity(ies) granting rights
     under this Public License.

  k. Share means to provide material to the public by any means or
     process that requires permission under the Licensed Rights, such
     as reproduction, public display, public performance, distribution,
     dissemination, communication, or importation, and to make material
     available to the public including in ways that members of the
     public may access the material from a place and at a time
     individually chosen by them.

  l. Sui Generis Database Rights means rights other than copyright
     resulting from Directive 96/9/EC of the European Parliament and of
     the Council of 11 March 1996 on the legal protection of databases,
     as amended and/or succeeded, as well as other essentially
     equivalent rights anywhere in the world.

  m. You means the individual or entity exercising the Licensed Rights
     under this Public License. Your has a corresponding meaning.


Section 2 -- Scope.

  a. License grant.

       1. Subject to the terms and conditions of this Public License,
          the Licensor hereby grants You a worldwide, royalty-free,
          non-sublicensable, non-exclusive, irrevocable license to
          exercise the Licensed Rights in the Licensed Material to:

            a. reproduce and Share the Licensed Material, in whole or
               in part; and

            b. produce, reproduce, and Share Adapted Material.

       2. Exceptions and Limitations. For the avoidance of doubt, where
          Exceptions and Limitations apply to Your use, this Public
          License does not apply, and You do not need to comply with
          its terms and conditions.

       3. Term. The term of this Public License is specified in Section
          6(a).

       4. Media and formats; technical modifications allowed. The
          Licensor authorizes You to exercise the Licensed Rights in
          all media and formats whether now known or hereafter created,
          and to make technical modifications necessary to do so. The
          Licensor waives and/or agrees not to assert any right or
          authority to forbid You from making technical modifications
          necessary to exercise the Licensed Rights, including
          technical modifications necessary to circumvent Effective
          Technological Measures. For purposes of this Public License,
          simply making modifications authorized by this Section 2(a)
          (4) never produces Adapted Material.

       5. Downstream recipients.

            a. Offer from the Licensor -- Licensed Material. Every
               recipient of the Licensed Material automatically
               receives an offer from the Licensor to exercise the
               Licensed Rights under the terms and conditions of this
               Public License.

            b. Additional offer from the Licensor -- Adapted Material.
               Every recipient of Adapted Material from You
               automatically receives an offer from the Licensor to
               exercise the Licensed Rights in the Adapted Material
               under the conditions of the Adapter's License You apply.

            c. No downstream restrictions. You may not offer or impose
               any additional or different terms or conditions on, or
               apply any Effective Technological Measures to, the
               Licensed Material if doing so restricts exercise of the
               Licensed Rights by any recipient of the Licensed
               Material.

       6. No endorsement. Nothing in this Public License constitutes or
          may be construed as permission to assert or imply that You
          are, or that Your use of the Licensed Material is, connected
          with, or sponsored, endorsed, or granted official status by,
          the Licensor or others designated to receive attribution as
          provided in Section 3(a)(1)(A)(i).

  b. Other rights.

       1. Moral rights, such as the right of integrity, are not
          licensed under this Public License, nor are publicity,
          privacy, and/or other similar personality rights; however, to
          the extent possible, the Licensor waives and/or agrees not to
          assert any such rights held by the Licensor to the limited
          extent necessary to allow You to exercise the Licensed
          Rights, but not otherwise.

       2. Patent and trademark rights are not licensed under this
          Public License.

       3. To the extent possible, the Licensor waives any right to
          collect royalties from You for the exercise of the Licensed
          Rights, whether directly or through a collecting society
          under any voluntary or waivable statutory or compulsory
          licensing scheme. In all other cases the Licensor expressly
          reserves any right to collect such royalties.


Section 3 -- License Conditions.

Your exercise of the Licensed Rights is expressly made subject to the
following conditions.

  a. Attribution.

       1. If You Share the Licensed Material (including in modified
          form), You must:

            a. retain the following if it is supplied by the Licensor
               with the Licensed Material:

                 i. identification of the creator(s) of the Licensed
                    Material and any others designated to receive
                    attribution, in any reasonable manner requested by
                    the Licensor (including by pseudonym if
                    designated);

                ii. a copyright notice;

               iii. a notice that refers to this Public License;

                iv. a notice that refers to the disclaimer of
                    warranties;

                 v. a URI or hyperlink to the Licensed Material to the
                    extent reasonably practicable;

            b. indicate if You modified the Licensed Material and
               retain an indication of any previous modifications; and

            c. indicate the Licensed Material is licensed under this
               Public License, and include the text of, or the URI or
               hyperlink to, this Public License.

       2. You may satisfy the conditions in Section 3(a)(1) in any
          reasonable manner based on the medium, means, and context in
          which You Share the Licensed Material. For example, it may be
          reasonable to satisfy the conditions by providing a URI or
          hyperlink to a resource that includes the required
          information.

       3. If requested by the Licensor, You must remove any of the
          information required by Section 3(a)(1)(A) to the extent
          reasonably practicable.

  b. ShareAlike.

     In addition to the conditions in Section 3(a), if You Share
     Adapted Material You produce, the following conditions also apply.

       1. The Adapter's License You apply must be a Creative Commons
          license with the same License Elements, this version or
          later, or a BY-SA Compatible License.

       2. You must include the text of, or the URI or hyperlink to, the
          Adapter's License You apply. You may satisfy this condition
          in any reasonable manner based on the medium, means, and
          context in which You Share Adapted Material.

       3. You may not offer or impose any additional or different terms
          or conditions on, or apply any Effective Technological
          Measures to, Adapted Material that restrict exercise of the
          rights granted under the Adapter's License You apply.


Section 4 -- Sui Generis Database Rights.

Where the Licensed Rights include Sui Generis Database Rights that
apply to Your use of the Licensed Material:

  a. for the avoidance of doubt, Section 2(a)(1) grants You the right
     to extract, reuse, reproduce, and Share all or a substantial
     portion of the contents of the database;

  b. if You include all or a substantial portion of the database
     contents in a database in which You have Sui Generis Database
     Rights, then the database in which You have Sui Generis Database
     Rights (but not its individual contents) is Adapted Material,
     including for purposes of Section 3(b); and

  c. You must comply with the conditions in Section 3(a) if You Share
     all or a substantial portion of the contents of the database.

For the avoidance of doubt, this Section 4 supplements and does not
replace Your obligations under this Public License where the Licensed
Rights include other Copyright and Similar Rights.


Section 5 -- Disclaimer of Warranties and Limitation of Liability.

  a. UNLESS OTHERWISE SEPARATELY UNDERTAKEN BY THE LICENSOR, TO THE
     EXTENT POSSIBLE, THE LICENSOR OFFERS THE LICENSED MATERIAL AS-IS
     AND AS-AVAILABLE, AND MAKES NO REPRESENTATIONS OR WARRANTIES OF
     ANY KIND CONCERNING THE LICENSED MATERIAL, WHETHER EXPRESS,
     IMPLIED, STATUTORY, OR OTHER. THIS INCLUDES, WITHOUT LIMITATION,
     WARRANTIES OF TITLE, MERCHANTABILITY, FITNESS FOR A PARTICULAR
     PURPOSE, NON-INFRINGEMENT, ABSENCE OF LATENT OR OTHER DEFECTS,
     ACCURACY, OR THE PRESENCE OR ABSENCE OF ERRORS, WHETHER OR NOT
     KNOWN OR DISCOVERABLE. WHERE DISCLAIMERS OF WARRANTIES ARE NOT
     ALLOWED IN FULL OR IN PART, THIS DISCLAIMER MAY NOT APPLY TO YOU.

  b. TO THE EXTENT POSSIBLE, IN NO EVENT WILL THE LICENSOR BE LIABLE
     TO YOU ON ANY LEGAL THEORY (INCLUDING, WITHOUT LIMITATION,
     NEGLIGENCE) OR OTHERWISE FOR ANY DIRECT, SPECIAL, INDIRECT,
     INCIDENTAL, CONSEQUENTIAL, PUNITIVE, EXEMPLARY, OR OTHER LOSSES,
     COSTS, EXPENSES, OR DAMAGES ARISING OUT OF THIS PUBLIC LICENSE OR
     USE OF THE LICENSED MATERIAL, EVEN IF THE LICENSOR HAS BEEN
     ADVISED OF THE POSSIBILITY OF SUCH LOSSES, COSTS, EXPENSES, OR
     DAMAGES. WHERE A LIMITATION OF LIABILITY IS NOT ALLOWED IN FULL OR
     IN PART, THIS LIMITATION MAY NOT APPLY TO YOU.

  c. The disclaimer of warranties and limitation of liability provided
     above shall be interpreted in a manner that, to the extent
     possible, most closely approximates an absolute disclaimer and
     waiver of all liability.


Section 6 -- Term and Termination.

  a. This Public License applies for the term of the Copyright and
     Similar Rights licensed here. However, if You fail to comply with
     this Public License, then Your rights under this Public License
     terminate automatically.

  b. Where Your right to use the Licensed Material has terminated under
     Section 6(a), it reinstates:

       1. automatically as of the date the violation is cured, provided
          it is cured within 30 days of Your discovery of the
          violation; or

       2. upon express reinstatement by the Licensor.

     For the avoidance of doubt, this Section 6(b) does not affect any
     right the Licensor may have to seek remedies for Your violations
     of this Public License.

  c. For the avoidance of doubt, the Licensor may also offer the
     Licensed Material under separate terms or conditions or stop
     distributing the Licensed Material at any time; however, doing so
     will not terminate this Public License.

  d. Sections 1, 5, 6, 7, and 8 survive termination of this Public
     License.


Section 7 -- Other Terms and Conditions.

  a. The Licensor shall not be bound by any additional or different
     terms or conditions communicated by You unless expressly agreed.

  b. Any arrangements, understandings, or agreements regarding the
     Licensed Material not stated herein are separate from and
     independent of the terms and conditions of this Public License.


Section 8 -- Interpretation.

  a. For the avoidance of doubt, this Public License does not, and
     shall not be interpreted to, reduce, limit, restrict, or impose
     conditions on any use of the Licensed Material that could lawfully
     be made without permission under this Public License.

  b. To the extent possible, if any provision of this Public License is
     deemed unenforceable, it shall be automatically reformed to the
     minimum extent necessary to make it enforceable. If the provision
     cannot be reformed, it shall be severed from this Public License
     without affecting the enforceability of the remaining terms and
     conditions.

  c. No term or condition of this Public License will be waived and no
     failure to comply consented to unless expressly agreed to by the
     Licensor.

  d. Nothing in this Public License constitutes or may be interpreted
     as a limitation upon, or waiver of, any privileges and immunities
     that apply to the Licensor or You, including from the legal
     processes of any jurisdiction or authority.


=======================================================================

Creative Commons is not a party to its public
licenses. Notwithstanding, Creative Commons may elect to apply one of
its public licenses to material it publishes and in those instances
will be considered the “Licensor.” The text of the Creative Commons
public licenses is dedicated to the public domain under the CC0 Public
Domain Dedication. Except for the limited purpose of indicating that
material is shared under a Creative Commons public license or as
otherwise permitted by the Creative Commons policies published at
creativecommons.org/policies, Creative Commons does not authorize the
use of the trademark "Creative Commons" or any other trademark or logo
of Creative Commons without its prior written consent including,
without limitation, in connection with any unauthorized modifications
to any of its public licenses or any other arrangements,
understandings, or agreements concerning use of licensed material. For
the avoidance of doubt, this paragraph does not form part of the
public licenses.

Creative Commons may be contacted at creativecommons.org.

`, ga = `Copyright (c) 2012, Brad Larson, Ben Cochran, Hugues Lismonde, Keitaroh Kobayashi, Alaric Cole, Matthew Clark, Jacob Gundersen, Chris Williams.
All rights reserved.

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.
Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.
Neither the name of the GPUImage framework nor the names of its contributors may be used to endorse or promote products derived from this software without specific prior written permission.
THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
`, ba = `Attribution 4.0 International

=======================================================================

Creative Commons Corporation ("Creative Commons") is not a law firm and
does not provide legal services or legal advice. Distribution of
Creative Commons public licenses does not create a lawyer-client or
other relationship. Creative Commons makes its licenses and related
information available on an "as-is" basis. Creative Commons gives no
warranties regarding its licenses, any material licensed under their
terms and conditions, or any related information. Creative Commons
disclaims all liability for damages resulting from their use to the
fullest extent possible.

Using Creative Commons Public Licenses

Creative Commons public licenses provide a standard set of terms and
conditions that creators and other rights holders may use to share
original works of authorship and other material subject to copyright
and certain other rights specified in the public license below. The
following considerations are for informational purposes only, are not
exhaustive, and do not form part of our licenses.

     Considerations for licensors: Our public licenses are
     intended for use by those authorized to give the public
     permission to use material in ways otherwise restricted by
     copyright and certain other rights. Our licenses are
     irrevocable. Licensors should read and understand the terms
     and conditions of the license they choose before applying it.
     Licensors should also secure all rights necessary before
     applying our licenses so that the public can reuse the
     material as expected. Licensors should clearly mark any
     material not subject to the license. This includes other CC-
     licensed material, or material used under an exception or
     limitation to copyright. More considerations for licensors:
    wiki.creativecommons.org/Considerations_for_licensors

     Considerations for the public: By using one of our public
     licenses, a licensor grants the public permission to use the
     licensed material under specified terms and conditions. If
     the licensor's permission is not necessary for any reason--for
     example, because of any applicable exception or limitation to
     copyright--then that use is not regulated by the license. Our
     licenses grant only permissions under copyright and certain
     other rights that a licensor has authority to grant. Use of
     the licensed material may still be restricted for other
     reasons, including because others have copyright or other
     rights in the material. A licensor may make special requests,
     such as asking that all changes be marked or described.
     Although not required by our licenses, you are encouraged to
     respect those requests where reasonable. More considerations
     for the public:
    wiki.creativecommons.org/Considerations_for_licensees

=======================================================================

Creative Commons Attribution 4.0 International Public License

By exercising the Licensed Rights (defined below), You accept and agree
to be bound by the terms and conditions of this Creative Commons
Attribution 4.0 International Public License ("Public License"). To the
extent this Public License may be interpreted as a contract, You are
granted the Licensed Rights in consideration of Your acceptance of
these terms and conditions, and the Licensor grants You such rights in
consideration of benefits the Licensor receives from making the
Licensed Material available under these terms and conditions.


Section 1 -- Definitions.

  a. Adapted Material means material subject to Copyright and Similar
     Rights that is derived from or based upon the Licensed Material
     and in which the Licensed Material is translated, altered,
     arranged, transformed, or otherwise modified in a manner requiring
     permission under the Copyright and Similar Rights held by the
     Licensor. For purposes of this Public License, where the Licensed
     Material is a musical work, performance, or sound recording,
     Adapted Material is always produced where the Licensed Material is
     synched in timed relation with a moving image.

  b. Adapter's License means the license You apply to Your Copyright
     and Similar Rights in Your contributions to Adapted Material in
     accordance with the terms and conditions of this Public License.

  c. Copyright and Similar Rights means copyright and/or similar rights
     closely related to copyright including, without limitation,
     performance, broadcast, sound recording, and Sui Generis Database
     Rights, without regard to how the rights are labeled or
     categorized. For purposes of this Public License, the rights
     specified in Section 2(b)(1)-(2) are not Copyright and Similar
     Rights.

  d. Effective Technological Measures means those measures that, in the
     absence of proper authority, may not be circumvented under laws
     fulfilling obligations under Article 11 of the WIPO Copyright
     Treaty adopted on December 20, 1996, and/or similar international
     agreements.

  e. Exceptions and Limitations means fair use, fair dealing, and/or
     any other exception or limitation to Copyright and Similar Rights
     that applies to Your use of the Licensed Material.

  f. Licensed Material means the artistic or literary work, database,
     or other material to which the Licensor applied this Public
     License.

  g. Licensed Rights means the rights granted to You subject to the
     terms and conditions of this Public License, which are limited to
     all Copyright and Similar Rights that apply to Your use of the
     Licensed Material and that the Licensor has authority to license.

  h. Licensor means the individual(s) or entity(ies) granting rights
     under this Public License.

  i. Share means to provide material to the public by any means or
     process that requires permission under the Licensed Rights, such
     as reproduction, public display, public performance, distribution,
     dissemination, communication, or importation, and to make material
     available to the public including in ways that members of the
     public may access the material from a place and at a time
     individually chosen by them.

  j. Sui Generis Database Rights means rights other than copyright
     resulting from Directive 96/9/EC of the European Parliament and of
     the Council of 11 March 1996 on the legal protection of databases,
     as amended and/or succeeded, as well as other essentially
     equivalent rights anywhere in the world.

  k. You means the individual or entity exercising the Licensed Rights
     under this Public License. Your has a corresponding meaning.


Section 2 -- Scope.

  a. License grant.

       1. Subject to the terms and conditions of this Public License,
          the Licensor hereby grants You a worldwide, royalty-free,
          non-sublicensable, non-exclusive, irrevocable license to
          exercise the Licensed Rights in the Licensed Material to:

            a. reproduce and Share the Licensed Material, in whole or
               in part; and

            b. produce, reproduce, and Share Adapted Material.

       2. Exceptions and Limitations. For the avoidance of doubt, where
          Exceptions and Limitations apply to Your use, this Public
          License does not apply, and You do not need to comply with
          its terms and conditions.

       3. Term. The term of this Public License is specified in Section
          6(a).

       4. Media and formats; technical modifications allowed. The
          Licensor authorizes You to exercise the Licensed Rights in
          all media and formats whether now known or hereafter created,
          and to make technical modifications necessary to do so. The
          Licensor waives and/or agrees not to assert any right or
          authority to forbid You from making technical modifications
          necessary to exercise the Licensed Rights, including
          technical modifications necessary to circumvent Effective
          Technological Measures. For purposes of this Public License,
          simply making modifications authorized by this Section 2(a)
          (4) never produces Adapted Material.

       5. Downstream recipients.

            a. Offer from the Licensor -- Licensed Material. Every
               recipient of the Licensed Material automatically
               receives an offer from the Licensor to exercise the
               Licensed Rights under the terms and conditions of this
               Public License.

            b. No downstream restrictions. You may not offer or impose
               any additional or different terms or conditions on, or
               apply any Effective Technological Measures to, the
               Licensed Material if doing so restricts exercise of the
               Licensed Rights by any recipient of the Licensed
               Material.

       6. No endorsement. Nothing in this Public License constitutes or
          may be construed as permission to assert or imply that You
          are, or that Your use of the Licensed Material is, connected
          with, or sponsored, endorsed, or granted official status by,
          the Licensor or others designated to receive attribution as
          provided in Section 3(a)(1)(A)(i).

  b. Other rights.

       1. Moral rights, such as the right of integrity, are not
          licensed under this Public License, nor are publicity,
          privacy, and/or other similar personality rights; however, to
          the extent possible, the Licensor waives and/or agrees not to
          assert any such rights held by the Licensor to the limited
          extent necessary to allow You to exercise the Licensed
          Rights, but not otherwise.

       2. Patent and trademark rights are not licensed under this
          Public License.

       3. To the extent possible, the Licensor waives any right to
          collect royalties from You for the exercise of the Licensed
          Rights, whether directly or through a collecting society
          under any voluntary or waivable statutory or compulsory
          licensing scheme. In all other cases the Licensor expressly
          reserves any right to collect such royalties.


Section 3 -- License Conditions.

Your exercise of the Licensed Rights is expressly made subject to the
following conditions.

  a. Attribution.

       1. If You Share the Licensed Material (including in modified
          form), You must:

            a. retain the following if it is supplied by the Licensor
               with the Licensed Material:

                 i. identification of the creator(s) of the Licensed
                    Material and any others designated to receive
                    attribution, in any reasonable manner requested by
                    the Licensor (including by pseudonym if
                    designated);

                ii. a copyright notice;

               iii. a notice that refers to this Public License;

                iv. a notice that refers to the disclaimer of
                    warranties;

                 v. a URI or hyperlink to the Licensed Material to the
                    extent reasonably practicable;

            b. indicate if You modified the Licensed Material and
               retain an indication of any previous modifications; and

            c. indicate the Licensed Material is licensed under this
               Public License, and include the text of, or the URI or
               hyperlink to, this Public License.

       2. You may satisfy the conditions in Section 3(a)(1) in any
          reasonable manner based on the medium, means, and context in
          which You Share the Licensed Material. For example, it may be
          reasonable to satisfy the conditions by providing a URI or
          hyperlink to a resource that includes the required
          information.

       3. If requested by the Licensor, You must remove any of the
          information required by Section 3(a)(1)(A) to the extent
          reasonably practicable.

       4. If You Share Adapted Material You produce, the Adapter's
          License You apply must not prevent recipients of the Adapted
          Material from complying with this Public License.


Section 4 -- Sui Generis Database Rights.

Where the Licensed Rights include Sui Generis Database Rights that
apply to Your use of the Licensed Material:

  a. for the avoidance of doubt, Section 2(a)(1) grants You the right
     to extract, reuse, reproduce, and Share all or a substantial
     portion of the contents of the database;

  b. if You include all or a substantial portion of the database
     contents in a database in which You have Sui Generis Database
     Rights, then the database in which You have Sui Generis Database
     Rights (but not its individual contents) is Adapted Material; and

  c. You must comply with the conditions in Section 3(a) if You Share
     all or a substantial portion of the contents of the database.

For the avoidance of doubt, this Section 4 supplements and does not
replace Your obligations under this Public License where the Licensed
Rights include other Copyright and Similar Rights.


Section 5 -- Disclaimer of Warranties and Limitation of Liability.

  a. UNLESS OTHERWISE SEPARATELY UNDERTAKEN BY THE LICENSOR, TO THE
     EXTENT POSSIBLE, THE LICENSOR OFFERS THE LICENSED MATERIAL AS-IS
     AND AS-AVAILABLE, AND MAKES NO REPRESENTATIONS OR WARRANTIES OF
     ANY KIND CONCERNING THE LICENSED MATERIAL, WHETHER EXPRESS,
     IMPLIED, STATUTORY, OR OTHER. THIS INCLUDES, WITHOUT LIMITATION,
     WARRANTIES OF TITLE, MERCHANTABILITY, FITNESS FOR A PARTICULAR
     PURPOSE, NON-INFRINGEMENT, ABSENCE OF LATENT OR OTHER DEFECTS,
     ACCURACY, OR THE PRESENCE OR ABSENCE OF ERRORS, WHETHER OR NOT
     KNOWN OR DISCOVERABLE. WHERE DISCLAIMERS OF WARRANTIES ARE NOT
     ALLOWED IN FULL OR IN PART, THIS DISCLAIMER MAY NOT APPLY TO YOU.

  b. TO THE EXTENT POSSIBLE, IN NO EVENT WILL THE LICENSOR BE LIABLE
     TO YOU ON ANY LEGAL THEORY (INCLUDING, WITHOUT LIMITATION,
     NEGLIGENCE) OR OTHERWISE FOR ANY DIRECT, SPECIAL, INDIRECT,
     INCIDENTAL, CONSEQUENTIAL, PUNITIVE, EXEMPLARY, OR OTHER LOSSES,
     COSTS, EXPENSES, OR DAMAGES ARISING OUT OF THIS PUBLIC LICENSE OR
     USE OF THE LICENSED MATERIAL, EVEN IF THE LICENSOR HAS BEEN
     ADVISED OF THE POSSIBILITY OF SUCH LOSSES, COSTS, EXPENSES, OR
     DAMAGES. WHERE A LIMITATION OF LIABILITY IS NOT ALLOWED IN FULL OR
     IN PART, THIS LIMITATION MAY NOT APPLY TO YOU.

  c. The disclaimer of warranties and limitation of liability provided
     above shall be interpreted in a manner that, to the extent
     possible, most closely approximates an absolute disclaimer and
     waiver of all liability.


Section 6 -- Term and Termination.

  a. This Public License applies for the term of the Copyright and
     Similar Rights licensed here. However, if You fail to comply with
     this Public License, then Your rights under this Public License
     terminate automatically.

  b. Where Your right to use the Licensed Material has terminated under
     Section 6(a), it reinstates:

       1. automatically as of the date the violation is cured, provided
          it is cured within 30 days of Your discovery of the
          violation; or

       2. upon express reinstatement by the Licensor.

     For the avoidance of doubt, this Section 6(b) does not affect any
     right the Licensor may have to seek remedies for Your violations
     of this Public License.

  c. For the avoidance of doubt, the Licensor may also offer the
     Licensed Material under separate terms or conditions or stop
     distributing the Licensed Material at any time; however, doing so
     will not terminate this Public License.

  d. Sections 1, 5, 6, 7, and 8 survive termination of this Public
     License.


Section 7 -- Other Terms and Conditions.

  a. The Licensor shall not be bound by any additional or different
     terms or conditions communicated by You unless expressly agreed.

  b. Any arrangements, understandings, or agreements regarding the
     Licensed Material not stated herein are separate from and
     independent of the terms and conditions of this Public License.


Section 8 -- Interpretation.

  a. For the avoidance of doubt, this Public License does not, and
     shall not be interpreted to, reduce, limit, restrict, or impose
     conditions on any use of the Licensed Material that could lawfully
     be made without permission under this Public License.

  b. To the extent possible, if any provision of this Public License is
     deemed unenforceable, it shall be automatically reformed to the
     minimum extent necessary to make it enforceable. If the provision
     cannot be reformed, it shall be severed from this Public License
     without affecting the enforceability of the remaining terms and
     conditions.

  c. No term or condition of this Public License will be waived and no
     failure to comply consented to unless expressly agreed to by the
     Licensor.

  d. Nothing in this Public License constitutes or may be interpreted
     as a limitation upon, or waiver of, any privileges and immunities
     that apply to the Licensor or You, including from the legal
     processes of any jurisdiction or authority.


=======================================================================

Creative Commons is not a party to its public
licenses. Notwithstanding, Creative Commons may elect to apply one of
its public licenses to material it publishes and in those instances
will be considered the “Licensor.” The text of the Creative Commons
public licenses is dedicated to the public domain under the CC0 Public
Domain Dedication. Except for the limited purpose of indicating that
material is shared under a Creative Commons public license or as
otherwise permitted by the Creative Commons policies published at
creativecommons.org/policies, Creative Commons does not authorize the
use of the trademark "Creative Commons" or any other trademark or logo
of Creative Commons without its prior written consent including,
without limitation, in connection with any unauthorized modifications
to any of its public licenses or any other arrangements,
understandings, or agreements concerning use of licensed material. For
the avoidance of doubt, this paragraph does not form part of the
public licenses.

Creative Commons may be contacted at creativecommons.org.

`, ya = `MIT License

Copyright (c) 2017 João Almeida

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
`, U = [0.2126, 0.7152, 0.0722], Te = { floor: 5 / 255, shoulder: 6 / 255 };
function wa(e, t) {
  const a = t > e, n = a ? 1 - e : e, i = a ? 1 - t : t, o = Math.min(n, Te.floor), s = Te.shoulder, r = o + s - i;
  if (r <= 0) return t;
  const d = Math.min(n, o + s * s / (s + r));
  return a ? 1 - d : d;
}
function Pt(e, t, a, n) {
  const i = Math.max(a / Math.max(1e-8, 1 - e), -t / Math.max(1e-8, e)), o = 1 - n;
  if (i <= o) return 1;
  const s = i - o;
  return (o + n * s / (n + s)) / i;
}
const Ee = (e) => e <= 0.04045 ? e / 12.92 : ((e + 0.055) / 1.055) ** 2.4, ze = (e) => e <= 31308e-7 ? 12.92 * e : 1.055 * e ** (1 / 2.4) - 0.055;
function A(e, t, a) {
  const n = Math.min(1, Math.max(0, (a - e) / (t - e)));
  return n * n * (3 - 2 * n);
}
function Sa(e) {
  const t = 1 - A(0.12, 0.56, e), a = A(0.48, 0.91, e);
  return { shadows: t, midtones: 1 - t - a, highlights: a };
}
function va([e, t, a]) {
  const n = Math.max(e, t, a), i = n - Math.min(e, t, a), o = Math.atan2(Math.sqrt(3) * (t - a), 2 * e - t - a) * 180 / Math.PI, s = A(-16, 20, o) * (1 - A(47, 92, o)), r = i / Math.max(1e-3, n);
  return s * A(0.065, 0.38, i) * (1 - A(0.7, 0.98, r));
}
function Ca(e, t, a) {
  if (e <= 0 || e >= 1) return e;
  const n = a.exposureEV + a.shadowEV * t.shadows + a.highlightEV * t.highlights, i = 0.1845 / (1 - 0.1845), o = i * (e / (1 - e) / i) ** a.contrast * 2 ** n;
  return o / (1 + o);
}
function Ia(e, t) {
  if (t.presetId === "standard") return e;
  const a = Ee(e[0]), n = Ee(e[1]), i = Ee(e[2]), o = a * U[0] + n * U[1] + i * U[2];
  if (o < 1e-8 || o > 1 - 1e-8) return e;
  const s = ze(o), r = Sa(s), d = Ca(o, r, t.base), l = A(0.065, 0.22, s) * (1 - A(0.82, 0.984, s)), c = o + (d - o) * l, { style: h } = t, u = va(e) * h.skinProtection, p = Math.min(...e), b = Math.max(...e), f = b - p, m = A(0, 0.18, p) * (1 - A(0.78, 1, b)), S = 1 + (h.saturation - 1) * (1 - 0.72 * u) * (h.saturation > 1 ? m * (1 - 0.65 * f) : 1), g = c > o ? (1 - c) / (1 - o) : c / o, w = r.shadows * h.shadows[0] + r.midtones * h.midtones[0] + r.highlights * h.highlights[0], v = r.shadows * h.shadows[1] + r.midtones * h.midtones[1] + r.highlights * h.highlights[1], y = A(0.045, 0.24, s) * (1 - A(0.73, 0.99, s)), T = A(-0.065, 0.1, e[2] - e[0]) * A(-0.17, -0.01, e[2] - e[1]), E = A(0.02, 0.48, w) * T, R = y * (1 - 0.9 * u) * (1 - 0.63 * f) * (1 - 0.97 * E), C = w + 0.55 * v, P = 0.12 * w - 0.52 * v, N = -1.1 * w + 0.4 * v, F = (c + (a - o) * g) * 2 ** (C * R), _ = (c + (n - o) * g) * 2 ** (P * R), q = (c + (i - o) * g) * 2 ** (N * R), Y = c / (F * U[0] + _ * U[1] + q * U[2]), z = (F * Y - c) * S, W = (_ * Y - c) * S, X = (q * Y - c) * S, Ue = Pt(c, Math.min(z, W, X), Math.max(z, W, X), 0.09), je = 0.76 * A(0.72, 0.98, b) * A(0.52, 0.94, f), J = (fe, ie) => {
    const oe = ze(c + Ue * ie);
    return oe + je * (fe - oe);
  };
  return [J(e[0], z), J(e[1], W), J(e[2], X)];
}
function dt(e, t) {
  const a = Ee(e), n = 2 ** t;
  return ze(a * n / (1 + a * (n - 1))) - e;
}
function ne(e) {
  const t = {
    ...e,
    base: {
      ...e.base,
      get temperature() {
        return t.style.midtones[0];
      },
      get tint() {
        return t.style.midtones[1];
      },
      get saturation() {
        return t.style.saturation;
      },
      get shadows() {
        return dt(0.25, this.shadowEV);
      },
      get highlights() {
        return dt(0.75, this.highlightEV);
      }
    }
  };
  return t;
}
const Ea = ne({
  presetId: "standard",
  name: "标准",
  englishName: "Standard",
  description: "忠实保留画面的固有色与明暗层次。",
  swatch: "#738b88",
  swatchLight: "#cfdfd5",
  base: { exposureEV: 0, contrast: 1, shadowEV: 0, highlightEV: 0 },
  style: {
    shadows: [0, 0],
    midtones: [0, 0],
    highlights: [0, 0],
    saturation: 1,
    skinProtection: 0
  },
  defaultFilterConfig: { presetId: "standard", paletteX: 0.5, paletteY: 0.5, intensity: 1 },
  profile: [0.53, 0.4, 0.42, 0, 0],
  subjects: ["other"],
  recommendedScenes: ["日常记录", "光线均衡"],
  reasonTemplate: "保留当前明暗和色彩"
}), Ra = ne({
  presetId: "rose_gold",
  name: "玫瑰金",
  englishName: "Rose Gold",
  description: "微暖的玫瑰色中间调，配合柔和阴影。",
  swatch: "#a2646c",
  swatchLight: "#edc4ac",
  base: { exposureEV: 0.09, contrast: 0.93, shadowEV: 0.26, highlightEV: -0.1 },
  style: {
    shadows: [-0.08, 0.26],
    midtones: [0.23, 0.64],
    highlights: [0.35, 0.24],
    saturation: 0.93,
    skinProtection: 0.8
  },
  defaultFilterConfig: { presetId: "rose_gold", paletteX: 0.55, paletteY: 0.47, intensity: 0.84 },
  profile: [0.59, 0.29, 0.39, 0.05, -0.1],
  subjects: ["person"],
  recommendedScenes: ["柔光人像", "低饱和室内"],
  reasonTemplate: "以柔和玫瑰调衔接中间色"
}), La = ne({
  presetId: "amber",
  name: "琥珀色",
  englishName: "Amber",
  description: "偏琥珀的暖影与略深的层次。",
  swatch: "#975021",
  swatchLight: "#efb65f",
  base: { exposureEV: -0.12, contrast: 1.11, shadowEV: -0.19, highlightEV: -0.13 },
  style: {
    shadows: [0.26, 0.24],
    midtones: [0.9, 0.14],
    highlights: [0.38, -0.15],
    saturation: 0.96,
    skinProtection: 0.72
  },
  defaultFilterConfig: { presetId: "amber", paletteX: 0.53, paletteY: 0.52, intensity: 0.87 },
  profile: [0.39, 0.39, 0.33, 0.23, -0.02],
  subjects: ["object", "animal"],
  recommendedScenes: ["木质静物", "暖光"],
  reasonTemplate: "用琥珀色加深暖色层次"
}), Ta = ne({
  presetId: "gold",
  name: "金色",
  englishName: "Gold",
  description: "金黄高光、轻亮暗部与鲜明色彩。",
  swatch: "#a78524",
  swatchLight: "#f4db77",
  base: { exposureEV: 0.13, contrast: 1.01, shadowEV: 0.08, highlightEV: -0.13 },
  style: {
    shadows: [-0.12, -0.1],
    midtones: [0.44, -0.27],
    highlights: [0.88, -0.16],
    saturation: 1.14,
    skinProtection: 0.74
  },
  defaultFilterConfig: { presetId: "gold", paletteX: 0.53, paletteY: 0.45, intensity: 0.83 },
  profile: [0.63, 0.35, 0.49, 0.32, 0.06],
  subjects: ["object"],
  recommendedScenes: ["日照静物", "金色时刻"],
  reasonTemplate: "以金黄和较高明度突出暖色"
}), Pa = ne({
  presetId: "cool",
  name: "冷调",
  englishName: "Cool",
  description: "蓝青中间调与清晰的灰阶对比。",
  swatch: "#496c98",
  swatchLight: "#bbd5e6",
  base: { exposureEV: 0.01, contrast: 1.05, shadowEV: -0.06, highlightEV: -0.12 },
  style: {
    shadows: [-0.78, -0.12],
    midtones: [-0.63, -0.22],
    highlights: [-0.08, 0.11],
    saturation: 0.92,
    skinProtection: 0.86
  },
  defaultFilterConfig: { presetId: "cool", paletteX: 0.55, paletteY: 0.51, intensity: 0.83 },
  profile: [0.46, 0.38, 0.45, -0.26, 0.04],
  subjects: ["other"],
  recommendedScenes: ["阴天", "蓝色物体"],
  reasonTemplate: "用蓝青色延续冷色氛围"
}), ka = ne({
  presetId: "neutral",
  name: "中性",
  englishName: "Neutral",
  description: "压低彩度和反差，柔化鲜明的色彩。",
  swatch: "#837e86",
  swatchLight: "#d5cbc7",
  base: { exposureEV: -0.025, contrast: 0.87, shadowEV: 0.22, highlightEV: -0.24 },
  style: {
    shadows: [-0.11, 0.04],
    midtones: [-0.03, -0.035],
    highlights: [0.08, 0.04],
    saturation: 0.72,
    skinProtection: 0.56
  },
  defaultFilterConfig: { presetId: "neutral", paletteX: 0.46, paletteY: 0.48, intensity: 0.88 },
  profile: [0.51, 0.74, 0.67, 0, 0.05],
  subjects: ["person", "animal"],
  recommendedScenes: ["强光", "高饱和场景"],
  reasonTemplate: "柔化高彩度或强反差"
}), le = [Ea, Ra, La, Ta, Pa, ka], Na = new Map(le.map((e) => [e.presetId, e]));
function Aa(e) {
  const t = Na.get(e);
  if (!t) throw new RangeError("未知滤镜 " + e);
  return t;
}
const Ma = ["Film", "Cinematic", "Japanese", "Korean", "Retro", "Editorial", "Mood", "Monochrome"], xa = { min: [0, 0, 0], max: [1, 1, 1] };
function he(e, t = 256) {
  if (!Number.isInteger(e) || e < 2 || e > t) throw new RangeError("LUT 边长须为 2 至 " + t + " 的整数");
}
function kt(e, t, a, n = xa) {
  if (he(e), he(a, 65), t.length !== e ** 3 * 3) throw new RangeError("RGB 数据长度与 LUT 边长不符");
  if (n.min.length !== 3 || n.max.length !== 3 || !n.min.every((c, h) => Number.isFinite(c) && Number.isFinite(n.max[h]) && c < n.max[h]))
    throw new RangeError("输入 DOMAIN 每个通道必须有有限且递增的上下界");
  const i = new Uint8Array(a ** 3 * 3), o = t instanceof Float32Array ? 255 : 1, s = [0, 1, 2].map((c) => Array.from({ length: a }, (h, u) => {
    const p = (u / (a - 1) - n.min[c]) / (n.max[c] - n.min[c]), b = Math.max(0, Math.min(1, p)) * (e - 1), f = Math.min(e - 2, Math.floor(b));
    return { low: f, f: b - f };
  })), r = 3 * e, d = r * e;
  let l = 0;
  for (const c of s[2]) for (const h of s[1]) for (const u of s[0]) {
    const p = 3 * u.low + r * h.low + d * c.low;
    for (let b = 0; b < 3; b++) {
      const f = p + b, m = ((1 - u.f) * t[f] + u.f * t[f + 3]) * (1 - h.f) + ((1 - u.f) * t[f + r] + u.f * t[f + r + 3]) * h.f, S = ((1 - u.f) * t[f + d] + u.f * t[f + d + 3]) * (1 - h.f) + ((1 - u.f) * t[f + d + r] + u.f * t[f + d + r + 3]) * h.f, g = (m + (S - m) * c.f) * o;
      i[l++] = Math.round(Math.max(0, Math.min(255, g)));
    }
  }
  return { size: a, data: i };
}
function Fa(e, t) {
  if (he(t, 65), e.length !== t ** 3 * 3) throw new RangeError("RGB8 长度应为 size³ × 3");
  return { size: t, data: e };
}
const lt = {
  MIT: [/Permission is hereby granted/i, /THE SOFTWARE IS PROVIDED/i],
  "BSD-3-Clause": [/Redistribution and use in source and binary forms/i, /neither the name/i],
  "BSD-2-Clause": [/Redistribution and use in source and binary forms/i, /THIS SOFTWARE IS PROVIDED/i],
  "Apache-2.0": [/Apache License/i, /Version 2\.0/i],
  "CC0-1.0": [/CC0 1\.0 Universal/i],
  "CC-BY-4.0": [/Attribution 4\.0 International/i, /Creative Commons/i],
  "CC-BY-SA-4.0": [/Attribution-ShareAlike 4\.0 International/i, /Creative Commons/i],
  "GPL-3.0-or-later": [/GNU GENERAL PUBLIC LICENSE/i, /Version 3/i]
}, Ua = [
  "id",
  "name",
  "description",
  "source",
  "sourceName",
  "sourceUrl",
  "author",
  "revision",
  "upstreamPath",
  "license",
  "licenseUrl",
  "licenseFile",
  "assetFormat",
  "assetPath",
  "category",
  "previewImage",
  "upstreamSha256",
  "processedSha256"
];
function ht(e) {
  return /^[a-zA-Z\d_][a-zA-Z\d_./ -]*$/.test(e) && e.split("/").every((t) => t !== "" && t !== "." && t !== "..");
}
function Nt(e, t) {
  if (!e || typeof e != "object") throw new TypeError("滤镜清单项必须是对象");
  const a = e;
  for (const s of Ua) if (typeof a[s] != "string" || !a[s].trim()) throw new Error("滤镜记录缺少 " + s);
  const n = e;
  if (!/^[a-z0-9]+(?:[-_][a-z0-9]+)*$/.test(n.id)) throw new Error("无效的滤镜 ID " + n.id);
  if (!Ma.includes(n.category)) throw new Error("未知滤镜分类 " + n.category);
  const i = t[n.licenseFile] ?? "";
  if (!Object.hasOwn(lt, n.license) || !ht(n.licenseFile) || !n.licenseFile.startsWith("licenses/") || !Object.hasOwn(t, n.licenseFile) || i.trim().length < 200 || !lt[n.license].every((s) => s.test(i)))
    throw new Error("许可无法验证或缺少本地许可全文 " + n.id);
  for (const s of [n.sourceUrl, n.licenseUrl]) {
    let r;
    try {
      r = new URL(s);
    } catch {
      throw new Error("授权与来源需要完整 HTTPS 地址 " + n.id);
    }
    if (r.protocol !== "https:") throw new Error("来源与许可需要 HTTPS 地址 " + n.id);
  }
  if (![n.upstreamSha256, n.processedSha256].every((s) => /^[a-f0-9]{64}$/.test(s))) throw new Error("来源或处理后文件缺少 SHA-256 " + n.id);
  const o = { rgb8: ".rgb", cube: ".cube", hald: ".png" };
  if (!Object.hasOwn(o, n.assetFormat) || !ht(n.assetPath) || !n.assetPath.startsWith("data/") || !n.assetPath.toLowerCase().endsWith(o[n.assetFormat])) throw new Error("资产路径与格式不符 " + n.id);
  if (he(n.size, 65), !Number.isFinite(n.defaultIntensity) || n.defaultIntensity < 0 || n.defaultIntensity > 1) throw new Error("默认强度超出 0 至 1");
  for (const s of [n.tags, n.recommendedScenes, n.supportedColorSpaces])
    if (!Array.isArray(s) || !s.length || !s.every((r) => typeof r == "string" && !!r.trim())) throw new Error("标签、场景和色彩空间需要非空条目");
  if (!n.supportedColorSpaces.includes("sRGB")) throw new Error("当前渲染管线需要 sRGB LUT " + n.id);
  if (n.previewImage !== "current-frame" && n.previewImage !== "/filter-previews/" + n.id + ".webp") throw new Error("预览图路径必须与滤镜 ID 一致");
  return n;
}
const ja = /* @__PURE__ */ Object.assign({ "../assets/gpuimage.json": ua, "../assets/manifest.json": ma }), Ga = /* @__PURE__ */ Object.assign({ "/public/licenses/Natron-upstream-README.md": pa, "/public/licenses/Pat-David-CC-BY-SA-4.0.txt": fa, "/public/licenses/gpuimage-bsd-3-clause.txt": ga, "/public/licenses/slay-CC-BY-4.0.txt": ba, "/public/licenses/t3mujinpack-MIT.txt": ya }), ce = {};
for (const [e, t] of Object.entries(Ga)) {
  const a = "licenses/" + e.slice(e.lastIndexOf("/") + 1);
  if (Object.hasOwn(ce, a) && t !== ce[a]) throw new Error("许可文件名称冲突 " + a);
  ce[a] = t;
}
const Oa = {
  standard: "Editorial",
  neutral: "Editorial",
  rose_gold: "Korean",
  amber: "Retro",
  gold: "Film",
  cool: "Cinematic"
}, ut = (e) => (e === "rose_gold" ? "roseGold" : e) + ".ts", At = le.map((e) => ({
  id: e.presetId,
  name: e.name,
  englishName: e.englishName,
  category: Oa[e.presetId],
  description: e.description,
  source: "AI Camera B 本地仓库",
  sourceName: e.englishName,
  author: "Selene / AI Camera B",
  sourceUrl: "",
  revision: "478a3a0cc2fa1585c49c0ecbb4c79f03ccd92732",
  upstreamPath: "b-module-web-mvp/src/modules/filter-recommendation/presets/" + ut(e.presetId),
  license: "项目原创（未声明对外分发许可）",
  licenseFile: "",
  licenseUrl: "",
  assetFormat: "recipe",
  assetPath: "src/color/recommendation/presets/" + ut(e.presetId),
  size: 17,
  defaultIntensity: e.defaultFilterConfig.intensity,
  tags: [e.name],
  recommendedScenes: e.recommendedScenes,
  supportedColorSpaces: ["sRGB"],
  previewImage: "/filter-previews/" + e.presetId + ".webp",
  swatch: e.swatch,
  swatchLight: e.swatchLight,
  defaultFilterConfig: e.defaultFilterConfig
})), Ba = {
  Film: ["#8d755a", "#d2c4a8"],
  Cinematic: ["#546b6d", "#bdc6b8"],
  Japanese: ["#8a9583", "#d4ddc5"],
  Korean: ["#9e8992", "#e8d8d5"],
  Retro: ["#9f7358", "#d9baa0"],
  Editorial: ["#707789", "#c0c5d0"],
  Mood: ["#655d78", "#ada3bb"],
  Monochrome: ["#656565", "#d2d2d2"]
}, We = /* @__PURE__ */ new Map(), Mt = [];
for (const [e, t] of Object.entries(ja)) {
  if (!Array.isArray(t)) throw new Error("滤镜清单必须是数组 " + e);
  for (const a of t) {
    const n = Nt(a, ce);
    if (We.has(n.id) || At.some((s) => s.id === n.id)) throw new Error("重复的滤镜 ID " + n.id);
    We.set(n.id, n);
    const [i, o] = Ba[n.category];
    Mt.push({
      ...n,
      englishName: n.englishName ?? n.name,
      previewImage: "/filter-previews/" + n.id + ".webp",
      swatch: i,
      swatchLight: o,
      defaultFilterConfig: { presetId: "standard", lookId: n.id, paletteX: 0.5, paletteY: 0.5, intensity: n.defaultIntensity }
    });
  }
}
const xt = [...At, ...Mt], Da = new Map(xt.map((e) => [e.id, e])), Ha = () => xt, Xe = (e) => We.get(e), $e = (e) => e.lookId ?? e.presetId;
function Pe(e) {
  const t = Da.get(e);
  if (!t) throw new RangeError("未知滤镜 " + e);
  return t;
}
const _a = (e) => ({ ...Pe(e).defaultFilterConfig }), Ve = (e, t, a) => (0.2126 * e + 0.7152 * t + 0.0722 * a) / 255;
function Ya(e, t) {
  return Math.min(1, 2 * Math.sqrt(Math.max(0, t - e * e)));
}
function Ke(e, t, a) {
  const n = Math.max(e, t, a);
  return n === 0 ? 0 : (n - Math.min(e, t, a)) / n;
}
const za = (e, t) => (e - t) / 255, qe = 64;
function ye() {
  return Array(qe).fill(0);
}
function we(e, t, a) {
  const n = Math.max(0, Math.min(qe - 1, Math.floor(t * qe)));
  e[n] += a;
}
function Se(e, t) {
  return e.map((a) => a / t);
}
function Wa(e, t, a, n, i) {
  const o = Math.max(e, t, a), s = o - Math.min(e, t, a);
  return n < 0.075 || s < 16 || i < 0.2 ? null : (60 * (o === e ? (t - a) / s : o === t ? 2 + (a - e) / s : 4 + (e - t) / s) + 360) % 360;
}
function Xa(e) {
  if (e.length === 0 || e.length % 4 !== 0) throw new Error("分析需要完整的 RGBA 像素。");
  const t = { y: ye(), r: ye(), g: ye(), b: ye() }, a = /* @__PURE__ */ new Map();
  let n = 0, i = 0, o = 0, s = 0, r = 0, d = 0, l = 0, c = 0, h = 0, u = 0;
  for (let g = 0; g < e.length; g += 4) {
    const w = e[g + 3] / 255;
    if (w === 0) continue;
    const v = e[g], y = e[g + 1], T = e[g + 2], E = Ve(v, y, T);
    r += v * w, d += y * w, l += T * w, n += w, i += E * w, o += E * E * w;
    const R = Ke(v, y, T);
    s += R * w;
    const C = Wa(v, y, T, E, R);
    C !== null && (u += w, C >= 65 && C < 170 ? c += w : C >= 170 && C < 260 && (h += w)), we(t.y, E, w), we(t.r, v / 255, w), we(t.g, y / 255, w), we(t.b, T / 255, w);
    const P = v >> 5 << 6 | y >> 5 << 3 | T >> 5;
    let N = a.get(P);
    N || (N = { weight: 0, red: 0, green: 0, blue: 0 }, a.set(P, N)), N.weight += w, N.red += v * w, N.green += y * w, N.blue += T * w;
  }
  if (!n) throw new Error("这张图片完全透明，请选择有可见内容的图片。");
  const p = i / n, b = r / n, f = d / n, m = l / n, S = [...a.values()].sort((g, w) => w.weight - g.weight).slice(0, 5).map((g) => "#" + [g.red, g.green, g.blue].map((w) => Math.round(w / g.weight).toString(16).padStart(2, "0")).join(""));
  return {
    brightness: p,
    saturation: s / n,
    contrast: Ya(p, o / n),
    warmth: za(b, m),
    averageColor: { r: Math.round(b), g: Math.round(f), b: Math.round(m) },
    luminanceHistogram: Se(t.y, n),
    rgbHistogram: {
      r: Se(t.r, n),
      g: Se(t.g, n),
      b: Se(t.b, n)
    },
    dominantColors: S,
    hueCoverage: { green: c / n, blueCyan: h / n, chromatic: u / n }
  };
}
const Va = 255 * Math.sqrt(3), ee = (e) => Math.max(0, Math.min(1, e)), se = (e) => Math.round(100 * e) + "%";
function mt(e, t, a) {
  return +(e <= 2) | +(t <= 2) << 1 | +(a <= 2) << 2 | +(e >= 253) << 3 | +(t >= 253) << 4 | +(a >= 253) << 5;
}
function ve(e, t, a) {
  let n = 0;
  for (let i = 0; i < e.length; i++)
    if (n += e[i], n >= t * a) return i / (e.length - 1);
  return 1;
}
function Ka(e, t, a, n) {
  const i = 128 - 0.1687 * e - 0.3313 * t + 0.5 * a, o = 128 + 0.5 * e - 0.4187 * t - 0.0813 * a;
  return n > 0.06 && n < 0.95 && i >= 75 && i <= 129 && o >= 133 && o <= 177;
}
function pt(e, t, a, n) {
  return "#" + [e, t, a].map((i) => Math.round(i / n).toString(16).padStart(2, "0")).join("");
}
function Ft(e, t, a, n) {
  const i = e.data;
  if (e.width * e.height * 4 !== i.length || t.length !== i.length)
    throw new Error("试渲染必须与原图缩略图逐像素对齐。");
  const o = new Float64Array(256), s = new Float64Array(256), r = /* @__PURE__ */ new Map();
  let d = 0, l = 0, c = 0, h = 0, u = 0, p = 0, b = 0, f = 0, m = 0, S = 0, g = 0, w = 0, v = 0, y = 0, T = 0, E = 0, R = 0, C = 0, P = 0, N = 0, F = 0, _ = 0;
  const q = a.x * e.width, Y = a.y * e.height, z = (a.x + a.width) * e.width, W = (a.y + a.height) * e.height;
  for (let L = 0; L < i.length; L += 4) {
    const I = i[L + 3] / 255;
    if (!I) continue;
    const O = i[L], j = i[L + 1], B = i[L + 2], Q = t[L], V = t[L + 1], Z = t[L + 2], ge = Q - O, re = V - j, be = Z - B, Ge = Math.hypot(ge, re, be) / Va, D = Ve(O, j, B), $ = Ve(Q, V, Z), at = Ke(O, j, B), nt = Ke(Q, V, Z), Xt = mt(O, j, B), it = mt(Q, V, Z);
    if (d += I, l += I * Ge, c += I * (ge - be) / 255, h += I * (nt - at), u += I * ($ - D), D <= 0.045 && (P += I, N += I * ($ - D)), D <= 0.28 && Math.max(O, j, B) - Math.min(O, j, B) <= 32 + 40 * D) {
      const Oe = Math.hypot(O - j, B - j), Vt = Math.hypot(Q - V, Z - V), Kt = Math.hypot(ge - re, be - re);
      _ += I * Math.max(0, Kt - Math.max(0, Oe - Vt)) / (255 * Math.SQRT2), F += I;
    }
    o[Math.round(D * 255)] += I, s[Math.round($ * 255)] += I, $ >= 0.98 && (p += I, D < 0.98 && (S += I)), $ <= 0.02 && (b += I, D > 0.02 && (g += I)), it && (f += I), it & ~Xt && (w += I), nt >= 0.94 && (m += I, at < 0.94 && (v += I));
    const ot = O >> 5 << 6 | j >> 5 << 3 | B >> 5;
    let G = r.get(ot);
    G || (G = { weight: 0, change: 0, r: 0, g: 0, b: 0, rr: 0, gg: 0, bb: 0 }, r.set(ot, G)), G.weight += I, G.change += I * Ge, G.r += I * O, G.g += I * j, G.b += I * B, G.rr += I * Q, G.gg += I * V, G.bb += I * Z;
    const rt = L / 4 % e.width + 0.5, st = Math.floor(L / 4 / e.width) + 0.5;
    if (rt >= q && rt < z && st >= Y && st < W && (y += I, T += I * Ge, n === "person" && Ka(O, j, B, D))) {
      C++, E += I;
      const Oe = Math.hypot(ge - re, be - re) / (255 * Math.SQRT2);
      R += I * (0.75 * Oe + 0.25 * Math.abs($ - D));
    }
  }
  if (!d) throw new Error("不能评估完全透明的试片。");
  const X = [...r.values()].sort((L, I) => I.weight - L.weight).slice(0, 5), Ue = X.map((L) => ({
    sourceColor: pt(L.r, L.g, L.b, L.weight),
    outputColor: pt(L.rr, L.gg, L.bb, L.weight),
    share: L.weight / d,
    shift: L.change / L.weight
  })), je = X.reduce((L, I) => L + I.weight, 0), J = (L) => ve(L, d, 0.95) - ve(L, d, 0.05), fe = E >= 12 && E >= y * 0.025, ie = fe ? R / E : null, oe = Math.max(0, d - y), et = J(s) - J(o), tt = (L) => ve(L, d, 0.75) - ve(L, d, 0.25);
  return {
    highlightClip: p / d,
    shadowClip: b / d,
    channelClip: f / d,
    oversaturation: m / d,
    newHighlightClip: S / d,
    newShadowClip: g / d,
    newChannelClip: w / d,
    newOversaturation: v / d,
    dynamicRangeLoss: Math.max(0, -et),
    colourChange: l / d,
    brightnessDelta: u / d,
    luminanceSpanDelta: et,
    midtoneSpanDelta: tt(s) - tt(o),
    darkFloorLift: P >= 8 ? N / P : null,
    darkLowChromaArea: F / d,
    darkLowChromaCastGain: F >= 8 ? _ / F : null,
    warmthDelta: c / d,
    saturationDelta: h / d,
    dominantColorShifts: Ue,
    dominantShift: X.reduce((L, I) => L + I.change, 0) / je,
    regionShifts: {
      subject: y > 0 ? T / y : null,
      background: oe > 1e-9 ? Math.max(0, l - T) / oe : null
    },
    skinStatus: n !== "person" ? "not-applicable" : fe ? "measured" : "insufficient",
    skinSamples: C,
    skinShift: ie,
    skinRisk: ie === null ? null : ee((ie - 0.035) / 0.14)
  };
}
function qa(e) {
  const t = [
    ["新增亮部剪切 " + se(e.newHighlightClip), 22 * ee(e.newHighlightClip / 0.12)],
    ["新增暗部剪切 " + se(e.newShadowClip), 18 * ee(e.newShadowClip / 0.12)],
    ["新增通道触边 " + se(e.newChannelClip), 16 * ee(e.newChannelClip / 0.3)],
    ["新增高饱和像素 " + se(e.newOversaturation), 10 * ee(e.newOversaturation / 0.35)],
    ["亮度跨度收窄 " + se(e.dynamicRangeLoss), 16 * ee(e.dynamicRangeLoss / 0.35)],
    ["人物框内近肤色样本偏移", 18 * (e.skinRisk ?? 0)]
  ], a = Math.round((100 - t.reduce((o, [, s]) => o + s, 0)) * 10) / 10, n = t.reduce((o, s) => s[1] > o[1] ? s : o), i = n[1] >= 2 ? n[0] : "新增剪切与色彩风险较低";
  return { qualityScore: a, qualityLabel: i };
}
const ft = [
  { id: "balanced", label: "按照片挑选" },
  { id: "warm", label: "偏暖" },
  { id: "cool", label: "偏冷" },
  { id: "vivid", label: "鲜明" }
], Be = {
  portrait: { label: "人像", suitable: ["standard", "rose_gold", "neutral"] },
  night: { label: "低照度", suitable: ["standard", "cool", "neutral"] },
  "warm-light": { label: "暖色画面", suitable: ["amber", "gold", "rose_gold"] },
  "high-contrast": { label: "高反差", suitable: ["neutral", "standard", "cool"] },
  landscape: { label: "风景", suitable: ["cool", "gold", "standard"] },
  "green-dominant": { label: "绿色主导", suitable: ["neutral", "cool"] },
  "blue-cyan-dominant": { label: "蓝青主导", suitable: ["cool", "neutral"] },
  everyday: { label: "日常", suitable: ["standard", "neutral"] }
};
function Ja(e) {
  const t = e.hueCoverage;
  if (!t) return null;
  const a = Math.max(t.green, t.blueCyan);
  return a < 0.4 || a < 0.58 * t.chromatic || Math.abs(t.green - t.blueCyan) < 0.15 ? null : t.green > t.blueCyan ? "green-dominant" : "blue-cyan-dominant";
}
function Ut(e, t, a = "auto") {
  let n = "everyday", i = "使用一般光照场景，已结合原图亮度和彩度";
  const o = Ja(e), s = e.luminanceHistogram.slice(-3).reduce((r, d) => r + d, 0);
  if (a !== "auto" && Object.hasOwn(Be, a))
    n = a, i = "采用调用方指定的场景";
  else if (t === "person")
    n = "portrait", i = "主体被标注为人物";
  else if (e.brightness < 0.3)
    n = "night", i = "原图平均亮度仅 " + Math.round(e.brightness * 100) + "%";
  else if (e.contrast > 0.58 || e.contrast >= 0.49 && s >= 0.07)
    n = "high-contrast", i = "原图亮度对比度 " + Math.round(e.contrast * 100) + "%，高亮端像素 " + Math.round(s * 100) + "%";
  else if (o && e.hueCoverage) {
    n = o;
    const r = o === "green-dominant" ? e.hueCoverage.green : e.hueCoverage.blueCyan;
    i = (o === "green-dominant" ? "绿色" : "蓝青色") + "像素占全部可见面积 " + Math.round(r * 100) + "%";
  } else e.warmth > 0.14 && (n = "warm-light", i = "原图红蓝均值差为 " + e.warmth.toFixed(2));
  return { scene: n, sceneReason: i, sceneLabel: Be[n].label, suitable: Be[n].suitable };
}
function te(e, t = "balanced") {
  const a = ft.find((i) => i.id === t) ?? ft[0], n = (i) => {
    const o = i.diagnostics?.aesthetic;
    return o ? o.natural ? M(i) === "standard" ? 3 : o.score >= o.baseline + (t === "balanced" ? 0.045 : -0.025) ? 4 : 2 : 1 : 0;
  };
  return e.map((i) => {
    const o = i.diagnostics;
    if (!o) return i;
    const s = a.id === "warm" ? o.warmthDelta : a.id === "cool" ? -o.warmthDelta : a.id === "vivid" ? o.saturationDelta : 0, r = Math.max(-1, Math.min(1, s / 0.12)) * 7, d = o.qualityScore / 100 * Math.max(0, 1 - (o.riskPenalty ?? 0) / 32), l = Math.round((r <= 0 ? r : r * d) * 10) / 10, c = Math.round(Math.max(0, Math.min(100, o.baseScore + l)) * 10) / 10, h = a.id === "balanced" ? o.baseReason : o.baseReason + " " + a.label + "偏好 " + (l >= 0 ? "+" : "") + l.toFixed(1) + " 分。";
    return { ...i, score: c, reason: h, diagnostics: { ...o, preference: a.id, preferenceAdjustment: l } };
  }).sort((i, o) => n(i) !== n(o) ? n(o) - n(i) : i.score !== o.score ? o.score - i.score : i.lookId || o.lookId ? M(i).localeCompare(M(o), "en") : le.findIndex((s) => s.presetId === i.presetId) - le.findIndex((s) => s.presetId === o.presetId));
}
const M = (e) => e.lookId ?? e.defaultFilterConfig.lookId ?? e.presetId, x = (e) => Math.min(1, Math.max(0, e)), ue = (e) => Math.round(e * 10) / 10, H = (e) => (e * 100).toFixed(1) + "%", Qa = {
  portrait: /portrait|人像|人物|肤色/,
  night: /night|低光|夜|暗光/,
  "warm-light": /warm-light|暖|夕阳|日落|金色时刻/,
  "high-contrast": /high-contrast|高反差|高对比/,
  landscape: /landscape|风景|山水|景观/,
  "green-dominant": /green-dominant|绿|植被/,
  "blue-cyan-dominant": /blue-cyan-dominant|蓝|青|冷色/,
  everyday: /everyday|日常|通用|自然光/
};
function Za(e, t, a) {
  const n = e.recommendedScenes.join(" ").toLowerCase();
  let i = Qa[t.scene].test(n) ? 96 : 62;
  if (i === 62 && (t.scene === "green-dominant" || t.scene === "blue-cyan-dominant") && /landscape|风景/.test(n) && (i = 80), Je(e)) {
    const o = a.hueCoverage?.chromatic ?? a.saturation;
    i -= 38 * x((o - 0.06) / 0.3);
  }
  return ue(Math.max(0, i));
}
function Je(e) {
  return e.category === "Monochrome" || /棕褐|单色|sepia/i.test(e.tags.join(" "));
}
function $a(e, t, a) {
  const n = a.scene === "night", i = e.luminanceHistogram.slice(0, 5).reduce((m, S) => m + S, 0), o = n && i >= 0.45, s = o ? 0.01 : Math.max(-0.035, Math.min(n ? 0.07 : 0.045, (0.48 - e.brightness) * (n ? 0.22 : 0.12))), r = Math.max(-0.05, Math.min(0.075, (0.44 - e.contrast) * 0.34)), d = Math.max(-0.055, Math.min(n ? 0.01 : 0.06, (0.4 - e.saturation) * 0.25)), l = (m, S, g) => 1 - x(Math.abs(m - S) / g);
  let c = 100 * (0.42 * l(t.brightnessDelta ?? 0, s, 0.16) + 0.32 * l(t.luminanceSpanDelta ?? -t.dynamicRangeLoss, r, 0.32) + 0.26 * l(t.saturationDelta, d, 0.3));
  o && t.darkFloorLift != null && (c = 0.6 * c + 40 * l(t.darkFloorLift, 4e-3, 0.075));
  const h = a.scene === "portrait" || e.saturation > 0.63 ? 0.045 : n ? 0.07 : 0.06, u = t.colourChange, p = u < h ? x(u / h) : 1 - x((u - h) / 0.2), b = 1 - x((t.dominantShift - 0.105) / 0.2);
  let f = 0.82 * p + 0.18 * b;
  if (a.scene === "portrait") {
    const m = t.skinShift === null ? 1 - x((t.regionShifts.subject ?? u) / 0.16) : 1 - x(Math.max(0, t.skinShift - 0.018) / 0.1);
    f = 0.65 * f + 0.35 * m;
  } else if (["landscape", "blue-cyan-dominant", "green-dominant", "high-contrast"].includes(a.scene)) {
    const m = e.contrast < 0.5 ? 0.045 : 0.012, S = l(t.midtoneSpanDelta ?? 0, m, 0.16);
    f = 0.68 * f + 0.32 * S;
  }
  return { matchScore: ue(c), effectScore: ue(100 * f) };
}
function en(e, t, a, n) {
  const i = n.scene === "night", o = t.darkLowChromaArea ?? 0, s = t.darkLowChromaCastGain ?? 0, r = [
    [x((t.newHighlightClip - 0.028) / 0.16), "新增近白像素 " + H(t.newHighlightClip)],
    [x((t.newShadowClip - (i ? 0.018 : 0.04)) / (i ? 0.12 : 0.2)), "新增近黑像素 " + H(t.newShadowClip)],
    [x((t.newOversaturation - 0.12) / 0.35), "新增高饱和像素 " + H(t.newOversaturation)],
    [x(((t.skinRisk ?? 0) - 0.2) / 0.55), "人物框近肤色偏移 " + (t.skinRisk ?? 0).toFixed(2)],
    [
      x((s - 0.022) / 0.105) * x(o / 0.5),
      "原图低彩暗部占 " + H(o) + "，其新增色偏幅度 " + H(s)
    ]
  ], [d, l] = r.reduce((b, f) => f[0] > b[0] ? f : b), c = /红外|infrared|\binfra\b/i.test([e.englishName, e.name, ...e.tags].join(" ")), h = x(((a.hueCoverage?.chromatic ?? a.saturation) - 0.05) / 0.35), u = c ? 24 : Je(e) ? 12 * h : 0, p = t.skinStatus === "insufficient" ? 6 * x((t.regionShifts.subject ?? t.colourChange) / 0.14) : 0;
  return {
    riskPenalty: ue(30 * d + u + p),
    caution: d > 0.08 ? l : c ? "红外风格色调变化较强" : Je(e) && h > 0.5 ? "单色处理会舍去原有主色" : ""
  };
}
function jt(e, t, a, n) {
  const { qualityScore: i, qualityLabel: o } = qa(n), { matchScore: s, effectScore: r } = $a(t, n, a), d = Za(e, a, t), { riskPenalty: l, caution: c } = en(e, n, t, a), h = ue(Math.max(0, 0.32 * i + 0.28 * s + 0.25 * r + 0.15 * d - l)), u = n.colourChange < 0.015 ? "接近原色" : "全图色彩变化 " + H(n.colourChange), p = n.brightnessDelta ?? 0, b = Math.abs(p) < 0.015 ? "整体亮度接近原图" : (p > 0 ? "整体提亮 " : "整体压暗 ") + H(Math.abs(p)), f = ["landscape", "blue-cyan-dominant", "green-dominant"].includes(a.scene), m = n.midtoneSpanDelta ?? 0, S = a.scene === "portrait" ? n.skinStatus === "measured" ? "人物框近肤色色差 " + H(n.skinShift ?? 0) : "近肤色样本不足，参照主体区域变化" : f ? "中间调亮度跨度" + (m < 0 ? "收窄 " : "扩大 ") + H(Math.abs(m)) : b, g = a.sceneLabel + "，" + u + "，" + S + "。" + (c || o) + "。", w = {
    ...n,
    scene: a.scene,
    sceneReason: a.sceneReason,
    sceneLabel: a.sceneLabel,
    matchScore: s,
    effectScore: r,
    sceneScore: d,
    qualityScore: i,
    qualityLabel: o,
    riskPenalty: l,
    styleCategory: e.category,
    baseScore: h,
    baseReason: g,
    preference: "balanced",
    preferenceAdjustment: 0
  };
  return {
    lookId: e.id,
    presetId: e.defaultFilterConfig.presetId,
    score: h,
    reason: g,
    defaultFilterConfig: { ...e.defaultFilterConfig },
    diagnostics: w
  };
}
function tn(e, t) {
  const a = Number.parseInt(e.slice(1), 16), n = Number.parseInt(t.slice(1), 16);
  return Math.hypot((a >> 16) - (n >> 16), (a >> 8 & 255) - (n >> 8 & 255), (a & 255) - (n & 255)) / (Math.sqrt(3) * 255);
}
function an(e, t) {
  const a = e.diagnostics, n = t.diagnostics;
  if (!a || !n) return 0;
  let i = 0, o = 0;
  for (const r of a.dominantColorShifts) {
    const d = n.dominantColorShifts.find((l) => l.sourceColor === r.sourceColor);
    d && (i += r.share * tn(r.outputColor, d.outputColor), o += r.share);
  }
  if (!o) return 0;
  const s = a.styleCategory && a.styleCategory === n.styleCategory;
  return 16 * (1 - x(i / o / 0.07)) + (s ? 2 : 0);
}
function xe(e, t = 3) {
  if (!e.length || t <= 0) return [];
  const a = [e[0]], n = e[0].diagnostics?.aesthetic !== void 0, i = e.slice(1).filter((o) => !n || o.diagnostics?.aesthetic !== void 0);
  for (; a.length < t && i.length; ) {
    let o = 0, s = -1 / 0;
    for (let r = 0; r < i.length; r++) {
      const d = i[r], l = d.score - Math.max(...a.map((c) => an(c, d)));
      l > s && (o = r, s = l);
    }
    a.push(i.splice(o, 1)[0]);
  }
  return a.map(M);
}
function Gt(e, t, a) {
  return e !== void 0 && Number.isFinite(e) && e >= t && e <= a ? e : null;
}
function nn(e) {
  const t = e.find((i) => i.zoomRatio === 1);
  if (!t) throw new Error("倍率候选缺少 1× 原始视野。");
  const a = [...e].sort((i, o) => o.score - i.score), n = [t];
  for (const i of a)
    if (!n.some((o) => Ze(o.crop, i.crop) > 0.9 + K) && (n.push(i), n.length === 3))
      break;
  return a.filter((i) => n.includes(i)).map(({ id: i, zoomRatio: o, crop: s, score: r, reason: d }) => ({ id: i, zoomRatio: o, crop: s, compositionScore: Gt(r, 0, 100), reason: d }));
}
function on(e, t, a = "balanced") {
  const n = /* @__PURE__ */ new Map();
  for (const c of te(t, a)) {
    const h = M(c);
    n.has(h) || n.set(h, c);
  }
  const i = (c) => Gt(c?.diagnostics?.aesthetic?.score, 1, 10);
  function o(c) {
    const h = n.get(c);
    return {
      lookId: c,
      role: c === "standard" ? "original" : "filter",
      lookScore: i(h),
      config: { ...h?.defaultFilterConfig ?? _a("standard") }
    };
  }
  const s = [...n.values()].filter((c) => M(c) !== "standard" && c.diagnostics?.aesthetic?.natural && i(c) !== null), r = xe(s, 2).map(o).sort((c, h) => h.lookScore - c.lookScore), d = [o("standard"), ...r], l = d.reduce((c, h) => (h.lookScore ?? -1) > (c.lookScore ?? -1) ? h : c);
  return { ...e, looks: d, recommendedLookId: l.lookId };
}
const De = (e, t = 0.5) => Number.isFinite(e) ? Math.max(0, Math.min(1, e)) : t;
function rn(e) {
  return { ...e, paletteX: De(e.paletteX), paletteY: De(e.paletteY), intensity: De(e.intensity, 1) };
}
const ke = { vividRestraint: 0.4, gamutKnee: 0.07 };
function Ot(e) {
  const t = rn(e);
  return { saturation: t.paletteX * 2, tone: 2 ** ((0.5 - t.paletteY) * 1.8) - 1, intensity: t.intensity };
}
function sn(e, t, a) {
  const n = e[0], i = e[1], o = e[2], s = n * U[0] + i * U[1] + o * U[2], r = s * (1 + a) / (1 + s * a), d = Math.min(n, i, o), l = Math.max(n, i, o), c = t <= 1 ? t : 1 + (t - 1) * (1 - ke.vividRestraint * (l - d)), h = ke.gamutKnee * Math.min(1, Math.abs(c - 1) + Math.abs(a)), u = Pt(r, (d - s) * c, (l - s) * c, h) * c;
  e[0] = r + (n - s) * u, e[1] = r + (i - s) * u, e[2] = r + (o - s) * u;
}
function Ne(e, t, a) {
  const { saturation: n, tone: i, intensity: o } = Ot(a);
  if (o === 0) return;
  const { size: s, data: r } = t, d = s * 3, l = d * s, c = new Uint8Array(256), h = new Float64Array(256);
  for (let p = 0; p < 256; p++) {
    const b = p * (s - 1) / 255;
    c[p] = Math.min(s - 2, Math.floor(b)), h[p] = b - c[p];
  }
  const u = new Float64Array(3);
  for (let p = 0; p < e.length; p += 4) {
    const b = e[p], f = e[p + 1], m = e[p + 2], S = c[b] * 3 + c[f] * d + c[m] * l, g = h[b], w = h[f], v = h[m], y = 1 - g, T = 1 - w;
    for (let E = 0; E < 3; E++) {
      const R = S + E, C = (r[R] * y + r[R + 3] * g) * T + (r[R + d] * y + r[R + d + 3] * g) * w, P = (r[R + l] * y + r[R + l + 3] * g) * T + (r[R + l + d] * y + r[R + l + d + 3] * g) * w;
      u[E] = (C + (P - C) * v) / 255;
    }
    sn(u, n, i);
    for (let E = 0; E < 3; E++) {
      const R = e[p + E] / 255, C = t.lookId ? u[E] : wa(R, u[E]);
      e[p + E] = Math.round(255 * (R + (C - R) * o));
    }
  }
}
function cn(e, t, a, n, i, o, s) {
  if (e.clearRect(0, 0, n, i), e.drawImage(t, a.x, a.y, a.width, a.height, 0, 0, n, i), o.intensity !== 0)
    for (let r = 0; r < i; r += 256) {
      const d = e.getImageData(0, r, n, Math.min(256, i - r));
      Ne(d.data, s, o), e.putImageData(d, 0, r);
    }
}
const dn = /^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/;
function He(e, t) {
  if (e.length !== 3 || e.some((a) => !dn.test(a) || !Number.isFinite(Number(a))))
    throw new Error("CUBE 第 " + t + " 行需要三个有限十进制数");
  return e.map(Number);
}
function ln(e, t) {
  if (e.length > 32 * 1024 * 1024) throw new RangeError("CUBE 超出本地导入上限 32 MiB");
  let a = 0, n = 0, i, o = [0, 0, 0], s = [1, 1, 1];
  const r = /* @__PURE__ */ new Set(), d = e.replace(/^\uFEFF/, "").split(/\r\n?|\n/);
  for (let l = 1; l <= d.length; l++) {
    const c = d[l - 1].trim();
    if (!c || c.startsWith("#")) continue;
    const h = /^TITLE\s+"[^"\r\n]*"\s*(?:#.*)?$/.test(c), u = c.split("#", 1)[0].trim(), [p, ...b] = u.split(/\s+/);
    if (/^[A-Za-z_]/.test(p)) {
      if (n || r.has(p)) throw new Error("CUBE 第 " + l + " 行头部重复或出现在颜色行之后");
      switch (r.add(p), p) {
        case "TITLE":
          if (!h) throw new Error("CUBE TITLE 需要双引号");
          break;
        case "LUT_3D_SIZE":
          if (b.length !== 1 || !/^\d+$/.test(b[0])) throw new Error("CUBE LUT_3D_SIZE 需要一个正整数");
          a = Number(b[0]), he(a, 65), i = new Float32Array(a ** 3 * 3);
          break;
        case "DOMAIN_MIN":
          o = He(b, l);
          break;
        case "DOMAIN_MAX":
          s = He(b, l);
          break;
        default:
          throw new Error("不支持 CUBE 指令 " + p + "，需要单个三维 LUT");
      }
    } else {
      if (!i) throw new Error("CUBE 颜色数据前缺少 LUT_3D_SIZE");
      if (n >= i.length) throw new Error("CUBE 数据行数超过声明的 size³");
      const f = He([p, ...b], l);
      if (f.some((m) => !Number.isFinite(Math.fround(m)))) throw new Error("CUBE 数据超出浮点范围");
      i.set(f, n), n += 3;
    }
  }
  if (!i || n !== i.length) throw new Error("CUBE 需要完整的 size³ 行颜色数据");
  return kt(a, i, t ?? a, { min: o, max: s });
}
function Bt(e, t) {
  const a = Math.round(Math.cbrt(e));
  if (!Number.isSafeInteger(e) || e !== t || a < 2 || a > 16 || a ** 3 !== e)
    throw new RangeError("HaldCLUT 必须为 level³ × level³ 正方形，level 在 2 至 16 之间");
  return a ** 2;
}
function hn(e, t, a, n) {
  const i = Bt(e, t);
  if (a.length !== e * t * 4) throw new RangeError("HaldCLUT 图像像素长度不符");
  const o = new Uint8Array(e * t * 3);
  for (let s = 0, r = 0; s < a.length; s += 4, r += 3) {
    if (a[s + 3] !== 255) throw new Error("HaldCLUT 需要不透明 RGB 颜色表");
    o[r] = a[s], o[r + 1] = a[s + 1], o[r + 2] = a[s + 2];
  }
  return kt(i, o, n ?? Math.min(65, i));
}
async function un(e, t) {
  const a = new DataView(await e.slice(0, 24).arrayBuffer());
  if (a.byteLength < 24 || a.getUint32(0) !== 2303741511 || a.getUint32(4) !== 218765834 || a.getUint32(8) !== 13 || a.getUint32(12) !== 1229472850) throw new Error("HaldCLUT 文件需要是带有 IHDR 的 PNG");
  const n = a.getUint32(16), i = a.getUint32(20);
  Bt(n, i);
  const o = await createImageBitmap(e, { colorSpaceConversion: "none", premultiplyAlpha: "none", imageOrientation: "none" }), s = document.createElement("canvas");
  try {
    if (o.width !== n || o.height !== i) throw new Error("HaldCLUT 解码尺寸与文件头不符");
    s.width = n, s.height = i;
    const r = s.getContext("2d", { colorSpace: "srgb", willReadFrequently: !0 });
    if (!r) throw new Error("浏览器无法读取 HaldCLUT 像素");
    return r.drawImage(o, 0, 0), hn(n, i, r.getImageData(0, 0, n, i).data, t);
  } finally {
    o.close(), s.width = s.height = 0;
  }
}
async function mn(e) {
  if (!globalThis.crypto?.subtle) throw new Error("验证 LUT 需要 HTTPS 或本机 localhost 的安全上下文");
  const t = await crypto.subtle.digest("SHA-256", e);
  return Array.from(new Uint8Array(t), (a) => a.toString(16).padStart(2, "0")).join("");
}
const pn = {};
async function fn(e, t, a) {
  const { id: n, assetFormat: i, size: o, processedSha256: s } = Nt(e, a), r = new Uint8Array(t);
  if (await mn(r) !== s) throw new Error("滤镜文件 SHA-256 与清单不符 " + n);
  const d = i === "rgb8" ? Fa(r, o) : i === "cube" ? ln(new TextDecoder("utf-8", { fatal: !0 }).decode(r), o) : await un(new Blob([r], { type: "image/png" }), o);
  return { presetId: "standard", lookId: n, ...d };
}
async function gn(e, t) {
  const a = "../assets/" + e.assetPath, n = t ? new URL(e.assetPath.split("/").pop(), t).href : pn[a];
  if (!n) throw new Error("滤镜资产不存在 " + e.assetPath);
  let i;
  {
    const o = await fetch(n);
    if (!o.ok) throw new Error("滤镜文件读取失败 " + e.id + "（HTTP " + o.status + "）");
    i = new Uint8Array(await o.arrayBuffer());
  }
  return fn(e, i, ce);
}
function bn([e, t, a], n) {
  const i = e * U[0] + t * U[1] + a * U[2], o = 4 * i * (1 - i), s = n.shadows * (1 - i) ** 2 + n.highlights * i ** 2, r = (i - 0.5) * n.contrast + 0.5 + s, d = n.saturation * n.contrast;
  return [
    r + (e - i) * d + o * (0.102 * n.temperature + 0.046 * n.tint),
    r + (t - i) * d + o * (0.018 * n.temperature - 0.076 * n.tint),
    r + (a - i) * d + o * (-0.118 * n.temperature + 0.052 * n.tint)
  ];
}
function yn(e) {
  return "style" in e && "exposureEV" in e.base;
}
function wn(e, t = 17) {
  if (!Number.isInteger(t) || t < 2 || t > 65) throw new RangeError("LUT 边长需要在 2 至 65 之间");
  const a = yn(e) ? (o) => Ia(o, e) : (o) => bn(o, e.base), n = new Uint8Array(t ** 3 * 3), i = t - 1;
  for (let o = 0; o < t; o++)
    for (let s = 0; s < t; s++)
      for (let r = 0; r < t; r++) {
        const d = a([r / i, s / i, o / i]), l = 3 * (r + t * (s + t * o));
        for (let c = 0; c < 3; c++) n[l + c] = Math.round(Math.max(0, Math.min(1, d[c])) * 255);
      }
  return { presetId: e.presetId, size: t, data: n };
}
const Ae = /* @__PURE__ */ new Map(), _e = /* @__PURE__ */ new Map();
function me(e, t) {
  const a = t && Xe(e) ? t + `
` + e : e, n = Ae.get(a);
  if (n) return n;
  const i = le.find((s) => s.presetId === e);
  if (!i)
    throw Xe(e) ? new Error("请先调用 prepareFilterLook 加载滤镜 " + e) : new RangeError("未知滤镜 " + e);
  const o = wn(i);
  return Ae.set(e, o), o;
}
async function Dt(e, t) {
  const a = Xe(e);
  if (!a) return me(e);
  const n = t ? t + `
` + e : e;
  if (Ae.has(n)) return me(e, t);
  let i = _e.get(n);
  return i || (i = gn(a, t).then((o) => (Ae.set(n, o), o)).finally(() => _e.delete(n)), _e.set(n, i)), i;
}
const Sn = { x: 0, y: 0, width: 1, height: 1 };
function Fe(e, t, a, n) {
  const i = document.createElement("canvas");
  i.width = a, i.height = n;
  try {
    const o = i.getContext("2d", { willReadFrequently: !0, colorSpace: "srgb" });
    return o.imageSmoothingQuality = "high", o.drawImage(e, t.x * e.width, t.y * e.height, t.width * e.width, t.height * e.height, 0, 0, a, n), o.getImageData(0, 0, a, n);
  } finally {
    i.width = i.height = 0;
  }
}
function gt(e, t) {
  const a = e[0].height * e[0].width, n = new Float32Array(e.length * 3 * a);
  for (let i = 0; i < e.length; i++) for (let o = 0; o < 3; o++) {
    const s = (3 * i + o) * a, r = e[i].data, d = [0.485, 0.456, 0.406][o], l = [0.229, 0.224, 0.225][o];
    for (let c = 0; c < a; c++) {
      const h = r[4 * c + o];
      n[s + c] = t ? h / 127.5 - 1 : (h / 256 - d) / l;
    }
  }
  return n;
}
async function vn(e) {
  const t = (l) => new URL(l, e).href, a = await fetch(t("availability.json"), { cache: "no-store" });
  if (!a.ok || !(await a.json()).ready) throw new Error("本地模型文件未就绪");
  const n = await import("./chunks/ort.wasm.min-DNIwnFBw.js");
  n.env.wasm.numThreads = 1, n.env.wasm.wasmPaths = { wasm: t("ort-wasm-simd-threaded.wasm"), mjs: t("ort-wasm-simd-threaded.mjs") };
  const i = { executionProviders: ["wasm"], graphOptimizationLevel: "all" }, o = await n.InferenceSession.create(t("gaic.onnx"), i);
  let s;
  try {
    s = await n.InferenceSession.create(t("nima.onnx"), i);
  } catch (l) {
    throw await o.release(), l;
  }
  let r = Promise.resolve();
  function d(l) {
    const c = r.then(l);
    return r = c.then(() => {
    }, () => {
    }), c;
  }
  return {
    gaic(l, c, h) {
      return d(async () => {
        h?.throwIfAborted();
        const u = Math.min(256 / Math.min(l.width, l.height), 1024 / Math.max(l.width, l.height)), p = Math.max(32, 32 * Math.round(l.width * u / 32)), b = Math.max(32, 32 * Math.round(l.height * u / 32)), f = new n.Tensor("float32", gt([Fe(l, Sn, p, b)], !1), [1, 3, b, p]), m = new n.Tensor("float32", Float32Array.from(c.flatMap((g) => [g.x * p, g.y * b, (g.x + g.width) * p, (g.y + g.height) * b])), [c.length, 4]), S = await o.run({ image: f, boxes: m });
        return Array.from(S.scores.data);
      });
    },
    async aesthetic(l, c) {
      const h = [];
      for (let u = 0; u < l.length; u += 4) {
        const p = l.slice(u, u + 4);
        if (p.some((f) => f.width !== 224 || f.height !== 224)) throw Error("NIMA 需要完整的 224 × 224 试片。");
        const b = await d(async () => {
          c?.throwIfAborted();
          const f = new n.Tensor("float32", gt(p, !0), [p.length, 3, 224, 224]);
          return (await s.run({ image: f })).scores.data;
        });
        for (let f = 0; f < p.length; f++) {
          const m = b.subarray(f * 10, (f + 1) * 10);
          if (m.length !== 10 || Math.abs(m.reduce((S, g) => S + g, 0) - 1) > 1e-3) throw Error("美学模型概率分布无效。");
          h.push(m.reduce((S, g, w) => S + g * (w + 1), 0));
        }
      }
      return h;
    }
  };
}
const Ye = /* @__PURE__ */ new Map();
let bt = Promise.resolve();
function Cn(e = new URL("./photo-models/", document.baseURI).href) {
  let t = Ye.get(e);
  return t || (t = bt.then(() => vn(e)).catch((a) => {
    throw Ye.delete(e), a;
  }), bt = t.then(() => {
  }, () => {
  }), Ye.set(e, t)), t;
}
function In(e, t) {
  let a = 0, n = 0, i = 0;
  for (let o = 0; o < e.length; o += 4) {
    if (e[o + 3] < 128) continue;
    i++;
    const s = e[o], r = e[o + 1], d = e[o + 2], l = (s + r + d) / 3;
    if (l < 40 || l > 246 || Math.max(s, r, d) - Math.min(s, r, d) > 36) continue;
    const c = t[o] - s, h = t[o + 1] - r, u = t[o + 2] - d;
    a += (Math.max(c, h, u) - Math.min(c, h, u)) / 255, n++;
  }
  return n && n >= i * 0.04 ? a / n : 0;
}
async function En(e, t, a, n, i, o, s, r, d = "balanced", l, c) {
  const h = te(a), u = /* @__PURE__ */ new Set(["standard", ...h.slice(0, 4).map(M), ...xe(h, 5)]);
  for (const y of ["warm", "cool", "vivid"]) u.add(M(te(h, y)[0]));
  const p = h.filter((y) => u.has(M(y))), b = Fe(e, t, 224, 224), f = Ut(s, o, a[0].diagnostics?.scene), m = p.flatMap((y) => {
    const T = M(y), E = me(T, c);
    return (T === "standard" ? [1] : [0.55, 1]).map((R) => {
      const C = { ...y.defaultFilterConfig, intensity: Math.round(1e3 * y.defaultFilterConfig.intensity * R) / 1e3 }, P = b.data.slice(), N = n.data.slice();
      Ne(P, E, C), Ne(N, E, C);
      const F = In(n.data, N);
      return { candidate: { ...jt(Pe(T), s, f, Ft(n, N, i, o)), defaultFilterConfig: C }, cast: F, pixels: { width: 224, height: 224, data: P } };
    });
  }), [S, ...g] = await r.aesthetic([b, ...m.map((y) => y.pixels)], l), w = m.map(({ candidate: y, cast: T }, E) => {
    const R = y.diagnostics, C = g[E];
    if (!Number.isFinite(C)) throw Error("滤镜美学读数无效。");
    const P = C - S, N = M(y), F = Pe(N), _ = /sepia|infrared|红外|棕褐/i.test([F.name, F.englishName, ...F.tags].join(" ")), q = N === "standard" || T <= 0.085 && (R.skinRisk ?? 0) < 0.4 && (R.riskPenalty ?? 0) < 18 && !(_ && (s.hueCoverage?.chromatic ?? 0) > 0.12), Y = Math.min(20, Math.max(0, T - 0.032) * 130), z = Math.max(0, Math.min(100, R.baseScore + 13 * Math.tanh(P / 0.25) - Y)), W = R.baseReason + " 浓度 " + Math.round(100 * y.defaultFilterConfig.intensity) + "%，裁后原色 " + S.toFixed(2) + "，试色 NIMA " + C.toFixed(2) + " / 10。";
    return { ...y, diagnostics: { ...R, aesthetic: { baseline: S, score: C, neutralCast: T, natural: q }, baseScore: z, baseReason: W } };
  }), v = /* @__PURE__ */ new Map();
  for (const y of te(w, d))
    v.has(M(y)) || v.set(M(y), y);
  return te(a.map((y) => v.get(M(y)) ?? y), d);
}
const yt = /* @__PURE__ */ new WeakMap();
async function Rn(e, t, a, n = {}) {
  if (!Number.isSafeInteger(e.width) || !Number.isSafeInteger(e.height) || e.width < 1 || e.height < 1 || e.width * e.height * 4 !== e.data.length) throw new Error("推荐试片需要有效的 RGBA 尺寸。");
  n.signal?.throwIfAborted();
  const i = Xa(e.data), o = Ut(i, a, n.scene), s = Ha(), r = [], d = [];
  let l = yt.get(e);
  l || (l = /* @__PURE__ */ new Map(), yt.set(e, l));
  const c = 4;
  for (let u = 0; u < s.length; u += c) {
    n.signal?.throwIfAborted();
    const p = s.slice(u, u + c), b = await Promise.all(p.map(async (f) => {
      try {
        const m = n.lutBaseUrl ? n.lutBaseUrl + `
` + f.id : f.id;
        let S = l.get(m);
        if (!S) {
          const w = await Dt(f.id, n.lutBaseUrl);
          n.signal?.throwIfAborted(), S = e.data.slice(), Ne(S, w, f.defaultFilterConfig), l.set(m, S);
        }
        const g = Ft(e, S, t, a);
        return { candidate: jt(f, i, o, g) };
      } catch (m) {
        return n.signal?.throwIfAborted(), { skipped: { id: f.id, reason: m instanceof Error ? m.message : "试渲染失败" } };
      }
    }));
    for (const f of b)
      f.candidate ? r.push(f.candidate) : f.skipped && d.push(f.skipped);
    n.onProgress?.(u + p.length, s.length), u + p.length < s.length && typeof window < "u" && await new Promise((f) => setTimeout(f, 0));
  }
  if (n.signal?.throwIfAborted(), !r.length) throw new Error("全库滤镜试片均失败，无法推荐。");
  const h = te(r, n.preference);
  return {
    features: i,
    filterCandidates: h,
    recommendedFilterId: M(h[0]),
    recommendedFilterIds: xe(h),
    skippedLooks: d
  };
}
async function Ln(e, t, a, n, i) {
  const o = await n.gaic(t, a.map((l) => l.crop), i), s = ta(a, o, e.subject.bbox, e.subject.label === "person"), r = a.map((l) => Fe(t, l.crop, 224, 224)), d = await n.aesthetic(r, i);
  return aa(s, d, d[a.findIndex((l) => l.zoomRatio === 1)], !0);
}
const wt = /* @__PURE__ */ new WeakMap();
function Tn(e, t, a) {
  const n = [a.x, a.y, a.width, a.height].join("/");
  let i = wt.get(e);
  if (i?.key !== n) {
    const d = a.width * e.preview.width, l = a.height * e.preview.height, c = Math.min(1, 128 / Math.max(d, l));
    i = { key: n, sample: Fe(e.preview, a, Math.max(1, Math.round(d * c)), Math.max(1, Math.round(l * c))) }, wt.set(e, i);
  }
  const o = Math.max(0, (t.x - a.x) / a.width), s = Math.max(0, (t.y - a.y) / a.height), r = {
    x: o,
    y: s,
    width: Math.max(0, Math.min(1, (t.x + t.width - a.x) / a.width) - o),
    height: Math.max(0, Math.min(1, (t.y + t.height - a.y) / a.height) - s)
  };
  return { sample: i.sample, relative: r };
}
async function Pn(e, t, a, n, i, o = {}) {
  const { sample: s, relative: r } = Tn(e, t, n), d = await Rn(s, r, a, o);
  let l = d.filterCandidates, c;
  if (i)
    try {
      l = await En(
        e.preview,
        n,
        l,
        s,
        r,
        a,
        d.features,
        i,
        o.preference,
        o.signal,
        o.lutBaseUrl
      );
    } catch (h) {
      o.signal?.throwIfAborted(), c = h instanceof Error ? h.message : "试片美学模型不可用";
    }
  return {
    features: d.features,
    filterCandidates: l,
    recommendedFilterId: M(l[0]),
    recommendedFilterIds: xe(l),
    skippedFilterLooks: d.skippedLooks,
    aestheticError: c
  };
}
async function kn(e, t, a, n, i = {}) {
  async function o(l) {
    i.signal?.throwIfAborted();
  }
  if (await o(), e.preview.width <= 0 || e.preview.height <= 0) throw Error("预览图片不可用。");
  const s = {
    schemaVersion: "1.0",
    frameId: e.frameId,
    image: { width: e.width, height: e.height, orientation: e.orientation, zoomRatio: 1, colorSpace: "sRGB" },
    subject: { trackId: "manual-subject", label: a, ...i.subjectMetadata, bbox: { ...t }, coordinateSpace: "normalized-oriented-image" }
  };
  await o();
  let r = "GAIC + NIMA";
  const d = await Cn(i.modelBaseUrl).catch((l) => {
    r = "几何与试色规则 · " + (l instanceof Error ? l.message : "模型加载失败");
  });
  return { request: s, stage: o, models: d, modelStatus: r };
}
async function Nn(e, t, a, n, i = {}) {
  const o = await kn(e, t, a, n, i), { request: s, stage: r } = o;
  let { models: d, modelStatus: l } = o;
  await r("正在比较安全的同中心变焦倍率");
  let c = ha(s, i.zoomCapabilities);
  if (d)
    try {
      c = await Ln(s, e.preview, c, d, i.signal);
    } catch (m) {
      i.signal?.throwIfAborted(), l = "几何与试色规则 · " + (m instanceof Error ? m.message : "构图模型不可用"), d = void 0;
    }
  const h = nn(c), u = /* @__PURE__ */ new Map(), p = [];
  for (const m of h) {
    await r("正在为 " + m.zoomRatio + "× 取景比较滤镜");
    const S = await Pn(e, t, a, m.crop, d, { ...i, onProgress: (g, w) => {
      i.onProgress?.(g, w);
    } });
    S.aestheticError && (l = "试片美学不可用 · " + S.aestheticError, d = void 0), u.set(m.id, S), p.push(on(m, S.filterCandidates, i.preference));
  }
  const b = p[0];
  return {
    recommendations: {
      schemaVersion: "3.0",
      status: "ok",
      sourceFrameId: e.frameId,
      aspectRatio: Rt(e.width, e.height),
      recommendedCompositionId: b.id,
      compositions: p
    },
    evaluatedCrops: u,
    features: u.get(b.id).features,
    response: { compositionCandidates: c, modelStatus: l }
  };
}
const de = (e) => typeof e == "object" && e !== null, Re = (e) => typeof e == "string" && e.trim().length > 0;
function An(e) {
  if (!de(e)) return !1;
  const { x: t, y: a, width: n, height: i } = e;
  return typeof t == "number" && typeof a == "number" && typeof n == "number" && typeof i == "number" && It({ x: t, y: a, width: n, height: i });
}
function Ht(e, t) {
  if (!de(t) || !de(t.image) || !de(t.subject) || !e) return !1;
  const { image: a, subject: n } = t;
  return t.schemaVersion === "3.0" && Re(t.frameId) && t.frameId === e.frameId && typeof t.timestampMs == "number" && Number.isFinite(t.timestampMs) && t.timestampMs >= 0 && Number.isSafeInteger(e.width) && e.width > 0 && Number.isSafeInteger(e.height) && e.height > 0 && a.width === e.width && a.height === e.height && a.orientation === "upright" && a.colorSpace === "sRGB" && a.zoomRatio === 1 && Tt(a) && Re(n.trackId) && Re(n.label) && An(n.bbox);
}
function Me(e, t, a) {
  return { schemaVersion: "3.0", sourceFrameId: de(e) && Re(e.frameId) ? e.frameId : null, status: t, compositions: [], recommendedCompositionId: null, reason: a };
}
async function Mn(e, t, a = {}) {
  if (!Ht(e, t) || !e.preview || e.preview.width < 1 || e.preview.height < 1)
    return Me(t, "invalid_input", "3.0 分析需要同帧编号、时间戳、有效的尺寸、主体框和设备倍率，以及 1× 转正的 sRGB 画面。");
  try {
    const { subject: n } = t, i = n.label, o = i === "person" || i === "animal" || i === "object" ? i : "other";
    return (await Nn(e, n.bbox, o, void 0, {
      ...a,
      zoomCapabilities: t.image,
      subjectMetadata: { trackId: n.trackId, label: i }
    })).recommendations;
  } catch (n) {
    const i = n instanceof Error ? n.message : "图像分析失败。";
    return Me(t, "analysis_failed", i);
  }
}
function Qe(e, t) {
  const a = e === void 0 ? new URL(t, import.meta.url) : new URL(e, document.baseURI);
  return a.pathname.endsWith("/") || (a.pathname += "/"), a.href;
}
function St(e, t) {
  const a = document.createElement("canvas");
  a.width = e, a.height = t;
  const n = a.getContext("2d", { colorSpace: "srgb" });
  if (!n) throw Error("当前环境无法创建 sRGB Canvas。");
  return { surface: a, ctx: n };
}
function ae(e) {
  return "getContext" in e && typeof e.getContext == "function";
}
function _t(e) {
  if ("colorSpace" in e && e.colorSpace !== "srgb") return !1;
  const { data: t, width: a, height: n } = e, i = Object.prototype.toString.call(t);
  return ArrayBuffer.isView(t) && (i === "[object Uint8Array]" || i === "[object Uint8ClampedArray]") && t.byteLength === a * n * 4;
}
function Yt(e) {
  const t = e.data, a = t.buffer instanceof ArrayBuffer ? new Uint8ClampedArray(t.buffer, t.byteOffset, t.byteLength) : new Uint8ClampedArray(t);
  return new ImageData(a, e.width, e.height);
}
function zt(e, t = 1600) {
  const { width: a, height: n } = e, i = Math.min(1, t / Math.max(a, n)), o = St(Math.max(1, Math.round(a * i)), Math.max(1, Math.round(n * i)));
  if (o.ctx.imageSmoothingQuality = "high", ae(e))
    return o.ctx.drawImage(e, 0, 0, o.surface.width, o.surface.height), o.surface;
  const s = Yt(e);
  if (i === 1)
    o.ctx.putImageData(s, 0, 0);
  else {
    const r = St(a, n);
    try {
      r.ctx.putImageData(s, 0, 0), o.ctx.drawImage(r.surface, 0, 0, o.surface.width, o.surface.height);
    } finally {
      r.surface.width = r.surface.height = 0;
    }
  }
  return o.surface;
}
function Wt(e) {
  return "naturalWidth" in e ? { width: e.naturalWidth, height: e.naturalHeight } : { width: e.width, height: e.height };
}
function xn(e, t, a) {
  if (!(e > 0 && t > 0 && [a.x, a.y, a.width, a.height].every(Number.isFinite) && a.width > 0 && a.height > 0 && a.x >= -1e-6 && a.y >= -1e-6 && a.x + a.width <= 1 + 1e-6 && a.y + a.height <= 1 + 1e-6))
    throw new RangeError("裁剪框超出原图或尺寸无效");
  const n = Math.max(0, Math.min(e - 1, Math.round(a.x * e))), i = Math.max(0, Math.min(t - 1, Math.round(a.y * t))), o = Math.min(e, Math.max(n + 1, Math.round((a.x + a.width) * e))), s = Math.min(t, Math.max(i + 1, Math.round((a.y + a.height) * t)));
  return { x: n, y: i, width: o - n, height: s - i };
}
function Fn(e, t, a = 1 / 0) {
  if (!(t >= 1 && a >= 1)) throw new RangeError("输出尺寸限制无效");
  const n = Math.min(1, t / Math.max(e.width, e.height), Math.sqrt(a / (e.width * e.height)));
  return { width: Math.max(1, Math.floor(e.width * n)), height: Math.max(1, Math.floor(e.height * n)) };
}
const Un = `#version 300 es\r
precision highp float;\r
out vec2 vUV;\r
void main() {\r
  vec2 pos = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);\r
  // Canvas uploads and normalized crop boxes both start at the top left.\r
  vUV = vec2(pos.x, 1.0 - pos.y);\r
  gl_Position = vec4(pos * 2.0 - 1.0, 0.0, 1.0);\r
}\r
`, jn = `#version 300 es\r
precision highp float;\r
precision highp sampler3D;\r
uniform sampler2D uImage;\r
uniform sampler3D uLut;\r
uniform vec4 uCrop;\r
uniform float uLutSize;\r
uniform vec3 uPalette;\r
uniform vec3 uLuma;\r
uniform vec2 uLimits;\r
uniform vec2 uRails;\r
uniform bool uProtectOutput;\r
in vec2 vUV;\r
out vec4 outColor;\r
\r
vec3 applyManualColor(vec3 color) {\r
  float y = dot(color, uLuma);\r
  float target = y * (1.0 + uPalette.y) / (1.0 + y * uPalette.y);\r
  float low = min(color.r, min(color.g, color.b));\r
  float high = max(color.r, max(color.g, color.b));\r
  float scale = min(1.0, uPalette.x) + max(0.0, uPalette.x - 1.0) * (1.0 - uLimits.x * (high - low));\r
  float knee = uLimits.y * min(1.0, abs(scale - 1.0) + abs(uPalette.y));\r
  float demand = max((high - y) * scale / max(1e-8, 1.0 - target), (y - low) * scale / max(1e-8, target));\r
  float start = 1.0 - knee;\r
  if (demand > start) {\r
    float excess = demand - start;\r
    scale *= (start + knee * excess / (knee + excess)) / demand;\r
  }\r
  return vec3(target) + (color - y) * scale;\r
}\r
\r
float protectOutputChannel(float source, float target) {\r
  bool upper = target > source;\r
  float before = upper ? 1.0 - source : source;\r
  float after = upper ? 1.0 - target : target;\r
  float floorValue = min(before, uRails.x);\r
  float penetration = floorValue + uRails.y - after;\r
  if (penetration <= 0.0) return target;\r
  float guarded = min(before, floorValue + uRails.y * uRails.y / (uRails.y + penetration));\r
  return upper ? 1.0 - guarded : guarded;\r
}\r
\r
void main() {\r
  vec4 original = texture(uImage, uCrop.xy + vUV * uCrop.zw);\r
  vec3 address = (original.rgb * (uLutSize - 1.0) + 0.5) / uLutSize;\r
  vec3 adjusted = applyManualColor(texture(uLut, address).rgb);\r
  vec3 guarded = uProtectOutput ? vec3(protectOutputChannel(original.r, adjusted.r),\r
                      protectOutputChannel(original.g, adjusted.g),\r
                      protectOutputChannel(original.b, adjusted.b)) : adjusted;\r
  outColor = vec4(mix(original.rgb, guarded, uPalette.z), original.a);\r
}\r
`;
function Gn(e) {
  const t = e.createProgram();
  if (!t) throw new Error("GPU 无法分配着色程序");
  const a = [];
  try {
    for (const [n, i] of [[e.VERTEX_SHADER, Un], [e.FRAGMENT_SHADER, jn]]) {
      const o = e.createShader(n);
      if (!o) throw new Error("GPU 无法分配着色器");
      if (a.push(o), e.shaderSource(o, i), e.compileShader(o), !e.getShaderParameter(o, e.COMPILE_STATUS)) throw new Error(e.getShaderInfoLog(o) || "GPU 着色器编译失败");
      e.attachShader(t, o);
    }
    if (e.linkProgram(t), !e.getProgramParameter(t, e.LINK_STATUS)) throw new Error(e.getProgramInfoLog(t) || "GPU 着色器链接失败");
    return t;
  } catch (n) {
    throw e.deleteProgram(t), n;
  } finally {
    for (const n of a) e.deleteShader(n);
  }
}
class On {
  canvas = document.createElement("canvas");
  gl;
  program;
  imageTexture;
  lutTexture;
  cropLoc;
  sizeLoc;
  paletteLoc;
  lastSource = null;
  lastLut = null;
  protectLoc;
  maxTextureSize;
  viewportLimits;
  constructor() {
    const t = this.canvas.getContext("webgl2", {
      alpha: !0,
      premultipliedAlpha: !1,
      depth: !1,
      stencil: !1,
      antialias: !1,
      preserveDrawingBuffer: !1
    });
    if (!t) throw new Error("当前浏览器未提供 WebGL2");
    this.gl = t;
    try {
      this.program = Gn(t);
      const a = t.createTexture(), n = t.createTexture();
      if (!a || !n) throw new Error("GPU 无法分配纹理");
      this.imageTexture = a, this.lutTexture = n, this.maxTextureSize = t.getParameter(t.MAX_TEXTURE_SIZE), this.viewportLimits = t.getParameter(t.MAX_VIEWPORT_DIMS), t.disable(t.DITHER), t.useProgram(this.program), this.cropLoc = t.getUniformLocation(this.program, "uCrop"), this.sizeLoc = t.getUniformLocation(this.program, "uLutSize"), this.paletteLoc = t.getUniformLocation(this.program, "uPalette"), this.protectLoc = t.getUniformLocation(this.program, "uProtectOutput"), t.uniform1i(t.getUniformLocation(this.program, "uImage"), 0), t.uniform1i(t.getUniformLocation(this.program, "uLut"), 1), t.uniform3f(t.getUniformLocation(this.program, "uLuma"), ...U), t.uniform2f(t.getUniformLocation(this.program, "uLimits"), ke.vividRestraint, ke.gamutKnee), t.uniform2f(t.getUniformLocation(this.program, "uRails"), Te.floor, Te.shoulder), t.pixelStorei(t.UNPACK_ALIGNMENT, 1), t.pixelStorei(t.UNPACK_FLIP_Y_WEBGL, !1), t.pixelStorei(t.UNPACK_PREMULTIPLY_ALPHA_WEBGL, !1);
      for (const [i, o, s] of [
        [t.TEXTURE0, t.TEXTURE_2D, this.imageTexture],
        [t.TEXTURE1, t.TEXTURE_3D, this.lutTexture]
      ])
        t.activeTexture(i), t.bindTexture(o, s), t.texParameteri(o, t.TEXTURE_MIN_FILTER, t.LINEAR), t.texParameteri(o, t.TEXTURE_MAG_FILTER, t.LINEAR), t.texParameteri(o, t.TEXTURE_WRAP_S, t.CLAMP_TO_EDGE), t.texParameteri(o, t.TEXTURE_WRAP_T, t.CLAMP_TO_EDGE), o === t.TEXTURE_3D && t.texParameteri(o, t.TEXTURE_WRAP_R, t.CLAMP_TO_EDGE);
    } catch (a) {
      throw t.getExtension("WEBGL_lose_context")?.loseContext(), a;
    }
  }
  draw(t, a, n, i, o, s = me($e(o))) {
    const r = this.gl, d = Wt(t);
    if (r.isContextLost()) throw new Error("WebGL2 上下文已丢失");
    if (Math.max(d.width, d.height) > this.maxTextureSize || n > this.viewportLimits[0] || i > this.viewportLimits[1]) throw new Error("图片超出 GPU 纹理或视口上限");
    if (this.canvas.width !== n && (this.canvas.width = n), this.canvas.height !== i && (this.canvas.height = i), r.drawingBufferWidth !== n || r.drawingBufferHeight !== i) throw new Error("GPU 输出尺寸不足");
    if (t !== this.lastSource || "getContext" in t) {
      if (r.activeTexture(r.TEXTURE0), r.texImage2D(r.TEXTURE_2D, 0, r.RGBA, r.RGBA, r.UNSIGNED_BYTE, t), r.getError() !== r.NO_ERROR) throw new Error("原图纹理上传失败");
      this.lastSource = "getContext" in t ? null : t;
    }
    if (s !== this.lastLut) {
      if (r.activeTexture(r.TEXTURE1), r.texImage3D(r.TEXTURE_3D, 0, r.RGB8, s.size, s.size, s.size, 0, r.RGB, r.UNSIGNED_BYTE, s.data), r.getError() !== r.NO_ERROR) throw new Error("3D LUT 纹理上传失败");
      r.uniform1f(this.sizeLoc, s.size), r.uniform1i(this.protectLoc, s.lookId ? 0 : 1), this.lastLut = s;
    }
    const l = Ot(o);
    if (r.viewport(0, 0, n, i), r.uniform4f(this.cropLoc, a.x / d.width, a.y / d.height, a.width / d.width, a.height / d.height), r.uniform3f(this.paletteLoc, l.saturation, l.tone, l.intensity), r.drawArrays(r.TRIANGLES, 0, 3), r.getError() !== r.NO_ERROR || r.isContextLost()) throw new Error("GPU 图像绘制失败");
    return this.canvas;
  }
  dispose() {
    this.gl.deleteTexture(this.imageTexture), this.gl.deleteTexture(this.lutTexture), this.gl.deleteProgram(this.program), this.lastSource = null, this.gl.getExtension("WEBGL_lose_context")?.loseContext(), this.canvas.width = this.canvas.height = 1;
  }
}
class vt {
  canvas = document.createElement("canvas");
  ctx;
  gpu = null;
  raf = null;
  disposed = !1;
  fallbackReason = "";
  get backend() {
    return this.gpu ? "webgl2" : "canvas2d";
  }
  constructor(t = {}) {
    const a = this.canvas.getContext("2d", { colorSpace: "srgb" });
    if (!a) throw new Error("浏览器无法创建图像画布");
    if (this.ctx = a, !t.forceCanvas)
      try {
        this.gpu = new On();
      } catch (n) {
        this.fallbackReason = n instanceof Error ? n.message : String(n);
      }
  }
  render(t, a, n, i = 1600, o = 1 / 0, s) {
    if (this.disposed) throw new Error("渲染器已释放");
    const r = s ?? me($e(n));
    this.raf !== null && (cancelAnimationFrame(this.raf), this.raf = null);
    const d = Wt(t), l = xn(d.width, d.height, a), { width: c, height: h } = Fn(l, i, o);
    if (this.canvas.width !== c && (this.canvas.width = c), this.canvas.height !== h && (this.canvas.height = h), this.gpu)
      try {
        const u = this.gpu.draw(t, l, c, h, n, r);
        return this.ctx.globalCompositeOperation = "copy", this.ctx.drawImage(u, 0, 0), this.ctx.globalCompositeOperation = "source-over", this.canvas;
      } catch (u) {
        this.fallbackReason = u instanceof Error ? u.message : String(u), this.ctx.globalCompositeOperation = "source-over", this.gpu.dispose(), this.gpu = null;
      }
    return cn(this.ctx, t, l, c, h, n, r), this.canvas;
  }
  schedule(t, a, n, i = 1600) {
    this.disposed || (this.raf !== null && cancelAnimationFrame(this.raf), this.raf = requestAnimationFrame(() => {
      this.raf = null, this.render(t, a, n, i);
    }));
  }
  dispose() {
    this.raf !== null && cancelAnimationFrame(this.raf), this.raf = null, this.gpu?.dispose(), this.gpu = null, this.canvas.width = this.canvas.height = 1, this.disposed = !0;
  }
}
const Bn = { x: 0, y: 0, width: 1, height: 1 }, Ce = /* @__PURE__ */ new WeakMap();
let Ie;
function Ct(e) {
  const t = e.getContext("2d", { colorSpace: "srgb" });
  if (!t || t.isContextLost?.()) throw Error("无法读取调色画面。");
  return t.getImageData(0, 0, e.width, e.height);
}
function Dn(e, t, a) {
  if (!a && !ae(e)) return Yt(e);
  const n = ae(e) && a ? e : zt(e, 1 / 0);
  let i;
  try {
    return a ? (i = Math.max(e.width, e.height) <= 1600 ? Ie ??= new vt() : new vt(), Ct(i.render(n, Bn, t, 1 / 0, 1 / 0, a))) : Ct(n);
  } catch (o) {
    throw i === Ie && (Ie = void 0), o;
  } finally {
    i && i !== Ie && i.dispose(), n !== e && (n.width = n.height = 0);
  }
}
function Hn(e, t) {
  const a = e.getContext("2d", { colorSpace: "srgb" });
  if (!a || a.isContextLost?.()) throw Error("目标画布需要可用的 2D 上下文。");
  const n = e.width, i = e.height, o = n !== t.width || i !== t.height, s = o && n && i ? a.getImageData(0, 0, n, i) : null;
  try {
    if (n !== t.width && (e.width = t.width), i !== t.height && (e.height = t.height), a.putImageData(t, 0, 0), a.isContextLost?.()) throw Error("目标画布无法容纳调色画面。");
  } catch (r) {
    throw o && (e.width = n, e.height = i, s && a.putImageData(s, 0, 0)), r;
  }
}
async function _n(e, t, a, n = {}) {
  if (!a || !ae(a)) throw TypeError("请提供独立的目标画布。");
  Ce.get(a)?.abort();
  const i = new AbortController();
  Ce.set(a, i);
  const o = () => i.abort(), s = n.signal;
  s?.addEventListener("abort", o, { once: !0 });
  try {
    if (s?.aborted && o(), i.signal.throwIfAborted(), !e || e === a || !Number.isSafeInteger(e.width) || !Number.isSafeInteger(e.height) || e.width <= 0 || e.height <= 0 || e.width * e.height > 1e8 || !ae(e) && !_t(e)) throw TypeError("请提供尺寸有效的独立 sRGB 原图像素。");
    if (!t || ![t.paletteX, t.paletteY, t.intensity].every((p) => Number.isFinite(p) && p >= 0 && p <= 1))
      throw RangeError("彩度、明暗和浓度必须是 0 至 1 之间的有限数值。");
    const r = { ...t };
    Aa(r.presetId);
    const d = $e(r);
    Pe(d);
    const l = Qe(n.lutBaseUrl, "../assets/luts/"), c = new Promise((p, b) => {
      i.signal.addEventListener("abort", () => b(i.signal.reason), { once: !0 });
    }), h = await Promise.race([c, r.intensity === 0 ? void 0 : Dt(d, l)]);
    i.signal.throwIfAborted();
    const u = Dn(e, r, h);
    i.signal.throwIfAborted(), Hn(a, u);
  } finally {
    s?.removeEventListener("abort", o), Ce.get(a) === i && Ce.delete(a);
  }
}
async function Yn(e, t, a = {}) {
  const n = { frameId: t?.frameId, width: e?.width, height: e?.height };
  if (!Ht(n, t) || n.width * n.height > 1e8 || !ae(e) && !_t(e))
    return Me(t, "invalid_input", "请提供与 3.0 元数据尺寸一致的转正 1× 画面、有效主体框与 sRGB RGBA 像素。");
  const i = {
    ...t,
    image: { ...t.image, supportedZoomRatios: t.image.supportedZoomRatios?.slice() },
    subject: { ...t.subject, bbox: { ...t.subject.bbox } }
  };
  let o;
  try {
    a.signal?.throwIfAborted();
    const s = Qe(a.modelBaseUrl, "../assets/photo-models/"), r = Qe(a.lutBaseUrl, "../assets/luts/");
    return o = zt(e), await Mn({ ...n, preview: o, orientation: "upright" }, i, { modelBaseUrl: s, lutBaseUrl: r, signal: a.signal });
  } catch (s) {
    return Me(i, "analysis_failed", s instanceof Error ? s.message : "图像分析失败。");
  } finally {
    o && (o.width = o.height = 0);
  }
}
export {
  Yn as analyzePhoto,
  _n as renderLook
};
