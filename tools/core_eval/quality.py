"""Summarize selected-region coverage and the actual pixel changes for fixed-view Android proofs."""
import argparse
import csv
from pathlib import Path
from PIL import ImageChops, ImageStat
from tools.core_eval.gallery import load, read


def coverage(crop, region):
    left,top,right,bottom=region
    w=max(0,min(right,crop[2])-max(left,crop[0]))
    h=max(0,min(bottom,crop[3])-max(top,crop[1]))
    return w*h/((right-left)*(bottom-top))


def write_table(path, rows):
    with path.open('w',newline='') as f:
        w=csv.DictWriter(f,fieldnames=rows[0].keys());w.writeheader();w.writerows(rows)


def run(root):
    geometry,colors=[],[]
    for case in read(root/'inputs/manifest.json'):
        key=case['id'];left,top,right,bottom=case['subject_box']
        for version in ('trace','r2','final'):
            folder=root/version/'android'/key
            for lane in ('device','cloud'):
                if lane=='device': crop=read(folder/'result.json')['crop']
                else:
                    cloud_version='baseline' if version=='trace' else version
                    crop=read(root/cloud_version/'cloud/B/plan'/(key+'.json'))['crop_rect']
                width,height=crop[2]-crop[0],crop[3]-crop[1]
                geometry.append(dict(case=key,version=version,lane=lane,
                    least_required_coverage=round(min(coverage(crop,b) for b in case['required_regions'].values()),5),
                    selected_width_fraction=round((right-left)/width,5),selected_height_fraction=round((bottom-top)/height,5),
                    selected_min_edge_fraction=round(min((left-crop[0])/width,(crop[2]-right)/width,(top-crop[1])/height,(crop[3]-bottom)/height),5)))
            fixed=folder/'fixed';recipe=read(fixed/'result.json')['recipe']
            rows=read(fixed/'response.json')['decisionTrace']['styles'][0]['rows']
            i=next(i for i,row in enumerate(rows) if row['recipe']==recipe)
            source=load(fixed/'trial-0.png');winner=load(fixed/f'trial-{i}.png')
            delta=ImageStat.Stat(ImageChops.difference(source,winner)).mean
            colors.append(dict(case=key,version=version,look=recipe['look_id'],strength=round(recipe['strength'],3),
                               mean_abs_rgb_8bit=round(sum(delta)/3,3),native_samples=source.width*source.height))
    write_table(root/'geometry-quality.csv',geometry);write_table(root/'fixed-colour-change.csv',colors)

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('root',type=Path);run(p.parse_args().root)
