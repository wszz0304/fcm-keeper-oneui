# FCM Keeper · FCM 监控

让**国行三星手机在不开代理的情况下也能及时收到 Google 推送（FCM）**，并用一个 App 实时看到推送是否正常。

原作 [Laiqingde/fcm-keeper](https://github.com/Laiqingde/fcm-keeper)（作者 Sl11p）。本分支（`feat/oneui-ui`）在 ONE UI 上做了一轮功能与界面改造：
界面全量改成 Jetpack Compose、新增 2×2 / 4×2 桌面小组件、港版自适应保活、root / Shizuku 双通道、FCM 应用管理与电池白名单自动维持，详见下面的「本分支新增的功能」。

当前版本 **0.9.4**（versionCode 28，守护程序 0.9.0），更新详情见 [Releases](https://github.com/wszz0304/fcm-keeper-oneui/releases)。

需要 root 或 [Shizuku](https://github.com/RikkaApps/Shizuku)，两者都没有时只能看监控、不能保活。已在 Galaxy Z Fold8 Ultra（SM-F9760，国行 CHC 固件，Android 17，KernelSU）
与 Galaxy Note20 Ultra（SM-N9860，港版 TGY 移植 ONE UI 9 / Android 17，KernelSU-Next）上验证。

<p>
<img src="docs/images/home.png" width="240" alt="首页：状态卡、今日数字、推送延迟 24 小时">
<img src="docs/images/charts.png" width="240" alt="点图表进入详细模式，可双指缩放">
<img src="docs/images/log.png" width="240" alt="事件日志：时间轴、按级别着色">
</p>
<p>
<img src="docs/images/apps.png" width="240" alt="应用管理：全部/用户/系统切换与状态筛选">
<img src="docs/images/settings.png" width="240" alt="设置：权限、外观、运行、桌面小组件">
<img src="docs/images/widget.png" width="240" alt="桌面小组件：2×2 与 4×2，底色与 OneUI 电池小组件一致">
</p>

---

## 为什么需要它

在国内用国行三星手机，即使装好了 Google Play 服务，推送也常常收不到或要等很久。原因有两层：

1. **三星国行系统会主动切断 Google Play 服务的联网。** system_server 里有一个 `GmsAlarmManager` 组件，同时满足以下条件时，它会用系统防火墙禁止 Google Play 服务、Google 配置更新、Google 日历同步联网，并限制它们的后台任务：
   - 系统区域是中国（`ro.csc.country_code=CHINA`）；
   - 默认通话卡是中国的 SIM 卡（ICCID 以 8986/8985 开头）；
   - 访问不了 `https://www.google.com/`；
   - **没在充电**。

   所以常见的现象是：开着代理、或者插着充电器时推送正常；拔掉充电器、关掉代理后，推送就断了。设备维护里看似相关的开关在这个机制上不起作用。

2. **推送长连接容易「假在线」。** 在移动网络下，Google Play 服务大约 14 分钟才发一次心跳。连接如果被中间网络悄悄断掉，最坏要十几分钟才会发现，这期间的推送都积压在服务器上。

另外，`mtalk.google.com`（FCM 的长连接服务器）目前在国内多数网络下**可以直连**，不需要代理。实测在联通宽带和联通移动网络下都能连上，只是偶尔会被中断。

完整的分析过程和证据见 [docs/how-it-works.md](docs/how-it-works.md)。

## 它做了什么

一个守护程序在后台巡检，周期按状态自适应：连接正常且空闲时国行 10 分钟 / 港版 15 分钟瞄一眼，真失活才转 60 秒一轮抢救：

| 问题 | 处理 |
|---|---|
| 三星把 Google Play 服务的联网切断了 | 以系统身份调用三星用的同一个接口，把相关应用的联网**重新放开**。不伪造充电状态，不影响其他应用 |
| 三星的防火墙规则被重建 | 在防火墙链最前面放行 DNS（53）和 FCM 端口（5228~5230），作为兜底 |
| 长连接假在线 | 让 Google Play 服务立刻发一次心跳，15 秒内没回应就判定为假在线，**强制断开并重连** |
| 某个推送服务器地址一直连不上 | 自动探测可直连的服务器地址，挑最快的写入 hosts（运行时挂载，重启即还原） |

「FCM 监控」App 负责：

- 显示推送是否正常（绿 / 黄 / 红），通知栏常驻状态；
- 推送延迟 24 小时散点图、连接与三星拦截的 24 小时时间带、今日推送数和断线次数、最近推送列表；
- 启动、停止守护程序，立即检查，查看日志；
- **守护程序内置在 App 里**：拿到 root 后自动释放并启动，App 升级时守护程序随之升级。

App 被杀后台**不影响**保活，守护程序是独立的 root 进程。

## 本分支新增的功能

原作解决的是「守护程序怎么把 FCM 救回来」；本分支补齐了一台机器长期使用时真正会遇到的东西。

**界面与导航**

- 整套界面用 **Jetpack Compose** 写成（图表仍是自绘 View，用 `AndroidView` 包进来）。
- 状态栏 / 导航栏图标按主题自动明暗，浅色深色都不再「看不清」；外观三选（跟随系统 / 浅色 / 深色）。
- 底部改为悬浮胶囊导航（详情 / 日志 / 应用 / 设置），向下滑动自动隐藏、向上滑动回来。
- 推送列表每页 100 条，分组可折叠；图表按像素抽样绘制，点图表进入详细模式，支持双击放大与双指缩放。
- 详情页上下贴边、分组卡片，块之间带分隔线，底部信息贴底；日志页改成时间轴，按级别着色，可「只看异常」。
- 图表的横轴时间：1 分钟以内的点给精确时刻，更久只给相对时间，过近的点自动避让不重叠。
- 首页「今日推送 / 今日断线 / 自动放开拦截」三张数字卡可点进去看明细，空态不占整屏。
- 首次启动有欢迎页：正文能滚动，按钮钉在底部，10 秒倒计时且要翻到底才能点「开始使用」。
- 设置改为分组列表积木；关于并入设置子级；可开关显示包名 / 版本 / 设备 / API 等信息；支持一键「恢复默认设置」。
- 同行按钮用低饱和的分色区分（并与背景保持对比），文中链接改成按钮样式；子级页面顶栏返回，「设置」不再是一层弹窗。

**加功能的位置**

- 设置里加一行：在 `ui/SettingsScreen.kt` 对应分组的 `SettingsGroup("…") { … }` 里写一行 `row(...)` 或 `toggle(...)`，
  分隔线由 `SettingsGroup` 自动插，不用再手写 `HRule`；需要特殊内容用 `custom { … }`。
- 加一个页面：在 `ui/Model.kt` 的 `Route` 里加一项，再到 `MainActivity.App()` 的 `when (route)` 里挂一个 `@Composable` 分支即可。

**桌面小组件**

- 两种尺寸：**2×2**（状态 + 直连/已连时长 + 今日推送 + 断线/放开 + 更新时间）与 **4×2**（状态 + 提权方式 + 手动刷新 + 三列计数 + 页脚）。
- 两版风格：「详细内容」开关（默认开）。开＝多显示巡检/心跳、最近推送与今日超时、上次断线，并带一条分隔线；关＝简洁版，只留核心几行，2×2 的状态时间挪到刷新按钮左侧。
- 背景三选：**自动**、**全透明**、**白色玻璃**（20/40/60/80/100 五档透明度）；文字颜色自动 / 白 / 黑。
- 「自动」实测对齐 OneUI 自带电池小组件：读三星 `/data/system/users/0/wallpaper_colors_info/home_phone.xml` 的区域平均色判亮暗，固定用 60% 白（亮壁纸）或 40% 白（暗壁纸），透明度 ≥ 20 时统一深色字保证对比；非三星 ROM 退到系统深浅色。
- 外观不做自绘圆角与阴影：底图铺满整块，圆角完全交给 OneUI 桌面裁剪，因此和同屏的系统小组件边缘一致；文字用细描边代替模糊阴影，避免发虚。
- 实时刷新：App 前台 10 秒、常驻服务 60 秒各推一次；点 ↻ / 亮屏 / 解锁会立刻重取；App 不在时每 5 分钟兜底。取不到新数据就沿用上次快照。
- 添加：设置 → 桌面小组件 → 「添加 2×2 / 添加 4×2」，或在桌面长按空白处手动添加。
- 两版三列数字字号统一（32sp），标签 12sp，换尺寸不会一大一小。

**港版自适应保活（叠加在低功耗之上）**

- 空闲几乎不管：自适应开着且连接正常时，只跑一次 `dumpsys GcmService` 瞄一眼连接（轻巡检），不碰防火墙、三星拦截、白名单；国行 10 分钟、港版 15 分钟一轮。
- 真失活才保活：未连接、或超过 45 分钟（港版）/ 30 分钟（国行）没有服务器数据，立刻转 60 秒一轮完整巡检并重连；连续 2 轮 `alive` 自动回空闲。
- 会记时间：每次失活按本地小时累加，同一小时累计 2 次即视为「易失活时段」，到点提前走完整巡检并每轮发心跳；记录保留 14 天自动衰减（`learn.json`）。
- 两个开关都在 设置 → 运行（仅港版显示）：「自适应保活」总开关，「空闲轻巡检」决定空闲这一档是只瞄一眼还是照旧完整巡检。改完下一轮生效，不用重启守护进程。

**后台省电（关闭 App 也保留核心）**

- 守护程序「健康自适应」：连续 4 轮（约 20 分钟）判为健康且没有拦截/断线，巡检周期才放宽到上限（国内 6 分钟、港版 10 分钟）；
  一旦出现未连接、三星拦截、白名单被降级、假在线或重连失败，立刻回到基础周期，修复后还有 10 分钟高频热期。省电只发生在「本来就好」的时候。
- 每轮不再重复跑 `dumpsys GcmService` 与 `samsungGms`（复用本轮结果），低功耗档 wakelock 从 90 秒缩到 30 秒。
- App 侧轮询自适应：前台 60 秒；切后台且开着「后台省电」时 180 秒；熄屏跳过查询。开关在 设置 → 运行 → 后台省电（`eco_poll`，默认开）。
- 状态里带 `eco` 字段：守护进程行与详情页会写「当前空闲，已降到低功耗周期」，不用猜它到底有没有在省。

**手动检查更新**

- 只在 设置 → 关于 → 检查更新 里点的时候联网一次（`api.github.com` 的 releases/latest），不做后台轮询、不强制、不推送更新提示。
- 连不上 GitHub（超时 / DNS 失败 / 被限流）就提示一句跳过，不弹错误；仓库还没发版本就直说「还没有发布版本」。
- 查到新版本弹窗列版本号与发布说明，点「去下载」用 `ACTION_VIEW` 交给系统默认浏览器，本 App 不下载、不安装、不捆绑下载器。

**提权**

- 支持 root 与 Shizuku 两条通道，同时可用时**优先 root**；可在设置里手动指定，没手动指定时，选中的方式失效会自动退回另一种（生效前会在日志里写一条）。
- 数据目录随模式走：root 模式 `/data/adb/fcm-keeper`，Shizuku 模式 `/data/local/tmp/fcm-keeper`。
- 港版固件的心跳间隔更长，自动把检测周期放宽到 5 分钟、存活窗口放宽到 3 分钟、等 Ack 延长到 25 秒；这些差异在设置 → 关于 里有一份说明。
- 守护程序的最近推送保留上限为 **800 条**，超出的按巡检周期滚动清理，不会无限涨。

**FCM 应用管理（第 4 个 tab）**

- 扫描全部声明了 `com.google.android.c2dm.intent.RECEIVE` / `com.google.firebase.MESSAGING_EVENT` 的应用（本机 42 个）。
- 下拉切换 全部 / 用户应用 / 系统应用；状态筛选 电池未优化 / 后台非活跃 / 通知关闭；支持按名称或包名搜索。
- 单个应用可一键：加入电池白名单、设为活跃分组、允许后台运行、强行停止、启动应用、移出白名单 / 恢复后台默认、
  打开通知设置、应用信息；也支持整批「一键优化」。
- 守护程序侧「自动维持」：按清单每轮复检 Doze 白名单，standby 分组与 stopped 标志每轮轮换抽查 1/6，
  被系统改回去就改回来（`app_whitelist_fixes` / `app_bucket_fixes` / `app_unstop_fixes`）。

**与 fcmfix 的关系**

[kooritea/fcmfix](https://github.com/kooritea/fcmfix) 用 LSPosed hook `system_server`，
给发往目标包的 FCM 广播补 `FLAG_INCLUDE_STOPPED_PACKAGES`。本项目不注入系统进程，改用 root 直接清掉 stopped 标志
（`dumpsys package` 读、`cmd package unstop` 复位），效果等价且不依赖 LSPosed；设置里仍会显示 fcmfix 是否安装。

## 安装与使用

1. 从 [Releases](../../releases) 下载 `FCM-Monitor-v*.apk` 并安装。
2. 打开「FCM 监控」，在 root 管理器（KernelSU / Magisk）里允许它使用 root；没有 root 就装好 [Shizuku](https://github.com/RikkaApps/Shizuku) 并在设置里切到 Shizuku 模式（首次会要求授权）。
3. 稍等片刻，App 会自动把守护程序释放到 `/data/adb/fcm-keeper` 并启动，顶部状态变成绿色的「FCM 正常」。
4. 允许 App 发送通知，状态会常驻在通知栏。

之后正常使用手机即可。建议：

- **把需要推送的 App 移出三星的「深度休眠应用」**（设置 → 电池 → 后台使用限制），否则推送送到手机后会因为 App 处于「已停止」状态而被系统丢弃（App 里会标红显示「被丢弃」）；
- 不要在设置里对需要推送的 App 点「强制停止」，原因同上。

### 主页说明

| 区域 | 含义 |
|---|---|
| 状态卡 | 绿 ✓ 正常；黄 ! 有推送延迟超过 60 秒，或三星拦截还没解除；红 ✕ 推送没连上，或守护程序没运行 |
| 今日推送 / 今日断线 / 自动放开拦截 | 今天 0 点以来的计数 |
| 推送延迟 · 24 小时 | 每个点是一条推送。纵轴是从服务器发出到手机收到的延迟。红点表示超过 60 秒或被丢弃。点按或左右拖动查看是哪个 App |
| 连接 · 24 小时 | 上条：推送连接是否在线；下条：三星是否在拦截（黄色表示在拦截，但已被放开）。灰色表示没有数据，例如守护程序没运行或手机关机 |
| 最近推送 | 最近 5 条经 FCM 送达的推送 |
| 详情 / 日志 / 应用 / 设置 | 连接和守护程序的技术细节、事件日志、FCM 应用清单、开关与「关于」（已并入设置子级） |

延迟是这样算的：FCM 消息 ID 里带有服务器发出时的时间戳（微秒），用手机收到的时间减去它。

## 注意事项

- **需要 root 或 Shizuku。** root 只在 KernelSU / KernelSU-Next 上验证过，Magisk 理论上可用（同样支持 `su -M`），但没有测试；Shizuku 模式不开 root 也能跑，权限范围比 root 小一些（改不了系统 hosts 挂载，其余功能正常）。
- **临时 root：** 如果你的 root 重启后会消失，守护程序也会随之停止。重新取得 root 后打开一次 App（或亮屏等一分钟，后台服务会自动探测 root），守护程序会被自动拉起。
- **只对三星国行有意义。** 非三星、或非国行固件没有这套拦截。不过守护程序的心跳和重连功能对所有机型都有效，App 的监控也照常可用。
- **只在一台机型上验证过。** 拦截放开用的是系统接口 `INetworkManagementService` 的事务码 91 / 92。三星系统更新后事务码可能变化，届时「自动放开拦截」会失败，日志里会写明，监控页会显示「三星拦截中」。
- **端口放行的副作用：** 被三星「联网控制」禁止的其他 App 也能做域名解析了，但它们的实际连接仍然会被拒绝。
- **推送列表只包含经 FCM 送达的推送。** 微信等 App 在进程存活时用自己的长连接收消息，这部分不经过 FCM，不会出现在列表里，属于正常现象。
- **「被丢弃」** 表示推送已经到了手机，但对应 App 处于「已停止」状态，系统不允许唤醒它，这条推送就永久丢失了。解决办法：打开一次那个 App，并把它移出深度休眠。
- **耗电：** 连接正常且空闲时国行 10 分钟 / 港版 15 分钟才唤醒一次，只做一次 `dumpsys GcmService`；只有真失活才转 60 秒一轮。实际耗电没有系统地测过，欢迎反馈。
- **不修改系统分区。** 所有改动（防火墙规则、hosts 挂载、联网放行）都在运行时生效，重启即还原。
- 本项目与 Google、三星无关。请仅在自己的设备上使用，风险自担。

## 命令行

守护程序装在 `/data/adb/fcm-keeper/`（Shizuku 模式在 `/data/local/tmp/fcm-keeper/`，命令等价）：

| 命令（root） | 作用 |
|---|---|
| `su -M -c sh /data/adb/fcm-keeper/start.sh` | 启动（已在运行则跳过） |
| `su -c sh /data/adb/fcm-keeper/stop.sh` | 停止 |
| `su -c /data/adb/fcm-keeper/fcm-keeper-run snapshot` | 输出当前全部状态（JSON，App 用的就是它） |
| `su -c /data/adb/fcm-keeper/fcm-keeper-run samsung [fix]` | 查看三星拦截状态，加 `fix` 立即放开 |
| `su -c /data/adb/fcm-keeper/fcm-keeper-run probe` | 探测可直连的 FCM 服务器地址 |
| `su -c /data/adb/fcm-keeper/fcm-keeper-run fw-clear` | 删除防火墙放行规则 |
| `su -c /data/adb/fcm-keeper/fcm-keeper-run hosts-clear` | 清除写入 hosts 的地址 |
| `su -c touch /data/adb/fcm-keeper/disable` | 暂停检查（删除该文件恢复） |

| 文件 | 内容 |
|---|---|
| `events.log` | 事件日志（启动、放开拦截、假在线、重连、换地址） |
| `status.json` | 守护程序当前状态和累计计数 |
| `history.jsonl` | 图表用的历史记录，保留 48 小时 |
| `learn.json` | 港版自适应学到的高风险小时，14 天自动衰减 |
| `adaptive` / `no-light` | 两个开关的落地文件（自适应保活 / 空闲轻巡检），由 App 增删 |

## 卸载

```sh
su -c sh /data/adb/fcm-keeper/stop.sh
su -c /data/adb/fcm-keeper/fcm-keeper-run fw-clear
su -c 'grep -q " /adb/fcm-keeper/hosts /system/etc/hosts " /proc/self/mountinfo && umount -l /system/etc/hosts'
su -c rm -rf /data/adb/fcm-keeper
```

然后卸载「FCM 监控」App。三星那边被放开的联网状态会在下次三星重新判定时恢复，或重启后恢复。

## 从源码构建

需要 Go 1.22+、JDK 17、Android SDK（API 34）。

```sh
echo "sdk.dir=/path/to/android-sdk" > app/local.properties
./build.sh        # 测试并编译守护程序 → 放进 App → 构建 APK，产物在 dist/
```

签名：在 `app/keystore.properties` 里填 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`（该文件不入库）；不提供时使用 debug 签名。

## 项目结构

```
daemon/     守护程序（Go，交叉编译为 arm64 静态二进制）
  main.go       主循环：按状态自适应巡检、心跳、假在线判定、重连
  learn.go      港版自适应：按本地小时学习易失活时段
  region.go     国行 / 港版判定与周期参数
  samsung.go    识别并放开三星的 Google Play 服务联网拦截
  firewall.go   防火墙兜底放行规则
  hosts.go      探测可直连的服务器地址、写 hosts
  history.go    24 小时历史记录
  snapshot.go   给 App 的状态快照
  wake_linux.go 能唤醒 CPU 的定时器与 wakelock
scripts/    start.sh / stop.sh
app/        「FCM 监控」安卓 App（Kotlin + Jetpack Compose；图表为自绘 View；Widget.kt 为桌面小组件）
docs/       原理说明与截图
```

## 致谢

这个项目能存在，主要功劳不在我。

- **Sl11p** —— 原作 `fcm-keeper` 的作者。三星 `GmsAlarmManager` 联网拦截的放开方式、心跳与假在线判定、
  hosts 自动换地址、Samsung 事务码 91/92 的用法，全部来自原作的分析与实现。可以说没有原作就没有这个 App。
  联系邮箱：renzhengfei@msn.com
- **Laiqingde** —— 上游仓库的维护者，本分支直接 fork 自 `Laiqingde/fcm-keeper`。
- **kooritea** —— [fcmfix](https://github.com/kooritea/fcmfix) 的作者。「向已停止的应用投递 FCM 广播」这个问题的
  定位来自该模块；本分支用 root 清 stopped 标志复刻了它的核心能力。
- **Rikka** —— [Shizuku](https://github.com/RikkaApps/Shizuku)。没有它，没有 root 的设备就只能看着监控页发呆。
- **LSPosed / KernelSU / Magisk** —— 模块与 root 生态的基石，也是本项目的测试环境。
- 以及所有在 issue 里反馈过港版、国行差异与耗电情况的人。

本分支的界面与功能改动：**XqFeng**。

原作同作者的另一个项目：[esim-local-manager](https://github.com/Laiqingde/esim-local-manager)，解除三星国行手机的 eSIM 区域和数量限制。

## 许可证

[MIT](LICENSE)
