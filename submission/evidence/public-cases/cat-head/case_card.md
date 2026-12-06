# cat-head 运行前记录

锁定于 2026-12-05T17:28:05+08:00。用途为开发展示。reference_author 为 AI 提议参考，待用户确认。review_status 为未确认，独立评价待填。

猫卧在白色台阶，身躯横贯画面，想突出右侧的双耳、表情和下巴，允许舍去尾巴、前爪与左侧墙面。

- 来源为 Alvesgaspar，CC BY-SA 3.0。[原页](https://commons.wikimedia.org/wiki/File:Cat_August_2010-4.jpg) · [许可](https://creativecommons.org/licenses/by-sa/3.0/)
- 可核实源文件 `tools/cloud_eval/fixtures/round3/test-images/animal_cat.jpg`，尺寸 (3640, 2226)，SHA-256 `2743ac102aca5d2aec6870e1a127041d97d1fd5b0be0900e58ec9e179f33a442`。取得时间：既有归档，本轮未重下；历史下载时刻未记录。
- 端侧静态回放文件 `artifacts/report-revision-20261205/inputs/cat-head.jpg`，尺寸 (1280, 783)，SHA-256 `35800185a24dd30d6c61db44e145deea915013539dc81fa688a1aa24daaf821d`。保持显示方向与纵横比。山湖的可核文件为既有回放 JPEG，上游相机全尺寸原件未在此批使用。
- 脚本提供 ROI [0.617, 0.204, 0.81, 0.553]，类型 part。所有框按转正显示、左上原点、右下为正，顺序为 left/top/right/bottom。意图文字与参考目标供评判；引擎接收 ROI、类别及局部标志。
- AI 参考框 [0.36, 0.06, 0.98, 0.68]。保持原画幅，边界可移动 0.06；主体标注完整，脸部相对原取景放大。
- AI 风格目标：原色或暖调柔和 0.385；观察白墙是否偏黄。
- 同图同裁框比较色彩，同配方比较取景；参考倍率 1×，范围 1–3×。短边预算取本次回放 JPEG 的短边；另存长边 480 的模型输入。记录推荐、拒绝和导出。真实镜头倍率回执无此项。
- 允许保留原色和拒绝不合法框。真人改选与评价在运行后另记。

## 实际运行与视觉复核

| 项目 | 端侧 | 默认云端 |
| --- | --- | --- |
| 输入 | 静态选区，参考帧 3，长边 480；实际图 [480, 294] | 同图、同框与范围；方案 `bae6139373e64611a3e6b07638304a7d` |
| 候选与约束 | 合法框 11，裁图 NIMA 9 个，NIMA 输入 224×224；原生试片 [224, 137]，其中 9 张复评 | 构图候选 6，实际备选试片 5 张，按候选编号选片 |
| 推荐框及倍率 | LTRB [0.27577, 0.14629, 0.88927, 0.75979]，1.630× | 源图整数像素 LTRB [0, 0, 1280, 783]，1.000× |
| 实际首选 | soft_film，0.800 | CLEAR，0.700 |
| 导出尺寸 | 785×480 | 1280×783 |

- 端侧 [请求、筛选与分数](../../../../artifacts/report-revision-20261205/after/cat-head/response.json)、[最终复核](../../../../artifacts/report-revision-20261205/after/cat-head/result.json)、[实际 JPEG](../../../../artifacts/report-revision-20261205/after/cat-head/chosen.jpg)，SHA-256 `24e5330f62fa9a679f7aa8eba7804090b5ba359303cc9ff72320b4643da03f4a`。
- 云端 [规划及逐框记录](../../../../artifacts/report-revision-20261205/cloud/B/plan/cat-head.json)、[实际选片及原因码](../../../../artifacts/report-revision-20261205/cloud/B/filters/cat-head.json)、[原生导出](../../../../artifacts/report-revision-20261205/cloud/B/final/cat-head/photo.jpg)，SHA-256 `0168b2c19d153954b8a87da48e0ae15de84103c3a9cc90e52e4e01b5dd2a38c5`。
- 用户手动改选：无。真人评价：待评，0 票。AI 诊断：端侧保住双耳和下巴，脸部相对放大；裁框偏左于参考提议，仍纳入较多前肢。云端保留整猫，未突出局部意图。
- 实际 APK、SDK 与服务见 [基线清单](../../../../artifacts/report-revision-20261205/baseline.json)。像素预算按静态输入短边 783 折算；回放没有物理镜头确认值。四格的列使用同一最终配方，不独立重选。其余三个诊断 JPEG 路径与指纹已列入 [逐例清单](../case_manifest.json)。
- [逐候选裁图、源像素边界及尺寸](../../../../artifacts/report-revision-20261205/candidate-materials/cat-head/geometry.json)，为制图按实际坐标从展示输入复裁；NIMA 送评尺寸另列。
