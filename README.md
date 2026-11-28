# 红果短剧修复（HongGuoTexFix）

针对 **红果免费短剧 `com.phoenix.read` 7.4.5.32** 的 LSPosed 模块。
基于 **Modern Xposed API（libxposed 102）**。

## 支持环境

| 项目 | 值 |
|---|---|
| 目标 App | `com.phoenix.read` 7.4.5.32（versionCode 74532） |
| 作用域 | `com.phoenix.read`（仅主进程） |
| 模块 API | libxposed `minApiVersion=102` / `targetApiVersion=102` |
| Android | 8.0 (API 26) ~ 16 (API 36) |
| 框架 | LSPosed / Vector（支持 Modern API 102） |

## 功能

### 1. 修复播放灰屏

**根因（7.4.5.32，已由反编译 + smali 字节码双重确认）**：

```
ib5.y.s(FrameLayout)
  └ nb5.h.a(Context context, Boolean forceTextureView)   ← 唯一的渲染方式决策点
      useTexture = VideoViewConfig.enableSurfaceView          （ssconfig "video_view_config_v613"，默认 false）
                   || this.textureViewOnly                     （nb5.h 构造参数）
                   || forceTextureView                         （按视频，adapter.e5() 恒 false）
      if (VideoTTPlayerViewConfig.enableTTPlayerView && (!onlySurfaceView || !useTexture))
          new nb5.i(ctx, useTexture ? 2 : 1)   // TTPlayerView：2 = TTTextureView
      else if (useTexture)  new nb5.t(ctx)     // "TextureViewHolder_"，继承 TextureView
      else                  new nb5.q(ctx)     // 继承 SurfaceView（独占 DPU 视频叠加层）
```

默认配置下 `useTexture = false` → 走 `nb5.q`（SurfaceView）→ 独占 DPU 叠加层 →
ColorOS 16 间歇性灰屏。改走 TextureView 后帧经 GPU 合成，等同于手动「停用 HW 叠加层」。

> **v2.0.0 为什么失效**：旧版 hook 的是 `TTPlayerView` / `isEnableSurfaceView` / `fq4.a`，
> 这几处在新版的默认配置下**根本不会被调用**（`enableTTPlayerView=false` 时不进 TTPlayerView
> 分支），而且配置解析入口已从 `fq4.a` 改名到 `vt4.a`。

**三层防线**（逐层独立，任一层失败不影响其他层）：

| 层 | Hook 目标 | 稳定性 | 作用 |
|---|---|---|---|
| L1 | `nb5.h#a(Context, Boolean)` | MEDIUM | 把 `forceTextureView` 参数强制为 `true`，主防线 |
| L0 | `vt4.a#a(Object,String,boolean)` / `b(String,T,boolean)` | MEDIUM | 在 ssconfig 解析时把 `video_view_config_v613` 的 `enableSurfaceView` 置为 `true` |
| L2 | `TTPlayerViewHelper#isEnableSurfaceView(Context)` / `TTPlayerView#<init>` | HIGH | 服务端若开启 TTPlayerView，仍强制 TTTextureView |

### 2. 弹幕过滤

红果弹幕是**带时间戳的 UGC 评论**，由独立的 KMP 弹幕引擎渲染（详见下文「弹幕子系统」）。
模块在弹幕数据进入引擎前完成过滤：

| 规则 | 说明 | 默认 |
|---|---|---|
| **关键词过滤** | 弹幕包含任一关键词即不显示。匹配时忽略大小写、空格、全角/半角差异（`加 微 信` ≡ `加微信`，`ＡＢＣ` ≡ `abc`） | 开 |
| **重复刷屏折叠** | 同一内容在滑动时间窗内重复出现达到阈值后，只保留前 N 条 | 窗口 10 s，阈值 4 次，保留 1 条 |

**数据流与 Hook 点**：

```
DanmakuRequestHelper.b(timeMs, from, cursor, cb)        ← 网络：按时间窗分页拉取
  └ DanmakuDataRepository.e(start, end, List<VideoDanmaku>)
      └ p(Long, Long, List)     已举报 ID → 按 ID 去重 → 合并
          └ v(List)             重建全量快照   ← ★ L1：关键词 + 重复折叠
DanmakuDataRepository.f(long)  按播放进度取出到点的弹幕
  └ engine.s1.c(long)          逐条投递
      └ DDanmakuEngine.p(List)                ← ★ L2：关键词兜底
          └ DDanmakuRLScrollLayer → Compose 绘制
```

`v(List)` 是全量快照的唯一重建入口，所有入库路径（`p` / `r` / `b` / `x` / `release`）都经过它，
所以在这里过滤，屏幕层、弹幕列表页和引擎看到的数据完全一致。重复折叠需要看到全量
历史，因此只在 L1 做；引擎投递是逐条到达的，L2 只做关键词。

**与官方「屏蔽词」的关系**：红果自带屏蔽词功能（`DanmakuBlockedWordDataCenter`），
但它是简单子串匹配、受 ssconfig 开关控制，且**完全不处理重复刷屏**。本模块的规则独立于官方设置，两者可同时生效。

## 安装

1. 安装 [release/hongguofix-2.1.0.apk](release/hongguofix-2.1.0.apk)（与 v2.0.0 同一签名，可直接覆盖）
2. 在 LSPosed 管理器中启用模块
3. **勾选作用域 `com.phoenix.read`** ← 最容易漏
4. 强制停止红果短剧后重新打开
5. 在桌面打开「红果修复」配置弹幕过滤的关键词和阈值

> LSPosed 侧模块注册状态可能丢失。若功能失效，先确认模块在 LSPosed 列表中处于启用状态。

## 日志

```bash
adb logcat | findstr HongguoTexFix     # Windows
adb logcat | grep HongguoTexFix        # Linux / macOS
```

生效标志示例：

```text
# 功能一
[RESOLVE] Feature1 L1 nb5.h#a(Context,Boolean) stability=MEDIUM

# 功能二
[RESOLVE] Feature2 L1 com.dragon.community.kmp_video_danmaku.repository.DanmakuDataRepository#v(List) stability=MEDIUM
[RESOLVE] Feature2 VideoDanmaku fields id=true text=true time=true
[INIT]    Feature2 config: enabled=true keyword=true(2 words) flood=true(window=10000ms count=4 keep=1) v1
[CALL]    L1 snapshot 120 -> 97
```

若看到 `fields id=false`，说明目标 App 版本的 `VideoDanmaku` 字段名已变化，模块会安全地不安装该 Hook。

## 构建

```bash
./gradlew assembleRelease          # 产物：app/build/outputs/apk/release/app-release-unsigned.apk
./gradlew :app:testReleaseUnitTest # 过滤规则的 JVM 单元测试
```

需要 JDK 17+、Android SDK（compileSdk 36、build-tools 36）。
在 `local.properties` 中配置 `sdk.dir` 指向本机 Android SDK。

## 工程结构

```text
app/src/main/java/com/zcode/hongguofix/
├─ ModuleMain.java                   入口
├─ FeatureGuard.java                 功能隔离
├─ ProcessRouter.java                进程判定，只处理主进程
├─ ReflectUtils.java                 反射封装
├─ LogUtils.java                     统一日志
├─ DanmakuFilterEngine.java          过滤规则（纯 Java，可单元测试）
├─ DanmakuFilterConfig.java          目标进程侧的配置读取
├─ DanmakuFilterSettings.java        配置存储
├─ DanmakuFilterProvider.java        ContentProvider，跨进程只读配置
├─ DanmakuFilterSettingsActivity.java 设置界面（原生控件，无 UI 依赖）
└─ hooks/
   ├─ RenderPathHook.java            功能一：灰屏（三层）
   └─ DanmakuFilterHook.java         功能二：弹幕过滤（两层）

app/src/main/resources/META-INF/xposed/
├─ java_init.list / scope.list / module.prop
```

## 弹幕子系统（7.4.5.32 逆向分析）

### 包结构

红果同时打包了两套弹幕实现：

| 包 | 说明 |
|---|---|
| `com.bytedance.kmp.danmaku.*` | **KMP 弹幕引擎**（与抖音共用的跨平台库）：`engine.core.DDanmakuEngine`、`engine.layer.DDanmakuRLScrollLayer`、`render.DDanmakuRenderOperator`、`engine.driver/time/interact` |
| `com.dragon.community.kmp_video_danmaku.*` | **业务层**：`repository.DanmakuDataRepository`、`engine.s1`、`list.DanmakuRequestHelper`、`impl.blocked_word`、`publish`、`config.VideoDanmakuConfig` |
| `com.dragon.community.impl.danmaku.*` | 旧实现（`DanmakuDataManager`、`MeteorDanmakuEngineAdapter`），由 `IVideoDanmakuKmpEngineV737.enable` 开关切换 |
| `com.dragon.read.rpc.model.*` / `rpc.kmp.community.model.*` | 网络模型 |

> 注意区分：`com.bytedance.ies.bullet.*` 是**评论区 SDK**（"bullet" 在字节内部指评论），与弹幕无关。

### 数据来源

- **请求** `GetDanmakuCommentRequest(itemId, bookId, startTime, totalTime, itemVersion)`
- **响应** `GetDanmakuCommentData{ comments: List<NovelComment>, curEndTime, nextStartTime, hasMore }` — 游标式分页，按时间窗拉取
- **单条弹幕** `NovelComment`：`text`（内容）、`offsetTime`（视频内偏移）、`commentId`、`userInfo`、`diggCount` 等 100+ 字段，与书评共用模型
- 拉取触发：`DanmakuRequestHelper.b(long timeMs, RequestFrom, String cursor, cb)`，`RequestFrom` 含 `ON_SEEK_FINISH` 等

### 数据模型

**`VideoDanmaku`**（业务层，字段名为 DEX 真实名）：

| 字段 | 类型 | 含义 |
|---|---|---|
| `c` | String | 弹幕 ID |
| `d` | String | 弹幕文本（渲染时 `\n` 替换为空格） |
| `y` | long | 出现时间（ms） |
| `h` | String | 投票 PK 分组 key（null = 普通弹幕） |
| `f` | `es2.g0` | 富样式 |
| `D` / `j` | bool / enum | 投票阵营 |

**`gx0.b`**（引擎层弹幕项）：`a : gx0.a { a=id(String), b=text(String), c=time(long), d=double, e=int, f=bool }`。
`gx0.b` 自身字段：`a`=数据、`b/p/q/r/s`=引擎运行时状态位（`p` 在 `DDanmakuEngine.p()` 中表示「已显示」）、`s`=所属图层。

### 引擎

- **`DDanmakuEngine`**：`p(List)` 投递 → `B(item)` 选层 → `v()` 分发到 `DDanmakuRLScrollLayer`（右→左滚动层）→ `DDanmakuRenderOperator` 用 **Compose** 绘制（`DDanmakuEngine.Content` @ `DDanmakuEngine.kt:411`）
- **驱动**：`DDanmakuDriveOperator`（帧循环与播放状态 `DDanmakuPlayerState`）、`DDanmakuTimeOperator`（播放进度同步，`tryUpdateTime` 投递到驱动线程）
- **官方过滤器**：`DDanmakuEngine.registerFilter` 注册 `fx0.b { a(item): boolean; b(): DDanmakuFilterType }`，类型有 `BLOCK_WORDS` / `DISLIKE_IDS` / `DISLIKE_TEXT` / `REPORT_IDS` / `REPORT_TEXT` / `ENGINE_INPUT`
- **删除**：`deleteDanmaku` / `deleteDanmakuById`

### 仓库 `DanmakuDataRepository`

- 内存中的全量快照 `f106631q`（按时间排序的索引 + 可见列表），由 `v(List)` 重建
- `p(Long, Long, List)`：新数据入库的汇聚点。依次做：海外模式空文本过滤 → 剔除已举报 ID（`aw2.b.a()` 读 `"reported_comment_ids"`）→ 按 ID 去重 → 合并进时间分段
- `f(long)`：按播放位置取出到点的弹幕
- `r(Function1)` / `w(Function1)`：按谓词批量移除
- `cw2.a.c(List, visible)`：投票 PK 弹幕的放行控制

### 官方屏蔽词

`impl.blocked_word.b.a(text)`：

```java
if (!settings.k() || !DanmakuBlockedWordDataCenter.enabled) return false;
for (word : blockedWords) if (text.contains(word, ignoreCase=true)) return true;
```

- 受 ssconfig 开关 + 用户开关双重控制，词长受 `VideoDanmakuBlockWordConfig{blockWordMinLength, blockWordMaxLength}` 限制
- 仅子串匹配；词库会同步到服务端（`uploadBlockedWordConfig`）
- **不处理重复刷屏**

### 用户设置

`VideoDanmakuConfig`：`DanmakuLineCount`（行数）、`DanmakuTextSize`（字号）、`DanmakuSpeed`（速度）、`DanmakuLineSpace`（行距）。
相关 ssconfig 约 50 个（`IVideoDanmaku*`），如 `IVideoDanmakuKmpEngineV737{enable, composeOpt, driverFix, renderAllocOpt, styleFastPath, frameLoopKeyFix}`。

## 已知限制

- 弹幕的**重复折叠**基于文本完全相同（规范化后）；近似文本（如「前方高能」与「前方高能！！」）不视为重复
- 自己发送的弹幕若命中关键词或重复规则同样会被过滤
- 过滤只作用于 KMP 弹幕引擎路径；若红果切回旧 `MeteorDanmakuEngineAdapter`，L2 兜底仍做关键词过滤，但重复折叠不生效
- App 更新后混淆名（`nb5.h`、`vt4.a`、`v`/`p`）可能变化；模块找不到目标时会安全地不安装，日志会给出 `[FAIL]`

## 免责声明

本模块仅用于个人设备问题诊断与技术学习，请勿用于商业或侵权用途。
