# Ball Battle Online / 球球大作战

一个从零手写的多人在线对战小游戏：**Android 客户端（Kotlin） + Node.js 权威服务器 + 浏览器网页版**，三端可同房对战。
不依赖任何第三方库——WebSocket 协议、游戏循环、渲染都在项目内自己实现。

- 安卓端：纯 Android Framework（无 Jetpack、无第三方依赖），自定义 `View` + `Canvas` 渲染，自建 WebSocket 客户端
- 服务端：Node.js 内置模块实现 HTTP + WebSocket，服务器权威（server-authoritative）逻辑 + 快照广播
- 网页版：同一套服务器，浏览器打开即玩，可与手机端同房

## 玩法

| 操作 | 安卓 | 网页 |
| --- | --- | --- |
| 移动 | 左侧虚拟摇杆（拖动后松手保持方向，轻点回中停球） | 画布上按下拖出摇杆；或 WASD / 方向键 |
| 分裂 | 右下「分裂」按钮 | 空格 |
| 吐孢子 | 「吐球」按钮，长按可连吐 | J，长按可连吐 |
| 重新开始 | 死亡后点击屏幕 | 死亡后点击屏幕 |

规则对齐原版手感：质量 ≥36 可分裂（最多 16 个球），≥32 可吐孢子（每个消耗 14 质量），体积按质量平方根增长、速度随质量衰减，质量 >220 开始自然衰减，吃球需要质量比 1.12 倍，分裂后 4 秒可合体（带 0.55 秒融合动画）。

## 演示

<!-- 把截图放到 docs/ 下，改这里的文件名即可 -->
![网页版联机对战](docs/screenshot-web.png)

## 快速开始

### 1. 起服务器（网页版 + 联机）

需要 Node.js 16+，不需要 `npm install`。

```bash
node server/server.js
# 或 Windows 直接双击 start-server.bat
```

- 电脑浏览器打开 <http://localhost:8787/>
- 手机连同一 Wi-Fi，打开 `http://电脑IP:8787/`

### 2. 跑安卓端

用 Android Studio 打开本仓库根目录直接运行；或命令行：

```bash
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

也可以直接安装 `release/BallBattle-online.apk`（已编译好的 debug 包）。

联机时在游戏内的地址栏填入 `ws://电脑IP:8787`。

### 3. 手机 + 电脑同房

1. 电脑跑 `node server/server.js`
2. 手机装 APK，填 `ws://电脑局域网IP:8787`，点连接
3. 电脑浏览器打开 `http://localhost:8787/`，点「联机」
4. 两边都在同一房间里，可以看到对方的球

## 目录结构

```
.
├── src/main/                 # Android 客户端
│   ├── java/com/ballbattle/game/
│   │   ├── GameEngine.kt     # 纯逻辑引擎：移动/分裂/吐球/合并/吞噬/衰减，不依赖 Android
│   │   ├── GameView.kt       # 渲染与输入：Canvas 绘制、镜头、HUD、触屏手势
│   │   ├── NetworkClient.kt  # 手写 WebSocket 客户端（握手 + 帧编解码 + 回调）
│   │   ├── Models.kt         # 实体与全局数值参数
│   │   └── MainActivity.kt
│   └── AndroidManifest.xml
├── server/
│   ├── server.js             # HTTP 静态页 + WebSocket 服务器 + 房间与广播
│   └── game-engine.js        # 服务端权威游戏逻辑（与客户端规则一致）
├── web/index.html            # 网页版（单文件，Canvas + 原生 JS）
├── tests/                    # 回归测试
├── release/                  # 已编译 APK
└── gradle/ gradlew*          # Gradle Wrapper
```

## 架构

```
     Android (Kotlin)                Browser (JS)
          │  ws://host:8787              │
          └──────────┬───────────────────┘
                     ▼
            Node.js 权威服务器
   ┌─────────────────────────────────────┐
   │ 每帧 tick：输入 → 物理 → 吞噬/分裂    │
   │ → 序列化快照 → 广播给房间内所有连接   │
   └─────────────────────────────────────┘
```

- 服务器 60Hz tick，输出世界快照（实体 id、坐标、质量、状态）；客户端负责渲染与插值，一切判定以服务器为准
- 客户端保留本地预测：单机模式直接跑同一套 `GameEngine`，联机模式收到快照后覆盖状态
- 协议极简：客户端发 `{type:"join"}` / `{type:"input", dx, dy, split, eject}`，服务器回 `{type:"state", ...}`

## 测试

```bash
cd tests
node verify_fixes.js        # 玩法回归：孢子质量、质量守恒、分裂后合体
node web_runtime_test.js    # 无头跑网页版 600 帧，mock DOM + Canvas
```

Kotlin 侧的两个测试是带 `main()` 的独立验证程序（不依赖 JUnit），可在 Android Studio 里直接运行：

- `tests/SmokeTest.kt` — 3000 帧随机输入跑引擎，检查不崩、状态合法
- `tests/MergeAnimTest.kt` — 分裂后合体流程与质量守恒
- `tests/NetworkClientTest.kt` — 连本地服务器，验证握手与快照接收

当前结果：

```
PASS | 孢子实体带质量 mass=14
PASS | 吐球质量守恒 42 → 球28+孢子14
PASS | 分裂产生 2 个球
PASS | 冷却结束后完成合体 2 → 1 个球
ALL PASS
```

## 已知限制

- 无死亡观战、无房间列表、无密码房；重连后是新的球
- 快照为全量广播，未做增量同步与插值平滑，人多时带宽会涨
- 未做反作弊：服务器权威但输入未限速
- APK 为 debug 签名，仅用于演示

## License

MIT
