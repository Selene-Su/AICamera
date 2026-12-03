// The native side transfers a private port to this bundled document only.
window.addEventListener("message", event => {
  const port = event.ports[0];
  if (!port) return;
  let active;
  port.onmessage = async ({data}) => {
    const job = JSON.parse(data);
    if (job.cancel) {
      if (active?.id === job.id) active.controller.abort();
      return;
    }
    const controller = new AbortController();
    active?.controller.abort();
    active = {id: job.id, controller};
    try {
      const {analyzePhoto} = await import("./dist/index.js");
      const response = await fetch("./frames/" + job.id, {signal: controller.signal, cache: "no-store"});
      if (!response.ok) throw Error("相机画面已过期");
      const {width, height} = job.request.image;
      const pixels = new Uint8Array(await response.arrayBuffer());
      const result = await analyzePhoto({width, height, data: pixels}, job.request, {signal: controller.signal});
      if (!controller.signal.aborted) port.postMessage(JSON.stringify({id: job.id, result}));
    } catch (error) {
      if (!controller.signal.aborted) port.postMessage(JSON.stringify({id: job.id, error: String(error)}));
    } finally {
      if (active?.id === job.id) active = undefined;
    }
  };
  port.postMessage(JSON.stringify({ready: true}));
}, {once:true});
