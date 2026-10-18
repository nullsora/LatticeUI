# 02 统一恢复展示保存行为

## 授权与基线

用户先确认规划中的行为选择，再于 2026-10-18 使用 `$implement 开始吧` 授权实施、复审并提交到当前分支，不推送。

01 已单独提交为 `a0dffa424ac1ca8a46afbda201fa09e3b83de030`，不包含 02 的 `CONTEXT.md` 术语。本任务实现／复审固定以该提交为基线，包含所有新增文件。

本轮基线经 Windows pwsh 与 `Local\LatticeUI-Gradle` mutex 实际执行 `clean fullCheck --offline --no-build-cache --no-daemon --console=plain`：JUnit 305 项，301 通过、4 个既有 symlink 权限 skip、0 失败错误；122/122 required GameTest，发布 jar 无开发测试类。原始证据在 `/tmp/opencode/latticeui-presentation/baseline-20261018-115957/`，不是后续改动的验证。

## 已确认行为

| 编号 | 契约 |
| --- | --- |
| RP-1 | 恢复展示记录按来源槽维护，背包／公共叠加层、玩家及环境独立；加载记录本身不创建活动模块或授权。恢复仍需服务端新授权和合法原位置／变体；不从空闲位置池推断资格，不写回旧库存快照。 |
| RP-2 | 普通模块／随身容器的显式属性编辑保存成功才推进相应成功基线；失败回滚本次编辑并保留原展示缓存／文件。编辑成功不结束容器访问，也不取消恢复意图。 |
| RP-3 | 导入／重置先联合提交本地布局与展示清理，成功后再结束相关活动、取消所属布局恢复。失败不得因本次操作提前清空活动、展示或恢复意图；另一布局不受影响。来源仍可独立失效，不承诺文件与服务器之间跨端原子事务。 |
| RP-4 | 两种布局都具备所属范围全量取消恢复的能力，覆盖未显示记录、tickets、pending batch 与相关访问，不仅是客户端已知 token。仅作用于该玩家和原请求目标范围，不能按接收时的新 GUI 猜测范围。 |
| RP-5 | 取消请求／回执保留单调身份、连接／玩家／环境资格和有界重试；迟到、重复、旧连接与错误范围不得清除新状态或另一布局。取消回执不是库存回执，不绑定 epoch、确认库存或释放 FIFO，不授予访问资格。必要时改变取消消息并双端同批升级开发协议，不保留旧开发 wire 兼容空实现。 |
| RP-6 | 普通关闭保存失败仍允许退出并提示，不推进成功保存基线；死亡／断线等退出仍尽力保存并按原生命周期撤权。不新增展示写盘的跨宿主重试队列，不保证未落盘展示跨重连保留。既有取消确认／重试不是展示补存队列。 |
| RP-7 | 展示候选回退只回退对应记录记账与候选显示；真实 host adapter 继续负责激活／可见性／bindings 与生命周期，权威协调器继续负责 owner、请求屏障、Ready／BatchReady、token／epoch 及库存。候选失败不得复活旧授权。 |
| RP-8 | resize／rebuild／render／取消预览不读写文件、不重放失败编辑，不形成每 tick 失败写盘风暴。末影去重、兄弟记录及显式重试语义保持。 |

## module 与实现范围

以既有 `LayoutEditPersistence` 为展示 module 的起点，收回两宿主重复的记录维护、末影去重、已提交展示捕获／裁剪、成功保存基线和回退记账；两个宿主使用共同 implementation 的独立实例。宿主不再持有并自行维护其可变缓存与保存基线。不增加仅转发旧方法的 shallow module，不用大量布尔参数隐藏策略。

优先直接复用 `LayoutStore.resetLayout/importLayout` 已有联合提交与失败回退，不重写文件锁、备份、原子替换或存档格式。保留 `CarriedHostView` 这一真实 seam，不增设另一套库存授权 seam。

主要文件：`client/LayoutEditPersistence.kt`、`LatticeInventoryScreen.kt`、`SharedOverlayHost.kt`；范围取消定点涉及 `ClientCarriedSession.kt`、`CarriedContainerClientState.kt`、`server/CarriedContainerPackets.kt` 与 `CarriedContainerAccess.kt`。路径以 `src/main/kotlin/com/nullsora/latticeui/` 为根。其他生产文件若确有需要，先说明契约理由。

## 预先同意的测试 seams

用户已批准规划中的既有生产 interface 与真实依赖测试面；新增 seam 必须再确认，不通过构造新 fake 宿主逃避生产接线。

1. **展示／编辑提交 seam**：`LayoutEditPersistence` 配合真实 `LayoutSession`、`LayoutStore` 与临时文件；通过生产 interface 读取展示、保存、导入／重置并重新打开 store 观察结果。复用 `HostInPlaceEditingTest`／`LayoutPersistenceTest`，不检查私有字段或复制 host 保存流程。
2. **恢复取消 seam**：现有客户端取消协调器的请求／回执 interface，使用实际 typed payload 和可控外部发送／连接身份；不模拟库存算法，也不把取消回执当 stock。
3. **服务端 handler seam**：真实 `CarriedContainerPackets` 处理器、ServerPlayer、Menu／Slot，复用 `GameTestPlayers`／`GameTestCarriedAccess`。验证范围取消、记录、旧请求与库存守恒，不把直接 handler 调用声称为真实客户端网络。

按垂直切片推进，一条真实行为 RED → 最小 GREEN → 下一条。编译脚手架或编译失败不是行为 RED。纯职责迁移复用既有行为证据，不制造无意义失败；不先铺完全部新测试，不恢复 01 删除的手写假流程、结构元测试或新建大型测试框架。

Minecraft/NeoForge 当前启动器只有 namespace 选择，没有可信的启动时类／方法过滤：JUnit 定点运行单文件；必要的服务端 RED/GREEN 使用现有 GameTestServer 集合。完整 JUnit＋GameTest＋产物隔离入口在最终统一执行，实际代码修复需要的再验证如实记录。方法数不作为固定门槛，skip 单列。

## 非目标与交付

不重做库存交互算法、存档／布局格式、全仓目录或通用存储框架；不继续 17／P5，不定位或宣称修复 G-01。保留历史证据。最终 Minecraft 与双客户端走查交由用户自主完成，代理不操作游戏。

按根 AGENTS.md 做一次独立广度复审，逐条裁定并保留历史，修复复用同一代理定向核验，最多两轮。最终记录实际命令／失败／结果、责任迁移与测试替换、协议／产物及证据粒度，提交当前分支，不推送。
