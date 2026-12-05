/** Replay the frozen selector on the final measured pool (identical crops and identical readings). */
import {readFile,writeFile,readdir,mkdtemp,rm} from 'node:fs/promises'
import path from 'node:path'
import os from 'node:os'
import {pathToFileURL} from 'node:url'
import {build} from '../../modules/camera-b-sdk/node_modules/esbuild/lib/main.js'
const root=path.resolve(process.argv[2]), round=process.argv[3] || 'final'
const source=path.join(root,'baseline/replay-source/modules/camera-b-sdk/src/composition/engine')
const dir=await mkdtemp(path.join(os.tmpdir(),'aicamera-ablation-'))
try {
  const entry=path.join(dir,'evaluate.mjs')
  await build({stdin:{contents:"export {cropTrials,rankPhotographs} from './photographicRanking'; export {chooseOffset} from './spatialGuidance'",resolveDir:source},bundle:true,platform:'node',format:'esm',outfile:entry})
  const {cropTrials,rankPhotographs,chooseOffset}=await import(pathToFileURL(entry))
  const cases=JSON.parse(await readFile(path.join(root,'inputs/manifest.json'),'utf8'))
  const results=[]
  for (const c of cases) {
    const p=path.join(root,round,'android',c.id)
    const {decisionTrace:t}=JSON.parse(await readFile(path.join(p,'response.json'),'utf8'))
    const records=t.framing[0].rows
    const [x,y,r,b]=c.subject_box.map(Math.fround)
    const old=cropTrials(records,records.map(row=>row.gaic),{x,y,width:r-x,height:b-y},c.label==='person')
    const legal=old.filter(t=>t.candidate.result)
    const control=legal.find(t=>t.candidate.crop.width===1).candidate
    const ranked=rankPhotographs(legal,legal.map(t=>t.candidate.result.aesthetic),control.result.aesthetic,true)
    const centers=ranked.filter(row=>row.id.includes('/zoom/'))
    const offset=chooseOffset(centers,ranked.filter(row=>row.id.includes('/offset/')))
    const best=(rows,value)=>rows.reduce((a,b)=>value(b)>value(a)?b:a).crop
    const rated=records.filter(r=>r.result)
    const oldPick=offset ? {x:offset.targetBox[0],y:offset.targetBox[1],width:offset.targetBox[2],height:offset.targetBox[3]} : centers[0].crop
    results.push({id:c.id, legal_gaic:records.length, common_measured:rated.length,
      rule:best(rated,r=>r.rule),gaic:best(rated,r=>r.gaic),nima:best(rated,r=>r.result.aesthetic),
      frozen_selector:oldPick,final:JSON.parse(await readFile(path.join(p,'result.json'),'utf8')).crop})
  }
  await writeFile(path.join(root,round,'ablation.json'),JSON.stringify(results,null,2)+'\n')
} finally {await rm(dir,{recursive:true,force:true})}
