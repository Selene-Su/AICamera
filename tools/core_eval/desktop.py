"""Replay identical Android PNGs through the bundled GAIC/NIMA in desktop Chromium."""
import argparse
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Thread
from playwright.sync_api import sync_playwright
from tools.core_eval.gallery import read, write

JS = """async ({id,row,variants}) => {
 const sdk=await import('/sdk/dist/index.js');
 async function image(path) {
   const bitmap=await createImageBitmap(await (await fetch(path)).blob());
   const c=document.createElement('canvas');c.width=bitmap.width;c.height=bitmap.height;
   const ctx=c.getContext('2d');ctx.drawImage(bitmap,0,0);bitmap.close();
   return ctx.getImageData(0,0,c.width,c.height);
 }
 const ref=await image('/data/'+id+'/reference.png');
 const dims=await image('/inputs/'+id+'.jpg');
 const [x,y,r,b]=row.subject_box;
 const subject={x:Math.fround(x),y:Math.fround(y),width:Math.fround(r)-Math.fround(x),height:Math.fround(b)-Math.fround(y)};
 const stages={};const trace=(name,row)=>(stages[name]??=[]).push(row);
 const request={schemaVersion:'3.0',frameId:'1',timestampMs:1,enableGuidance:true,
  image:{width:ref.width,height:ref.height,orientation:'upright',colorSpace:'sRGB',zoomRatio:1,maxZoomRatio:3,continuousZoom:true,sourceShortSide:Math.min(dims.width,dims.height)},
  subject:{trackId:'same',label:row.label,bbox:subject,scope:row.scope}};
 const result=await sdk.analyzePhoto(ref,request,{trace,framingOnly:true,modelBaseUrl:'/sdk/assets/photo-models/'});
 if(result.framingStatus!=='model')throw Error(JSON.stringify(result));
 const planes=[];for (let i=0;i<variants.length;i++)planes.push(await image('/data/'+id+'/fixed/trial-'+i+'.png'));
 const buffer=new Uint8ClampedArray(planes[0].data.length*planes.length);
 planes.forEach((p,i)=>buffer.set(p.data,p.data.length*i));
 await sdk.rankRenderedLooks(variants,planes[0].width,planes[0].height,buffer,subject,row.label,undefined,new URL('/sdk/assets/photo-models/',location.href),trace);
 return stages;
}"""
def main(root,run):
    out=root/run; cases=read(root/'inputs/manifest.json')
    with TemporaryDirectory() as tmp:
        base=Path(tmp); (base/'sdk').symlink_to(Path('modules/camera-b-sdk').resolve())
        (base/'data').symlink_to((out/'android').resolve());(base/'inputs').symlink_to((root/'inputs').resolve())
        (base/'index.html').write_text('<html lang="en"></html>')
        server=ThreadingHTTPServer(('127.0.0.1',0),partial(SimpleHTTPRequestHandler,directory=str(base)))
        Thread(target=server.serve_forever,daemon=True).start()
        try:
            with sync_playwright() as pw:
                browser=pw.chromium.launch(args=['--disable-gpu','--no-sandbox'])
                page=browser.new_page();page.goto(f'http://127.0.0.1:{server.server_port}/')
                results=[]
                for c in cases:
                    key=c['id'];d=out/'android'/key
                    stages=page.evaluate(JS,dict(id=key,row=c,variants=read(d/'variants.json')))
                    dev=read(d/'response.json')['decisionTrace']; fixed=read(d/'fixed/response.json')['decisionTrace']
                    def geom_key(row): return tuple(round(row['crop'][k],7) for k in ('x','y','width','height'))
                    android={geom_key(r):r for r in dev['framing'][0]['rows']}
                    pc={geom_key(r):r for r in stages['framing'][0]['rows']}
                    if pc.keys()!=android.keys():raise ValueError('candidate sets differ: '+key)
                    gaic=max(abs(pc[k]['gaic']-v['gaic']) for k,v in android.items())
                    def ratings(rows):
                        return {(r['recipe']['look_id'],round(r['recipe']['strength'],4)):r['nima'] for r in rows if r.get('nima') is not None}
                    crop_dev={k:v['result']['aesthetic'] for k,v in android.items() if v['result']}
                    crop_pc={k:v['result']['aesthetic'] for k,v in pc.items() if v['result']}
                    assert crop_dev.keys()==crop_pc.keys()
                    a=ratings(fixed['styles'][0]['rows']);b=ratings(stages['styles'][0]['rows'])
                    assert a.keys()==b.keys()
                    results.append(dict(id=key,gaic_windows=len(pc),max_gaic_error=gaic,style_scores=len(a),
                        max_nima_error=max(abs(a[k]-b[k]) for k in a),same_style_rank=sorted(a,key=a.get)==sorted(b,key=b.get),
                        measured_crops=len(crop_dev),max_crop_nima_error=max(abs(v-crop_pc[k]) for k,v in crop_dev.items())))
                write(out/'desktop-parity.json',dict(chromium=browser.version,cases=results));browser.close()
        finally:server.shutdown();server.server_close()
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('root',type=Path);p.add_argument('run');a=p.parse_args();main(a.root,a.run)
