# 跟踪评测照片

六张 JPEG 均为从 Wikimedia Commons 下载的实拍原图，当前目录保留原始字节。来源、摄影者、原图尺寸、许可链接和 SHA-256 见 [素材清单](manifest.json)。派生帧仅作评测，按各图片的来源和许可保留署名。

| 评测序列 | 照片及署名 | 许可 |
| --- | --- | --- |
| 自然风景平移 | [Joshua tree at Joshua Tree National Park](https://commons.wikimedia.org/wiki/File:Joshua_tree_at_Joshua_Tree_National_Park.jpg)，Ciar | [作者放弃版权](https://commons.wikimedia.org/wiki/Template:PD-self) |
| 建筑缩放与抖动 | [Washington Monument WAMO 1390](https://commons.wikimedia.org/wiki/File:Washington_Monument_WAMO_1390.jpg)，National Park Service Digital Image Archives | [美国公有领域](https://commons.wikimedia.org/wiki/Template:PD-USGov-NPS) |
| 人物静止 | [Astronaut Jessica Watkins poses for an official portrait in a blue flight suit](https://commons.wikimedia.org/wiki/File:Astronaut_Jessica_Watkins_poses_for_an_official_portrait_in_a_blue_flight_suit_(jsc2026e035015_alt).jpg)，NASA Johnson Space Center / Bill Stafford | [美国公有领域](https://commons.wikimedia.org/wiki/Template:PD-NASA) |
| 静物遮挡 | [Coffee and white saucer](https://commons.wikimedia.org/wiki/File:Coffee_and_white_saucer.jpg)，Douglas Perkins | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) |
| 低纹理抖动 | [Calm seascape with blue sky background](https://commons.wikimedia.org/wiki/File:Calm_seascape_with_blue_sky_background.jpg)，jurek d.（Jerzy Durczak） | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| 同类物体干扰与出画返回 | [Two apples](https://commons.wikimedia.org/wiki/File:Two_apples_(29234068141).jpg)，freestocks.org | [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) |

从仓库根目录运行以下命令。依赖版本见 [requirements.txt](../requirements.txt)。

```bash
python3 tools/tracking_eval/fixtures.py --profile standard --output /tmp/aicamera-track-fixtures
python3 tools/tracking_eval/fixtures.py --profile camera --output /tmp/aicamera-track-fixtures-camera
```

每张照片手工指定一个初始触点和目标框。树冠、纪念碑塔身和天空标注的是触点所在的局部区域。人物、杯子和苹果标注的是原照中可见物体的外接矩形。取景窗口通过关键帧平滑插值，缩小窗口表示放大，确定性平移扰动表示抖动。静物再叠加一块移动矩形模拟遮挡。重投影和图像采样使用同一个窗口边界，时间戳以 25 Hz 递增。

`standard` 生成原有的 480 × 640 JPEG。`camera` 以转正后的 960 × 1280 重新从同一照片取样，对应 CameraX 优先请求的 1280 × 960 分析分辨率。两个配置共用源照片、取景轨迹、触点、遮挡边界和逐帧真值，适合对照输入尺寸的影响。CameraX 实际分辨率取决于设备和会话协商。

设备输入只有各序列 `input/` 内的帧、时间戳和一个触点。逐帧参考框、可见性、遮挡占比和干扰框存于宿主的 `truth.json`。完全出画时参考框为 `null`。完全遮挡时保留同一目标的位置，并令可见性为 `false`。部分出画帧的框被裁到取景边界，`inFrameFraction` 为剩余占比。低纹理天空的区域在物理上可见，跟踪器可能因缺少特征点而拒绝锁定。

六段回放用于控制变量。源照片内的物体不产生独立运动，遮挡是固定几何形状。相机滚动快门、景深、自动曝光和真实多主体运动需要用另外的实拍视频评估。
