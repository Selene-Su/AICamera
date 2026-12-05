"""Render the actual device outputs used in the report. Never run a filter on the host."""
import argparse
from pathlib import Path
from PIL import Image, ImageDraw, ImageOps
from tools.core_eval.gallery import box, font, load, panel, read


def montage(rows, path):
    width, height = 380, 266
    image = Image.new('RGB', (3 * width, len(rows) * (height + 42)), '#f3f5f5')
    draw = ImageDraw.Draw(image)
    for y, cells in enumerate(rows):
        for x, (photo, label) in enumerate(cells):
            small = ImageOps.contain(photo, (width - 10, height - 6))
            top = y * (height + 42)
            image.paste(small, (x * width + (width - small.width) // 2, top + (height - small.height) // 2))
            draw.text((x * width + 10, top + height + 5), label, fill='#103745', font=font(21))
    image.save(path, quality=94, subsampling=0)


def render(root, dest):
    dest.mkdir(parents=True, exist_ok=True)
    cases = {r['id']: r for r in read(root / 'inputs/manifest.json')}
    def pic(key, version):
        return load(root / version / 'android' / key / 'chosen.jpg')
    def ref(key):
        photo = load(root / 'inputs' / (key + '.jpg'))
        panel(photo, '#df196b', cases[key]['subject_box'], 7)
        return photo
    def cloud(key, version):
        return load(root / version / 'cloud/B/final' / key / 'photo.jpg')
    montage([
        [(ref('cat-head'), 'Selected region'), (pic('cat-head','r2'), 'Device, first revision | 1.00x'),
         (pic('cat-head','final'), 'Device, final | 1.63x')],
        [(ref('cat-head'), 'Selected region'), (cloud('cat-head','baseline'), 'Cloud, baseline | 2.50x'),
         (cloud('cat-head','final'), 'Cloud, final | 1.63x')],
    ], dest / 'core-crop.jpg')
    montage([
        [(ref('architecture'), 'Washington Monument'), (pic('architecture','baseline'), 'Baseline | vivid 0.396'),
         (pic('architecture','final'), 'Final | original')],
        [(ref('similar_objects'), 'Selected apple'), (pic('similar_objects','baseline'), 'Baseline | vivid 0.720'),
         (pic('similar_objects','final'), 'Final | original')],
        [(ref('moraine-lake'), 'Moraine Lake'), (pic('moraine-lake','baseline'), 'Baseline | vivid 0.396'),
         (pic('moraine-lake','final'), 'Final | original')],
    ], dest / 'core-looks.jpg')
    ablated = read(root / 'final/ablation.json')
    for a in ablated:
        key = a['id']
        photo = load(root / 'inputs' / (key+'.jpg'))
        tiles=[(ref(key),'Selection')]
        for field,title in [('rule','Framing prior'),('gaic','GAIC only'),('nima','NIMA only'),('frozen_selector','Frozen selector'),('final','Final selector')]:
            c=a[field]
            if isinstance(c,dict):
                c=(c['x'],c['y'],c['x']+c['width'],c['y']+c['height'])
            tiles.append((photo.crop(box(photo,c)),title))
        montage([tiles[:3],tiles[3:]],root / 'final/sheets' / (key+'-ablation.jpg'))

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('root',type=Path);p.add_argument('dest',type=Path)
    a=p.parse_args();render(a.root,a.dest)
