# moraine-lake 运行前记录

锁定于 2026-12-05T17:28:05+08:00。用途为开发展示。reference_author 为 AI 提议参考，待用户确认。review_status 为未确认，独立评价待填。

雪峰、林线及倒影构成上下呼应，倒影已抵下边。保住山峰与镜像，允许保留全图。

- 来源为 Gorgo，Public domain。[原页](https://commons.wikimedia.org/wiki/File:Moraine_Lake_17092005.jpg) · [许可](https://commons.wikimedia.org/wiki/File:Moraine_Lake_17092005.jpg)
- 可核实源文件 `artifacts/core-decisions/inputs/moraine-lake.jpg`，尺寸 (1280, 960)，SHA-256 `e2e135a3908d0c74d0571fb5aed988a77609ea0c2645bfefe77ec9a819efe5f1`。取得时间：既有归档，本轮未重下；历史下载时刻未记录。
- 端侧静态回放文件 `artifacts/report-revision-20261205/inputs/moraine-lake.jpg`，尺寸 (1280, 960)，SHA-256 `e2e135a3908d0c74d0571fb5aed988a77609ea0c2645bfefe77ec9a819efe5f1`。保持显示方向与纵横比。山湖的可核文件为既有回放 JPEG，上游相机全尺寸原件未在此批使用。
- 脚本提供 ROI [0.01, 0.11, 0.78, 0.54]，类型 whole。所有框按转正显示、左上原点、右下为正，顺序为 left/top/right/bottom。意图文字与参考目标供评判；引擎接收 ROI、类别及局部标志。
- AI 参考框 [0, 0, 1, 1]。上下各最多让出 0.015，拒绝显著削弱倒影的收紧。
- AI 风格目标：保留原色，比较鲜明风景 0.396 与 0.720，观察水色与雪面细节。
- 同图同裁框比较色彩，同配方比较取景；参考倍率 1×，范围 1–3×。短边预算取本次回放 JPEG 的短边；另存长边 480 的模型输入。记录推荐、拒绝和导出。真实镜头倍率回执无此项。
- 允许保留原色和拒绝不合法框。真人改选与评价在运行后另记。

## 实际运行与视觉复核

| 项目 | 端侧 | 默认云端 |
| --- | --- | --- |
| 输入 | 静态选区，参考帧 4，长边 480；实际图 [480, 360] | 同图、同框与范围；方案 `c9ecafe026484b0996580ecb234ce57d` |
| 候选与约束 | 合法框 1，裁图 NIMA 1 个，NIMA 输入 224×224；原生试片 [224, 168]，其中 9 张复评 | 构图候选 5，实际备选试片 5 张，按候选编号选片 |
| 推荐框及倍率 | LTRB [0, 0, 1, 1]，1.000× | 源图整数像素 LTRB [13, 14, 1057, 798]，1.225× |
| 实际首选 | vivid_landscape，0.396 | WARM_LIGHT，0.650 |
| 导出尺寸 | 1280×960 | 1044×784 |

- 端侧 [请求、筛选与分数](../../../../artifacts/report-revision-20261205/after/moraine-lake/response.json)、[最终复核](../../../../artifacts/report-revision-20261205/after/moraine-lake/result.json)、[实际 JPEG](../../../../artifacts/report-revision-20261205/after/moraine-lake/chosen.jpg)，SHA-256 `81e15b911efc7cabe51bc9ce698b34e3e948137d251682445b9b2f2cc4ce83c0`。
- 云端 [规划及逐框记录](../../../../artifacts/report-revision-20261205/cloud/B/plan/moraine-lake.json)、[实际选片及原因码](../../../../artifacts/report-revision-20261205/cloud/B/filters/moraine-lake.json)、[原生导出](../../../../artifacts/report-revision-20261205/cloud/B/final/moraine-lake/photo.jpg)，SHA-256 `d185b7cc68a51268729820688cac399b23db38a67ebe49b42f3f674598c58d14`。
- 用户手动改选：无。真人评价：待评，0 票。AI 诊断：端侧全幅保留倒影，轻档鲜明较原色增强蓝绿。云端暖调裁片的下边界为 798/960，减少了倒影，与原先保留范围有距离。
- 实际 APK、SDK 与服务见 [基线清单](../../../../artifacts/report-revision-20261205/baseline.json)。像素预算按静态输入短边 960 折算；回放没有物理镜头确认值。四格的列使用同一最终配方，不独立重选。其余三个诊断 JPEG 路径与指纹已列入 [逐例清单](../case_manifest.json)。
- [逐候选裁图、源像素边界及尺寸](../../../../artifacts/report-revision-20261205/candidate-materials/moraine-lake/geometry.json)，为制图按实际坐标从展示输入复裁；NIMA 送评尺寸另列。
