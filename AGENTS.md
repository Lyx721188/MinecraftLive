# AGENTS.md — MinecraftLive AI 开发指南

本文件为 AI 编程助手提供项目上下文、多版本模块架构、核心边界约束及构建验证说明。

## 1. 项目概览

- **项目名称**：MinecraftLive（我的世界多版本观战共享）
- **当前版本**：`1.0.0`
- **开源协议**：MIT License（[LICENSE](LICENSE)），仓库 `<https://github.com/Lyx721188/MinecraftLive>`
- **支持平台**：Minecraft `1.16.5`、`1.18.2`、`1.19.2`、`1.20.1`、`1.21.1`、`1.21.4`、`1.21.8`、`1.21.11`（Fabric Loader + Fabric API + Fabric Language Kotlin，可选 ModMenu）
- **核心架构**：
  - **`:core`（纯 Kotlin，Java 8 字节码目标，零 MC/Fabric 依赖）**：包含协议 v2（`McVersionCompat` 多版本校验与 `RoomState.mcVersion`）、多房间云中继与 `.mclive` 录像核心，通过 `:core:relayJar` 生成独立无头 `minecraftlive-relay-1.0.0.jar`。
  - **`:client-core`（纯 Java 8，零 MC/Fabric 依赖）**：共享配置持久化、I18n 路由、主机/观众/回放会话状态机与最小桥接接口 `com.minecraftlive.client.bridge.*`。
  - **`common-resources/`**：共享图标与双语语言文件 `assets/minecraftlive/lang/{en_us,zh_cn}.json`。
  - **`:versions:<mc>`（8 个独立 Fabric Loom 适配子工程）**：针对各 MC 版本原生 Mojang Mappings 实现采集 Mixins、镜像应用、玩家替身与控制面板 UI。

## 2. 构建与 CI 工作流（GitHub Actions）

项目已配置 [`.github/workflows/build.yml`](.github/workflows/build.yml)，在 `ubuntu-24.04` 上并行运行三类任务：
1. `core-and-relay`：`./gradlew :core:test :client-core:test :core:relayJar -PcoreOnly=true --console=plain`，并校验 Java 8 字节码、语言文件键齐与中继 CLI 冒烟。
2. `build-mod`：通过 `strategy.matrix` 对全部 8 个版本并行执行 `./gradlew :versions:<mc>:build -PtargetVersion=<mc> --console=plain`，校验产物字节码上限、Mixin 映射结果与资源清单。
3. `bundle-dist`：汇总 9 个 JAR 并生成 `SHA256SUMS.txt`；打 `v*` 标签时自动发布 GitHub Release。

> `settings.gradle` 支持 `-PcoreOnly=true` 与 `-PtargetVersion=<mc>`，可实现单版本快速装载与隔离构建；不传参数时默认装载全部 8 个版本与共享模块。

## 3. 代码结构

```text
core/
  src/main/kotlin/com/minecraftlive/
    protocol/        # ProtocolModels (McVersionCompat), ChunkSectionCodec, ProtocolCodec, ProtocolTransport
    relay/           # RelayRoomServer, RoomInstance, RoomMirrorCache, StandaloneRelayMain, LatestOnlyThrottle, ChunkMath, RoomMetrics
    replay/          # ReplayModels, ReplayWriter, ReplayReader
  src/test/kotlin/   # ChunkSectionCodecTest, ProtocolCodecTest, BoundaryEnforcerTest, LatestOnlyThrottleTest, ReplayIOTest
client-core/
  src/main/java/com/minecraftlive/
    client/bridge/   # McClientBridge, McHostWorldAdapter, McViewerWorldAdapter
    config/          # RoomConfig, RoomConfigStore
    host/            # HostRelayClient, HostSessionManager
    state/           # ChatEntry, MinecraftLiveClientState
    util/            # ClientI18n
    viewer/          # ViewerRelayClient, ViewerSessionManager, ReplaySessionManager
  src/test/kotlin/   # RelayIntegrationTest
common-resources/
  assets/minecraftlive/
    icon.png
    lang/            # en_us.json & zh_cn.json（需保持键值 100% 对齐）
versions/
  {1.16.5,1.18.2,1.19.2,1.20.1,1.21.1,1.21.4,1.21.8,1.21.11}/
    build.gradle
    src/main/
      java/com/minecraftlive/
        MinecraftLiveMod.java, MinecraftLiveClient.java, compat/ModMenuIntegration.java,
        host/HostSnapshotCollector.java,
        mixin/{ClientLevelMixin,ClientChunkCacheMixin,ClientPacketListenerMixin}.java,
        ui/{HudOverlayRenderer,MinecraftLiveControlScreen}.java,
        viewer/{Mc*ClientBridge,Mc*ViewerAdapter,MirroredPlayerEntity,MirroredPlayerManager,ViewerCameraHelper,ViewerWorldBootstrapper,ViewerWorldMirrorApplier}.java
      resources/{fabric.mod.json,minecraftlive.mixins.json}
```

## 4. 关键开发约束

1. **纯 JVM 无头边界**：
   - `:core`（Java 8 Kotlin）与 `:client-core`（Java 8）严禁引入任何 `net.minecraft.*`、`net.fabricmc.*` 或 Java 9+ API，确保同时兼容独立的 `minecraftlive-relay-1.0.0.jar` 与 MC `1.16.5` 的 Java 8 环境。
2. **Netty 兼容与 Pipeline 顺序**：
   - 必须通过 `ProtocolTransport.configurePipeline(...)` 统一装配（`JdkZlibDecoder()` 无参构造兼容 Netty 4.1.25–4.2.x，且解压器在分帧器之前）。
3. **Gson 与线程安全边界**：
   - `:client-core` 保持 `GSON.fromJson(raw, JsonElement.class)` 等 Gson 2.8+ 兼容写法，避免 MC 1.16.5 的旧版 Gson `NoSuchMethodError`。
   - Netty IO 线程绝不能直接操作 MC 客户端或 `IntegratedServer` 对象；服务端区块/BE/实体更新走 `IntegratedServer.execute(...)`，客户端玩家替身/音效/粒子走 MC 客户端主线程。
4. **Mixin 与 i18n 规范**：
   - 禁止对 Minecraft 原版类/方法使用硬编码字符串反射，统一使用各版本 Mojang Mappings API 与 Fabric Mixin。
   - 新增或修改 `common-resources/assets/minecraftlive/lang/{en_us,zh_cn}.json` 键时须保持 100% 对齐，且各版本 `minecraftlive.mixins.json` 的 `compatibilityLevel` 需与目标 Java 版本匹配（`JAVA_8` / `JAVA_17` / `JAVA_21`）。
