function ye(e, t = 0, a = 1) {
  return Math.min(a, Math.max(t, e));
}
const K = 1e-9, ra = 480;
function kt(e) {
  return !!e && [e.x, e.y, e.width, e.height].every(Number.isFinite) && e.x >= 0 && e.y >= 0 && e.width > 0 && e.height > 0 && e.x + e.width <= 1 + K && e.y + e.height <= 1 + K;
}
function Mt(e, t) {
  const a = Math.min(e.x + e.width, t.x + t.width) - Math.max(e.x, t.x), n = Math.min(e.y + e.height, t.y + t.height) - Math.max(e.y, t.y);
  return Math.max(0, a) * Math.max(0, n);
}
function sa(e, t) {
  return ye(Mt(e, t) / (t.width * t.height));
}
function Ge(e, t) {
  const a = Mt(e, t);
  return a / (e.width * e.height + t.width * t.height - a);
}
function Nt(e) {
  if (!Number.isFinite(e) || e < 1) throw new Error("变焦倍率必须为至少 1 的有限数值。");
  const t = 1 / e;
  return { x: (1 - t) / 2, y: (1 - t) / 2, width: t, height: t };
}
function xt(e, t) {
  if (!Number.isSafeInteger(e) || !Number.isSafeInteger(t) || e < 1 || t < 1)
    throw new RangeError("需要有效的原图像素尺寸。");
  let a = e, n = t;
  for (; n > 0; ) {
    const i = a % n;
    a = n, n = i;
  }
  return `${e / a}:${t / a}`;
}
const mt = {
  subjectRetention: 0.34,
  ruleOfThirds: 0.13,
  subjectOccupancy: 0.2,
  headroom: 0.12,
  visualBalance: 0.09,
  cropQuality: 0.12
};
function At(e, t) {
  return [(t.x + t.width / 2 - e.x) / e.width, (t.y + t.height / 2 - e.y) / e.height];
}
function ca(e, t) {
  return sa(e, t);
}
function da(e, t) {
  const [a, n] = At(e, t), i = Math.min(Math.abs(a - 1 / 3), Math.abs(a - 2 / 3)), o = Math.min(Math.abs(n - 1 / 3), Math.abs(n - 2 / 3));
  return ye(1 - Math.hypot(i, o) / 0.47);
}
function la(e, t, a) {
  const n = a === "person" ? t.height / e.height : Math.max(t.width / e.width, t.height / e.height), i = a === "person" ? 0.66 : a === "animal" ? 0.6 : 0.53;
  return ye(1 - Math.abs(n - i) / i);
}
function ha(e, t, a) {
  const n = (t.y - e.y) / e.height;
  return ye(1 - Math.abs(n - (a === "person" ? 0.12 : 0.2)) / 0.36);
}
function ua(e, t) {
  const [a, n] = At(e, t);
  return ye(1 - Math.hypot(a - 0.5, n - 0.48) / 0.7);
}
function ma(e) {
  return Math.sqrt(e.width * e.height);
}
function pa(e, t, a) {
  const n = {
    subjectRetention: ca(e, t),
    ruleOfThirds: da(e, t),
    subjectOccupancy: la(e, t, a),
    headroom: ha(e, t, a),
    visualBalance: ua(e, t),
    cropQuality: ma(e)
  }, i = Object.keys(mt).reduce(
    (o, s) => o + n[s] * mt[s],
    0
  );
  return { scoreBreakdown: n, score: Math.round(i * 1e3) / 10 };
}
const fa = [1, 1.25, 1.5, 2, 3];
function Ft({ supportedZoomRatios: e, maxZoomRatio: t, continuousZoom: a, sourceShortSide: n }) {
  return (e === void 0 || Array.isArray(e) && e.every((i) => Number.isFinite(i) && i > 0)) && (t === void 0 || Number.isFinite(t) && t > 0) && (a === void 0 || typeof a == "boolean") && (n === void 0 || Number.isSafeInteger(n) && n > 0);
}
function $e(e, t) {
  const a = e.image.zoomRatio, n = t.sourceShortSide ?? Math.min(e.image.width, e.image.height), i = Math.min(t.maxZoomRatio ?? 1 / 0, a * n / ra);
  if (i <= a) return [a];
  if (t.supportedZoomRatios || !t.continuousZoom) {
    const m = t.supportedZoomRatios ?? fa;
    return [a, ...[...new Set(m)].filter((g) => g > a && g <= i).sort((g, f) => g - f)];
  }
  const o = e.subject.bbox, s = Math.max(o.width, o.height);
  if (s >= 0.8) return [a];
  const r = e.subject.label === "person" ? [0.44, 0.59, 0.71] : [0.42, 0.63, 0.82], c = Math.min(i, a * r[2] / s);
  if (c <= a) return [a];
  const d = Math.min(o.x, o.y, 1 - o.x - o.width, 1 - o.y - o.height), l = a * 0.46 / Math.max(1e-3, 0.5 - d), u = [
    Math.min(c, a * 1.25),
    Math.min(c, l),
    Math.sqrt(a * c),
    ...r.map((m) => Math.min(c, a * m / s))
  ], h = [a];
  for (const m of u.sort((g, f) => g - f)) {
    const g = Math.floor(m * 100 + 1e-8) / 100;
    g / h[h.length - 1] >= 1.06 && h.push(g);
  }
  return h;
}
function ga(e, t = {}) {
  const { width: a, height: n } = e.image, { bbox: i, label: o } = e.subject;
  if (!kt(i) || !Ft(t) || !(e.image.zoomRatio > 0))
    throw new Error("构图需要有效的主体框、参考帧和设备倍率。");
  const s = xt(a, n), r = $e(e, t), c = [];
  for (const d of r) {
    const l = Nt(d / e.image.zoomRatio);
    if (l.x > i.x + K || l.y > i.y + K || l.x + l.width + K < i.x + i.width || l.y + l.height + K < i.y + i.height) continue;
    const { score: u, scoreBreakdown: h } = pa(l, i, o), m = d + "× 中心取景";
    c.push({
      id: e.frameId + "/zoom/" + d,
      zoomRatio: d,
      label: m,
      aspectRatio: s,
      crop: l,
      coordinateSpace: "normalized-source-image",
      sourceFrameId: e.frameId,
      score: u,
      scoreBreakdown: h,
      subjectRetention: h.subjectRetention,
      canApply: !0,
      reason: m + "，主体完整，保留原画面面积 " + Math.round(100 * l.width * l.height) + "%。"
    });
  }
  return c;
}
function ba(e, t = {}, a) {
  const n = e.subject.bbox, i = n.x + n.width / 2, o = n.y + n.height / 2, s = [];
  for (const r of $e(e, t)) {
    if (r === e.image.zoomRatio) continue;
    const c = e.image.zoomRatio / r, d = Math.max(0.04 * c, 0.05 * n.width), l = Math.max(0.04 * c, 0.05 * n.height), u = Math.max(0, n.x + n.width + d - c), h = Math.min(1 - c, n.x - d), m = Math.max(0, n.y + n.height + l - c), g = Math.min(1 - c, n.y - l);
    if (u > h + K || m > g + K) {
      a?.("rejected", { zoom: r, reason: "subject-margin", left: u, right: h, top: m, bottom: g });
      continue;
    }
    const f = [[0.5, 0.5], [1 / 3, 1 / 3], [2 / 3, 1 / 3], [1 / 3, 2 / 3], [2 / 3, 2 / 3]];
    f.push([i, o]);
    for (const [y, v] of f) {
      const b = Math.min(h, Math.max(u, i - y * c)), w = Math.min(g, Math.max(m, o - v * c));
      if (Math.hypot(b + c / 2 - 0.5, w + c / 2 - 0.5) < 0.015 * c || s.some((E) => E.width === c && Math.hypot(E.x - b, E.y - w) < 0.025 * c)) {
        a?.("rejected", { crop: { x: b, y: w, width: c, height: c }, zoom: r, reason: "center-or-duplicate" });
        continue;
      }
      s.push({ x: b, y: w, width: c, height: c });
    }
  }
  return s;
}
function ya(e, t) {
  const a = Math.max(...e.map((h) => h.score)), n = (h) => Math.hypot(h.x + h.width / 2 - 0.5, h.y + h.height / 2 - 0.5), i = [...t].sort((h, m) => m.score - h.score || n(h.crop) - n(m.crop))[0];
  if (!i || !Number.isFinite(a) || !(i.score > a)) return null;
  const { x: o, y: s, width: r, height: c } = i.crop, d = o + r / 2 - 0.5, l = s + c / 2 - 0.5, u = Math.abs(d) >= Math.abs(l) ? d > 0 ? "MOVE_RIGHT" : "MOVE_LEFT" : l > 0 ? "MOVE_DOWN" : "MOVE_UP";
  return {
    targetBox: [o, s, r, c],
    targetZoomRatio: i.zoomRatio,
    direction: u,
    compositionScore: i.score,
    scoreGain: Number((i.score - a).toFixed(2))
  };
}
const me = (e) => Math.min(1, Math.max(0, e)), N = (e) => e.width * e.height;
function Ut(e, t) {
  const a = [t.x, t.y, 1 - t.x - t.width, 1 - t.y - t.height], n = [
    (t.x - e.x) / e.width,
    (t.y - e.y) / e.height,
    (e.x + e.width - t.x - t.width) / e.width,
    (e.y + e.height - t.y - t.height) / e.height
  ];
  return Math.min(...n.map((i, o) => a[o] < 8e-3 ? 1 : me(i / Math.min(0.055, a[o]))));
}
function wa(e, t, a, n, i) {
  const o = Math.max(t.width / e.width, t.height / e.height), s = Ut(e, t);
  if (i) return 0.78 * me(N(e) / n) + 0.22 * s;
  const c = Math.exp(-0.5 * ((o - (a ? 0.71 : 0.84)) / 0.145) ** 2), d = me(Math.sqrt(N(e) / n) / 0.47);
  return 0.73 * c + 0.18 * s + 0.09 * d;
}
function Sa(e, t, a) {
  const n = [];
  for (const i of e)
    if (n.every((o) => Ge(i.candidate.crop, o.candidate.crop) < a) && n.push(i), n.length >= t) break;
  return n;
}
function va(e, t, a, n, i = !1) {
  if (!e.length || t.length !== e.length || t.some((g) => !Number.isFinite(g))) throw Error("构图模型候选分数无效。");
  const o = e.reduce((g, f) => N(f.crop) > N(g.crop) ? f : g), s = Math.max(a.width / o.crop.width, a.height / o.crop.height), r = [a.x, a.y, 1 - a.x - a.width, 1 - a.y - a.height], c = s >= 0.8 || r.filter((g) => g <= 2e-3).length >= 2, d = Math.max(...e.map((g) => Math.max(a.width / g.crop.width, a.height / g.crop.height))), u = Math.min(n ? 0.71 : 0.84, d) - s, h = Math.max(...t), m = Math.min(...t);
  return e.map((g, f) => {
    const y = 1 - (h - t[f]) / Math.max(0.65, h - m);
    let v = wa(g.crop, a, n, N(o.crop), c);
    if (i && !c && u >= 0.08) {
      const w = Math.max(a.width / g.crop.width, a.height / g.crop.height);
      v = 0.65 * me((w - s) / u) + 0.2 * Ut(g.crop, a) + 0.15 * v;
    }
    const b = (c ? 0.84 : 0.69) * v + (c ? 0.16 : 0.31) * y;
    return { candidate: g, gaic: t[f], learned: y, intent: v, protect: c, prior: b };
  });
}
function Ca(e, t, a, n = !1) {
  if (!Number.isFinite(a) || t.length !== e.length || t.some((y) => !Number.isFinite(y)))
    throw Error("美学模型返回了无效分数。");
  const i = e.map((y, v) => {
    const { candidate: b, gaic: w, intent: E, protect: S, prior: k } = y, L = t[v], C = L - a, p = 100 * me(0.8 * k + 0.2 * (0.5 + 0.5 * Math.tanh(C / 0.4))), I = Math.round(100 * N(b.crop)), R = S ? "保留环境 · " + b.label : I <= 52 ? "突出主体 · " + b.label : b.label;
    return {
      ...b,
      label: R,
      score: Math.round(p * 100) / 100,
      modelScores: { gaic: w, aesthetic: L, originalAesthetic: a, framing: E },
      reason: R + "，主体完整，保留原图面积 " + I + "%。"
    };
  });
  if (!i.length) return [];
  const o = i.reduce((y, v) => v.score > y.score ? v : y);
  let s = !1;
  if (!e[0].protect) {
    const y = i.slice().sort((w, E) => N(E.crop) - N(w.crop)), v = N(y[0].crop), b = /* @__PURE__ */ new Map();
    for (const w of y) {
      const E = N(w.crop), S = b.get(E);
      S ? S.push(w) : b.set(E, [w]);
    }
    for (const [w, E] of b) {
      const S = E.reduce((p, I) => I.score > p.score ? I : p);
      if (S.modelScores.aesthetic >= a - 0.08) continue;
      const k = w <= v * 0.36, L = y.filter((p) => N(p.crop) >= 1.5 * w && (k || p.modelScores.framing >= S.modelScores.framing - 0.1) && p.modelScores.gaic >= S.modelScores.gaic + 0.35 && p.modelScores.aesthetic >= S.modelScores.aesthetic + 0.12);
      if (!L.length) continue;
      const C = Math.max(0, Math.max(...L.map((p) => p.score)) - 2);
      if (S.score > C) {
        const p = S.score - C;
        for (const I of E)
          I.score = Math.max(0, Math.round((I.score - p) * 100) / 100), I.reason += "GAIC 与 NIMA 对较宽的取景评价更高。";
        E.includes(o) && (s = !0);
      }
    }
  }
  i.sort((y, v) => v.score - y.score);
  const r = [], c = (y) => s && N(y.crop) >= 1.5 * N(o.crop) ? N(y.crop) : 0;
  for (let y = 0; y < i.length; ) {
    const v = i[y].score;
    let b = y + 1;
    for (; b < i.length && i[b].score >= v - 1; ) b++;
    const w = i.slice(y, b).sort((E, S) => c(S) - c(E) || Math.round(S.modelScores.framing * 1e3) - Math.round(E.modelScores.framing * 1e3) || S.modelScores.gaic - E.modelScores.gaic || E.crop.x - S.crop.x || E.crop.y - S.crop.y);
    r.push(...w.map((E) => ({ ...E, score: v }))), y = b;
  }
  if (n) return r;
  const d = Sa(r.map((y) => ({ candidate: y })), 3, 0.9).map((y) => y.candidate), l = d[0];
  if (!l || e[0].protect) return d;
  s && c(l) > 0 && (l.label = "环境取景 · " + l.label.replace(/^突出主体 · /, ""), l.reason = l.label + "，主体完整，两种模型都支持保留更多周围环境。");
  const u = Math.max(...r.map((y) => N(y.crop))), h = r.find((y) => N(y.crop) >= 0.985 * u);
  if (N(h.crop) < 1.5 * N(l.crop)) {
    const y = r.find((v) => N(v.crop) * 1.8 <= N(l.crop));
    return !y || d.some((v) => N(v.crop) * 1.8 <= N(l.crop)) ? d : [...d.slice(0, 2), y];
  }
  const m = [l], g = d.slice(1).find((y) => Ge(y.crop, h.crop) < 0.86);
  g && m.push(g);
  const f = "环境取景 · " + h.label.replace(/^(?:突出主体|环境取景) · /, "");
  return m.push({ ...h, label: f, reason: f + "，主体完整，保留原图面积 " + Math.round(100 * N(h.crop)) + "%。" }), m;
}
const Ia = [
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
], Ea = /* @__PURE__ */ JSON.parse('[{"id":"t3-agfa-apx-100","name":"爱克发 APX 100 街头黑白","englishName":"AGFA APX 100","category":"Monochrome","description":"用黑白灰阶勾勒街头纹理和建筑线条。","source":"t3mujinpack","sourceName":"AGFA APX 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-agfa-apx-100.rgb","size":33,"defaultIntensity":0.98,"tags":["银盐街头","黑白负片"],"recommendedScenes":["建筑","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-agfa-apx-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Black%20and%20White%20-%20AGFA%20APX%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Black and White - AGFA APX 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"d8908ce4f610d45eb39451675d9108dd6154bf0b763d0413dda06639a26f89f9","processedSha256":"e6f1ce521191f59d76762e5fa460d0ceb1b287a6cefdb19cd8b0da8c1c35d49c"},{"id":"t3-fuji-neopan-acros-100","name":"富士 100 细腻灰阶","englishName":"Fuji Neopan Acros 100","category":"Monochrome","description":"灰阶过渡细腻，适合人像和静物。","source":"t3mujinpack","sourceName":"Fuji Neopan Acros 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-neopan-acros-100.rgb","size":33,"defaultIntensity":1,"tags":["细腻灰阶","黑白负片"],"recommendedScenes":["人像","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-neopan-acros-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Black%20and%20White%20-%20Fuji%20Neopan%20Acros%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Black and White - Fuji Neopan Acros 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"a71934edddbd42aff4bc7d4f70f093220f0755fb9464c943e3aa33211e000c71","processedSha256":"56061441be96c9134f03fa18bf404b5e95a80d2fbe19002a04e4fc91452075f7"},{"id":"t3-ilford-hp5-plus-400","name":"伊尔福 HP5+ 400 纪实黑白","englishName":"Ilford HP5 Plus 400","category":"Monochrome","description":"以明暗区分人物与环境，适合街头纪实。","source":"t3mujinpack","sourceName":"Ilford HP5 Plus 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-ilford-hp5-plus-400.rgb","size":33,"defaultIntensity":1,"tags":["黑白纪实","黑白负片"],"recommendedScenes":["人像","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-ilford-hp5-plus-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Black%20and%20White%20-%20Ilford%20HP5%20Plus%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Black and White - Ilford HP5 Plus 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"753f05a4e373d4cd196624daf472ad370894ca5659090c5c02606fd8805ec1d1","processedSha256":"867ea914e84dd0956d7a53361e2e37fa742bb5028fc00c2b6e31ddd691e14aaa"},{"id":"t3-kodak-tri-x-400","name":"柯达 400 街拍黑白","englishName":"Kodak Tri-X 400","category":"Monochrome","description":"让城市线条和人物神态在黑白画面中更突出。","source":"t3mujinpack","sourceName":"Kodak Tri-X 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-tri-x-400.rgb","size":33,"defaultIntensity":1,"tags":["街拍黑白","黑白负片"],"recommendedScenes":["街拍","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-tri-x-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Black%20and%20White%20-%20Kodak%20Tri-X%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Black and White - Kodak Tri-X 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"4982b8bb2267073168839adc3915901cbb57a23810a12e730049342b7b08bf32","processedSha256":"e5bfd2666ea916837e2694b57b6bca416926fcda914da9883f8d534c7d0c6417"},{"id":"t3-agfa-vista-100","name":"爱克发 100 日光负片","englishName":"Agfa Vista 100","category":"Retro","description":"用日光负片的色调记录户外草地、衣物与街景。","source":"t3mujinpack","sourceName":"Agfa Vista 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-agfa-vista-100.rgb","size":33,"defaultIntensity":0.82,"tags":["日光负片","彩色负片"],"recommendedScenes":["日常","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-agfa-vista-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Agfa%20Vista%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Agfa Vista 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"19b4565795ea783c873e916a96ea201223249778a1a3a8aa11bd34c04640cf45","processedSha256":"0a189a69d6c2a26e451cbbf3e08b6bea766546e9d717b3c37a42c443251b3843"},{"id":"t3-fuji-pro-400h","name":"富士 400H 柔调人像","englishName":"Fuji Pro 400H","category":"Korean","description":"肤色、浅色衣物和背景之间过渡柔和，适合自然光人像。","source":"t3mujinpack","sourceName":"Fuji Pro 400H","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-pro-400h.rgb","size":33,"defaultIntensity":0.82,"tags":["清柔人像","彩色负片"],"recommendedScenes":["人像","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-pro-400h.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Fuji%20Pro%20400H.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Fuji Pro 400H.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"ad0c45098635efacadb5772d0ab2250212306be372073e342b8af24991b296c8","processedSha256":"68c205458152e4823987c614238cba57748de3c5992f6dda6338262195da22b7"},{"id":"t3-fuji-superia-400","name":"富士 400 街头彩片","englishName":"Fuji Superia 400","category":"Japanese","description":"街景中的红绿和人物肤色兼顾，适合日常快照。","source":"t3mujinpack","sourceName":"Fuji Superia 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-superia-400.rgb","size":33,"defaultIntensity":0.83,"tags":["街头日常","彩色负片"],"recommendedScenes":["街拍","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-superia-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Fuji%20Superia%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Fuji Superia 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"95569521f2a08ac20e408e8fcaf6a41bf979bf1790a202507e48f27de60317f6","processedSha256":"b97f707bea44b03205b793dcaebd012b68393d7d312f4f0cfdf385cfeb3849c4"},{"id":"t3-kodak-colorplus-200","name":"柯达 200 旅行负片","englishName":"Kodak ColorPlus 200","category":"Retro","description":"适合晴天出游，以日光下的彩墙与衣着丰富画面。","source":"t3mujinpack","sourceName":"Kodak ColorPlus 200","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-colorplus-200.rgb","size":33,"defaultIntensity":0.82,"tags":["旅行负片","彩色负片"],"recommendedScenes":["街拍","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-colorplus-200.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20ColorPlus%20200.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak ColorPlus 200.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"33c3c74fded395c54b0e8042f94b5011117c0ef296fcf587066e85218a29e19a","processedSha256":"44147f4a71cf557ec81b16eaf1aac0b53f4036d4e31152c48d3bf0c03989fcee"},{"id":"t3-kodak-ektar-100","name":"柯达 100 鲜彩负片","englishName":"Kodak Ektar 100","category":"Film","description":"不同色块分得鲜明，适合风景、水果和彩色物件。","source":"t3mujinpack","sourceName":"Kodak Ektar 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-ektar-100.rgb","size":33,"defaultIntensity":0.8,"tags":["风景彩负","彩色负片"],"recommendedScenes":["风景","美食"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-ektar-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20Ektar%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak Ektar 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"7c9df98ea781e7164444f1dc4c4bb5f18c213b898ea6357db43b8bab0f8a2b13","processedSha256":"05f5cda0a4ff0fea7e0e6e0e13942a7382dd290e426995eb92eecaf236063384"},{"id":"t3-kodak-gold-200","name":"柯达金 200 暖调负片","englishName":"Kodak Gold 200","category":"Retro","description":"日光略带暖意，适合家庭合影与旅行街景。","source":"t3mujinpack","sourceName":"Kodak Gold 200","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-gold-200.rgb","size":33,"defaultIntensity":0.83,"tags":["经典彩负","彩色负片"],"recommendedScenes":["暖光","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-gold-200.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20Gold%20200.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak Gold 200.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"9c826805918965d7b2cb57e1035d63fd2e6dc154ba4de523b7e99c4cd640107c","processedSha256":"542166a7f7da71e8a3c419eefc9993f26086b12de77722d9bb3e67d92dd6844e"},{"id":"t3-kodak-portra-400","name":"柯达 400 人像负片","englishName":"Kodak Portra 400","category":"Korean","description":"柔和表现面部与浅色衣物之间的层次，适合环境人像。","source":"t3mujinpack","sourceName":"Kodak Portra 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-portra-400.rgb","size":33,"defaultIntensity":0.85,"tags":["柔和肤色","彩色负片"],"recommendedScenes":["人像","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-portra-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20Portra%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak Portra 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"bdcbda2dfa510a88436c6ac1488b4b9eec73971ec8d8eefec3210b7e1179032b","processedSha256":"8da4e1d5fd6c63f91d19f9bddbeeee4b927e3097acc6ed8c6f1e8962a9aeef93"},{"id":"t3-kodak-ultra-max-400","name":"柯达 400 旅行街景","englishName":"Kodak Ultra Max 400","category":"Film","description":"适合同时拍到天空、阴影和彩色招牌的城市街景。","source":"t3mujinpack","sourceName":"Kodak Ultra Max 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-ultra-max-400.rgb","size":33,"defaultIntensity":0.82,"tags":["全天候彩负","彩色负片"],"recommendedScenes":["街拍","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-ultra-max-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Negative%20-%20Kodak%20Ultra%20Max%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Negative - Kodak Ultra Max 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"55d49f6a779ffdd2018a74f6a05e3bffee5159559a41c61f79dfef50f8b7eeba","processedSha256":"c6b233e812d292c119ba0b58196706f84d50a40ddb0788ec1170bbdb566b206d"},{"id":"t3-fuji-astia-100f","name":"富士 100F 柔彩反转","englishName":"Fuji Astia 100F","category":"Korean","description":"以柔和的反转片色彩表现人像、服饰和花卉。","source":"t3mujinpack","sourceName":"Fuji Astia 100F","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-astia-100f.rgb","size":33,"defaultIntensity":0.86,"tags":["轻柔人像","彩色反转片"],"recommendedScenes":["人像","美食"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-astia-100f.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Astia%20100F.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Astia 100F.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"6c32ca40f5411fa0f7d407139136869d84ebfb3a75c0529c2fa7e1207f4906e0","processedSha256":"29bccaea86de648428979142966eaaab1144014cc5b1fc6cb5e15581dd423570"},{"id":"t3-fuji-fortia-sp-50","name":"富士 SP 50 浓彩反转","englishName":"Fuji Fortia SP 50","category":"Film","description":"浓郁的色彩适合表现户外日光下的花朵和绿叶。","source":"t3mujinpack","sourceName":"Fuji Fortia SP 50","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-fortia-sp-50.rgb","size":33,"defaultIntensity":0.74,"tags":["鲜彩反转","彩色反转片"],"recommendedScenes":["风景","绿植"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-fortia-sp-50.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Fortia%20SP%2050.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Fortia SP 50.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"18e0f86015820db8333e355274389df2c177bf78412aa7a2c6ef938be021ca2b","processedSha256":"f8e9b40fe4f69b21b4f61818dbeead5c3309768b96de36524355d76e73263bbc"},{"id":"t3-fuji-provia-100f","name":"富士 100F 自然反转","englishName":"Fuji Provia 100F","category":"Japanese","description":"均衡呈现蓝天、灰墙和街角色彩，适合自然光街景。","source":"t3mujinpack","sourceName":"Fuji Provia 100F","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-provia-100f.rgb","size":33,"defaultIntensity":0.82,"tags":["写实街景","彩色反转片"],"recommendedScenes":["街拍","蓝天与水面"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-provia-100f.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Provia%20100F.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Provia 100F.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"c21646e31f8e87f521c0e2a9c7d0f392ad02649c7b8f796ab5a49db8fd1a24cc","processedSha256":"1afab6393e9f5a3f13059160926494488b2bfdbfce681f9864aaa3505b67795d"},{"id":"t3-fuji-sensia-100","name":"富士 100 日常反转","englishName":"Fuji Sensia 100","category":"Japanese","description":"以平实的反转片色调记录日常街角、庭园与旅途。","source":"t3mujinpack","sourceName":"Fuji Sensia 100","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-sensia-100.rgb","size":33,"defaultIntensity":0.82,"tags":["日常反转","彩色反转片"],"recommendedScenes":["日常","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-sensia-100.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Sensia%20100.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Sensia 100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"8fcfe3abadf4f164f85b5ef5d3a41474ec279f0f94bed4e8486080fc7e03d1c9","processedSha256":"45500e53fad128cfcce8190e1036ff27379eac223dc7630d0be0c4131633c480"},{"id":"t3-fuji-velvia-50","name":"富士 50 鲜彩风光","englishName":"Fuji Velvia 50","category":"Film","description":"强调植被和天空的饱和色彩，适合明亮的风光照片。","source":"t3mujinpack","sourceName":"Fuji Velvia 50","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-fuji-velvia-50.rgb","size":33,"defaultIntensity":0.74,"tags":["风光反转","彩色反转片"],"recommendedScenes":["风景","绿植"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-fuji-velvia-50.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Fuji%20Velvia%2050.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Fuji Velvia 50.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"73dbff69fd948b0a268e660c4582f78d0b7da67f0c672d49f67acfc92cc38809","processedSha256":"71e3e2ba0f42d411fa95a7eb10a31395a27a4655a35adfe6eb6c5f4ca2ba6104"},{"id":"t3-kodak-ektachrome-100-gx","name":"柯达 E100GX 暖调反转","englishName":"Kodak Ektachrome 100 GX","category":"Editorial","description":"为服饰、室内陈设和肤色带来暖调反转片的色彩。","source":"t3mujinpack","sourceName":"Kodak Ektachrome 100 GX","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-ektachrome-100-gx.rgb","size":33,"defaultIntensity":0.82,"tags":["暖调反转","彩色反转片"],"recommendedScenes":["人像","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-ektachrome-100-gx.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Kodak%20Ektachrome%20100%20GX.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Kodak Ektachrome 100 GX.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"ad9c47d583882107f873a0862cc5b9f5e57341e5a235c8e03868dee62800d4ac","processedSha256":"a20960ebcba8070659666fb692cf4d8a68d3df07df72b1293aa446652bd52028"},{"id":"t3-kodak-elite-chrome-400","name":"柯达 400 城市反转","englishName":"Kodak Elite Chrome 400","category":"Film","description":"以彩色反转片的影调记录城市建筑和开阔风景。","source":"t3mujinpack","sourceName":"Kodak Elite Chrome 400","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-elite-chrome-400.rgb","size":33,"defaultIntensity":0.8,"tags":["彩色反转","彩色反转片"],"recommendedScenes":["街拍","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-elite-chrome-400.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Kodak%20Elite%20Chrome%20400.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Kodak Elite Chrome 400.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"0c0d2d1eaba1cabcc1cdd14712e8ab5a5dff878c04b2357715ad0f50f18804c0","processedSha256":"ac19bd2a7b07ea4e502077e5fac1ad5e774a1568ef18978802c68e31931fdf65"},{"id":"t3-kodak-kodachrome-64","name":"柯达克罗姆 64 经典反转","englishName":"Kodak Kodachrome 64","category":"Retro","description":"用经典彩色幻灯片的影调呈现街景与织物。","source":"t3mujinpack","sourceName":"Kodak Kodakchrome 64","license":"MIT","licenseUrl":"https://opensource.org/license/mit","licenseFile":"licenses/t3mujinpack-MIT.txt","assetFormat":"rgb8","assetPath":"data/t3-kodak-kodachrome-64.rgb","size":33,"defaultIntensity":0.84,"tags":["经典反转","彩色反转片"],"recommendedScenes":["街拍","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/t3-kodak-kodachrome-64.webp","author":"João Almeida","authorUrl":"https://t3mujinpack.github.io/","sourceRepo":"t3mujinpack/t3mujinpack","sourceUrl":"https://github.com/t3mujinpack/t3mujinpack/blob/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Kodak%20Kodakchrome%2064.png","revision":"0b421f3e25209ed78253d1724a29cc6255c5e7fe","upstreamPath":"haldcluts/t3mujinpack - Color Slide - Kodak Kodakchrome 64.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"6f1fbabd6ca87e599b2302bddbf8488bc7ba10e01cf66695bdd3b57702a4978d","processedSha256":"b7648f94a179ff64484cb757317cc715857a21dbaa66a9e8842b4d065b6be2cf"},{"id":"pd-polaroid-px-70","name":"宝丽来 PX-70 即时彩片","englishName":"Polaroid PX-70","category":"Retro","description":"以即时彩片的显色表现蓝天、花朵和日光人像。","source":"Pat David · Film Emulation","sourceName":"Polaroid PX-70","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-px-70.rgb","size":33,"defaultIntensity":0.73,"tags":["即时彩片","即时成像"],"recommendedScenes":["日常","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-px-70.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_consumer/polaroid_px-70.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_consumer/polaroid_px-70.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"33c0ec3aa0b5a9c2e486e30c80bce72eba92d240003f09d36f488a1d26158fbd","processedSha256":"eba9cdf4ceaa71eaffcb0fc3d98256dbd03da8ba5a862dfd445407e7f944398f"},{"id":"pd-polaroid-px-100uv-cold","name":"宝丽来 PX-100UV+ 冷显影","englishName":"Polaroid PX-100UV+ Cold","category":"Mood","description":"模拟低温显影即时片的色调，适合浅背景人像和静物。","source":"Pat David · Film Emulation","sourceName":"Polaroid PX-100UV+ Cold","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-px-100uv-cold.rgb","size":33,"defaultIntensity":0.76,"tags":["低温显影","即时成像"],"recommendedScenes":["人像","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-px-100uv-cold.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_consumer/polaroid_px-100uv%2B_cold.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_consumer/polaroid_px-100uv+_cold.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"4487e5dfba0b4b4521ffecc4ae5922e25e8f82fd200948e58b96f6d1dde63b56","processedSha256":"c9884e9f6ccb536181f05d52f1761127795777caaa704e906593d5933deb28f0"},{"id":"pd-polaroid-px-680","name":"宝丽来 PX-680 旅行快照","englishName":"Polaroid PX-680","category":"Retro","description":"带有即时片色彩的旅行快照，适合桌上静物与随手拍。","source":"Pat David · Film Emulation","sourceName":"Polaroid PX-680","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-px-680.rgb","size":33,"defaultIntensity":0.75,"tags":["即时快照","即时成像"],"recommendedScenes":["日常","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-px-680.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_consumer/polaroid_px-680.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_consumer/polaroid_px-680.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"2f41b5725fa0897071fa70e7e3b49aa1cb04a6d00522715bfecf14a74b30ec18","processedSha256":"eb2b973567236503e3d72fd798fb892f2643487c0697aa3fe0c50188afa32c96"},{"id":"pd-polaroid-time-zero-expired","name":"宝丽来时光零号过期片","englishName":"Polaroid Time Zero (Expired)","category":"Mood","description":"褪色和偏色带来过期即时片的观感，适合旧物与夜色。","source":"Pat David · Film Emulation","sourceName":"Polaroid Time Zero (Expired)","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-time-zero-expired.rgb","size":33,"defaultIntensity":0.71,"tags":["过期即时","即时成像"],"recommendedScenes":["静物","夜景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-time-zero-expired.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_consumer/polaroid_time_zero_(expired).png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_consumer/polaroid_time_zero_(expired).png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"214c546be398c45898041f33cb6df2ab6855b996b9a0599c1fdadc086821335d","processedSha256":"6dfbc4c671043793cdae9cbbb1e32945fab626216906b95a41bcf19134145dbd"},{"id":"pd-fuji-fp-100c","name":"富士 FP-100C 彩色撕拉片","englishName":"Fuji FP-100C","category":"Japanese","description":"用彩色撕拉片的色调记录环境人像与旅行街景。","source":"Pat David · Film Emulation","sourceName":"Fuji FP-100C","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-fuji-fp-100c.rgb","size":33,"defaultIntensity":0.79,"tags":["旅行即时","即时成像"],"recommendedScenes":["人像","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-fuji-fp-100c.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/fuji_fp-100c.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/fuji_fp-100c.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"7e27b2e8966a64c08d212bdfa6758dacef20e2e31d8fb6b5447b923a0b115b70","processedSha256":"5bcb237e053b4dfc9d3d7b648d6ed05226a0b8347c4fcda0487292d8a44ca17b"},{"id":"pd-fuji-fp-3000b","name":"富士 FP-3000B 黑白撕拉片","englishName":"Fuji FP-3000B","category":"Monochrome","description":"用黑白撕拉片的灰阶表现低光人物的明暗层次。","source":"Pat David · Film Emulation","sourceName":"Fuji FP-3000B","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-fuji-fp-3000b.rgb","size":33,"defaultIntensity":1,"tags":["即影黑白","即时成像"],"recommendedScenes":["人像","夜景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-fuji-fp-3000b.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/fuji_fp-3000b.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/fuji_fp-3000b.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"9b913c19e133401f11222711d822b4746a421e6324a60994f36966d6a3726cad","processedSha256":"03e3e00980d82af4461dd4c32b4df61394895b4ad07fc8585095b5b6309c0741"},{"id":"pd-polaroid-665","name":"宝丽来 665 黑白即时片","englishName":"Polaroid 665","category":"Monochrome","description":"以黑白即时片的明暗衬托人物、静物与几何轮廓。","source":"Pat David · Film Emulation","sourceName":"Polaroid 665","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-665.rgb","size":33,"defaultIntensity":1,"tags":["即时灰阶","即时成像"],"recommendedScenes":["人像","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-665.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/polaroid_665.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/polaroid_665.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"907145984f712239fcc27a8a7614ee5b7dc72dca6adbbc37e852a3456278f208","processedSha256":"3de4da34ceb60e7974d00ff8fdf92a3c7f0842b2a9bb5ccf3d03252f92985aef"},{"id":"pd-polaroid-669","name":"宝丽来 669 经典即时彩片","englishName":"Polaroid 669","category":"Retro","description":"用复古即时片的色彩拍摄桌面静物与旅行人像。","source":"Pat David · Film Emulation","sourceName":"Polaroid 669","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-669.rgb","size":33,"defaultIntensity":0.79,"tags":["即时经典","即时成像"],"recommendedScenes":["人像","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-669.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/polaroid_669.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/polaroid_669.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"75850c511afa7879e924ae7b30dca2aa4bdd7c7376e4d7f9194442cdb4a3eeb5","processedSha256":"4378476d046a6a5fc594f472e925cd13dbb5037833fe22d5d07bd656266e4a91"},{"id":"pd-polaroid-690","name":"宝丽来 690 暮光即时片","englishName":"Polaroid 690","category":"Mood","description":"适合室内旧物与夕照，让即时片的色彩融入暖光。","source":"Pat David · Film Emulation","sourceName":"Polaroid 690","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-690.rgb","size":33,"defaultIntensity":0.76,"tags":["即时氛围","即时成像"],"recommendedScenes":["静物","暖光"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-690.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/instant_pro/polaroid_690.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"instant_pro/polaroid_690.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"dee45961789dfdbf5a97cb403e232f3c81eb93647834ed8d05b42c1f23c95a60","processedSha256":"f590b2e7b9535e21bcb216c4a6db2515c6ba4699f0810fed33400c1dfc11b68e"},{"id":"pd-polaroid-polachrome","name":"宝丽来即显幻灯片","englishName":"Polaroid Polachrome","category":"Editorial","description":"即时反转片的色彩适合轮廓简洁的街景与静物。","source":"Pat David · Film Emulation","sourceName":"Polaroid Polachrome","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-polaroid-polachrome.rgb","size":33,"defaultIntensity":0.8,"tags":["即时幻灯","即时成像"],"recommendedScenes":["建筑","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-polaroid-polachrome.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/colorslide/polaroid_polachrome.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"colorslide/polaroid_polachrome.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"73506919a5a005f20ad99807797e0b05c354a43395bd806b007603af40daeb7d","processedSha256":"ea637e9ec7121964526f2690da73f3ac55a87e9c19c0a9a47e1b3ba452053b0c"},{"id":"pd-lomography-x-pro-slide-200","name":"乐魔 200 交叉显影","englishName":"Lomography X-Pro Slide 200","category":"Cinematic","description":"色相偏移打破原有的冷暖关系，适合城市夜景与人物。","source":"Pat David · Film Emulation","sourceName":"Lomography X-Pro Slide 200","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-lomography-x-pro-slide-200.rgb","size":33,"defaultIntensity":0.72,"tags":["交叉显影","正片负冲"],"recommendedScenes":["夜景","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-lomography-x-pro-slide-200.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/colorslide/lomography_x-pro_slide_200.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"colorslide/lomography_x-pro_slide_200.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"dd5bc2dc1d32b1b7d90c846f7c74dbb5926458a7f1933a5bdd4c7c3b42163fd6","processedSha256":"b5021b69e8acce3f7611aee4a47e6d4283e772d9d39a71b39e16b6aebcc1653f"},{"id":"pd-agfa-precisa-100","name":"爱克发 100 风光反转","englishName":"Agfa Precisa 100","category":"Film","description":"适合日照下的户外风景，让天空、亮墙与红绿色块形成对照。","source":"Pat David · Film Emulation","sourceName":"Agfa Precisa 100","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-agfa-precisa-100.rgb","size":33,"defaultIntensity":0.82,"tags":["反转风景","彩色反转片"],"recommendedScenes":["风景","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-agfa-precisa-100.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/colorslide/agfa_precisa_100.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"colorslide/agfa_precisa_100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"db60a3882733319b9496d11493ced91585dbe462756543d95b478f326eb824cd","processedSha256":"accc48a5f71b5655fba6d6076268fdb8b41e3d680b902a77c2f047d796311ebb"},{"id":"pd-fuji-superia-reala-100","name":"富士 100 自然日光","englishName":"Fuji Superia Reala 100","category":"Japanese","description":"自然地呈现日光静物与街头人像的色彩层次。","source":"Pat David · Film Emulation","sourceName":"Fuji Superia Reala 100","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-fuji-superia-reala-100.rgb","size":33,"defaultIntensity":0.84,"tags":["清晰日常","彩色负片"],"recommendedScenes":["日常","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-fuji-superia-reala-100.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/negative_color/fuji_superia_reala_100.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"negative_color/fuji_superia_reala_100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"19050e927641288b6d0de753c68e6c1283a531b74d20edb51d3a3fb0786f8981","processedSha256":"7a51be39ee008ab9a83178bfe009276beff0942754f7201c34d83af88af90a9d"},{"id":"pd-kodak-elite-100-xpro","name":"柯达 100 正片负冲","englishName":"Kodak Elite 100 XPRO","category":"Cinematic","description":"用交叉显影的偏色处理霓虹招牌、街景与舞台灯光。","source":"Pat David · Film Emulation","sourceName":"Kodak Elite 100 XPRO","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-kodak-elite-100-xpro.rgb","size":33,"defaultIntensity":0.72,"tags":["交叉色调","交叉显影"],"recommendedScenes":["夜景","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-kodak-elite-100-xpro.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/negative_color/kodak_elite_100_xpro.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"negative_color/kodak_elite_100_xpro.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"b5d69a800d76cd1c92423f8126cc2dba9c5dc1e0a8d825934a8854be13ca7aa5","processedSha256":"64ef0657522fcee2f109a479ec04be6e62f82a179152db1caa5f2879b2773e4b"},{"id":"pd-agfa-ultra-color-100","name":"爱克发绚彩 100","englishName":"Agfa Ultra Color 100","category":"Editorial","description":"适合表现水果、服饰与产品上的大面积鲜明色块。","source":"Pat David · Film Emulation","sourceName":"Agfa Ultra Color 100","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-agfa-ultra-color-100.rgb","size":33,"defaultIntensity":0.74,"tags":["彩色物件","彩色负片"],"recommendedScenes":["美食","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-agfa-ultra-color-100.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/negative_color/agfa_ultra_color_100.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"negative_color/agfa_ultra_color_100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"e028bd17e9119bdb6eaf202b566a01b7456f0d7756a56187fa875b36f546a311","processedSha256":"126801a157cb5e9ac8da5c62d3ad23ae28b2b8a1009d187195bbb2425adbd4f4"},{"id":"pd-lomography-redscale-100","name":"乐魔红调 100","englishName":"Lomography Redscale 100","category":"Mood","description":"把整体色相推向红暖色，适合夕照、舞台灯光和剪影。","source":"Pat David · Film Emulation","sourceName":"Lomography Redscale 100","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-lomography-redscale-100.rgb","size":33,"defaultIntensity":0.66,"tags":["红调负片","彩色负片"],"recommendedScenes":["暖光","夜景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-lomography-redscale-100.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/negative_color/lomography_redscale_100.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"negative_color/lomography_redscale_100.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"857902b54bd10888a28cb871fd1cf5380b63b1550146a8546d0f961b75283e7f","processedSha256":"50e78d503c003bcf3defbb3c71a66497ba86a435baa9ce174bc6040961d959b4"},{"id":"pd-rollei-ortho-25","name":"禄来 25 正色黑白","englishName":"Rollei Ortho 25","category":"Monochrome","description":"以正色黑白片的灰阶区分不同颜色，适合彩色静物与红色面料。","source":"Pat David · Film Emulation","sourceName":"Rollei Ortho 25","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-rollei-ortho-25.rgb","size":33,"defaultIntensity":1,"tags":["正色黑白","黑白负片"],"recommendedScenes":["建筑","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-rollei-ortho-25.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/bw/rollei_ortho_25.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"bw/rollei_ortho_25.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"b1adacf51d7c7f773ee25072626668f897dcc6516709e306311881d4d5446262","processedSha256":"2767cc416a86efb6daa7e367b81118ed89b3172ac1a0fb42823d84d27216601a"},{"id":"pd-kodak-hie-hs-infra","name":"柯达 HIE 红外风格黑白","englishName":"Kodak HIE (HS Infra)","category":"Monochrome","description":"用普通彩照模拟红外黑白的灰阶，适合天空与绿植同框的风景。","source":"Pat David · Film Emulation","sourceName":"Kodak HIE (HS Infra)","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-kodak-hie-hs-infra.rgb","size":33,"defaultIntensity":1,"tags":["红外风格","黑白负片"],"recommendedScenes":["绿植","风景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-kodak-hie-hs-infra.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/bw/kodak_hie_(hs_infra).png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"bw/kodak_hie_(hs_infra).png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"babe8e4e438734da32e891cb31653dac8963fec41c518c868edef2b725021063","processedSha256":"6c38a7a7f3732a6d25927e08bfa4ab8693b39ba349664fd864f3c0078e91469f"},{"id":"pd-kodak-bw-400-cn","name":"柯达 BW400CN 染料黑白","englishName":"Kodak BW 400 CN","category":"Monochrome","description":"把人像与街景的色彩转成灰阶，模拟染料型黑白负片的影调。","source":"Pat David · Film Emulation","sourceName":"Kodak BW 400 CN","license":"CC-BY-SA-4.0","licenseUrl":"https://creativecommons.org/licenses/by-sa/4.0/","licenseFile":"licenses/Pat-David-CC-BY-SA-4.0.txt","assetFormat":"rgb8","assetPath":"data/pd-kodak-bw-400-cn.rgb","size":33,"defaultIntensity":1,"tags":["染料黑白","黑白负片"],"recommendedScenes":["人像","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/pd-kodak-bw-400-cn.webp","author":"Pat David","authorUrl":"https://patdavid.net/","sourceRepo":"NatronGitHub/clut","sourceUrl":"https://github.com/NatronGitHub/clut/blob/af7b50d4caf6244fb6895a647f5b6a84efe7931a/bw/kodak_bw_400_cn.png","revision":"af7b50d4caf6244fb6895a647f5b6a84efe7931a","upstreamPath":"bw/kodak_bw_400_cn.png","upstreamFormat":"hald-png","modifications":"Trilinearly resampled the original Hald PNG to a 33³ sRGB display LUT and quantized to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"f0a86dcf58188e0191d1c2e2230ca8133d9e8e459c4646f7a6c08884fe623830","processedSha256":"1107ca8462510e5b4c7663f2d29f574dce1ddd2d7487a23e96325d3db7b50713"},{"id":"slay-amber","name":"琥珀晚照","englishName":"slay Amber","category":"Cinematic","description":"暖亮部与温和的对比适合夕照下的风景和户外人像。","source":"slay camera LUTs","sourceName":"slay Amber","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-amber.rgb","size":33,"defaultIntensity":0.8,"tags":["金色时刻","电影调色"],"recommendedScenes":["暖光","人像"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-amber.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-01-amber.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-01-amber.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"5912a5761bb9663901ae1a311add997055390e94972f77fe32407d88dca20b08","processedSha256":"1b295a72f9bb3b978a50c75563398bd7e31abc561eabea8d7e104ae78b847337"},{"id":"slay-fade","name":"哑光褪色","englishName":"slay Fade","category":"Mood","description":"抬高黑位、降低饱和度并柔化高光，让照片带上淡淡的褪色感。","source":"slay camera LUTs","sourceName":"slay Fade","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-fade.rgb","size":33,"defaultIntensity":0.82,"tags":["哑光褪色","低饱和"],"recommendedScenes":["日常","静物"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-fade.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-02-fade.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-02-fade.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"0fc029d88a11c13abad35729c4a665ccd4bccfe8fb841d89874ab6c74651dc96","processedSha256":"6440ee86e28ffc43ddaba954cc84c19b90638be7838692b4a72e77a73386fbcd"},{"id":"slay-neon","name":"青紫霓虹","englishName":"slay Neon","category":"Cinematic","description":"用青色暗部与品红亮部表现城市招牌和夜间灯光。","source":"slay camera LUTs","sourceName":"slay Neon","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-neon.rgb","size":33,"defaultIntensity":0.75,"tags":["城市霓虹","冷暖分色"],"recommendedScenes":["夜景","街拍"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-neon.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-03-neon.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-03-neon.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"07ac89f666c74e638d79fb28f4de5a5e18ae47bfc9ba04bb5c50e005555e7141","processedSha256":"766df7fa10a6dd9ce911ef30936d08257c337b504d77a2651ea94c13b4dfe0d2"},{"id":"slay-film","name":"青影暖肤","englishName":"slay Film","category":"Cinematic","description":"青色阴影衬托偏暖的肤色，适合环境人像与城市夜景。","source":"slay camera LUTs","sourceName":"slay Film","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-film.rgb","size":33,"defaultIntensity":0.78,"tags":["电影对比","冷暖分色"],"recommendedScenes":["人像","夜景"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-film.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-04-film.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-04-film.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"d846f24a0ce3affbeaa5f3969b0dde5b54018a9aedf7e46614bf963fffbf4738","processedSha256":"7e11ade757d77159d0210e59639648338727c7b7fefaa876b80d240bcd9868f1"},{"id":"slay-portrait","name":"柔光肖像","englishName":"slay Portrait","category":"Korean","description":"柔和的对比与高光过渡适合近景人像，突出面部的光影层次。","source":"slay camera LUTs","sourceName":"slay Portrait","license":"CC-BY-4.0","licenseUrl":"https://creativecommons.org/licenses/by/4.0/","licenseFile":"licenses/slay-CC-BY-4.0.txt","assetFormat":"rgb8","assetPath":"data/slay-portrait.rgb","size":33,"defaultIntensity":0.82,"tags":["柔光肖像","柔和对比"],"recommendedScenes":["人像","日常"],"supportedColorSpaces":["sRGB"],"previewImage":"/filter-previews/slay-portrait.webp","author":"slay","authorUrl":"https://www.slaycamera.com/","sourceRepo":"slaycamera/luts","sourceUrl":"https://github.com/slaycamera/luts/blob/a1709044efe115640dde1dee17d4185fc059af0d/luts/slay-05-portrait.cube","revision":"a1709044efe115640dde1dee17d4185fc059af0d","upstreamPath":"luts/slay-05-portrait.cube","upstreamFormat":"cube","modifications":"Quantized the original 33³ display LUT to RGB8, red index fastest. Chinese descriptions and default blend are project curation.","upstreamSha256":"432898146d41e061db1d36d37f89130d1394fb9f4eb13e80630e18e10d2cc895","processedSha256":"c2036366359a40827d55177ce6156033044816fec79cc0009d6caf847bf00258"}]'), Ra = `#HaldCLUT Presets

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

`, La = `Attribution-ShareAlike 4.0 International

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

`, Ta = `Copyright (c) 2012, Brad Larson, Ben Cochran, Hugues Lismonde, Keitaroh Kobayashi, Alaric Cole, Matthew Clark, Jacob Gundersen, Chris Williams.
All rights reserved.

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.
Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.
Neither the name of the GPUImage framework nor the names of its contributors may be used to endorse or promote products derived from this software without specific prior written permission.
THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
`, Pa = `Attribution 4.0 International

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

`, ka = `MIT License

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
`, G = [0.2126, 0.7152, 0.0722], Me = { floor: 5 / 255, shoulder: 6 / 255 };
function Ma(e, t) {
  const a = t > e, n = a ? 1 - e : e, i = a ? 1 - t : t, o = Math.min(n, Me.floor), s = Me.shoulder, r = o + s - i;
  if (r <= 0) return t;
  const c = Math.min(n, o + s * s / (s + r));
  return a ? 1 - c : c;
}
function jt(e, t, a, n) {
  const i = Math.max(a / Math.max(1e-8, 1 - e), -t / Math.max(1e-8, e)), o = 1 - n;
  if (i <= o) return 1;
  const s = i - o;
  return (o + n * s / (n + s)) / i;
}
const Pe = (e) => e <= 0.04045 ? e / 12.92 : ((e + 0.055) / 1.055) ** 2.4, Ve = (e) => e <= 31308e-7 ? 12.92 * e : 1.055 * e ** (1 / 2.4) - 0.055;
function A(e, t, a) {
  const n = Math.min(1, Math.max(0, (a - e) / (t - e)));
  return n * n * (3 - 2 * n);
}
function Na(e) {
  const t = 1 - A(0.12, 0.56, e), a = A(0.48, 0.91, e);
  return { shadows: t, midtones: 1 - t - a, highlights: a };
}
function xa([e, t, a]) {
  const n = Math.max(e, t, a), i = n - Math.min(e, t, a), o = Math.atan2(Math.sqrt(3) * (t - a), 2 * e - t - a) * 180 / Math.PI, s = A(-16, 20, o) * (1 - A(47, 92, o)), r = i / Math.max(1e-3, n);
  return s * A(0.065, 0.38, i) * (1 - A(0.7, 0.98, r));
}
function Aa(e, t, a) {
  if (e <= 0 || e >= 1) return e;
  const n = a.exposureEV + a.shadowEV * t.shadows + a.highlightEV * t.highlights, i = 0.1845 / (1 - 0.1845), o = i * (e / (1 - e) / i) ** a.contrast * 2 ** n;
  return o / (1 + o);
}
function Fa(e, t) {
  if (t.presetId === "standard") return e;
  const a = Pe(e[0]), n = Pe(e[1]), i = Pe(e[2]), o = a * G[0] + n * G[1] + i * G[2];
  if (o < 1e-8 || o > 1 - 1e-8) return e;
  const s = Ve(o), r = Na(s), c = Aa(o, r, t.base), d = A(0.065, 0.22, s) * (1 - A(0.82, 0.984, s)), l = o + (c - o) * d, { style: u } = t, h = xa(e) * u.skinProtection, m = Math.min(...e), g = Math.max(...e), f = g - m, y = A(0, 0.18, m) * (1 - A(0.78, 1, g)), v = 1 + (u.saturation - 1) * (1 - 0.72 * h) * (u.saturation > 1 ? y * (1 - 0.65 * f) : 1), b = l > o ? (1 - l) / (1 - o) : l / o, w = r.shadows * u.shadows[0] + r.midtones * u.midtones[0] + r.highlights * u.highlights[0], E = r.shadows * u.shadows[1] + r.midtones * u.midtones[1] + r.highlights * u.highlights[1], S = A(0.045, 0.24, s) * (1 - A(0.73, 0.99, s)), k = A(-0.065, 0.1, e[2] - e[0]) * A(-0.17, -0.01, e[2] - e[1]), L = A(0.02, 0.48, w) * k, C = S * (1 - 0.9 * h) * (1 - 0.63 * f) * (1 - 0.97 * L), p = w + 0.55 * E, I = 0.12 * w - 0.52 * E, R = -1.1 * w + 0.4 * E, T = (l + (a - o) * b) * 2 ** (p * C), x = (l + (n - o) * b) * 2 ** (I * C), j = (l + (i - o) * b) * 2 ** (R * C), O = l / (T * G[0] + x * G[1] + j * G[2]), q = (T * O - l) * v, J = (x * O - l) * v, B = (j * O - l) * v, ee = jt(l, Math.min(q, J, B), Math.max(q, J, B), 0.09), te = 0.76 * A(0.72, 0.98, g) * A(0.52, 0.94, f), Z = (V, H) => {
    const Q = Ve(l + ee * H);
    return Q + te * (V - Q);
  };
  return [Z(e[0], q), Z(e[1], J), Z(e[2], B)];
}
function pt(e, t) {
  const a = Pe(e), n = 2 ** t;
  return Ve(a * n / (1 + a * (n - 1))) - e;
}
function ce(e) {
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
        return pt(0.25, this.shadowEV);
      },
      get highlights() {
        return pt(0.75, this.highlightEV);
      }
    }
  };
  return t;
}
const Ua = ce({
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
}), ja = ce({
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
}), Ga = ce({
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
}), Oa = ce({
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
}), Ba = ce({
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
}), Da = ce({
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
}), pe = [Ua, ja, Ga, Oa, Ba, Da], _a = new Map(pe.map((e) => [e.presetId, e]));
function Ha(e) {
  const t = _a.get(e);
  if (!t) throw new RangeError("未知滤镜 " + e);
  return t;
}
const Ya = ["Film", "Cinematic", "Japanese", "Korean", "Retro", "Editorial", "Mood", "Monochrome"], za = { min: [0, 0, 0], max: [1, 1, 1] };
function fe(e, t = 256) {
  if (!Number.isInteger(e) || e < 2 || e > t) throw new RangeError("LUT 边长须为 2 至 " + t + " 的整数");
}
function Gt(e, t, a, n = za) {
  if (fe(e), fe(a, 65), t.length !== e ** 3 * 3) throw new RangeError("RGB 数据长度与 LUT 边长不符");
  if (n.min.length !== 3 || n.max.length !== 3 || !n.min.every((l, u) => Number.isFinite(l) && Number.isFinite(n.max[u]) && l < n.max[u]))
    throw new RangeError("输入 DOMAIN 每个通道必须有有限且递增的上下界");
  const i = new Uint8Array(a ** 3 * 3), o = t instanceof Float32Array ? 255 : 1, s = [0, 1, 2].map((l) => Array.from({ length: a }, (u, h) => {
    const m = (h / (a - 1) - n.min[l]) / (n.max[l] - n.min[l]), g = Math.max(0, Math.min(1, m)) * (e - 1), f = Math.min(e - 2, Math.floor(g));
    return { low: f, f: g - f };
  })), r = 3 * e, c = r * e;
  let d = 0;
  for (const l of s[2]) for (const u of s[1]) for (const h of s[0]) {
    const m = 3 * h.low + r * u.low + c * l.low;
    for (let g = 0; g < 3; g++) {
      const f = m + g, y = ((1 - h.f) * t[f] + h.f * t[f + 3]) * (1 - u.f) + ((1 - h.f) * t[f + r] + h.f * t[f + r + 3]) * u.f, v = ((1 - h.f) * t[f + c] + h.f * t[f + c + 3]) * (1 - u.f) + ((1 - h.f) * t[f + c + r] + h.f * t[f + c + r + 3]) * u.f, b = (y + (v - y) * l.f) * o;
      i[d++] = Math.round(Math.max(0, Math.min(255, b)));
    }
  }
  return { size: a, data: i };
}
function Wa(e, t) {
  if (fe(t, 65), e.length !== t ** 3 * 3) throw new RangeError("RGB8 长度应为 size³ × 3");
  return { size: t, data: e };
}
const ft = {
  MIT: [/Permission is hereby granted/i, /THE SOFTWARE IS PROVIDED/i],
  "BSD-3-Clause": [/Redistribution and use in source and binary forms/i, /neither the name/i],
  "BSD-2-Clause": [/Redistribution and use in source and binary forms/i, /THIS SOFTWARE IS PROVIDED/i],
  "Apache-2.0": [/Apache License/i, /Version 2\.0/i],
  "CC0-1.0": [/CC0 1\.0 Universal/i],
  "CC-BY-4.0": [/Attribution 4\.0 International/i, /Creative Commons/i],
  "CC-BY-SA-4.0": [/Attribution-ShareAlike 4\.0 International/i, /Creative Commons/i],
  "GPL-3.0-or-later": [/GNU GENERAL PUBLIC LICENSE/i, /Version 3/i]
}, Va = [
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
function gt(e) {
  return /^[a-zA-Z\d_][a-zA-Z\d_./ -]*$/.test(e) && e.split("/").every((t) => t !== "" && t !== "." && t !== "..");
}
function Ot(e, t) {
  if (!e || typeof e != "object") throw new TypeError("滤镜清单项必须是对象");
  const a = e;
  for (const s of Va) if (typeof a[s] != "string" || !a[s].trim()) throw new Error("滤镜记录缺少 " + s);
  const n = e;
  if (!/^[a-z0-9]+(?:[-_][a-z0-9]+)*$/.test(n.id)) throw new Error("无效的滤镜 ID " + n.id);
  if (!Ya.includes(n.category)) throw new Error("未知滤镜分类 " + n.category);
  const i = t[n.licenseFile] ?? "";
  if (!Object.hasOwn(ft, n.license) || !gt(n.licenseFile) || !n.licenseFile.startsWith("licenses/") || !Object.hasOwn(t, n.licenseFile) || i.trim().length < 200 || !ft[n.license].every((s) => s.test(i)))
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
  if (!Object.hasOwn(o, n.assetFormat) || !gt(n.assetPath) || !n.assetPath.startsWith("data/") || !n.assetPath.toLowerCase().endsWith(o[n.assetFormat])) throw new Error("资产路径与格式不符 " + n.id);
  if (fe(n.size, 65), !Number.isFinite(n.defaultIntensity) || n.defaultIntensity < 0 || n.defaultIntensity > 1) throw new Error("默认强度超出 0 至 1");
  for (const s of [n.tags, n.recommendedScenes, n.supportedColorSpaces])
    if (!Array.isArray(s) || !s.length || !s.every((r) => typeof r == "string" && !!r.trim())) throw new Error("标签、场景和色彩空间需要非空条目");
  if (!n.supportedColorSpaces.includes("sRGB")) throw new Error("当前渲染管线需要 sRGB LUT " + n.id);
  if (n.previewImage !== "current-frame" && n.previewImage !== "/filter-previews/" + n.id + ".webp") throw new Error("预览图路径必须与滤镜 ID 一致");
  return n;
}
const Xa = /* @__PURE__ */ Object.assign({ "../assets/gpuimage.json": Ia, "../assets/manifest.json": Ea }), Ka = /* @__PURE__ */ Object.assign({ "/public/licenses/Natron-upstream-README.md": Ra, "/public/licenses/Pat-David-CC-BY-SA-4.0.txt": La, "/public/licenses/gpuimage-bsd-3-clause.txt": Ta, "/public/licenses/slay-CC-BY-4.0.txt": Pa, "/public/licenses/t3mujinpack-MIT.txt": ka }), he = {};
for (const [e, t] of Object.entries(Ka)) {
  const a = "licenses/" + e.slice(e.lastIndexOf("/") + 1);
  if (Object.hasOwn(he, a) && t !== he[a]) throw new Error("许可文件名称冲突 " + a);
  he[a] = t;
}
const qa = {
  standard: "Editorial",
  neutral: "Editorial",
  rose_gold: "Korean",
  amber: "Retro",
  gold: "Film",
  cool: "Cinematic"
}, bt = (e) => (e === "rose_gold" ? "roseGold" : e) + ".ts", Bt = pe.map((e) => ({
  id: e.presetId,
  name: e.name,
  englishName: e.englishName,
  category: qa[e.presetId],
  description: e.description,
  source: "AI Camera B 本地仓库",
  sourceName: e.englishName,
  author: "Selene / AI Camera B",
  sourceUrl: "",
  revision: "478a3a0cc2fa1585c49c0ecbb4c79f03ccd92732",
  upstreamPath: "b-module-web-mvp/src/modules/filter-recommendation/presets/" + bt(e.presetId),
  license: "项目原创（未声明对外分发许可）",
  licenseFile: "",
  licenseUrl: "",
  assetFormat: "recipe",
  assetPath: "src/color/recommendation/presets/" + bt(e.presetId),
  size: 17,
  defaultIntensity: e.defaultFilterConfig.intensity,
  tags: [e.name],
  recommendedScenes: e.recommendedScenes,
  supportedColorSpaces: ["sRGB"],
  previewImage: "/filter-previews/" + e.presetId + ".webp",
  swatch: e.swatch,
  swatchLight: e.swatchLight,
  defaultFilterConfig: e.defaultFilterConfig
})), Ja = {
  Film: ["#8d755a", "#d2c4a8"],
  Cinematic: ["#546b6d", "#bdc6b8"],
  Japanese: ["#8a9583", "#d4ddc5"],
  Korean: ["#9e8992", "#e8d8d5"],
  Retro: ["#9f7358", "#d9baa0"],
  Editorial: ["#707789", "#c0c5d0"],
  Mood: ["#655d78", "#ada3bb"],
  Monochrome: ["#656565", "#d2d2d2"]
}, Xe = /* @__PURE__ */ new Map(), Dt = [];
for (const [e, t] of Object.entries(Xa)) {
  if (!Array.isArray(t)) throw new Error("滤镜清单必须是数组 " + e);
  for (const a of t) {
    const n = Ot(a, he);
    if (Xe.has(n.id) || Bt.some((s) => s.id === n.id)) throw new Error("重复的滤镜 ID " + n.id);
    Xe.set(n.id, n);
    const [i, o] = Ja[n.category];
    Dt.push({
      ...n,
      englishName: n.englishName ?? n.name,
      previewImage: "/filter-previews/" + n.id + ".webp",
      swatch: i,
      swatchLight: o,
      defaultFilterConfig: { presetId: "standard", lookId: n.id, paletteX: 0.5, paletteY: 0.5, intensity: n.defaultIntensity }
    });
  }
}
const _t = [...Bt, ...Dt], Za = new Map(_t.map((e) => [e.id, e])), Qa = () => _t, Ke = (e) => Xe.get(e), et = (e) => e.lookId ?? e.presetId;
function Ne(e) {
  const t = Za.get(e);
  if (!t) throw new RangeError("未知滤镜 " + e);
  return t;
}
const $a = (e) => ({ ...Ne(e).defaultFilterConfig }), qe = (e, t, a) => (0.2126 * e + 0.7152 * t + 0.0722 * a) / 255;
function en(e, t) {
  return Math.min(1, 2 * Math.sqrt(Math.max(0, t - e * e)));
}
function Je(e, t, a) {
  const n = Math.max(e, t, a);
  return n === 0 ? 0 : (n - Math.min(e, t, a)) / n;
}
const tn = (e, t) => (e - t) / 255, Ze = 64;
function Ce() {
  return Array(Ze).fill(0);
}
function Ie(e, t, a) {
  const n = Math.max(0, Math.min(Ze - 1, Math.floor(t * Ze)));
  e[n] += a;
}
function Ee(e, t) {
  return e.map((a) => a / t);
}
function an(e, t, a, n, i) {
  const o = Math.max(e, t, a), s = o - Math.min(e, t, a);
  return n < 0.075 || s < 16 || i < 0.2 ? null : (60 * (o === e ? (t - a) / s : o === t ? 2 + (a - e) / s : 4 + (e - t) / s) + 360) % 360;
}
function Ht(e) {
  if (e.length === 0 || e.length % 4 !== 0) throw new Error("分析需要完整的 RGBA 像素。");
  const t = { y: Ce(), r: Ce(), g: Ce(), b: Ce() }, a = /* @__PURE__ */ new Map();
  let n = 0, i = 0, o = 0, s = 0, r = 0, c = 0, d = 0, l = 0, u = 0, h = 0;
  for (let b = 0; b < e.length; b += 4) {
    const w = e[b + 3] / 255;
    if (w === 0) continue;
    const E = e[b], S = e[b + 1], k = e[b + 2], L = qe(E, S, k);
    r += E * w, c += S * w, d += k * w, n += w, i += L * w, o += L * L * w;
    const C = Je(E, S, k);
    s += C * w;
    const p = an(E, S, k, L, C);
    p !== null && (h += w, p >= 65 && p < 170 ? l += w : p >= 170 && p < 260 && (u += w)), Ie(t.y, L, w), Ie(t.r, E / 255, w), Ie(t.g, S / 255, w), Ie(t.b, k / 255, w);
    const I = E >> 5 << 6 | S >> 5 << 3 | k >> 5;
    let R = a.get(I);
    R || (R = { weight: 0, red: 0, green: 0, blue: 0 }, a.set(I, R)), R.weight += w, R.red += E * w, R.green += S * w, R.blue += k * w;
  }
  if (!n) throw new Error("这张图片完全透明，请选择有可见内容的图片。");
  const m = i / n, g = r / n, f = c / n, y = d / n, v = [...a.values()].sort((b, w) => w.weight - b.weight).slice(0, 5).map((b) => "#" + [b.red, b.green, b.blue].map((w) => Math.round(w / b.weight).toString(16).padStart(2, "0")).join(""));
  return {
    brightness: m,
    saturation: s / n,
    contrast: en(m, o / n),
    warmth: tn(g, y),
    averageColor: { r: Math.round(g), g: Math.round(f), b: Math.round(y) },
    luminanceHistogram: Ee(t.y, n),
    rgbHistogram: {
      r: Ee(t.r, n),
      g: Ee(t.g, n),
      b: Ee(t.b, n)
    },
    dominantColors: v,
    hueCoverage: { green: l / n, blueCyan: u / n, chromatic: h / n }
  };
}
const nn = 255 * Math.sqrt(3), oe = (e) => Math.max(0, Math.min(1, e)), le = (e) => Math.round(100 * e) + "%";
function yt(e, t, a) {
  return +(e <= 2) | +(t <= 2) << 1 | +(a <= 2) << 2 | +(e >= 253) << 3 | +(t >= 253) << 4 | +(a >= 253) << 5;
}
function Re(e, t, a) {
  let n = 0;
  for (let i = 0; i < e.length; i++)
    if (n += e[i], n >= t * a) return i / (e.length - 1);
  return 1;
}
function on(e, t, a, n) {
  const i = 128 - 0.1687 * e - 0.3313 * t + 0.5 * a, o = 128 + 0.5 * e - 0.4187 * t - 0.0813 * a;
  return n > 0.06 && n < 0.95 && i >= 75 && i <= 129 && o >= 133 && o <= 177;
}
function wt(e, t, a, n) {
  return "#" + [e, t, a].map((i) => Math.round(i / n).toString(16).padStart(2, "0")).join("");
}
function tt(e, t, a, n) {
  const i = e.data;
  if (e.width * e.height * 4 !== i.length || t.length !== i.length)
    throw new Error("试渲染必须与原图缩略图逐像素对齐。");
  const o = new Float64Array(256), s = new Float64Array(256), r = /* @__PURE__ */ new Map();
  let c = 0, d = 0, l = 0, u = 0, h = 0, m = 0, g = 0, f = 0, y = 0, v = 0, b = 0, w = 0, E = 0, S = 0, k = 0, L = 0, C = 0, p = 0, I = 0, R = 0, T = 0, x = 0;
  const j = a.x * e.width, O = a.y * e.height, q = (a.x + a.width) * e.width, J = (a.y + a.height) * e.height;
  for (let M = 0; M < i.length; M += 4) {
    const P = i[M + 3] / 255;
    if (!P) continue;
    const Y = i[M], D = i[M + 1], z = i[M + 2], ae = t[M], $ = t[M + 1], ne = t[M + 2], Se = ae - Y, de = $ - D, ve = ne - z, Be = Math.hypot(Se, de, ve) / nn, W = qe(Y, D, z), ie = qe(ae, $, ne), st = Je(Y, D, z), ct = Je(ae, $, ne), na = yt(Y, D, z), dt = yt(ae, $, ne);
    if (c += P, d += P * Be, l += P * (Se - ve) / 255, u += P * (ct - st), h += P * (ie - W), W <= 0.045 && (I += P, R += P * (ie - W)), W <= 0.28 && Math.max(Y, D, z) - Math.min(Y, D, z) <= 32 + 40 * W) {
      const De = Math.hypot(Y - D, z - D), ia = Math.hypot(ae - $, ne - $), oa = Math.hypot(Se - de, ve - de);
      x += P * Math.max(0, oa - Math.max(0, De - ia)) / (255 * Math.SQRT2), T += P;
    }
    o[Math.round(W * 255)] += P, s[Math.round(ie * 255)] += P, ie >= 0.98 && (m += P, W < 0.98 && (v += P)), ie <= 0.02 && (g += P, W > 0.02 && (b += P)), dt && (f += P), dt & ~na && (w += P), ct >= 0.94 && (y += P, st < 0.94 && (E += P));
    const lt = Y >> 5 << 6 | D >> 5 << 3 | z >> 5;
    let _ = r.get(lt);
    _ || (_ = { weight: 0, change: 0, r: 0, g: 0, b: 0, rr: 0, gg: 0, bb: 0 }, r.set(lt, _)), _.weight += P, _.change += P * Be, _.r += P * Y, _.g += P * D, _.b += P * z, _.rr += P * ae, _.gg += P * $, _.bb += P * ne;
    const ht = M / 4 % e.width + 0.5, ut = Math.floor(M / 4 / e.width) + 0.5;
    if (ht >= j && ht < q && ut >= O && ut < J && (S += P, k += P * Be, n === "person" && on(Y, D, z, W))) {
      p++, L += P;
      const De = Math.hypot(Se - de, ve - de) / (255 * Math.SQRT2);
      C += P * (0.75 * De + 0.25 * Math.abs(ie - W));
    }
  }
  if (!c) throw new Error("不能评估完全透明的试片。");
  const B = [...r.values()].sort((M, P) => P.weight - M.weight).slice(0, 5), ee = B.map((M) => ({
    sourceColor: wt(M.r, M.g, M.b, M.weight),
    outputColor: wt(M.rr, M.gg, M.bb, M.weight),
    share: M.weight / c,
    shift: M.change / M.weight
  })), te = B.reduce((M, P) => M + P.weight, 0), Z = (M) => Re(M, c, 0.95) - Re(M, c, 0.05), V = L >= 12 && L >= S * 0.025, H = V ? C / L : null, Q = Math.max(0, c - S), ot = Z(s) - Z(o), rt = (M) => Re(M, c, 0.75) - Re(M, c, 0.25);
  return {
    highlightClip: m / c,
    shadowClip: g / c,
    channelClip: f / c,
    oversaturation: y / c,
    newHighlightClip: v / c,
    newShadowClip: b / c,
    newChannelClip: w / c,
    newOversaturation: E / c,
    dynamicRangeLoss: Math.max(0, -ot),
    colourChange: d / c,
    brightnessDelta: h / c,
    luminanceSpanDelta: ot,
    midtoneSpanDelta: rt(s) - rt(o),
    darkFloorLift: I >= 8 ? R / I : null,
    darkLowChromaArea: T / c,
    darkLowChromaCastGain: T >= 8 ? x / T : null,
    warmthDelta: l / c,
    saturationDelta: u / c,
    dominantColorShifts: ee,
    dominantShift: B.reduce((M, P) => M + P.change, 0) / te,
    regionShifts: {
      subject: S > 0 ? k / S : null,
      background: Q > 1e-9 ? Math.max(0, d - k) / Q : null
    },
    skinStatus: n !== "person" ? "not-applicable" : V ? "measured" : "insufficient",
    skinSamples: p,
    skinShift: H,
    skinRisk: H === null ? null : oe((H - 0.035) / 0.14)
  };
}
function rn(e) {
  const t = [
    ["新增亮部剪切 " + le(e.newHighlightClip), 22 * oe(e.newHighlightClip / 0.12)],
    ["新增暗部剪切 " + le(e.newShadowClip), 18 * oe(e.newShadowClip / 0.12)],
    ["新增通道触边 " + le(e.newChannelClip), 16 * oe(e.newChannelClip / 0.3)],
    ["新增高饱和像素 " + le(e.newOversaturation), 10 * oe(e.newOversaturation / 0.35)],
    ["亮度跨度收窄 " + le(e.dynamicRangeLoss), 16 * oe(e.dynamicRangeLoss / 0.35)],
    ["人物框内近肤色样本偏移", 18 * (e.skinRisk ?? 0)]
  ], a = Math.round((100 - t.reduce((o, [, s]) => o + s, 0)) * 10) / 10, n = t.reduce((o, s) => s[1] > o[1] ? s : o), i = n[1] >= 2 ? n[0] : "新增剪切与色彩风险较低";
  return { qualityScore: a, qualityLabel: i };
}
const St = [
  { id: "balanced", label: "按照片挑选" },
  { id: "warm", label: "偏暖" },
  { id: "cool", label: "偏冷" },
  { id: "vivid", label: "鲜明" }
], _e = {
  portrait: { label: "人像", suitable: ["standard", "rose_gold", "neutral"] },
  night: { label: "低照度", suitable: ["standard", "cool", "neutral"] },
  "warm-light": { label: "暖色画面", suitable: ["amber", "gold", "rose_gold"] },
  "high-contrast": { label: "高反差", suitable: ["neutral", "standard", "cool"] },
  landscape: { label: "风景", suitable: ["cool", "gold", "standard"] },
  "green-dominant": { label: "绿色主导", suitable: ["neutral", "cool"] },
  "blue-cyan-dominant": { label: "蓝青主导", suitable: ["cool", "neutral"] },
  everyday: { label: "日常", suitable: ["standard", "neutral"] }
};
function sn(e) {
  const t = e.hueCoverage;
  if (!t) return null;
  const a = Math.max(t.green, t.blueCyan);
  return a < 0.4 || a < 0.58 * t.chromatic || Math.abs(t.green - t.blueCyan) < 0.15 ? null : t.green > t.blueCyan ? "green-dominant" : "blue-cyan-dominant";
}
function at(e, t, a = "auto") {
  let n = "everyday", i = "使用一般光照场景，已结合原图亮度和彩度";
  const o = sn(e), s = e.luminanceHistogram.slice(-3).reduce((r, c) => r + c, 0);
  if (a !== "auto" && Object.hasOwn(_e, a))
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
  return { scene: n, sceneReason: i, sceneLabel: _e[n].label, suitable: _e[n].suitable };
}
function re(e, t = "balanced") {
  const a = St.find((i) => i.id === t) ?? St[0], n = (i) => {
    const o = i.diagnostics?.aesthetic;
    return o ? o.natural ? F(i) === "standard" ? 3 : o.score >= o.baseline + (t === "balanced" ? 0.045 : -0.025) ? 4 : 2 : 1 : 0;
  };
  return e.map((i) => {
    const o = i.diagnostics;
    if (!o) return i;
    const s = a.id === "warm" ? o.warmthDelta : a.id === "cool" ? -o.warmthDelta : a.id === "vivid" ? o.saturationDelta : 0, r = Math.max(-1, Math.min(1, s / 0.12)) * 7, c = o.qualityScore / 100 * Math.max(0, 1 - (o.riskPenalty ?? 0) / 32), d = Math.round((r <= 0 ? r : r * c) * 10) / 10, l = Math.round(Math.max(0, Math.min(100, o.baseScore + d)) * 10) / 10, u = a.id === "balanced" ? o.baseReason : o.baseReason + " " + a.label + "偏好 " + (d >= 0 ? "+" : "") + d.toFixed(1) + " 分。";
    return { ...i, score: l, reason: u, diagnostics: { ...o, preference: a.id, preferenceAdjustment: d } };
  }).sort((i, o) => n(i) !== n(o) ? n(o) - n(i) : i.score !== o.score ? o.score - i.score : i.lookId || o.lookId ? F(i).localeCompare(F(o), "en") : pe.findIndex((s) => s.presetId === i.presetId) - pe.findIndex((s) => s.presetId === o.presetId));
}
const F = (e) => e.lookId ?? e.defaultFilterConfig.lookId ?? e.presetId, U = (e) => Math.min(1, Math.max(0, e)), ge = (e) => Math.round(e * 10) / 10, X = (e) => (e * 100).toFixed(1) + "%", cn = {
  portrait: /portrait|人像|人物|肤色/,
  night: /night|低光|夜|暗光/,
  "warm-light": /warm-light|暖|夕阳|日落|金色时刻/,
  "high-contrast": /high-contrast|高反差|高对比/,
  landscape: /landscape|风景|山水|景观/,
  "green-dominant": /green-dominant|绿|植被/,
  "blue-cyan-dominant": /blue-cyan-dominant|蓝|青|冷色/,
  everyday: /everyday|日常|通用|自然光/
};
function dn(e, t, a) {
  const n = e.recommendedScenes.join(" ").toLowerCase();
  let i = cn[t.scene].test(n) ? 96 : 62;
  if (i === 62 && (t.scene === "green-dominant" || t.scene === "blue-cyan-dominant") && /landscape|风景/.test(n) && (i = 80), Qe(e)) {
    const o = a.hueCoverage?.chromatic ?? a.saturation;
    i -= 38 * U((o - 0.06) / 0.3);
  }
  return ge(Math.max(0, i));
}
function Qe(e) {
  return e.category === "Monochrome" || /棕褐|单色|sepia/i.test(e.tags.join(" "));
}
function ln(e, t, a) {
  const n = a.scene === "night", i = e.luminanceHistogram.slice(0, 5).reduce((y, v) => y + v, 0), o = n && i >= 0.45, s = o ? 0.01 : Math.max(-0.035, Math.min(n ? 0.07 : 0.045, (0.48 - e.brightness) * (n ? 0.22 : 0.12))), r = Math.max(-0.05, Math.min(0.075, (0.44 - e.contrast) * 0.34)), c = Math.max(-0.055, Math.min(n ? 0.01 : 0.06, (0.4 - e.saturation) * 0.25)), d = (y, v, b) => 1 - U(Math.abs(y - v) / b);
  let l = 100 * (0.42 * d(t.brightnessDelta ?? 0, s, 0.16) + 0.32 * d(t.luminanceSpanDelta ?? -t.dynamicRangeLoss, r, 0.32) + 0.26 * d(t.saturationDelta, c, 0.3));
  o && t.darkFloorLift != null && (l = 0.6 * l + 40 * d(t.darkFloorLift, 4e-3, 0.075));
  const u = a.scene === "portrait" || e.saturation > 0.63 ? 0.045 : n ? 0.07 : 0.06, h = t.colourChange, m = h < u ? U(h / u) : 1 - U((h - u) / 0.2), g = 1 - U((t.dominantShift - 0.105) / 0.2);
  let f = 0.82 * m + 0.18 * g;
  if (a.scene === "portrait") {
    const y = t.skinShift === null ? 1 - U((t.regionShifts.subject ?? h) / 0.16) : 1 - U(Math.max(0, t.skinShift - 0.018) / 0.1);
    f = 0.65 * f + 0.35 * y;
  } else if (["landscape", "blue-cyan-dominant", "green-dominant", "high-contrast"].includes(a.scene)) {
    const y = e.contrast < 0.5 ? 0.045 : 0.012, v = d(t.midtoneSpanDelta ?? 0, y, 0.16);
    f = 0.68 * f + 0.32 * v;
  }
  return { matchScore: ge(l), effectScore: ge(100 * f) };
}
function hn(e, t, a, n) {
  const i = n.scene === "night", o = t.darkLowChromaArea ?? 0, s = t.darkLowChromaCastGain ?? 0, r = [
    [U((t.newHighlightClip - 0.028) / 0.16), "新增近白像素 " + X(t.newHighlightClip)],
    [U((t.newShadowClip - (i ? 0.018 : 0.04)) / (i ? 0.12 : 0.2)), "新增近黑像素 " + X(t.newShadowClip)],
    [U((t.newOversaturation - 0.12) / 0.35), "新增高饱和像素 " + X(t.newOversaturation)],
    [U(((t.skinRisk ?? 0) - 0.2) / 0.55), "人物框近肤色偏移 " + (t.skinRisk ?? 0).toFixed(2)],
    [
      U((s - 0.022) / 0.105) * U(o / 0.5),
      "原图低彩暗部占 " + X(o) + "，其新增色偏幅度 " + X(s)
    ]
  ], [c, d] = r.reduce((g, f) => f[0] > g[0] ? f : g), l = /红外|infrared|\binfra\b/i.test([e.englishName, e.name, ...e.tags].join(" ")), u = U(((a.hueCoverage?.chromatic ?? a.saturation) - 0.05) / 0.35), h = l ? 24 : Qe(e) ? 12 * u : 0, m = t.skinStatus === "insufficient" ? 6 * U((t.regionShifts.subject ?? t.colourChange) / 0.14) : 0;
  return {
    riskPenalty: ge(30 * c + h + m),
    caution: c > 0.08 ? d : l ? "红外风格色调变化较强" : Qe(e) && u > 0.5 ? "单色处理会舍去原有主色" : ""
  };
}
function nt(e, t, a, n) {
  const { qualityScore: i, qualityLabel: o } = rn(n), { matchScore: s, effectScore: r } = ln(t, n, a), c = dn(e, a, t), { riskPenalty: d, caution: l } = hn(e, n, t, a), u = ge(Math.max(0, 0.32 * i + 0.28 * s + 0.25 * r + 0.15 * c - d)), h = n.colourChange < 0.015 ? "接近原色" : "全图色彩变化 " + X(n.colourChange), m = n.brightnessDelta ?? 0, g = Math.abs(m) < 0.015 ? "整体亮度接近原图" : (m > 0 ? "整体提亮 " : "整体压暗 ") + X(Math.abs(m)), f = ["landscape", "blue-cyan-dominant", "green-dominant"].includes(a.scene), y = n.midtoneSpanDelta ?? 0, v = a.scene === "portrait" ? n.skinStatus === "measured" ? "人物框近肤色色差 " + X(n.skinShift ?? 0) : "近肤色样本不足，参照主体区域变化" : f ? "中间调亮度跨度" + (y < 0 ? "收窄 " : "扩大 ") + X(Math.abs(y)) : g, b = a.sceneLabel + "，" + h + "，" + v + "。" + (l || o) + "。", w = {
    ...n,
    scene: a.scene,
    sceneReason: a.sceneReason,
    sceneLabel: a.sceneLabel,
    matchScore: s,
    effectScore: r,
    sceneScore: c,
    qualityScore: i,
    qualityLabel: o,
    riskPenalty: d,
    styleCategory: e.category,
    baseScore: u,
    baseReason: b,
    preference: "balanced",
    preferenceAdjustment: 0
  };
  return {
    lookId: e.id,
    presetId: e.defaultFilterConfig.presetId,
    score: u,
    reason: b,
    defaultFilterConfig: { ...e.defaultFilterConfig },
    diagnostics: w
  };
}
function un(e, t) {
  const a = Number.parseInt(e.slice(1), 16), n = Number.parseInt(t.slice(1), 16);
  return Math.hypot((a >> 16) - (n >> 16), (a >> 8 & 255) - (n >> 8 & 255), (a & 255) - (n & 255)) / (Math.sqrt(3) * 255);
}
function mn(e, t) {
  const a = e.diagnostics, n = t.diagnostics;
  if (!a || !n) return 0;
  let i = 0, o = 0;
  for (const r of a.dominantColorShifts) {
    const c = n.dominantColorShifts.find((d) => d.sourceColor === r.sourceColor);
    c && (i += r.share * un(r.outputColor, c.outputColor), o += r.share);
  }
  if (!o) return 0;
  const s = a.styleCategory && a.styleCategory === n.styleCategory;
  return 16 * (1 - U(i / o / 0.07)) + (s ? 2 : 0);
}
function Oe(e, t = 3) {
  if (!e.length || t <= 0) return [];
  const a = [e[0]], n = e[0].diagnostics?.aesthetic !== void 0, i = e.slice(1).filter((o) => !n || o.diagnostics?.aesthetic !== void 0);
  for (; a.length < t && i.length; ) {
    let o = 0, s = -1 / 0;
    for (let r = 0; r < i.length; r++) {
      const c = i[r], d = c.score - Math.max(...a.map((l) => mn(l, c)));
      d > s && (o = r, s = d);
    }
    a.push(i.splice(o, 1)[0]);
  }
  return a.map(F);
}
function Yt(e, t, a) {
  return e !== void 0 && Number.isFinite(e) && e >= t && e <= a ? e : null;
}
function pn(e) {
  const t = e.find((i) => i.crop.width === 1);
  if (!t) throw new Error("倍率候选缺少 参考帧的原始视野。");
  const a = [...e].sort((i, o) => o.score - i.score), n = [t];
  for (const i of a)
    if (!n.some((o) => Ge(o.crop, i.crop) > 0.9 + K) && (n.push(i), n.length === 3))
      break;
  return a.filter((i) => n.includes(i)).map(({ id: i, zoomRatio: o, crop: s, score: r, reason: c }) => ({ id: i, zoomRatio: o, crop: s, compositionScore: Yt(r, 0, 100), reason: c }));
}
function vt(e, t, a = "balanced") {
  return { ...e, ...zt(t, a) };
}
function zt(e, t = "balanced") {
  const a = /* @__PURE__ */ new Map();
  for (const h of re(e, t)) {
    const m = F(h);
    a.has(m) || a.set(m, h);
  }
  const n = (h) => Yt(h?.diagnostics?.aesthetic?.score, 1, 10);
  function i(h) {
    const m = a.get(h);
    return {
      lookId: h,
      role: h === "standard" ? "original" : "filter",
      lookScore: n(m),
      config: { ...m?.defaultFilterConfig ?? $a("standard") }
    };
  }
  const o = [...a.values()].filter((h) => F(h) !== "standard" && h.diagnostics?.aesthetic?.natural && n(h) !== null), s = Oe(o, 2).map(i).sort((h, m) => m.lookScore - h.lookScore), r = [i("standard"), ...s], c = r.reduce((h, m) => (m.lookScore ?? -1) > (h.lookScore ?? -1) ? m : h), d = r[0], l = t === "balanced" ? 0.045 : 0, u = d.lookScore !== null && (c.lookScore ?? 0) - d.lookScore < l;
  return { looks: r, recommendedLookId: u ? d.lookId : c.lookId };
}
const He = (e, t = 0.5) => Number.isFinite(e) ? Math.max(0, Math.min(1, e)) : t;
function fn(e) {
  return { ...e, paletteX: He(e.paletteX), paletteY: He(e.paletteY), intensity: He(e.intensity, 1) };
}
const xe = { vividRestraint: 0.4, gamutKnee: 0.07 };
function Wt(e) {
  const t = fn(e);
  return { saturation: t.paletteX * 2, tone: 2 ** ((0.5 - t.paletteY) * 1.8) - 1, intensity: t.intensity };
}
function gn(e, t, a) {
  const n = e[0], i = e[1], o = e[2], s = n * G[0] + i * G[1] + o * G[2], r = s * (1 + a) / (1 + s * a), c = Math.min(n, i, o), d = Math.max(n, i, o), l = t <= 1 ? t : 1 + (t - 1) * (1 - xe.vividRestraint * (d - c)), u = xe.gamutKnee * Math.min(1, Math.abs(l - 1) + Math.abs(a)), h = jt(r, (c - s) * l, (d - s) * l, u) * l;
  e[0] = r + (n - s) * h, e[1] = r + (i - s) * h, e[2] = r + (o - s) * h;
}
function Ae(e, t, a) {
  const { saturation: n, tone: i, intensity: o } = Wt(a);
  if (o === 0) return;
  const { size: s, data: r } = t, c = s * 3, d = c * s, l = new Uint8Array(256), u = new Float64Array(256);
  for (let m = 0; m < 256; m++) {
    const g = m * (s - 1) / 255;
    l[m] = Math.min(s - 2, Math.floor(g)), u[m] = g - l[m];
  }
  const h = new Float64Array(3);
  for (let m = 0; m < e.length; m += 4) {
    const g = e[m], f = e[m + 1], y = e[m + 2], v = l[g] * 3 + l[f] * c + l[y] * d, b = u[g], w = u[f], E = u[y], S = 1 - b, k = 1 - w;
    for (let L = 0; L < 3; L++) {
      const C = v + L, p = (r[C] * S + r[C + 3] * b) * k + (r[C + c] * S + r[C + c + 3] * b) * w, I = (r[C + d] * S + r[C + d + 3] * b) * k + (r[C + d + c] * S + r[C + d + c + 3] * b) * w;
      h[L] = (p + (I - p) * E) / 255;
    }
    gn(h, n, i);
    for (let L = 0; L < 3; L++) {
      const C = e[m + L] / 255, p = t.lookId ? h[L] : Ma(C, h[L]);
      e[m + L] = Math.round(255 * (C + (p - C) * o));
    }
  }
}
function bn(e, t, a, n, i, o, s) {
  if (e.clearRect(0, 0, n, i), e.drawImage(t, a.x, a.y, a.width, a.height, 0, 0, n, i), o.intensity !== 0)
    for (let r = 0; r < i; r += 256) {
      const c = e.getImageData(0, r, n, Math.min(256, i - r));
      Ae(c.data, s, o), e.putImageData(c, 0, r);
    }
}
const yn = /^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/;
function Ye(e, t) {
  if (e.length !== 3 || e.some((a) => !yn.test(a) || !Number.isFinite(Number(a))))
    throw new Error("CUBE 第 " + t + " 行需要三个有限十进制数");
  return e.map(Number);
}
function wn(e, t) {
  if (e.length > 32 * 1024 * 1024) throw new RangeError("CUBE 超出本地导入上限 32 MiB");
  let a = 0, n = 0, i, o = [0, 0, 0], s = [1, 1, 1];
  const r = /* @__PURE__ */ new Set(), c = e.replace(/^\uFEFF/, "").split(/\r\n?|\n/);
  for (let d = 1; d <= c.length; d++) {
    const l = c[d - 1].trim();
    if (!l || l.startsWith("#")) continue;
    const u = /^TITLE\s+"[^"\r\n]*"\s*(?:#.*)?$/.test(l), h = l.split("#", 1)[0].trim(), [m, ...g] = h.split(/\s+/);
    if (/^[A-Za-z_]/.test(m)) {
      if (n || r.has(m)) throw new Error("CUBE 第 " + d + " 行头部重复或出现在颜色行之后");
      switch (r.add(m), m) {
        case "TITLE":
          if (!u) throw new Error("CUBE TITLE 需要双引号");
          break;
        case "LUT_3D_SIZE":
          if (g.length !== 1 || !/^\d+$/.test(g[0])) throw new Error("CUBE LUT_3D_SIZE 需要一个正整数");
          a = Number(g[0]), fe(a, 65), i = new Float32Array(a ** 3 * 3);
          break;
        case "DOMAIN_MIN":
          o = Ye(g, d);
          break;
        case "DOMAIN_MAX":
          s = Ye(g, d);
          break;
        default:
          throw new Error("不支持 CUBE 指令 " + m + "，需要单个三维 LUT");
      }
    } else {
      if (!i) throw new Error("CUBE 颜色数据前缺少 LUT_3D_SIZE");
      if (n >= i.length) throw new Error("CUBE 数据行数超过声明的 size³");
      const f = Ye([m, ...g], d);
      if (f.some((y) => !Number.isFinite(Math.fround(y)))) throw new Error("CUBE 数据超出浮点范围");
      i.set(f, n), n += 3;
    }
  }
  if (!i || n !== i.length) throw new Error("CUBE 需要完整的 size³ 行颜色数据");
  return Gt(a, i, t ?? a, { min: o, max: s });
}
function Vt(e, t) {
  const a = Math.round(Math.cbrt(e));
  if (!Number.isSafeInteger(e) || e !== t || a < 2 || a > 16 || a ** 3 !== e)
    throw new RangeError("HaldCLUT 必须为 level³ × level³ 正方形，level 在 2 至 16 之间");
  return a ** 2;
}
function Sn(e, t, a, n) {
  const i = Vt(e, t);
  if (a.length !== e * t * 4) throw new RangeError("HaldCLUT 图像像素长度不符");
  const o = new Uint8Array(e * t * 3);
  for (let s = 0, r = 0; s < a.length; s += 4, r += 3) {
    if (a[s + 3] !== 255) throw new Error("HaldCLUT 需要不透明 RGB 颜色表");
    o[r] = a[s], o[r + 1] = a[s + 1], o[r + 2] = a[s + 2];
  }
  return Gt(i, o, n ?? Math.min(65, i));
}
async function vn(e, t) {
  const a = new DataView(await e.slice(0, 24).arrayBuffer());
  if (a.byteLength < 24 || a.getUint32(0) !== 2303741511 || a.getUint32(4) !== 218765834 || a.getUint32(8) !== 13 || a.getUint32(12) !== 1229472850) throw new Error("HaldCLUT 文件需要是带有 IHDR 的 PNG");
  const n = a.getUint32(16), i = a.getUint32(20);
  Vt(n, i);
  const o = await createImageBitmap(e, { colorSpaceConversion: "none", premultiplyAlpha: "none", imageOrientation: "none" }), s = document.createElement("canvas");
  try {
    if (o.width !== n || o.height !== i) throw new Error("HaldCLUT 解码尺寸与文件头不符");
    s.width = n, s.height = i;
    const r = s.getContext("2d", { colorSpace: "srgb", willReadFrequently: !0 });
    if (!r) throw new Error("浏览器无法读取 HaldCLUT 像素");
    return r.drawImage(o, 0, 0), Sn(n, i, r.getImageData(0, 0, n, i).data, t);
  } finally {
    o.close(), s.width = s.height = 0;
  }
}
async function Cn(e) {
  if (!globalThis.crypto?.subtle) throw new Error("验证 LUT 需要 HTTPS 或本机 localhost 的安全上下文");
  const t = await crypto.subtle.digest("SHA-256", e);
  return Array.from(new Uint8Array(t), (a) => a.toString(16).padStart(2, "0")).join("");
}
async function In(e, t, a) {
  const { id: n, assetFormat: i, size: o, processedSha256: s } = Ot(e, a), r = new Uint8Array(t);
  if (await Cn(r) !== s) throw new Error("滤镜文件 SHA-256 与清单不符 " + n);
  const c = i === "rgb8" ? Wa(r, o) : i === "cube" ? wn(new TextDecoder("utf-8", { fatal: !0 }).decode(r), o) : await vn(new Blob([r], { type: "image/png" }), o);
  return { presetId: "standard", lookId: n, ...c };
}
async function En(e, t) {
  if (!t) throw new Error("滤镜资产不存在 " + e.assetPath);
  const a = new URL(e.assetPath.split("/").pop(), t), n = await fetch(a.href);
  if (!n.ok) throw new Error("滤镜文件读取失败 " + e.id + "（HTTP " + n.status + "）");
  return In(e, new Uint8Array(await n.arrayBuffer()), he);
}
function Rn([e, t, a], n) {
  const i = e * G[0] + t * G[1] + a * G[2], o = 4 * i * (1 - i), s = n.shadows * (1 - i) ** 2 + n.highlights * i ** 2, r = (i - 0.5) * n.contrast + 0.5 + s, c = n.saturation * n.contrast;
  return [
    r + (e - i) * c + o * (0.102 * n.temperature + 0.046 * n.tint),
    r + (t - i) * c + o * (0.018 * n.temperature - 0.076 * n.tint),
    r + (a - i) * c + o * (-0.118 * n.temperature + 0.052 * n.tint)
  ];
}
function Ln(e) {
  return "style" in e && "exposureEV" in e.base;
}
function Tn(e, t = 17) {
  if (!Number.isInteger(t) || t < 2 || t > 65) throw new RangeError("LUT 边长需要在 2 至 65 之间");
  const a = Ln(e) ? (o) => Fa(o, e) : (o) => Rn(o, e.base), n = new Uint8Array(t ** 3 * 3), i = t - 1;
  for (let o = 0; o < t; o++)
    for (let s = 0; s < t; s++)
      for (let r = 0; r < t; r++) {
        const c = a([r / i, s / i, o / i]), d = 3 * (r + t * (s + t * o));
        for (let l = 0; l < 3; l++) n[d + l] = Math.round(Math.max(0, Math.min(1, c[l])) * 255);
      }
  return { presetId: e.presetId, size: t, data: n };
}
const Fe = /* @__PURE__ */ new Map(), ze = /* @__PURE__ */ new Map();
function be(e, t) {
  const a = t && Ke(e) ? t + `
` + e : e, n = Fe.get(a);
  if (n) return n;
  const i = pe.find((s) => s.presetId === e);
  if (!i)
    throw Ke(e) ? new Error("请先调用 prepareFilterLook 加载滤镜 " + e) : new RangeError("未知滤镜 " + e);
  const o = Tn(i);
  return Fe.set(e, o), o;
}
async function Xt(e, t) {
  const a = Ke(e);
  if (!a) return be(e);
  const n = t ? t + `
` + e : e;
  if (Fe.has(n)) return be(e, t);
  let i = ze.get(n);
  return i || (i = En(a, t).then((o) => (Fe.set(n, o), o)).finally(() => ze.delete(n)), ze.set(n, i)), i;
}
const Kt = { x: 0, y: 0, width: 1, height: 1 };
function we(e, t, a, n) {
  const i = document.createElement("canvas");
  i.width = a, i.height = n;
  try {
    const o = i.getContext("2d", { willReadFrequently: !0, colorSpace: "srgb" });
    return o.imageSmoothingQuality = "high", o.drawImage(e, t.x * e.width, t.y * e.height, t.width * e.width, t.height * e.height, 0, 0, a, n), o.getImageData(0, 0, a, n);
  } finally {
    i.width = i.height = 0;
  }
}
function Ct(e, t) {
  const a = e[0].height * e[0].width, n = new Float32Array(e.length * 3 * a);
  for (let i = 0; i < e.length; i++) for (let o = 0; o < 3; o++) {
    const s = (3 * i + o) * a, r = e[i].data, c = [0.485, 0.456, 0.406][o], d = [0.229, 0.224, 0.225][o];
    for (let l = 0; l < a; l++) {
      const u = r[4 * l + o];
      n[s + l] = t ? u / 127.5 - 1 : (u / 256 - c) / d;
    }
  }
  return n;
}
async function Pn(e) {
  const t = (d) => new URL(d, e).href, a = await fetch(t("availability.json"), { cache: "no-store" });
  if (!a.ok || !(await a.json()).ready) throw new Error("本地模型文件未就绪");
  const n = await import("./chunks/ort.wasm.min-DNIwnFBw.js");
  n.env.wasm.numThreads = 1, n.env.wasm.wasmPaths = { wasm: t("ort-wasm-simd-threaded.wasm"), mjs: t("ort-wasm-simd-threaded.mjs") };
  const i = { executionProviders: ["wasm"], graphOptimizationLevel: "all" }, o = await n.InferenceSession.create(t("gaic.onnx"), i);
  let s;
  try {
    s = await n.InferenceSession.create(t("nima.onnx"), i);
  } catch (d) {
    throw await o.release(), d;
  }
  let r = Promise.resolve();
  function c(d) {
    const l = r.then(d);
    return r = l.then(() => {
    }, () => {
    }), l;
  }
  return {
    gaic(d, l, u) {
      return c(async () => {
        u?.throwIfAborted();
        const h = Math.min(256 / Math.min(d.width, d.height), 1024 / Math.max(d.width, d.height)), m = Math.max(32, 32 * Math.round(d.width * h / 32)), g = Math.max(32, 32 * Math.round(d.height * h / 32)), f = new n.Tensor("float32", Ct([we(d, Kt, m, g)], !1), [1, 3, g, m]), y = new n.Tensor("float32", Float32Array.from(l.flatMap((b) => [b.x * m, b.y * g, (b.x + b.width) * m, (b.y + b.height) * g])), [l.length, 4]), v = await o.run({ image: f, boxes: y });
        return Array.from(v.scores.data);
      });
    },
    async aesthetic(d, l) {
      const u = [];
      for (let h = 0; h < d.length; h += 4) {
        const m = d.slice(h, h + 4);
        if (m.some((f) => f.width !== 224 || f.height !== 224)) throw Error("NIMA 需要完整的 224 × 224 试片。");
        const g = await c(async () => {
          l?.throwIfAborted();
          const f = new n.Tensor("float32", Ct(m, !0), [m.length, 3, 224, 224]);
          return (await s.run({ image: f })).scores.data;
        });
        for (let f = 0; f < m.length; f++) {
          const y = g.subarray(f * 10, (f + 1) * 10);
          if (y.length !== 10 || Math.abs(y.reduce((v, b) => v + b, 0) - 1) > 1e-3) throw Error("美学模型概率分布无效。");
          u.push(y.reduce((v, b, w) => v + b * (w + 1), 0));
        }
      }
      return u;
    }
  };
}
const We = /* @__PURE__ */ new Map();
let It = Promise.resolve();
function qt(e = new URL("./photo-models/", document.baseURI).href) {
  let t = We.get(e);
  return t || (t = It.then(() => Pn(e)).catch((a) => {
    throw We.delete(e), a;
  }), It = t.then(() => {
  }, () => {
  }), We.set(e, t)), t;
}
function Jt(e, t) {
  let a = 0, n = 0, i = 0;
  for (let o = 0; o < e.length; o += 4) {
    if (e[o + 3] < 128) continue;
    i++;
    const s = e[o], r = e[o + 1], c = e[o + 2], d = (s + r + c) / 3;
    if (d < 40 || d > 246 || Math.max(s, r, c) - Math.min(s, r, c) > 36) continue;
    const l = t[o] - s, u = t[o + 1] - r, h = t[o + 2] - c;
    a += (Math.max(l, u, h) - Math.min(l, u, h)) / 255, n++;
  }
  return n && n >= i * 0.04 ? a / n : 0;
}
async function kn(e, t, a, n, i, o, s, r, c = "balanced", d, l) {
  const u = re(a), h = /* @__PURE__ */ new Set(["standard", ...u.slice(0, 4).map(F), ...Oe(u, 5)]);
  for (const S of ["warm", "cool", "vivid"]) h.add(F(re(u, S)[0]));
  const m = u.filter((S) => h.has(F(S))), g = we(e, t, 224, 224), f = at(s, o, a[0].diagnostics?.scene), y = m.flatMap((S) => {
    const k = F(S), L = be(k, l);
    return (k === "standard" ? [1] : [0.55, 1]).map((C) => {
      const p = { ...S.defaultFilterConfig, intensity: Math.round(1e3 * S.defaultFilterConfig.intensity * C) / 1e3 }, I = g.data.slice(), R = n.data.slice();
      Ae(I, L, p), Ae(R, L, p);
      const T = Jt(n.data, R);
      return { candidate: { ...nt(Ne(k), s, f, tt(n, R, i, o)), defaultFilterConfig: p }, cast: T, pixels: { width: 224, height: 224, data: I } };
    });
  }), [v, ...b] = await r.aesthetic([g, ...y.map((S) => S.pixels)], d), w = y.map(({ candidate: S, cast: k }, L) => {
    const C = Ne(F(S)), p = /sepia|infrared|红外|棕褐/i.test([C.name, C.englishName, ...C.tags].join(" "));
    return Qt(S, k, b[L], v, s, p);
  }), E = /* @__PURE__ */ new Map();
  for (const S of re(w, c))
    E.has(F(S)) || E.set(F(S), S);
  return re(a.map((S) => E.get(F(S)) ?? S), c);
}
function Zt(e, t) {
  const a = e.diagnostics;
  return t <= 0.085 && (a.skinRisk ?? 0) < 0.4 && (a.riskPenalty ?? 0) < 18;
}
function Qt(e, t, a, n, i, o) {
  const s = e.diagnostics;
  if (!Number.isFinite(a)) throw Error("滤镜美学读数无效。");
  const r = a - n, c = F(e) === "standard" || Zt(e, t) && !(o && (i.hueCoverage?.chromatic ?? 0) > 0.12), d = Math.min(20, Math.max(0, t - 0.032) * 130), l = Math.max(0, Math.min(100, s.baseScore + 13 * Math.tanh(r / 0.25) - d)), u = s.baseReason + " 浓度 " + Math.round(100 * e.defaultFilterConfig.intensity) + "%，裁后原色 " + n.toFixed(2) + "，试色 NIMA " + a.toFixed(2) + " / 10。";
  return { ...e, diagnostics: { ...s, aesthetic: { baseline: n, score: a, neutralCast: t, natural: c }, baseScore: l, baseReason: u } };
}
const Et = /* @__PURE__ */ new WeakMap();
async function Mn(e, t, a, n = {}) {
  if (!Number.isSafeInteger(e.width) || !Number.isSafeInteger(e.height) || e.width < 1 || e.height < 1 || e.width * e.height * 4 !== e.data.length) throw new Error("推荐试片需要有效的 RGBA 尺寸。");
  n.signal?.throwIfAborted();
  const i = Ht(e.data), o = at(i, a, n.scene), s = Qa(), r = [], c = [];
  let d = Et.get(e);
  d || (d = /* @__PURE__ */ new Map(), Et.set(e, d));
  const l = 4;
  for (let h = 0; h < s.length; h += l) {
    n.signal?.throwIfAborted();
    const m = s.slice(h, h + l), g = await Promise.all(m.map(async (f) => {
      try {
        const y = n.lutBaseUrl ? n.lutBaseUrl + `
` + f.id : f.id;
        let v = d.get(y);
        if (!v) {
          const w = await Xt(f.id, n.lutBaseUrl);
          n.signal?.throwIfAborted(), v = e.data.slice(), Ae(v, w, f.defaultFilterConfig), d.set(y, v);
        }
        const b = tt(e, v, t, a);
        return { candidate: nt(f, i, o, b) };
      } catch (y) {
        return n.signal?.throwIfAborted(), { skipped: { id: f.id, reason: y instanceof Error ? y.message : "试渲染失败" } };
      }
    }));
    for (const f of g)
      f.candidate ? r.push(f.candidate) : f.skipped && c.push(f.skipped);
    n.onProgress?.(h + m.length, s.length), h + m.length < s.length && typeof window < "u" && await new Promise((f) => setTimeout(f, 0));
  }
  if (n.signal?.throwIfAborted(), !r.length) throw new Error("全库滤镜试片均失败，无法推荐。");
  const u = re(r, n.preference);
  return {
    features: i,
    filterCandidates: u,
    recommendedFilterId: F(u[0]),
    recommendedFilterIds: Oe(u),
    skippedLooks: c
  };
}
async function Nn(e, t, a, n, i) {
  const { signal: o } = i, s = i.enableGuidance ? ba(e, i.zoomCapabilities, i.trace) : [], r = e.image.zoomRatio, c = e.subject.bbox, d = i.enableGuidance ? a.filter(({ zoomRatio: C, crop: p }) => C === r || Math.min(c.x - p.x, c.y - p.y, p.x + p.width - c.x - c.width, p.y + p.height - c.y - c.height) >= 0.04 * p.width - 1e-9) : a, l = [...d, ...s.map((C, p) => ({
    ...d[0],
    crop: C,
    id: e.frameId + "/offset/" + p,
    zoomRatio: r / C.width,
    label: "偏心取景"
  }))], u = performance.now();
  if (i.trace) {
    const C = $e(e, i.zoomCapabilities ?? {});
    i.trace("limits", {
      reference: r,
      maxZoom: i.zoomCapabilities?.maxZoomRatio,
      shortSide: i.zoomCapabilities?.sourceShortSide,
      levels: C,
      subject: c
    });
    for (const p of C) d.some((I) => I.zoomRatio === p) || i.trace("rejected", {
      crop: Nt(p / r),
      zoom: p,
      reason: a.some((I) => I.zoomRatio === p) ? "subject-margin" : "incomplete-subject"
    });
  }
  const h = await n.gaic(t, l.map((C) => C.crop), o), m = performance.now() - u, g = va(l, h, c, e.subject.label === "person", e.subject.scope === "part"), f = g.slice(0, d.length);
  let y = g.slice(d.length);
  if (i.zoomCapabilities?.continuousZoom && y.length > 7) {
    const C = y.sort((T, x) => x.prior - T.prior), p = /* @__PURE__ */ new Map();
    for (const T of C)
      p.has(T.candidate.crop.width) || p.set(T.candidate.crop.width, T);
    const I = C.reduce((T, x) => T.gaic >= x.gaic ? T : x), R = [.../* @__PURE__ */ new Set([...p.values(), I])];
    for (const T of C) {
      if (R.length >= 7) break;
      R.every((x) => Ge(x.candidate.crop, T.candidate.crop) < 0.88) && R.push(T);
    }
    y = R.slice(0, 7);
  }
  const v = [...f, ...y], b = v.map((C) => we(t, C.candidate.crop, 224, 224)), w = performance.now(), E = await n.aesthetic(b, o), S = Ca(v, E, E[d.findIndex((C) => C.zoomRatio === r)], !0);
  if (i.trace) {
    const C = new Map(S.map((p, I) => [p.id, { rank: I + 1, score: p.score, ...p.modelScores }]));
    i.trace("framing", { gaicMs: m, nimaMs: performance.now() - w, rows: g.map((p) => ({
      id: p.candidate.id,
      crop: p.candidate.crop,
      zoom: p.candidate.zoomRatio,
      rule: p.intent,
      gaic: p.gaic,
      normalizedGaic: p.learned,
      prior: p.prior,
      result: C.get(p.candidate.id) ?? null
    })) });
  }
  const k = new Set(d.map((C) => C.id)), L = S.filter((C) => k.has(C.id));
  return { ranked: L, guidance: ya(L, S.filter((C) => !k.has(C.id))) };
}
const Rt = /* @__PURE__ */ new WeakMap();
function xn(e, t, a) {
  const n = [a.x, a.y, a.width, a.height].join("/");
  let i = Rt.get(e);
  if (i?.key !== n) {
    const c = a.width * e.preview.width, d = a.height * e.preview.height, l = Math.min(1, 128 / Math.max(c, d));
    i = { key: n, sample: we(e.preview, a, Math.max(1, Math.round(c * l)), Math.max(1, Math.round(d * l))) }, Rt.set(e, i);
  }
  const o = Math.max(0, (t.x - a.x) / a.width), s = Math.max(0, (t.y - a.y) / a.height), r = {
    x: o,
    y: s,
    width: Math.max(0, Math.min(1, (t.x + t.width - a.x) / a.width) - o),
    height: Math.max(0, Math.min(1, (t.y + t.height - a.y) / a.height) - s)
  };
  return { sample: i.sample, relative: r };
}
async function An(e, t, a, n, i, o = {}) {
  const { sample: s, relative: r } = xn(e, t, n), c = await Mn(s, r, a, o);
  let d = c.filterCandidates, l;
  if (i)
    try {
      d = await kn(
        e.preview,
        n,
        d,
        s,
        r,
        a,
        c.features,
        i,
        o.preference,
        o.signal,
        o.lutBaseUrl
      );
    } catch (u) {
      o.signal?.throwIfAborted(), l = u instanceof Error ? u.message : "试片美学模型不可用";
    }
  return {
    features: c.features,
    filterCandidates: d,
    recommendedFilterId: F(d[0]),
    recommendedFilterIds: Oe(d),
    skippedFilterLooks: c.skippedLooks,
    aestheticError: l
  };
}
async function Fn(e, t, a, n, i = {}) {
  async function o(d) {
    i.signal?.throwIfAborted();
  }
  if (await o(), e.preview.width <= 0 || e.preview.height <= 0) throw Error("预览图片不可用。");
  const s = {
    schemaVersion: "1.0",
    frameId: e.frameId,
    image: { width: e.width, height: e.height, orientation: e.orientation, zoomRatio: i.referenceZoom ?? 1, colorSpace: "sRGB" },
    subject: { trackId: "manual-subject", label: a, ...i.subjectMetadata, bbox: { ...t }, coordinateSpace: "normalized-oriented-image" }
  };
  await o();
  let r = "GAIC + NIMA";
  const c = await qt(i.modelBaseUrl).catch((d) => {
    r = "几何与试色规则 · " + (d instanceof Error ? d.message : "模型加载失败");
  });
  return { request: s, stage: o, models: c, modelStatus: r };
}
async function Un(e, t, a, n, i = {}) {
  const o = await Fn(e, t, a, n, i), { request: s, stage: r } = o;
  let { models: c, modelStatus: d } = o;
  await r("正在比较主体位置、环境留白和取景范围");
  let l = ga(s, i.zoomCapabilities), u = null;
  if (c)
    try {
      const b = await Nn(s, e.preview, l, c, i);
      l = b.ranked, u = b.guidance;
    } catch (b) {
      i.signal?.throwIfAborted(), d = "几何与试色规则 · " + (b instanceof Error ? b.message : "构图模型不可用"), c = void 0;
    }
  i.enableGuidance && !c && (l = l.filter((b) => b.crop.width === 1)), i.trace?.("status", d);
  const h = c ? "model" : "geometry-fallback", m = pn(l);
  async function g(b) {
    if (i.framingOnly) return vt(b, []);
    await r("正在为 " + b.zoomRatio + "× 取景比较滤镜");
    const w = await An(e, t, a, b.crop, c, { ...i, onProgress: (E, S) => {
      i.onProgress?.(E, S);
    } });
    return w.aestheticError && (d = "试片美学不可用 · " + w.aestheticError, c = void 0), vt(b, w.filterCandidates, i.preference);
  }
  const f = [];
  for (const b of m) f.push(await g(b));
  if (u) {
    const [b, w, E, S] = u.targetBox, k = { x: b, y: w, width: E, height: S };
    u.composition = await g({
      id: e.frameId + "/offset",
      crop: k,
      zoomRatio: u.targetZoomRatio,
      compositionScore: u.compositionScore,
      reason: "移动取景以采用所选构图"
    });
  }
  const y = f[0];
  return {
    recommendations: {
      schemaVersion: "3.0",
      status: "ok",
      sourceFrameId: e.frameId,
      aspectRatio: xt(e.width, e.height),
      recommendedCompositionId: y.id,
      compositions: f,
      ...i.enableGuidance ? { guidance: u, framingStatus: h } : {}
    },
    response: { compositionCandidates: l, modelStatus: d }
  };
}
const ue = (e) => typeof e == "object" && e !== null, ke = (e) => typeof e == "string" && e.trim().length > 0;
function jn(e) {
  if (!ue(e)) return !1;
  const { x: t, y: a, width: n, height: i } = e;
  return typeof t == "number" && typeof a == "number" && typeof n == "number" && typeof i == "number" && kt({ x: t, y: a, width: n, height: i });
}
function $t(e, t) {
  if (!ue(t) || !ue(t.image) || !ue(t.subject) || !e) return !1;
  const { image: a, subject: n } = t;
  return (t.enableGuidance === void 0 || typeof t.enableGuidance == "boolean") && t.schemaVersion === "3.0" && ke(t.frameId) && t.frameId === e.frameId && typeof t.timestampMs == "number" && Number.isFinite(t.timestampMs) && t.timestampMs >= 0 && Number.isSafeInteger(e.width) && e.width > 0 && Number.isSafeInteger(e.height) && e.height > 0 && a.width === e.width && a.height === e.height && a.orientation === "upright" && a.colorSpace === "sRGB" && typeof a.zoomRatio == "number" && Number.isFinite(a.zoomRatio) && a.zoomRatio > 0 && Ft(a) && (a.maxZoomRatio === void 0 || typeof a.maxZoomRatio == "number" && a.zoomRatio <= a.maxZoomRatio) && ke(n.trackId) && ke(n.label) && jn(n.bbox);
}
function Ue(e, t, a) {
  return { schemaVersion: "3.0", sourceFrameId: ue(e) && ke(e.frameId) ? e.frameId : null, status: t, compositions: [], recommendedCompositionId: null, reason: a };
}
async function Gn(e, t, a = {}) {
  if (!$t(e, t) || !e.preview || e.preview.width < 1 || e.preview.height < 1)
    return Ue(t, "invalid_input", "3.0 分析需要同帧编号、时间戳、有效的尺寸、主体框和设备倍率，以及转正的 sRGB 参考画面。");
  try {
    const { subject: n } = t, i = n.label, o = i === "person" || i === "animal" || i === "object" ? i : "other";
    return (await Un(e, n.bbox, o, void 0, {
      ...a,
      enableGuidance: t.enableGuidance,
      referenceZoom: t.image.zoomRatio,
      zoomCapabilities: t.image,
      subjectMetadata: { trackId: n.trackId, label: i, scope: n.scope }
    })).recommendations;
  } catch (n) {
    const i = n instanceof Error ? n.message : "图像分析失败。";
    return Ue(t, "analysis_failed", i);
  }
}
function je(e, t) {
  const a = e === void 0 ? new URL(t, import.meta.url) : new URL(e, document.baseURI);
  return a.pathname.endsWith("/") || (a.pathname += "/"), a.href;
}
function Lt(e, t) {
  const a = document.createElement("canvas");
  a.width = e, a.height = t;
  const n = a.getContext("2d", { colorSpace: "srgb" });
  if (!n) throw Error("当前环境无法创建 sRGB Canvas。");
  return { surface: a, ctx: n };
}
function se(e) {
  return "getContext" in e && typeof e.getContext == "function";
}
function ea(e) {
  if ("colorSpace" in e && e.colorSpace !== "srgb") return !1;
  const { data: t, width: a, height: n } = e, i = Object.prototype.toString.call(t);
  return ArrayBuffer.isView(t) && (i === "[object Uint8Array]" || i === "[object Uint8ClampedArray]") && t.byteLength === a * n * 4;
}
function ta(e) {
  const t = e.data, a = t.buffer instanceof ArrayBuffer ? new Uint8ClampedArray(t.buffer, t.byteOffset, t.byteLength) : new Uint8ClampedArray(t);
  return new ImageData(a, e.width, e.height);
}
function it(e, t = 1600) {
  const { width: a, height: n } = e, i = Math.min(1, t / Math.max(a, n)), o = Lt(Math.max(1, Math.round(a * i)), Math.max(1, Math.round(n * i)));
  if (o.ctx.imageSmoothingQuality = "high", se(e))
    return o.ctx.drawImage(e, 0, 0, o.surface.width, o.surface.height), o.surface;
  const s = ta(e);
  if (i === 1)
    o.ctx.putImageData(s, 0, 0);
  else {
    const r = Lt(a, n);
    try {
      r.ctx.putImageData(s, 0, 0), o.ctx.drawImage(r.surface, 0, 0, o.surface.width, o.surface.height);
    } finally {
      r.surface.width = r.surface.height = 0;
    }
  }
  return o.surface;
}
function On(e, t) {
  let a = 0;
  for (let n = 0; n < e.length; n += 4)
    for (let i = n; i < n + 3; i++)
      e[i] >= 8 && e[i] <= 247 && (t[i] <= 1 || t[i] >= 254) && a++;
  return a / (e.length / 4 * 3);
}
async function Kn(e, t, a, n, i, o, s, r, c) {
  const d = t * a * 4;
  if (!Number.isSafeInteger(t) || !Number.isSafeInteger(a) || t < 1 || a < 1 || !e.length || e[0].qualityPolicy !== "identity" || n.byteLength !== d * e.length)
    throw Error("端侧试片批次不完整。");
  const l = { width: t, height: a, data: n.subarray(0, d) }, u = Ht(l.data), h = at(u, o), m = await qt(je(r, "../assets/photo-models/")), g = e.map((p, I) => {
    s?.throwIfAborted();
    const R = n.subarray(I * d, (I + 1) * d), T = p.qualityPolicy === "luminance", x = tt(l, R, i, T ? "other" : o), j = I === 0 ? "standard" : p.recipe.look_id, O = {
      id: j,
      name: p.displayName,
      englishName: j,
      tags: [],
      recommendedScenes: p.scenes,
      category: T ? "Monochrome" : p.family,
      defaultFilterConfig: { presetId: "standard", lookId: j, paletteX: 0.5, paletteY: 0.5, intensity: p.recipe.strength }
    }, q = nt(O, u, h, x), J = T ? 0 : Jt(l.data, R), B = I === 0 ? 0 : On(l.data, R), ee = I === 0 || Zt(q, J) && B <= 0.035, te = new Uint8ClampedArray(256 * 3);
    for (let V = 0; V < 16; V++) for (let H = 0; H < 16; H++) {
      const Q = 4 * (Math.floor((V + 0.5) * a / 16) * t + Math.floor((H + 0.5) * t / 16));
      te.set(R.subarray(Q, Q + 3), 3 * (16 * V + H));
    }
    const Z = B > 0.035 ? "native-channel-clipping" : ee ? "budget" : "quality";
    return { candidate: q, cast: J, pixels: R, signature: te, usable: ee, index: I, clippedFraction: B, reason: Z };
  }), f = [g[0]], y = /* @__PURE__ */ new Set([e[0].family]);
  function v(p, I) {
    let R = 0;
    for (let T = 0; T < p.length; T++) R += Math.abs(p[T] - I[T]);
    return R / p.length;
  }
  for (; f.length < 9; ) {
    let p, I = !1, R = 0;
    for (const T of g) {
      if (!T.usable || f.includes(T)) continue;
      const x = Math.min(...f.map((O) => v(T.signature, O.signature)));
      if (x < 2) {
        T.reason = "similar-pixels";
        continue;
      }
      const j = !y.has(e[T.index].family);
      (!p || j && !I || j === I && x > R) && (p = T, I = j, R = x);
    }
    if (!p) break;
    f.push(p), y.add(e[p.index].family);
  }
  const b = performance.now(), w = f.map(({ pixels: p }) => {
    const I = it({ width: t, height: a, data: p });
    try {
      return we(I, Kt, 224, 224);
    } finally {
      I.width = I.height = 0;
    }
  }), E = await m.aesthetic(w, s), S = f.map(({ candidate: p, cast: I }, R) => Qt(p, I, E[R], E[0], u, !1)), k = zt(S);
  c?.("styles", { nimaMs: performance.now() - b, rows: g.map((p) => {
    const I = f.indexOf(p), R = p.candidate.diagnostics;
    return {
      recipe: e[p.index].recipe,
      score: I >= 0 ? S[I].diagnostics?.baseScore : null,
      nima: I >= 0 ? E[I] : null,
      quality: R.qualityScore,
      risk: R.riskPenalty,
      skin: R.skinRisk,
      highlight: R.newHighlightClip,
      shadow: R.newShadowClip,
      skinSamples: R.skinSamples,
      newClipFraction: p.clippedFraction,
      neutralCast: p.cast,
      natural: p.usable,
      stage: I >= 0 ? "measured" : p.reason
    };
  }) });
  const L = k.looks.map(({ role: p, lookId: I, config: R, lookScore: T }) => {
    const x = p === "original" ? 0 : e.findIndex((O) => O.recipe.look_id === I && O.recipe.strength === R.intensity), j = e[x].recipe;
    return { role: p, lookId: j.look_id, recipe: j, lookScore: T };
  }), C = k.recommendedLookId === "standard" ? L[0].lookId : k.recommendedLookId;
  return { looks: L, recommendedLookId: C };
}
function aa(e) {
  return "naturalWidth" in e ? { width: e.naturalWidth, height: e.naturalHeight } : { width: e.width, height: e.height };
}
function Bn(e, t, a) {
  if (!(e > 0 && t > 0 && [a.x, a.y, a.width, a.height].every(Number.isFinite) && a.width > 0 && a.height > 0 && a.x >= -1e-6 && a.y >= -1e-6 && a.x + a.width <= 1 + 1e-6 && a.y + a.height <= 1 + 1e-6))
    throw new RangeError("裁剪框超出原图或尺寸无效");
  const n = Math.max(0, Math.min(e - 1, Math.round(a.x * e))), i = Math.max(0, Math.min(t - 1, Math.round(a.y * t))), o = Math.min(e, Math.max(n + 1, Math.round((a.x + a.width) * e))), s = Math.min(t, Math.max(i + 1, Math.round((a.y + a.height) * t)));
  return { x: n, y: i, width: o - n, height: s - i };
}
function Dn(e, t, a = 1 / 0) {
  if (!(t >= 1 && a >= 1)) throw new RangeError("输出尺寸限制无效");
  const n = Math.min(1, t / Math.max(e.width, e.height), Math.sqrt(a / (e.width * e.height)));
  return { width: Math.max(1, Math.floor(e.width * n)), height: Math.max(1, Math.floor(e.height * n)) };
}
const _n = `#version 300 es\r
precision highp float;\r
out vec2 vUV;\r
void main() {\r
  vec2 pos = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);\r
  // Canvas uploads and normalized crop boxes both start at the top left.\r
  vUV = vec2(pos.x, 1.0 - pos.y);\r
  gl_Position = vec4(pos * 2.0 - 1.0, 0.0, 1.0);\r
}\r
`, Hn = `#version 300 es\r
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
function Yn(e) {
  const t = e.createProgram();
  if (!t) throw new Error("GPU 无法分配着色程序");
  const a = [];
  try {
    for (const [n, i] of [[e.VERTEX_SHADER, _n], [e.FRAGMENT_SHADER, Hn]]) {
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
class zn {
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
      this.program = Yn(t);
      const a = t.createTexture(), n = t.createTexture();
      if (!a || !n) throw new Error("GPU 无法分配纹理");
      this.imageTexture = a, this.lutTexture = n, this.maxTextureSize = t.getParameter(t.MAX_TEXTURE_SIZE), this.viewportLimits = t.getParameter(t.MAX_VIEWPORT_DIMS), t.disable(t.DITHER), t.useProgram(this.program), this.cropLoc = t.getUniformLocation(this.program, "uCrop"), this.sizeLoc = t.getUniformLocation(this.program, "uLutSize"), this.paletteLoc = t.getUniformLocation(this.program, "uPalette"), this.protectLoc = t.getUniformLocation(this.program, "uProtectOutput"), t.uniform1i(t.getUniformLocation(this.program, "uImage"), 0), t.uniform1i(t.getUniformLocation(this.program, "uLut"), 1), t.uniform3f(t.getUniformLocation(this.program, "uLuma"), ...G), t.uniform2f(t.getUniformLocation(this.program, "uLimits"), xe.vividRestraint, xe.gamutKnee), t.uniform2f(t.getUniformLocation(this.program, "uRails"), Me.floor, Me.shoulder), t.pixelStorei(t.UNPACK_ALIGNMENT, 1), t.pixelStorei(t.UNPACK_FLIP_Y_WEBGL, !1), t.pixelStorei(t.UNPACK_PREMULTIPLY_ALPHA_WEBGL, !1);
      for (const [i, o, s] of [
        [t.TEXTURE0, t.TEXTURE_2D, this.imageTexture],
        [t.TEXTURE1, t.TEXTURE_3D, this.lutTexture]
      ])
        t.activeTexture(i), t.bindTexture(o, s), t.texParameteri(o, t.TEXTURE_MIN_FILTER, t.LINEAR), t.texParameteri(o, t.TEXTURE_MAG_FILTER, t.LINEAR), t.texParameteri(o, t.TEXTURE_WRAP_S, t.CLAMP_TO_EDGE), t.texParameteri(o, t.TEXTURE_WRAP_T, t.CLAMP_TO_EDGE), o === t.TEXTURE_3D && t.texParameteri(o, t.TEXTURE_WRAP_R, t.CLAMP_TO_EDGE);
    } catch (a) {
      throw t.getExtension("WEBGL_lose_context")?.loseContext(), a;
    }
  }
  draw(t, a, n, i, o, s = be(et(o))) {
    const r = this.gl, c = aa(t);
    if (r.isContextLost()) throw new Error("WebGL2 上下文已丢失");
    if (Math.max(c.width, c.height) > this.maxTextureSize || n > this.viewportLimits[0] || i > this.viewportLimits[1]) throw new Error("图片超出 GPU 纹理或视口上限");
    if (this.canvas.width !== n && (this.canvas.width = n), this.canvas.height !== i && (this.canvas.height = i), r.drawingBufferWidth !== n || r.drawingBufferHeight !== i) throw new Error("GPU 输出尺寸不足");
    if (t !== this.lastSource || "getContext" in t) {
      if (r.activeTexture(r.TEXTURE0), r.texImage2D(r.TEXTURE_2D, 0, r.RGBA, r.RGBA, r.UNSIGNED_BYTE, t), r.getError() !== r.NO_ERROR) throw new Error("原图纹理上传失败");
      this.lastSource = "getContext" in t ? null : t;
    }
    if (s !== this.lastLut) {
      if (r.activeTexture(r.TEXTURE1), r.texImage3D(r.TEXTURE_3D, 0, r.RGB8, s.size, s.size, s.size, 0, r.RGB, r.UNSIGNED_BYTE, s.data), r.getError() !== r.NO_ERROR) throw new Error("3D LUT 纹理上传失败");
      r.uniform1f(this.sizeLoc, s.size), r.uniform1i(this.protectLoc, s.lookId ? 0 : 1), this.lastLut = s;
    }
    const d = Wt(o);
    if (r.viewport(0, 0, n, i), r.uniform4f(this.cropLoc, a.x / c.width, a.y / c.height, a.width / c.width, a.height / c.height), r.uniform3f(this.paletteLoc, d.saturation, d.tone, d.intensity), r.drawArrays(r.TRIANGLES, 0, 3), r.getError() !== r.NO_ERROR || r.isContextLost()) throw new Error("GPU 图像绘制失败");
    return this.canvas;
  }
  dispose() {
    this.gl.deleteTexture(this.imageTexture), this.gl.deleteTexture(this.lutTexture), this.gl.deleteProgram(this.program), this.lastSource = null, this.gl.getExtension("WEBGL_lose_context")?.loseContext(), this.canvas.width = this.canvas.height = 1;
  }
}
class Tt {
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
        this.gpu = new zn();
      } catch (n) {
        this.fallbackReason = n instanceof Error ? n.message : String(n);
      }
  }
  render(t, a, n, i = 1600, o = 1 / 0, s) {
    if (this.disposed) throw new Error("渲染器已释放");
    const r = s ?? be(et(n));
    this.raf !== null && (cancelAnimationFrame(this.raf), this.raf = null);
    const c = aa(t), d = Bn(c.width, c.height, a), { width: l, height: u } = Dn(d, i, o);
    if (this.canvas.width !== l && (this.canvas.width = l), this.canvas.height !== u && (this.canvas.height = u), this.gpu)
      try {
        const h = this.gpu.draw(t, d, l, u, n, r);
        return this.ctx.globalCompositeOperation = "copy", this.ctx.drawImage(h, 0, 0), this.ctx.globalCompositeOperation = "source-over", this.canvas;
      } catch (h) {
        this.fallbackReason = h instanceof Error ? h.message : String(h), this.ctx.globalCompositeOperation = "source-over", this.gpu.dispose(), this.gpu = null;
      }
    return bn(this.ctx, t, d, l, u, n, r), this.canvas;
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
const Wn = { x: 0, y: 0, width: 1, height: 1 }, Le = /* @__PURE__ */ new WeakMap();
let Te;
function Pt(e) {
  const t = e.getContext("2d", { colorSpace: "srgb" });
  if (!t || t.isContextLost?.()) throw Error("无法读取调色画面。");
  return t.getImageData(0, 0, e.width, e.height);
}
function Vn(e, t, a) {
  if (!a && !se(e)) return ta(e);
  const n = se(e) && a ? e : it(e, 1 / 0);
  let i;
  try {
    return a ? (i = Math.max(e.width, e.height) <= 1600 ? Te ??= new Tt() : new Tt(), Pt(i.render(n, Wn, t, 1 / 0, 1 / 0, a))) : Pt(n);
  } catch (o) {
    throw i === Te && (Te = void 0), o;
  } finally {
    i && i !== Te && i.dispose(), n !== e && (n.width = n.height = 0);
  }
}
function Xn(e, t) {
  const a = e.getContext("2d", { colorSpace: "srgb" });
  if (!a || a.isContextLost?.()) throw Error("目标画布需要可用的 2D 上下文。");
  const n = e.width, i = e.height, o = n !== t.width || i !== t.height, s = o && n && i ? a.getImageData(0, 0, n, i) : null;
  try {
    if (n !== t.width && (e.width = t.width), i !== t.height && (e.height = t.height), a.putImageData(t, 0, 0), a.isContextLost?.()) throw Error("目标画布无法容纳调色画面。");
  } catch (r) {
    throw o && (e.width = n, e.height = i, s && a.putImageData(s, 0, 0)), r;
  }
}
async function qn(e, t, a, n = {}) {
  if (!a || !se(a)) throw TypeError("请提供独立的目标画布。");
  Le.get(a)?.abort();
  const i = new AbortController();
  Le.set(a, i);
  const o = () => i.abort(), s = n.signal;
  s?.addEventListener("abort", o, { once: !0 });
  try {
    if (s?.aborted && o(), i.signal.throwIfAborted(), !e || e === a || !Number.isSafeInteger(e.width) || !Number.isSafeInteger(e.height) || e.width <= 0 || e.height <= 0 || e.width * e.height > 1e8 || !se(e) && !ea(e)) throw TypeError("请提供尺寸有效的独立 sRGB 原图像素。");
    if (!t || ![t.paletteX, t.paletteY, t.intensity].every((m) => Number.isFinite(m) && m >= 0 && m <= 1))
      throw RangeError("彩度、明暗和浓度必须是 0 至 1 之间的有限数值。");
    const r = { ...t };
    Ha(r.presetId);
    const c = et(r);
    Ne(c);
    const d = je(n.lutBaseUrl, "../assets/luts/"), l = new Promise((m, g) => {
      i.signal.addEventListener("abort", () => g(i.signal.reason), { once: !0 });
    }), u = await Promise.race([l, r.intensity === 0 ? void 0 : Xt(c, d)]);
    i.signal.throwIfAborted();
    const h = Vn(e, r, u);
    i.signal.throwIfAborted(), Xn(a, h);
  } finally {
    s?.removeEventListener("abort", o), Le.get(a) === i && Le.delete(a);
  }
}
async function Jn(e, t, a = {}) {
  const n = { frameId: t?.frameId, width: e?.width, height: e?.height };
  if (!$t(n, t) || n.width * n.height > 1e8 || !se(e) && !ea(e))
    return Ue(t, "invalid_input", "请提供与 3.0 元数据尺寸一致的转正参考画面、有效主体框与 sRGB RGBA 像素。");
  const i = {
    ...t,
    image: { ...t.image, supportedZoomRatios: t.image.supportedZoomRatios?.slice() },
    subject: { ...t.subject, bbox: { ...t.subject.bbox } }
  };
  let o;
  try {
    a.signal?.throwIfAborted();
    const s = je(a.modelBaseUrl, "../assets/photo-models/"), r = je(a.lutBaseUrl, "../assets/luts/");
    return o = it(e), await Gn({ ...n, preview: o, orientation: "upright" }, i, { modelBaseUrl: s, lutBaseUrl: r, signal: a.signal, framingOnly: a.framingOnly, trace: a.trace });
  } catch (s) {
    return Ue(i, "analysis_failed", s instanceof Error ? s.message : "图像分析失败。");
  } finally {
    o && (o.width = o.height = 0);
  }
}
export {
  Jn as analyzePhoto,
  Kn as rankRenderedLooks,
  qn as renderLook
};
