# MinecraftLive 项目总结、代码审查与开发规划文档（v1.0.0 达成）

> **状态说明**：本项目已于 `v1.0.0` 完成全量重构，**P0、P1、P2 阶段及里程碑 1 / 2 / 3 的全部目标均已实现并通过测试验证**。本文档保留原始审查记录与最终架构总结作为技术参考。

---

## 一、 v1.0.0 最终架构与数据流

### 1.1 核心链路
```text
[房主客户端 LocalPlayer / ClientLevel]
   ├── Mixins (ClientLevelMixin / ClientChunkCacheMixin / ClientPacketListenerMixin)
   │     └─ 实时捕获方块更新、区块加载/卸载、BlockEntity NBT、BlockEvent、音效与粒子
   ▼
HostSnapshotCollector (Java) ──生成 HostSnapshot (ChunkSection RLE + Biomes + Entities + Skins + Env)──► HostRelayClient
                                                                                                               │
                                                                                                               ▼
                                                           RelayRoomServer (Kotlin · 本地内嵌或独立云中继 minecraftlive-relay.jar)
                                                           ├── 多房间路由 (roomCode) + Passcode + HostToken 鉴权
                                                           ├── RoomInstance (Kick / Ban / Chat 限流 / 15s 心跳 / 同源 RTT)
                                                           ├── RoomMirrorCache (ChunkSection + FastUtil Overlay + Bootstrap)
                                                           ├── LatestOnlyThrottle + 越界检查 (FREE_SPECTATOR -> REPOSITION)
                                                           └── ProtocolTransport (Zlib 流压缩 + LengthField 帧编解码)
                                                                                                               │
   ┌───────────────────────────────────────────────────────────────────────────────────────────────────────────┘
   ▼ (或离线加载 .mclive 录像文件 via ReplayReader / ReplayTimeline)
ViewerSessionManager / ReplaySessionManager (Java)
   ├── ViewerWorldBootstrapper (自动创建 Overworld / Nether / End 三维度临时虚空存档并自动清理)
   ├── ViewerWorldMirrorApplier (IntegratedServer 线程：Section 写入 / 群系 / 光照重算 / BlockEntity / 环境 / 非玩家实体)
   ├── MirroredPlayerManager & MirroredPlayerEntity (Client 主线程：RemotePlayer 皮肤/装备/姿态/挥手 + 音效/粒子)
   └── ReplayWriter (.mclive GZIP 录像：定期 Keyframe + 增量流 + 聊天流)
```

---

## 二、 历史审查缺陷（Code Review Findings）全量关闭确认

| 编号 | 原问题 | v1.0.0 解决方式 | 状态 |
| :--- | :--- | :--- | :--- |
| 2.1 | 反射获取 `getEffectiveRenderDistance` 在生产环境必败 | 移除反射，直接调用 Mojang Mappings `minecraft.options.getEffectiveRenderDistance()` | 已关闭 |
| 2.2 | 主线程每 Tick 30,000 次盲扫与巨量 `Long/Integer` 装箱 | 改为 Mixin 事件驱动采集 + `ChunkSectionCodec` 调色盘/RLE + FastUtil `Long2IntOpenHashMap` | 已关闭 |
| 2.3 | 协议解码缺少容量校验（OOM 风险）且未压缩（已修正 Zlib 与分帧顺序） | 全字段上限 + `dis.available()` 校验，且 `ProtocolTransport` 保证先解压缩后分帧 | 已关闭 |
| 2.4 | 临时观战世界缺少下界/末地维度、跨维度清理目标错误 | `ViewerWorldBootstrapper` 注册 Overworld/Nether/End 三维度，`ViewerWorldMirrorApplier` 记录旧维度精确清理 | 已关闭 |
| 2.5 | 两端系统时钟直接相减导致延迟失真 | 服务端发 `HEARTBEAT(serverTs)` -> 客户端回传 -> 服务端同源时钟计算 RTT | 已关闭 |
| 2.6 | HUD 错误颜色字符串匹配、硬编码中文异常与占位 URL | 引入 `HudLineKind` 结构化标记、`ErrorCode` / `CloseReasonCode` 枚举本地化与完整双语键集 | 已关闭 |

---

## 三、 阶段任务与里程碑完成清单

### 阶段 P0：缺陷修复与安全加固
- [x] **Task P0.1**：修复渲染距离获取反射 Bug
- [x] **Task P0.2**：加固 `ProtocolCodec` 防止畸形包 OOM
- [x] **Task P0.3**：改为基于同源时钟的 RTT 延迟计算
- [x] **Task P0.4**：消除 HUD 错误行硬编码字符串匹配

### 阶段 P1：核心性能、内存与带宽优化
- [x] **Task P1.1**：使用 FastUtil 集合与 Section 压缩模型重构世界缓存
- [x] **Task P1.2**：网络协议帧压缩支持（修正 `ProtocolTransport` 管道顺序）
- [x] **Task P1.3**：客户端区块加载、方块更新、BE、事件、音效、粒子 Mixin 全事件驱动采集

### 阶段 P2：观战还原度与多维度体验升级
- [x] **Task P2.1**：完善临时观战世界的多维度（下界 / 末地）注册与清理
- [x] **Task P2.2**：世界时间、天气与 4×4×4 生物群系同步
- [x] **Task P2.3**：真实皮肤 `MirroredPlayerEntity`（装备/附魔光效/姿态/挥手）与生物/镜头平滑插值

### 里程碑 2（`v0.3.0-beta`）：独立云中继与房间管理
- [x] 抽离纯 Kotlin 无头核心并新增 Gradle `relayJar` 任务输出独立可执行 CLI `minecraftlive-relay-1.0.0.jar`
- [x] 多房间路由（`roomCode`）、观众加入密码（`passcode`）与房主鉴权令牌（`hostToken`）
- [x] 控制面板实时观众列表、单人延迟显示，支持踢出（Kick）、封禁（Ban）与解除全部封禁（Unban All）
- [x] 观战聊天通道与房主一键开关/防刷屏速率限制

### 里程碑 3（`v1.0.0`）：正式发布与录像回放生态
- [x] 常见 BlockEntity（NBT 更新包同步）、BlockEvent、音效与粒子同步
- [x] 轻量级 `.mclive` 录像录制与离线回放系统（自动 Keyframe、时间线进度条 Seek、倍速 `0.25x~4.0x`、暂停/快进/快退）
- [x] 接入 ModMenu 配置入口、三页签控制面板（房主开房 / 加入观战 / 录像回放）、完整中英文双语本地化（`zh_cn.json` & `en_us.json`）

### 里程碑 4（多版本适配与 MIT 开源 CI 构建）：`1.16.5` – `1.21.11`
- [x] 将共享代码解耦为 `:core`（纯 Kotlin Java 8 目标）、`:client-core`（纯 Java 8 共享会话与桥接层）及 `common-resources`
- [x] 完成 `1.16.5`、`1.18.2`、`1.19.2`、`1.20.1`、`1.21.1`、`1.21.4`、`1.21.8`、`1.21.11` 共 8 个 Fabric 版本的独立适配模块与 Mixin 兼容层
- [x] `RoomInstance`、`ProtocolModels` 与 `ReplaySessionManager` 增加动态 `mcVersion` 与同版本家族兼容性校验，单云中继支持多 MC 版本混跑隔离
- [x] 以 MIT License 开源发布至 GitHub，并接入 GitHub Actions 8 版本矩阵并行编译、Mixin 校验与制品汇总流水线
