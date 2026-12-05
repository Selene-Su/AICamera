"""Show every submitted crop and proof; prepare the winning recipe for native full-size export."""
import argparse
import hashlib
from pathlib import Path
from PIL import Image
from tools.core_eval.gallery import load, read, write, panel, sheet, box

def make(root):
    dest=root/'sheets';dest.mkdir(exist_ok=True)
    stage=root/'B';crops=stage/'crops';crops.mkdir(exist_ok=True)
    manifest=[]
    for case in read(root/'inputs/manifest.json'):
        k=case['id'];photo=load(root/'inputs'/(k+'.jpg'));plan=read(stage/'plan'/(k+'.json'))
        marked=photo.copy();panel(marked,'#fa458d',case['subject_box'])
        tiles=[(marked,k,'reference and selected subject')]
        for t in plan.get('candidates',[]):
            tiles.append((photo.crop(box(photo,t['crop_rect'])),('* ' if t['candidate_id']==plan.get('candidate_id') else '')+t['candidate_id'],t.get('source','')))
        for t in plan.get('candidate_audit',[]):
            if t.get('status')=='rejected' and t.get('crop_rect'):
                marked=photo.copy();panel(marked,'#fc8c7e',t['crop_rect'])
                tiles.append((marked,'rejected',t.get('reason','')))
        sheet(tiles,dest/(k+'-cloud-crops.jpg'))
        if not (stage/'filters'/(k+'.json')).exists(): continue
        result=read(stage/'filters'/(k+'.json'))
        options=read(stage/'trials'/k/'options.json')
        selected=result.get('selected',[]); selected_ids=[t['candidate_id'] for t in selected]
        trials=[]
        for t in options:
            tid=t['candidate_id']
            proof=load(stage/'trials'/k/(tid+'.jpg'))
            rejected=result.get('rejected_trials',{}).get(tid)
            trials.append((proof,('* ' if tid in selected_ids else '')+t['filter_id']+f" {t['strength']:.2f}",rejected['reason'] if rejected else 'native proof '+tid))
        sheet(trials,dest/(k+'-cloud-styles.jpg'))
        if selected:
            target=crops/(k+'.jpg');crop=plan['crop_rect']
            if crop==[0,0,1,1]:target.write_bytes((root/'inputs'/(k+'.jpg')).read_bytes())
            else:photo.crop(box(photo,crop)).save(target,quality=97,subsampling=0)
            manifest.append(dict(id=k,legacy=False,filter_id=selected[0]['filter_id'],strength=selected[0]['strength'],
                source_sha256=case['sha256'],raster_crop=box(photo,crop),capture_input_sha256=hashlib.sha256(target.read_bytes()).hexdigest()))
    write(crops/'manifest.json',manifest)
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('root',type=Path);make(p.parse_args().root)
