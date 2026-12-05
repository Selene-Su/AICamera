"""Index the reproducible experiment, including unselected crops, rejections and withheld cases."""
import argparse
from collections import Counter
from html import escape
from pathlib import Path
from statistics import median
from tools.core_eval.gallery import load, read, write, rect, box, sheet

def main(root):
    import csv
    versions=['trace','r2','final'];cases=read(root/'inputs/manifest.json');records=[];cloud=[]
    rows=[]
    for c in cases:
        key=c['id']
        for ver in versions:
            p=root/ver/'android'/key; t=read(p/'response.json')['decisionTrace'];o=read(p/'result.json')
            fixed=read(p/'fixed/response.json')['decisionTrace']['styles'][0]; a=t['framing'][0]
            w,h=load(root/'inputs'/(key+'.jpg')).size
            records.append(dict(id=key,split=c['split'],version=ver,zoom=o['zoom'],crop=o['crop'],style=o['recipe']['look_id'],
                strength=o['recipe']['strength'],fixed_style=read(p/'fixed/result.json')['recipe']['look_id'],
                legacy_image_matches=(p/'chosen.jpg').read_bytes()==(root/'baseline/android'/key/'chosen.jpg').read_bytes(),
                gaic=len(a['rows']),nima_crops=sum(r['result'] is not None for r in a['rows']),gaic_ms=round(a['gaicMs'],1),
                nima_crop_ms=round(a['nimaMs'],1),fixed_styles=len(fixed['rows']),fixed_nima=sum(r.get('stage','measured')=='measured' for r in fixed['rows']),
                fixed_nima_ms=round(fixed['nimaMs'],1),style_stage=dict(Counter(r.get('stage','measured') for r in fixed['rows'])),
                declined=dict(Counter(r['reason'] for r in t.get('rejected',[]))),capture_short_px=round(min(w,h)/o['zoom'],2),
                status=t['status'][0],verified=o['verified']))
        for ver in ['baseline','r2','final']:
            p=root/ver/'cloud/B';plan=read(p/'plan'/(key+'.json'))
            f=p/'filters'/(key+'.json');choices=read(f) if f.is_file() else {}
            trials=p/'trials'/key/'options.json'; opts=read(trials) if trials.is_file() else []
            cloud.append(dict(id=key,version=ver,decision=plan.get('reason_code'),gaic=None,zoom=plan.get('target_zoom'),
                capture_short_px=round(min(w,h)/plan['target_zoom'],2) if plan.get('target_zoom') else None,
                crop_count=len(plan.get('candidates',[])),proofs=len(opts),styles=len({i['filter_id'] for i in opts}-{'NATURAL'}),
                style=[i['filter_id'] for i in choices.get('selected',[])],filter_status=choices.get('reason_code'),
                refused=choices.get('rejected_trials',{}),plan_ms=plan.get('metrics',{}).get('elapsed_ms'),filter_ms=choices.get('metrics',{}).get('elapsed_ms')))
        links=[]
        for v in versions:
            links.append(' '.join(f'<a href="{v}/sheets/{key}-{name}.jpg">{label}</a>' for name,label in [('crops','裁框及排名'),('fixed-styles','固定构图试色'),('selected-styles','获选裁图试色')])+f' <a href="{v}/android/{key}/response.json">记录</a>')
        for v in ['baseline','final']:
            links.append(f'<a href="{v}/cloud/sheets/{key}-cloud-crops.jpg">云端候选</a> <a href="{v}/cloud/sheets/{key}-cloud-styles.jpg">原生试片</a> <a href="{v}/cloud/B/plan/{key}.json">规划</a>')
        rows.append('<tr><td>'+f'<a href="cases/{key}.html">{escape(c["intent"])}</a><br>'+key+' · '+c['split']+'</td>'+''.join('<td>'+s+'</td>' for s in links)+f'<td><a href="blind/{key}.jpg">端侧</a> · <a href="blind/cloud-{key}.jpg">云端</a> · <a href="final/sheets/{key}-ablation.jpg">排序消融</a></td></tr>')
    write(root/'device-summary.json',records);write(root/'cloud-summary.json',cloud)
    with (root/'metrics.csv').open('w') as s:
        w=csv.DictWriter(s,fieldnames=records[0]);w.writeheader();w.writerows(records)
    html='''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>构图与滤镜固定图实验</title><style>body{font:16px/1.55 system-ui;margin:3%;color:#172636}table{border-collapse:collapse;width:100%}th,td{padding:.65em;border:1px solid #becbd0;text-align:left}a{color:#155b91}</style><h1>构图与滤镜固定图实验</h1><p>同一输入使用固定点选框，原图见素材清单。构图图中 G 是 GAIC 原始读数，N 是 NIMA，S 是最终排序分。被淘汰的候选保留原因。滤镜页每格使用 Android 渲染的像素，星号为采用配方。云端选片记录含候选编号和模型给出的画面依据。</p><p><a href="inputs/manifest.json">素材与拍摄意图</a> · <a href="asset-inventory.json">模型与 LUT 清单</a> · <a href="inputs/CREDITS.md">素材署名</a> · <a href="metrics.csv">端侧逐图数据</a> · <a href="geometry-quality.csv">选区保留及占比</a> · <a href="fixed-colour-change.csv">固定视野颜色差</a> · <a href="cloud-summary.json">云端逐图数据</a> · <a href="final/ablation.json">同候选消融</a> · <a href="final/desktop-parity.json">桌面重放</a> · <a href="verified/decision-equivalence.json">交付 APK 成片复核</a> · <a href="blind/votes.csv">独立评分表</a></p><table><tr><th>样例</th><th>冻结版决策</th><th>第二轮</th><th>最终版</th><th>旧云端</th><th>新云端</th><th>匿名对照</th></tr>'''
    (root/'index.html').write_text(html+'\n'.join(rows)+'</table></html>')
    for v in versions:
        data=[r for r in records if r['version']==v]
        print(v, 'GAIC',sum(r['gaic'] for r in data),'NIMA crop',sum(r['nima_crops'] for r in data),'style NIMA',sum(r['fixed_nima'] for r in data),'median style ms',median(r['fixed_nima_ms'] for r in data))
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('root',type=Path);main(p.parse_args().root)
