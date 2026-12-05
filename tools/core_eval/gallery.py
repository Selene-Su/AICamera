"""Contact sheets made from the Android replay, stage traces and original photographs."""
import argparse
import json
import math
from pathlib import Path
from random import Random
from PIL import Image, ImageDraw, ImageFont, ImageOps

FONT = '/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf'
def font(n): return ImageFont.truetype(FONT,n)
def read(p): return json.loads(p.read_text())
def write(p,data): p.write_text(json.dumps(data,indent=2,ensure_ascii=False)+'\n')
def load(p):
    with Image.open(p) as im: return im.convert('RGB')
def rect(c):
    return (c['x'],c['y'],c['x']+c['width'],c['y']+c['height'])
def box(im, coords):
    return tuple(round(x*(im.width if i%2==0 else im.height)) for i,x in enumerate(coords))
def panel(img, colour, coords, width=4):
    ImageDraw.Draw(img).rectangle(box(img,coords),outline=colour,width=width)
def sheet(cells,path,cols=4,w=225,h=175):
    bg=Image.new('RGB',(cols*w,math.ceil(len(cells)/cols)*(h+52)), '#17202b')
    dr=ImageDraw.Draw(bg)
    for i,(im,title,caption) in enumerate(cells):
        x=i%cols*w;y=i//cols*(h+52)
        small=ImageOps.contain(im,(w-8,h-4))
        bg.paste(small,(x+(w-small.width)//2,y+(h-small.height)//2))
        dr.text((x+5,y+h),title,font=font(14),fill='white')
        dr.text((x+5,y+h+23),caption,font=font(11),fill='#c5d5e2')
    bg.save(path,quality=91)
def gallery(root,run,split):
    dest=root/run/'sheets';dest.mkdir(parents=True,exist_ok=True)
    cells=[]
    for r in read(root/'inputs/manifest.json'):
        if split and r['split']!=split: continue
        key=r['id'];src=load(root/'inputs'/(key+'.jpg')); folder=root/run/'android'/key
        out=read(folder/'result.json'); response=read(folder/'response.json')
        marked=src.copy();panel(marked,'#e83baf',r['subject_box']);panel(marked,'#34fcbc',out['crop'])
        photo=load(folder/'chosen.jpg')
        cells.extend([(marked,key,'subject / accepted window'),(photo,f"{out['zoom']:.2f}x  {out['recipe']['look_id']}",'Android final')])
        if 'decisionTrace' not in response: continue
        trace=response['decisionTrace']
        rows=trace['framing'][0]['rows'];grid=[];over=src.copy()
        for t in rows: panel(over,'#65bcf5',rect(t['crop']),2)
        panel(over,'#ffd957',r['subject_box']);panel(over,'#fa4570',out['crop'])
        grid.append((over,key,'all windows / subject / selected'))
        for t in sorted(rows,key=lambda t:(t['result'] or {}).get('rank',999)):
            im=src.crop(box(src,rect(t['crop']))); rank=t['result'];chosen=all(abs(a-b)<.0001 for a,b in zip(rect(t['crop']),out['crop']))
            grid.append((im,('* ' if chosen else '')+(f"#{rank['rank']}  {t['zoom']:.2f}x" if rank else 'GAIC shortlist cut'),
                         f"G {t['gaic']:.2f}  rule {t['rule']:.2f}  "+(f"N {rank['aesthetic']:.2f}  S {rank['score']:.1f}" if rank else 'N --')))
        for reason in trace.get('rejected',[]):
            if 'crop' in reason:
                preview=src.copy();panel(preview,'#fe6b69',rect(reason['crop']));grid.append((preview,reason['reason'],f"{reason['zoom']:.2f}x rejected"))
            else: grid.append((src,reason['reason'],f"{reason['zoom']:.2f}x no feasible window"))
        sheet(grid,dest/(key+'-crops.jpg'))
        for name,d in [('selected',folder),('fixed',folder/'fixed')]:
            res=read(d/'response.json')['decisionTrace']['styles'][0];record=read(d/'result.json')
            tiles=[]
            for i,row in enumerate(res['rows']):
                rec=row['recipe'];win=rec['look_id']==record['recipe']['look_id'] and abs(rec['strength']-record['recipe']['strength'])<.001
                nima=row.get('nima',row.get('score'))
                tiles.append((load(d/f'trial-{i}.png'),('* ' if win else '')+rec['look_id']+f" {rec['strength']:.2f}",
                    f"N {nima:.3f}  Q {row['quality']:.1f}" if nima is not None else f"Q {row['quality']:.1f}  {row.get('stage','cut')}"))
            sheet(tiles,dest/(key+'-'+name+'-styles.jpg'))
    sheet(cells,dest/('outcomes-'+(split or 'all')+'.jpg'),cols=4)
def blind(root,old,new):
    dest=root/'blind';dest.mkdir(exist_ok=True)
    rng=Random(5137);keymap={};rows=[]
    for sample in read(root/'inputs/manifest.json'):
        key=sample['id']
        for lane in ['device','cloud']:
            code=key if lane=='device' else 'cloud-'+key
            order=[old,new];rng.shuffle(order);keymap[code]=order
            cells=[(load(root/'inputs'/(key+'.jpg')),'Reference','')]
            for label,version in zip('AB',order):
                path=root/version/('android' if lane=='device' else 'cloud/B/final')/key
                cells.append((load(path/('chosen.jpg' if lane=='device' else 'photo.jpg')),label,''))
            sheet(cells,dest/(code+'.jpg'),cols=3,w=330,h=290)
            rows.append(f'{code},,,')
    write(root/'blind-key.json',keymap)
    (dest/'votes.csv').write_text('case,reviewer,A/B/tie,reason\n'+'\n'.join(rows)+'\n')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('root',type=Path);p.add_argument('run');p.add_argument('--split');p.add_argument('--blind-with')
    a=p.parse_args();gallery(a.root,a.run,a.split)
    if a.blind_with: blind(a.root,a.blind_with,a.run)
