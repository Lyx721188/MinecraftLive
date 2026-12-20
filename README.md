# MinecraftLive（多版本观战共享 · Fabric 1.16.5 – 1.21.11 · v1.0.0）

MinecraftLive 是一个面向 **Minecraft Fabric（1.16.5 ~ 1.21.11）** 的实时观战共享与录像回放模组，基于 **MIT License** 开源。房主无需在目标服务器安装任何服务端插件，即可在单人世界或联机会话中实时共享已加载世界给多名观众；同时内置**独立无头云中继服务端**与 **`.mclive` 录像回放系统**。

- 开源协议：**[MIT License](LICENSE)**
- 仓库地址：<https://github.com/Lyx721188/MinecraftLive>
- 构建流水线：通过 **GitHub Actions** 多版本矩阵自动编译、测试并输出全部 8 个版本 Mod JAR 与云中继 JAR（`minecraftlive-dist`）。

---

## 1. 支持版本矩阵

单个独立云中继 `minecraftlive-relay-1.0.0.jar` 可同时托管不同 Minecraft 版本的房间，并在观众加入时依据每个房间的 `hostMcVersion` 执行同版本家族校验。

| Minecraft 版本 | Java 运行要求 | Fabric Loader | Fabric API | 可选 ModMenu | 产物文件名 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `1.16.5` | Java `8+` | `0.16.10+` | `0.42.0+1.16+` | `1.16.23` | `minecraftlive-1.0.0+mc1.16.5.jar` |
| `1.18.2` | Java `17+` | `0.16.10+` | `0.77.0+1.18.2+` | `3.2.5` | `minecraftlive-1.0.0+mc1.18.2.jar` |
| `1.19.2` | Java `17+` | `0.16.10+` | `0.77.0+1.19.2+` | `4.1.2` | `minecraftlive-1.0.0+mc1.19.2.jar` |
| `1.20.1` | Java `17+` | `0.16.10+` | `0.92.13+1.20.1+` | `7.2.2` | `minecraftlive-1.0.0+mc1.20.1.jar` |
| `1.21.1` | Java `21+` | `0.16.10+` | `0.116.8+1.21.1+` | `11.0.3` | `minecraftlive-1.0.0+mc1.21.1.jar` |
| `1.21.4` | Java `21+` | `0.16.10+` | `0.119.4+1.21.4+` | `13.0.4` | `minecraftlive-1.0.0+mc1.21.4.jar` |
| `1.21.8` | Java `21+` | `0.16.14+` | `0.136.1+1.21.8+` | `15.0.2` | `minecraftlive-1.0.0+mc1.21.8.jar` |
| `1.21.11` | Java `21+` | `0.18.4+` | `0.141.7+1.21.11+` | `17.0.0` | `minecraftlive-1.0.0+mc1.21.11.jar` |
| 独立云中继 CLI | Java `8+` | 无需 Minecraft / Fabric | — | — | `minecraftlive-relay-1.0.0.jar` |

> 注：`fabric-language-kotlin` 已通过 Jar-in-Jar 内嵌于各客户端 Mod JAR 中；安装匹配版本的 Mod 与 Fabric API 后放入房主和观众的 `.minecraft/mods` 目录即可使用。

---

## 2. 核心功能特性

### 2.1 事件驱动高速世界同步
- **Chunk-Section + RLE 压缩协议（Protocol v2）**：按区块区段进行调色盘 + VarInt RLE 编码，并经 `JdkZlib` + `LengthFieldBasedFrame` 流式压缩传输。
- **事件驱动采集（Fabric Mixin）**：通过 `ClientLevelMixin`、`ClientChunkCacheMixin`、`ClientPacketListenerMixin` 实时捕获方块更新、区块加载/卸载、方块实体 NBT、方块事件（箱子开合/音符盒/活塞等）、音效与粒子。
- **全维度观战世界**：自动创建包含 **主世界（Overworld）**、**下界（The Nether）** 与 **末地（The End）** 的本地临时虚空只读存档（`minecraftlive_viewer_tmp_*`），支持跨维度切换与退出自动清理。
- **高还原实体与真皮玩家替身**：支持 Mojang 皮肤纹理同步、真实名称、主副手/护甲（含附魔光效）、潜行/疾跑/游泳/鞘翅姿态、挥手动作与平滑插值。

### 2.2 独立云中继、多房间与房主管理
- **双开房模式**：支持客户端内置本地中继（Local Relay）及无头独立云中继（Cloud Relay）。
- **多房间与权限控制**：支持多房间码路由（`roomCode`）、观众密码（`passcode`）、房主鉴权令牌（`hostToken`）、同源时钟 RTT 测算、15 秒心跳超时、越界自动拉回及房主踢出/封禁/解除全部封禁。
- **观战互动聊天**：支持房主与观众发送观战消息（带速率限制），房主可随时开关观众发言。

### 2.3 `.mclive` 录像录制与离线回放
- **实时录制与离线播放**：会话中可随时按 `R` 录制 GZIP 压缩 `.mclive` 录像（`.minecraft/minecraftlive/replays/`），支持回放、暂停（`P`）、`0.25x` ~ `4.0x` 倍速、`±10s` 快进/快退、进度条点击 Seek 与同版本家族校验。

---

## 3. 默认快捷键

| 快捷键 | 功能 |
| :--- | :--- |
| `O` | 打开观战共享控制面板 |
| `V` | 切换视角模式（自由旁观 / 跟随房主，观战与回放均可使用） |
| `H` | 一键传送至房主当前位置（观战与回放均可使用） |
| `R` | 开始 / 停止录制 `.mclive` 录像 |
| `P` | 播放 / 暂停当前正在回放的录像 |

---

## 4. 独立云中继服务端部署

```bash
java -jar minecraftlive-relay-1.0.0.jar \
  --bind 0.0.0.0 \
  --port 25580 \
  --max-viewers 16 \
  --tick-rate 20 \
  --host-token your-secret-token
```

常用 CLI 参数（可用 `--help` 查看全部）：
- `--bind <addr>`：监听地址（默认 `0.0.0.0`）
- `--port <port>`：监听端口，`0` 为自动分配（默认 `25580`）
- `--max-viewers <n>`：单房间观众上限 `1..32`（默认 `16`）
- `--tick-rate <hz>`：转发广播频率 `5..20`（默认 `20`）
- `--passcode <text>`：默认观众密码（默认为空）
- `--host-token <token>`：房主开房鉴权令牌（默认不校验）
- `--single-room`：关闭多房间路由，仅使用单一 `default` 房间
- `--disable-chat`：默认关闭观众聊天

---

## 5. 项目结构与 CI 构建

项目采用 **共享核心 + 多版本薄适配层** 的 Gradle 多子工程架构：
- `core/`：纯 Kotlin/JVM（Java 8 字节码），零 Minecraft 依赖，包含二进制协议 v2、中继引擎、`.mclive` 录像编解码与独立 CLI。
- `client-core/`：纯 Java 8 共享客户端状态机、配置存储、网桥接口（`McClientBridge`、`McHostWorldAdapter`、`McViewerWorldAdapter`）与核心集成测试。
- `common-resources/`：全版本共享的图标与 100% 键对齐双语语言文件（`en_us.json` / `zh_cn.json`）。
- `versions/<mc>/`：`1.16.5`、`1.18.2`、`1.19.2`、`1.20.1`、`1.21.1`、`1.21.4`、`1.21.8`、`1.21.11` 各自独立的 Fabric Loom 适配层与 Mixin。
- `.github/workflows/build.yml`：每次推送到 `main`、`v*` 标签或 Pull Request 时，自动并行跑通测试与全部 8 个 MC 版本构建，并聚合输出到 `minecraftlive-dist` 制品包（打 `v*` 标签时自动创建 GitHub Release）。

```bash
# CI 常用的按模块选择性构建命令
./gradlew :core:test :client-core:test :core:relayJar -PcoreOnly=true --console=plain
./gradlew :versions:1.21.8:build -PtargetVersion=1.21.8 --console=plain
./gradlew clean build --console=plain
```

---

## 6. 许可证

本项目基于 **MIT License** 开源，完整文本见 [LICENSE](LICENSE)。
