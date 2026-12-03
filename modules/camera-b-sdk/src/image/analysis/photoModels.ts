import type { InferenceSession } from 'onnxruntime-web/wasm'
import type { NormalizedRect } from '../../shared/types/image.types'
import type { ImageSample } from './imageFeatureExtractor'

export const fullImage: NormalizedRect = { x:0, y:0, width:1, height:1 }

export function sampleRegion(source: HTMLCanvasElement, crop: NormalizedRect, width: number, height: number): ImageData {
  const canvas = document.createElement('canvas')
  canvas.width = width; canvas.height = height
  try {
    const ctx = canvas.getContext('2d',{willReadFrequently:true, colorSpace:'srgb'})!
    ctx.imageSmoothingQuality = 'high'
    ctx.drawImage(source, crop.x*source.width, crop.y*source.height, crop.width*source.width, crop.height*source.height, 0,0,width,height)
    return ctx.getImageData(0,0,width,height)
  } finally { canvas.width=canvas.height=0 }
}

function pack(samples: ImageSample[], nima: boolean) {
  const size = samples[0].height*samples[0].width
  const out = new Float32Array(samples.length*3*size)
  for (let b=0;b<samples.length;b++) for (let c=0;c<3;c++) {
    const offset=(3*b+c)*size, data=samples[b].data
    const mean = [.485,.456,.406][c], std = [.229,.224,.225][c]
    for (let p=0;p<size;p++) {
      const v=data[4*p+c]
      out[offset+p]=nima ? v/127.5-1 : (v/256-mean)/std
    }
  }
  return out
}

async function load(baseUrl:string) {
  const localUrl=(file:string)=>new URL(file,baseUrl).href
  const response = await fetch(localUrl('availability.json'), {cache:'no-store'})
  if (!response.ok || !(await response.json()).ready) throw new Error('本地模型文件未就绪')
  const ort = await import('onnxruntime-web/wasm')
  ort.env.wasm.numThreads=1
  ort.env.wasm.wasmPaths={wasm:localUrl('ort-wasm-simd-threaded.wasm'), mjs:localUrl('ort-wasm-simd-threaded.mjs')}
  const opts: InferenceSession.SessionOptions={executionProviders:['wasm'],graphOptimizationLevel:'all'}
  const gaic=await ort.InferenceSession.create(localUrl('gaic.onnx'),opts)
  let nima: InferenceSession
  try { nima=await ort.InferenceSession.create(localUrl('nima.onnx'),opts) } catch (err) { await gaic.release(); throw err }
  // ONNX Runtime's WASM session supports a single in-flight run. A new photo can
  // arrive before a cancelled job's current batch has returned.
  let tail=Promise.resolve()
  function queued<T>(job:()=>Promise<T>) {
    const next=tail.then(job)
    tail=next.then(()=>undefined,()=>undefined)
    return next
  }
  return {
    gaic(source: HTMLCanvasElement, rects: NormalizedRect[], signal?: AbortSignal) {
      return queued(async()=>{
        signal?.throwIfAborted()
        const scale=Math.min(256/Math.min(source.width,source.height),1024/Math.max(source.width,source.height))
        const w=Math.max(32,32*Math.round(source.width*scale/32)), h=Math.max(32,32*Math.round(source.height*scale/32))
        const input=new ort.Tensor('float32',pack([sampleRegion(source,fullImage,w,h)],false),[1,3,h,w])
        const boxes=new ort.Tensor('float32',Float32Array.from(rects.flatMap(r=>[r.x*w,r.y*h,(r.x+r.width)*w,(r.y+r.height)*h])),[rects.length,4])
        const result=await gaic.run({image:input,boxes})
        return Array.from(result.scores.data as Float32Array)
      })
    },
    async aesthetic(samples: ImageSample[], signal?: AbortSignal) {
      const ratings:number[]=[]
      for (let offset=0;offset<samples.length;offset+=4) {
        const chunk=samples.slice(offset,offset+4)
        if (chunk.some(s=>s.width!==224 || s.height!==224)) throw Error('NIMA 需要完整的 224 × 224 试片。')
        const batch=await queued(async()=>{
          signal?.throwIfAborted()
          const input=new ort.Tensor('float32',pack(chunk,true),[chunk.length,3,224,224])
          return (await nima.run({image:input})).scores.data as Float32Array
        })
        for (let i=0;i<chunk.length;i++) {
          const p=batch.subarray(i*10,(i+1)*10)
          if (p.length!==10 || Math.abs(p.reduce((a,b)=>a+b,0)-1)>.001) throw Error('美学模型概率分布无效。')
          ratings.push(p.reduce((v,n,k)=>v+n*(k+1),0))
        }
      }
      return ratings
    },
  }
}

export type PhotoModels=Awaited<ReturnType<typeof load>>
const loading = new Map<string,Promise<PhotoModels>>()
let initialization = Promise.resolve()
export function getPhotoModels(baseUrl = new URL(import.meta.env.BASE_URL+'photo-models/',document.baseURI).href) {
  let current=loading.get(baseUrl)
  if (!current) {
    // ORT's WASM initialization is process-wide. Serialize setup; sessions and weights belong to each URL.
    current=initialization.then(()=>load(baseUrl)).catch(error=>{loading.delete(baseUrl);throw error})
    initialization=current.then(()=>undefined,()=>undefined)
    loading.set(baseUrl,current)
  }
  return current
}
