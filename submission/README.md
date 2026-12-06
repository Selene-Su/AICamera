# AICamera 软件工程课程报告

报告正文、插图、排版和参考文献随仓库协作。个人署名放在本机的 `frontmatter/members.local.tex`，用 `\renewcommand{\ReportMembers}{姓名 & 学号 \\}` 覆盖封面占位内容。

当前[报告 PDF](AICamera-report.pdf) 为 12 月 6 日校园真机采样修订稿。12 月 5 日的[实验、构建与修改记录](report_revision_notes.md)继续对应同一批成片。插图来源及替换方式见[图位交接](figure_briefs.md)。

## 编译与逐页检查

从仓库根目录运行以下命令。宿主需要可用的 Docker 和 `docker compose` 命令。第一次构建会下载约 2.4 GB 的 TeX Live 基础镜像，还会安装容器内的字体和制图工具，之后复用本机缓存。编译容器在断网模式下读取本目录，并在 `build/` 写入产物。

```bash
cd submission
./scripts/build.sh
./scripts/check-pdf.sh
```

| 路径 | 用途 |
| --- | --- |
| `build/main.pdf` | 本次成功构建的报告 |
| `build/main.log` | 本次成功构建的 XeLaTeX 日志 |
| `build/latex/` | 构建过程日志与中间文件，包括 Biber 的 `main.blg` |
| `build/preview/page-*.png` | 按物理页顺序渲染的 PNG |
| `build/preview/{pdfinfo,fonts,text}.txt` | PDF 页面信息、字体清单及文本抽查材料 |

渲染默认使用 140 DPI。排查小字号和图注时可以用 `AICAMERA_REPORT_DPI=220 ./scripts/check-pdf.sh`。检查脚本会将终稿日志里的缺字、超出版心和未解析的引用报告为错误。逐页图用于查看分页、浮动体位置和截图文字。

## 编辑入口

- `main.tex` 负责组装封面、摘要、目录、九章正文、参考文献及附录。正文从阿拉伯数字 1 起编，前置页使用罗马数字。
- `frontmatter/metadata.tex` 管理报告标题、课程名称、成员姓名和学号、指导老师与报告日期。PDF 标题和主题从报告标题及课程名称生成。
- `chapters/` 按报告规划管理正文，`appendices/` 补充接口契约与证据指引。样式集中在 `style/course-report.sty`，使用 `ctexrep`、Fandol 中文字体、XeLaTeX 和 Biber 的 GB/T 7714 样式。
- `references.bib` 维护已核验且在正文实际引用的资料。团队资料和测试归档按 `evidence/README.md` 定位。写作及验收约定见 [AGENTS.md](AGENTS.md) 与 [项目 LaTeX 技能](.agents/skills/aicamera-report/SKILL.md)。

## 插图

正文四张流程图直接引用作者 PNG，原件放在 `figures/author/`。[图位清单](figure_briefs.md)记录各图所在章节。

第四章的模式菜单、端侧指引，第五章的倍率确认、风格预览，以及第七章的现场照片均直接引用校园实拍 JPEG。未入正文的图片也可按场景与阶段查找。[校园素材总索引](figures/real/README.md) · [逐图文件名与校验值](figures/real/manifest.csv)

历史模拟器截图保存在 `figures/screenshots/`，采集环境和测试归档见[证据索引](evidence/README.md)。

## 上游参考与接入方式

| 项目 | 本目录采用的做法 |
| --- | --- |
| [course-report-template](https://github.com/plHXeF/course-report-template) | 采用其中文课程报告版式思路，结合单独封面、罗马数字前置页和按章标题，实现独立样式文件。 |
| [dhuBachelor](https://github.com/3000ye/dhuBachelor) | 参考摘要、关键词、居中目录和章节层级。封面字段按课程报告需要设置。 |
| [latex-docker](https://github.com/xu-cheng/latex-docker) | 以固定摘要的历史 TeX Live 镜像为基础，补齐 CJK 字体、PlantUML、SVG 转换与 Poppler。 |
| [awesome-latex-skills](https://github.com/Calix-L/awesome-latex-skills) | 将 `latex-rescue` 的环境诊断、最小编译修复、保留日志和审阅 PDF 做法接入项目技能和脚本。 |
| [latex-arxiv-SKILL](https://github.com/appautomaton/latex-arxiv-SKILL) | 采用逐章验收、逐条核验引文和构建收敛的流程，使用本项目已有报告规划和中文样式。 |
| [PlantUML](https://github.com/plantuml/plantuml) | 使用固定版本的本地命令行工具生成 UML 矢量图。 |

两套上游 LaTeX 技能的相关流程汇入项目技能，写作和编译依赖均封装在本目录的规则与工具中。
