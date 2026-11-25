# 01：网格属性、编辑交互、紧凑下拉和背包三按钮

Status: ready-for-agent
Completion: completed
Completed: 2026-11-11
Blocked by: 无

依据：[规格](../spec.md)。2026-11-11 用户授权按顺序 S5→S1→S2→S3 实施，前台子代理，更新 arch 后统一复审。

## 验收

- [x] S5 格数字段与统一动态变体标签；保护仍为像素（切片候选，待统一复审）。
- [x] S1 右键短按与模块面板外部避让分离；真实输入不穿透，保护规则不变（切片候选，真实客户端仍待用户验收）。
- [x] S2 项目风格紧凑下拉，6行／滚动、独立当前项与候选标识、生命周期安全（切片候选，真实GPU／narrator待用户验收）。
- [x] S3 背包八款／公共层四款各入口校验；三按钮真实原版背包仅本次，不泄漏访问或页面选择（切片候选，织入Screen／视觉由用户最终验收）。
- [x] 两库顺序验证、现行 docs／arch 同步及一次统一独立复审，历史发现保留。

## Comments

### 2026-11-11：执行边界

本轮不做原需求4（JEI分宿主显隐）、REI／EMI、配方填充或旧格式迁移。主代理已明确范围；本体起始工作树干净，附属已有前轮两处修改和一个资源删除，禁止回退。未获提交或推送授权。

### 2026-11-11：S5 前台切片候选

同一前台实现代理两次收敛。四组真实行为红→绿（grid／labels／defaults／boundary）日志保存在 `D:/Temp/latticeui-s5-{red,green}-*.log`；先出现的两处 ManagementPanelTest 旧标签假设失败已修复，原失败XML保留。最终core定点85全过、quickCheck发现539／通过535／失败0／权限skip4；之后compat实际JEI／Curios四项及全部47项通过。日志 `latticeui-s5-targeted-final.log`、`latticeui-s5-quickcheck-final.log`、`latticeui-s5-compat-footprints.log`、`latticeui-s5-compat-test-final.log` 均在 D:/Temp。defaults 未保存草稿不冒充已提交标签，主代理已确认语义。尚未整体fullCheck或独立复审。

### 2026-11-11：S1 前台切片候选

四组行为红→绿日志在 `D:/Temp/latticeui-s1-*.log`。末次真实七类定点108全过；左拖目标／保存／取消／文件锁24场景另有回归，确认释放时选择没有错存旧目标。core quickCheck发现548／通过544／失败0／权限skip4；日志 `latticeui-s1-targeted-final.log`、`latticeui-s1-left-target-regression.log`、`latticeui-s1-quickcheck-final.log`。两host使用共同externalOccupiedBounds，surfaceHits仍保留真实输入；保护编辑没有实际popup，不人为造测试专用入口。真实JEI／GPU／手感不能由无窗口回归替代。尚未统一fullCheck或复审。

### 2026-11-11：S2 前台切片候选

三组 compact／metrics／keyboard 行为红→绿在 `D:/Temp/latticeui-s2-{red,green}-*.log`，首次定点111项中的3个旧Button假设失败已修复。随后真实输入红又暴露 narration proxy 默认消费release／drag，已修为非指针控件并验证。最终core定点114全过，quickCheck发现554／通过550／失败0／权限skip4；之后compat真实定义4项及全部47项通过。最终日志 `latticeui-s2-core-targeted-final.log`、`latticeui-s2-core-quickcheck-final.log`、`latticeui-s2-compat-footprints-final.log`、`latticeui-s2-compat-test-final.log`。新增Field／Item真实控件取代Button与状态尾缀，AbstractWidget原生非绘制注册／同widget退役接线已测；未放宽生产internal。尚未统一fullCheck或复审。

### 2026-11-11：S3及主代理完整回归候选

S3目录5/1、创建6/1、几何3/1、导航1/1、失效4/2、重入30/3的真实断言红分别转绿；nullable编译失败及旧shared遍历全局variants假设另记历史，不计行为红。末次14类定点190全过，core quickCheck发现592／通过588／权限skip4，再顺序compat47全过。证据 `D:/Temp/latticeui-s3-*.log` 及 `/tmp/opencode/latticeui-s3-implementation-report-20261111.md`。主代理随后两库 `fullCheck test --rerun --offline --console=plain` 正常退出0：core588通过／4权限skip＋146GT，compat47通过／0skip＋11GT，JAR隔离通过。最终统一复审及arch验收待后续记录，主记录见工作区 `docs/verification/ui-refinements-20261111.md`。

### 2026-11-11：唯一广度发现 UR-R1

前台独立reviewer确认控制按钮优先分支吞右键，紧凑款整个占位没有属性入口。主代理接受为BLOCKER，委托原前台S3代理批量修复该调用链及回归，后续复用原reviewer定向核验，不增加广度。原发现和裁定保留在工作区主记录。

### 2026-11-11：主代理完成验收

UR-R1先真实34项／24失败，修复共同beginControlPress后34及相关180项全过。修复后两库顺序完整验证正常退出0：core618发现／614通过／4既有权限skip＋146GT，compat47全过／0skip＋11GT，发布隔离通过；现行C4／metadata／链接已验证。原reviewer前台定向确认原阻塞解决且无新BLOCKER/FOLLOW_UP，主代理接受关闭。共一次广度＋一轮修复和定向，未追加审查代理。原始失败和所有裁定保留，未提交／推送，用户实机待验边界不算自动化通过。完整记录及最终产物hash见工作区 `docs/verification/ui-refinements-20261111.md`。
