// Every plane was rendered from the same ungraded crop by the Android photo renderer.
async function rankCrop(job, group, rankRenderedLooks, signal, trace) {
  const {crop} = group;
  const box = job.request.subject.bbox;
  const left = Math.max(0, (box.x - crop.x) / crop.width);
  const top = Math.max(0, (box.y - crop.y) / crop.height);
  const subject = {x: left, y: top,
    width: Math.max(0, Math.min(1, (box.x + box.width - crop.x) / crop.width) - left),
    height: Math.max(0, Math.min(1, (box.y + box.height - crop.y) / crop.height) - top)};
  try {
    const response = await fetch("./trials/" + job.id + "?" + new URLSearchParams(crop), {signal, cache: "no-store"});
    if (!response.ok) throw Error("无法取得本机试片");
    const buffer = await response.arrayBuffer();
    const dimensions = new DataView(buffer);
    return await rankRenderedLooks(job.variants, dimensions.getUint32(0), dimensions.getUint32(4),
      new Uint8ClampedArray(buffer, 8), subject, job.request.subject.label, signal, undefined, trace);
  } catch (error) {
    signal.throwIfAborted();
    const recipe = job.variants[0].recipe;
    return {looks: [{lookId: recipe.look_id, role: "original", recipe, lookScore: null}],
      recommendedLookId: recipe.look_id, lookError: String(error)};
  }
}

// The native side transfers a private port to this bundled document only.
window.addEventListener("message", event => {
  const port = event.ports[0];
  if (!port) return;
  let active;
  port.onmessage = async ({data}) => {
    const job = JSON.parse(data);
    if ("lookCompositionId" in job) {
      if (active?.id === job.id) active.select?.(job.lookCompositionId);
      return;
    }
    if (job.cancel) {
      if (active?.id === job.id) active.controller.abort();
      return;
    }
    const controller = new AbortController();
    active?.controller.abort();
    active = {id: job.id, controller};
    try {
      const {analyzePhoto, rankRenderedLooks} = await import("./dist/index.js");
      const response = await fetch("./frames/" + job.id, {signal: controller.signal, cache: "no-store"});
      if (!response.ok) throw Error("相机画面已过期");
      const {width, height} = job.request.image;
      const pixels = new Uint8Array(await response.arrayBuffer());
      const stages = {};
      const trace = job.diagnostics ? (name, item) => (stages[name] ??= []).push(item) : undefined;
      const result = await analyzePhoto({width, height, data: pixels}, job.request, {
        signal: controller.signal, framingOnly: Boolean(job.variants), trace
      });
      if (job.variants && result.status === "ok") {
        const groups = [...result.compositions];
        if (result.guidance?.composition) groups.push(result.guidance.composition);
        let selected = groups;
        if (job.selectLookComposition) {
          // Native geometry checks use the live anchor and physical viewport. Start directing
          // the shot now and spend film comparison time only on the accepted photograph.
          const choice = new Promise(resolve => {
            active.select = resolve;
            controller.signal.addEventListener("abort", () => resolve(null), {once: true});
          });
          port.postMessage(JSON.stringify({id: job.id, framing: result}));
          const selectedId = await choice;
          controller.signal.throwIfAborted();
          selected = groups.filter(group => group.id === selectedId);
        }
        for (const group of selected) {
          controller.signal.throwIfAborted();
          Object.assign(group, await rankCrop(job, group, rankRenderedLooks, controller.signal, trace));
        }
      }
      if (trace) result.decisionTrace = stages;
      if (!controller.signal.aborted) port.postMessage(JSON.stringify({id: job.id, result}));
    } catch (error) {
      if (!controller.signal.aborted) port.postMessage(JSON.stringify({id: job.id, error: String(error)}));
    } finally {
      if (active?.id === job.id) active = undefined;
    }
  };
  port.postMessage(JSON.stringify({ready: true}));
}, {once:true});
