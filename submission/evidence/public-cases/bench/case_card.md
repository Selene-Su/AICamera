# bench 运行前记录

锁定于 2026-12-05T17:28:05+08:00。用途为开发展示。reference_author 为 AI 提议参考，待用户确认。review_status 为未确认，独立评价待填。

石凳沿对角线连接两端雕像，右端底座已抵下边。保住两端、座面和接地关系，可少取上方草地，不能再截右下端。

- 来源为 Anna Frodesiak，CC0 1.0。[原页](https://commons.wikimedia.org/wiki/File:Park_bench_in_Qionghai_-_01.JPG) · [许可](https://creativecommons.org/publicdomain/zero/1.0/)
- 可核实源文件 `artifacts/report-revision-20261205/originals/bench.jpg`，尺寸 (3648, 2736)，SHA-256 `97898d2e7158bee052c31e2d7a36c35b0873cb6cf73c45d508066441fd61be0b`。取得时间：2026-12-05T17:26:38+08:00。
- 端侧静态回放文件 `artifacts/report-revision-20261205/inputs/bench.jpg`，尺寸 (1600, 1200)，SHA-256 `757dcf65f54bb4c091c466515c5dce8fdf3a760b11a47388f121e6cfe8e0d0c0`。保持显示方向与纵横比。山湖的可核文件为既有回放 JPEG，上游相机全尺寸原件未在此批使用。
- 脚本提供 ROI [0.079, 0.075, 0.89, 1.0]，类型 whole。所有框按转正显示、左上原点、右下为正，顺序为 left/top/right/bottom。意图文字与参考目标供评判；引擎接收 ROI、类别及局部标志。
- AI 参考框 [0, 0, 1, 1]。原图优先；上、左和右各最多让出 0.03，下边不再收。
- AI 风格目标：原色或暖调柔和 0.385；石材浅灰应保持可辨。
- 同图同裁框比较色彩，同配方比较取景；参考倍率 1×，范围 1–3×。短边预算取本次回放 JPEG 的短边；另存长边 480 的模型输入。记录推荐、拒绝和导出。真实镜头倍率回执无此项。
- 允许保留原色和拒绝不合法框。真人改选与评价在运行后另记。

## 实际运行与视觉复核

| 项目 | 端侧 | 默认云端 |
| --- | --- | --- |
| 输入 | 静态选区，参考帧 2，长边 480；实际图 [480, 360] | 同图、同框与范围；方案 `7c8956d8579d4339a982418929641ebe` |
| 候选与约束 | 合法框 1，裁图 NIMA 1 个，NIMA 输入 224×224；原生试片 [224, 168]，其中 9 张复评 | 构图候选 2，实际备选试片 5 张，按候选编号选片 |
| 推荐框及倍率 | LTRB [0, 0, 1, 1]，1.000× | 源图整数像素 LTRB [0, 0, 1600, 1200]，1.000× |
| 实际首选 | mono_classic，0.550 | CLEAR，0.700 |
| 导出尺寸 | 1600×1200 | 1600×1200 |

- 端侧 [请求、筛选与分数](../../../../artifacts/report-revision-20261205/after/bench/response.json)、[最终复核](../../../../artifacts/report-revision-20261205/after/bench/result.json)、[实际 JPEG](../../../../artifacts/report-revision-20261205/after/bench/chosen.jpg)，SHA-256 `0aff7ce4d13175b62e56e735646396d6839cd323df18af7f1d98a55c8609a1c3`。
- 云端 [规划及逐框记录](../../../../artifacts/report-revision-20261205/cloud/B/plan/bench.json)、[实际选片及原因码](../../../../artifacts/report-revision-20261205/cloud/B/filters/bench.json)、[原生导出](../../../../artifacts/report-revision-20261205/cloud/B/final/bench/photo.jpg)，SHA-256 `cba46e9f05c08b57d0f5919f3e9b87df8703544d099c17eaedc79d2fc25b1273`。
- 用户手动改选：无。真人评价：待评，0 票。AI 诊断：两端均保留座面和石雕。端侧半强度黑白明显削弱地砖与草地颜色，与本例自然色目标有分歧。云端清透保留环境色。
- 实际 APK、SDK 与服务见 [基线清单](../../../../artifacts/report-revision-20261205/baseline.json)。像素预算按静态输入短边 1200 折算；回放没有物理镜头确认值。四格的列使用同一最终配方，不独立重选。其余三个诊断 JPEG 路径与指纹已列入 [逐例清单](../case_manifest.json)。
- [逐候选裁图、源像素边界及尺寸](../../../../artifacts/report-revision-20261205/candidate-materials/bench/geometry.json)，为制图按实际坐标从展示输入复裁；NIMA 送评尺寸另列。
