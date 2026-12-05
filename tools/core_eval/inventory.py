"""Verify packaged model/LUT hashes, cross-reference per-asset metadata and credit all input images."""
import argparse
import hashlib
import json
from tools.cloud_eval.round3_compare import PUBLIC
from pathlib import Path

SDK = Path('modules/camera-b-sdk')
def read(p):
    return json.loads(p.read_text())
def digest(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()

def audit(root):
    manifest = read(SDK / 'ASSETS.json')
    catalog = SDK / 'src/color/library/assets'
    records = {r['id']: r for f in ['manifest.json','gpuimage.json'] for r in read(catalog / f)}
    for r in manifest['luts']:
        assert digest(SDK / r['file']) == r['sha256']
        assert (SDK / r['licenseFile']).is_file()
        info = records[r['id']]
        r.update({k:info.get(k) for k in ['name','category','description','recommendedScenes','supportedColorSpaces','defaultIntensity','assetFormat']})
    for key,r in manifest['models'].items():
        assert digest(SDK / 'assets/photo-models' / (key+'.onnx')) == r['sha256']
        assert (SDK / r['repositoryLicense']).is_file()
    manifest['android_catalog'] = distinct = read(root / 'final/android/still_life/variants.json')
    assert len({r['recipe']['look_id'] for r in distinct}) == 7
    (root/'asset-inventory.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n')
    imgdir = root/'inputs'
    sources = {row['id']: row for row in read(PUBLIC / 'manifest.json')['images']}
    credits=['# 固定输入的来源与授权','','所有裁框、试色和缩略图由项目在相应原图上生成。猫图和市政厅衍生图沿用原图的署名及相同方式共享许可。','']
    for r in read(imgdir/'manifest.json'):
        assert digest(imgdir/(r['id']+'.jpg'))==r['sha256']
        src=sources[r['source_id']] if 'source_id' in r else r
        credits.append(f"- {r['id']} · {src['author']} · {src['license']}。[来源原页]({src.get('source_page') or src.get('source')})")
    (imgdir/'CREDITS.md').write_text('\n'.join(credits)+'\n')

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('root',type=Path);audit(p.parse_args().root)
