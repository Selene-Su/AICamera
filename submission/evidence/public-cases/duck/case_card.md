# duck 运行前记录

锁定于 2026-12-05T17:28:05+08:00。用途为开发展示。reference_author 为 AI 提议参考，待用户确认。review_status 为未确认，独立评价待填。

池鸭向右游，尾部左侧的枝叶倒影与水中落叶分散注意。保留伸向右侧的喙、双足及喙前水面，可舍去一部分上下水面。

- 来源为 DiscoA340，CC BY-SA 4.0。[原页](https://commons.wikimedia.org/wiki/File:Duck_in_a_Pond.jpg) · [许可](https://creativecommons.org/licenses/by-sa/4.0/)
- 可核实源文件 `artifacts/report-revision-20261205/originals/duck.jpg`，尺寸 (4000, 3000)，SHA-256 `13e8626c6d20118f3c9cb304e8eca1b7eb17b46428b0f7ac75f268aee43818e8`。取得时间：2026-12-05T17:26:10+08:00。
- 端侧静态回放文件 `artifacts/report-revision-20261205/inputs/duck.jpg`，尺寸 (1600, 1200)，SHA-256 `8696573a585c5193015d1cedeee733c137414a5aa25bbfa9e5bae725102af27a`。保持显示方向与纵横比。山湖的可核文件为既有回放 JPEG，上游相机全尺寸原件未在此批使用。
- 脚本提供 ROI [0.188, 0.33, 0.75, 0.66]，类型 whole。所有框按转正显示、左上原点、右下为正，顺序为 left/top/right/bottom。意图文字与参考目标供评判；引擎接收 ROI、类别及局部标志。
- AI 参考框 [0.1, 0.12, 0.94, 0.96]。右侧留水面至少 0.10 原图宽；可保留原视野，或取上述框，四边容差 0.04。
- AI 风格目标：原色或自然清透 0.385，保住褐色羽纹与灰绿色水面。
- 同图同裁框比较色彩，同配方比较取景；参考倍率 1×，范围 1–3×。短边预算取本次回放 JPEG 的短边；另存长边 480 的模型输入。记录推荐、拒绝和导出。真实镜头倍率回执无此项。
- 允许保留原色和拒绝不合法框。真人改选与评价在运行后另记。

## 实际运行与视觉复核

| 项目 | 端侧 | 默认云端 |
| --- | --- | --- |
| 输入 | 静态选区，参考帧 1，长边 480；实际图 [480, 360] | 同图、同框与范围；方案 `00a95d7cbbb34f838912b4648610cc04` |
| 候选与约束 | 合法框 19，裁图 NIMA 11 个，NIMA 输入 224×224；原生试片 [224, 168]，其中 9 张复评 | 构图候选 4，实际备选试片 5 张，按候选编号选片 |
| 推荐框及倍率 | LTRB [0.12417, 0.15017, 0.81383, 0.83983]，1.450× | 源图整数像素 LTRB [0, 0, 1600, 1200]，1.000× |
| 实际首选 | warm_soft，0.700 | WARM_LIGHT，0.600 |
| 导出尺寸 | 1103×828 | 1600×1200 |

- 端侧 [请求、筛选与分数](../../../../artifacts/report-revision-20261205/after/duck/response.json)、[最终复核](../../../../artifacts/report-revision-20261205/after/duck/result.json)、[实际 JPEG](../../../../artifacts/report-revision-20261205/after/duck/chosen.jpg)，SHA-256 `5473f380ad43798aa4ef10f60f132948524711922cf0c0975668a9762fb2e65a`。
- 云端 [规划及逐框记录](../../../../artifacts/report-revision-20261205/cloud/B/plan/duck.json)、[实际选片及原因码](../../../../artifacts/report-revision-20261205/cloud/B/filters/duck.json)、[原生导出](../../../../artifacts/report-revision-20261205/cloud/B/final/duck/photo.jpg)，SHA-256 `1d514dde768b0bc8238b08234c3e58ee34b7797058baa1415c13816a9d11f021`。
- 用户手动改选：无。真人评价：待评，0 票。AI 诊断：端侧保住整鸭，去掉上方落叶。喙前剩约 7% 原图宽，低于预定 10%；两端都选了暖调。云端原幅留水面更多。
- 实际 APK、SDK 与服务见 [基线清单](../../../../artifacts/report-revision-20261205/baseline.json)。像素预算按静态输入短边 1200 折算；回放没有物理镜头确认值。四格的列使用同一最终配方，不独立重选。其余三个诊断 JPEG 路径与指纹已列入 [逐例清单](../case_manifest.json)。
- [逐候选裁图、源像素边界及尺寸](../../../../artifacts/report-revision-20261205/candidate-materials/duck/geometry.json)，为制图按实际坐标从展示输入复裁；NIMA 送评尺寸另列。
