"""Write per-case views with the complete model shortlist, scores and final Android verification."""
from html import escape
from pathlib import Path
import argparse
from tools.core_eval.gallery import read

STYLE = '<style>body{font:16px/1.55 system-ui;color:#132b35;max-width:1120px;margin:2rem auto;padding:0 1rem}table{border-collapse:collapse;width:100%}th,td{border-bottom:1px solid #ccd4d5;padding:.4rem;text-align:left}img{max-width:100%;height:auto}details{margin:.65rem 0}a{color:#225a73}</style>'
def value(x):
    if x is None: return '—'
    return escape(f'{x:.3f}' if isinstance(x,float) else str(x))
def table(labels,records):
    head='<tr>'+''.join('<th>'+value(k)+'</th>' for k in labels)+'</tr>'
    rows=['<tr>'+''.join('<td>'+value(v)+'</td>' for v in row)+'</tr>' for row in records]
    return '<table>'+head+''.join(rows)+'</table>'
def render(root):
    dest=root/'cases';dest.mkdir(exist_ok=True)
    for case in read(root/'inputs/manifest.json'):
        k=case['id'];doc=['<!doctype html><html lang="zh-CN"><meta charset="utf-8">'+STYLE+'<title>'+k+'</title>',
            '<a href="../index.html">全部实验</a><h1>'+escape(case['intent'])+'</h1>',
            f"<p>{k} · {case['split']} · 点选 {case['scope']} · 归一化主体范围 {case['subject_box']}</p>"]
        for rnd,name in [('trace','冻结版（带观测）'),('r2','第一次算法迭代'),('final','第二次算法迭代')]:
            d=root/rnd/'android'/k
            trace=read(d/'response.json')['decisionTrace'];fr=trace['framing'][0];o=read(d/'result.json')
            doc += [f'<h2>{name} · 端侧</h2><p>实际导出 {o["zoom"]:.2f}×，配方 {value(o["recipe"]["look_id"])}，强度 {o["recipe"]["strength"]:.3f}。</p>',
                    f'<details><summary>构图生成、淘汰与分数</summary><img src="../{rnd}/sheets/{k}-crops.jpg" alt="构图候选">']
            doc.append(table(['候选','倍率','规则','GAIC','归一化 GAIC','融合先验','NIMA','最终分','复评名次'],
                [(r['id'],r['zoom'],r['rule'],r['gaic'],r['normalizedGaic'],r['prior'],(r['result'] or {}).get('aesthetic'),(r['result'] or {}).get('score'),(r['result'] or {}).get('rank')) for r in fr['rows']]))
            doc.append(table(['淘汰原因','倍率','位置（若生成）'],[(r['reason'],r['zoom'],r.get('crop')) for r in trace.get('rejected',[])]));doc.append('</details>')
            for sub,label in [('', '获选构图'),('fixed','固定原取景')]:
                dr=d/sub; t=read(dr/'response.json')['decisionTrace']['styles'][0]['rows'];out=read(dr/'result.json')
                path='fixed' if sub else 'selected'
                measured=lambda row:row.get('nima',row.get('score'))
                ordered=sorted([i for i,row in enumerate(t) if measured(row) is not None],key=lambda i:measured(t[i]),reverse=True)
                doc+=[f'<details><summary>{label}的全部颜色试片、原始美学分与实际选择</summary><img src="../{rnd}/sheets/{k}-{path}-styles.jpg" alt="实际原生试片">']
                doc.append(table(['风格','强度','筛选阶段','质量','风险','肤色风险','新增高光剪切','新增暗部剪切','中性色偏','NIMA','NIMA 名次'],
                    [(r['recipe']['look_id'],r['recipe']['strength'],r.get('stage','measured'),r['quality'],r.get('risk'),r.get('skin'),r.get('highlight'),r.get('shadow'),r.get('neutralCast'),measured(r),ordered.index(i)+1 if i in ordered else None) for i,r in enumerate(t)]))
                doc.append('<p>原生复核后保留的预设（首项为默认选择） '+value(' / '.join(out['verified']))+'</p></details>')
        doc+=['<h2>云端顺序路径</h2>']
        for rnd,label in [('baseline','冻结版'),('r2','中间探索，开启场景几何'),('final','最终版')]:
            d=root/rnd/'cloud/B';plan=read(d/'plan'/(k+'.json'));f=read(d/'filters'/(k+'.json'))
            doc.append('<details><summary>'+label+' · '+value(plan['reason_code'])+' · '+value(f['reason_code'])+'</summary>')
            doc+=[f'<img src="../{rnd}/cloud/sheets/{k}-cloud-crops.jpg" alt="实际候选裁图"><p>构图理由 {value(plan.get("reason"))}</p>',
                f'<img src="../{rnd}/cloud/sheets/{k}-cloud-styles.jpg" alt="安卓送审试色">']
            doc.append(table(['获选试片','风格','强度','模型的画面依据'],[(s['candidate_id'],s['filter_id'],s['strength'],s.get('reason')) for s in f['selected']]))
            doc.append(f'<p><a href="../{rnd}/cloud/B/plan/{k}.json">全部构图记录</a> · <a href="../{rnd}/cloud/B/filters/{k}.json">匿名映射、拒绝原因与实际调用数</a></p></details>')
        (dest/(k+'.html')).write_text(''.join(doc)+'</html>')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('root',type=Path);render(p.parse_args().root)
