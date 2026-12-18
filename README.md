# 缺卡终结者（CloudCheckinGuard）

**缺卡终结者** 是一款 Android 打卡提醒应用。它从云之家和微信通知中识别打卡时间、地点，到点仍未检测到打卡时弹出提醒，并跟随系统情景模式控制响铃和振动。

- 语言：Kotlin + Jetpack Compose（Material 3）
- 最低系统：Android 8.0（API 26）
- 目标系统：Android 15（API 35）编译目标，兼容 Android 17 新系统，面向最新国产 ROM（HyperOS / HarmonyOS / ColorOS / OriginOS 等）做了保活与权限跳转适配
- 界面：奶油白 + 暖橙配色、圆角卡片、爱心图标

---

## 一、默认规则（全部可在设置里改）

| 时段 | 监测窗口（收到打卡即算已打卡） | 未打卡开始提醒 | 提醒截止 |
| --- | --- | --- | --- |
| 上午 · 上班 | 02:30 – 08:10 | 08:11 | 12:00 |
| 下午 · 下班 | 17:30 – 23:20 | 23:30 | 次日 02:00 |

事件驱动逻辑（无后台轮询）：

1. **收到打卡通知**
   - 从 1.3.7 起，实时接收和补扫都先检查包名。默认监控云之家 `com.kdweibo.client` / `com.kingdee.eas.ttalk`、微信 `com.tencent.mm`。列表外的应用只核对来源，跳过标题、正文和消息列表，也不会保存或清除这些通知。
   - 监控应用的通知匹配到“打卡成功”或“签到成功”等设定的关键词后才记录打卡。
   - 用正则解析 `打卡时间：HH:mm:ss` 与 `打卡地点：…`（解析不到时间就用系统当前时间）
   - 按打卡时刻归类：落在 `[上班开始, 上班提醒截止)` → 上班；落在 `[下班开始, 下班提醒截止)` → 下班；其余 → 其他（只记录不参与提醒）
   - 同一业务日 + 同一秒 + 同一时段去重，避免重复记录
   - 写入记录并持久化当日状态，清除"稍后提醒"倒计时
   - **立即事件通知前台服务**：停止正在进行的响铃、释放音频焦点 / 震动 / WakeLock、清除提醒通知、刷新状态栏，并重排下一次定时任务
   - 兼容微信等 MessagingStyle 通知（会解析 `EXTRA_MESSAGES` 消息列表）；微信/QQ 通知识别后**不会清除原消息**，只清云之家等打卡应用的原通知
   - **清除云之家原通知**（`cancelNotification`）
   - 发一条"已记录 · 今日上班已打卡 08:05"确认通知
2. **状态栏常驻通知**（低优先级、静默，由前台服务维持）：
   - 上班已打卡后标题变为 **"今日上班已打卡 08:05"**
   - 两次都打完 → "今日打卡已完成"
   - 未打卡时显示"打卡守护中 / 正在监测上班打卡，截止 08:10"
   - 通知使用权关闭时提示授权。已授权但监听未连接时，应用尝试重新连接，成功后补扫通知栏内仍保留的打卡通知。
   - 从 1.3.9 起，应用回到前台、守护服务启动或监听断开时会检查连接。在约第 1、4、10 秒发起重连请求。Android 14 及以上系统在第二次尝试时会先解绑本应用的监听服务，再立即请求重新绑定。此操作不更改系统通知使用权和监控列表。连接成功、撤销授权或暂停守护都会停止重试。
3. **每日定时检查（AlarmManager 事件）**：
   - 启动 / 重启 / 设置变更 / 每次事件后，都会注册 4 个每日任务：上班提醒开始（默认 08:11）、上班提醒截止（12:00）、下班提醒开始（23:30）、下班提醒截止（次日 02:00），另加可选的"稍后提醒"一次性任务
   - 到点由 `AlarmReceiver` 唤醒服务，**直接读取本地记录**：该时段已打卡 → 只更新状态栏正常反馈；无记录 → 启动响铃警报
   - 使用 `setExactAndAllowWhileIdle(RTC_WAKEUP)` + `USE_EXACT_ALARM`（Android 13+ 自动授予；12/12L 用 `SCHEDULE_EXACT_ALARM`），没有精确闹钟权限时降级为 `setAndAllowWhileIdle`，首页会提示去开启
4. **未打卡警报期间**：
   - 每轮：响 `ringDurationSec` 秒 → 静默 `ringRestSec` 秒 → 循环
   - 仅此时持有 WakeLock：`PARTIAL_WAKE_LOCK` 保持 CPU（最长 4 小时兜底），每轮短暂点亮屏幕（10 秒自动释放）
   - 1.3.4 起跟随系统情景模式。静音时只弹窗，振动时弹窗并振动，铃声模式下同时响铃和振动。以前的“仅震动”和“同时震动”选项由系统模式统一控制。
   - 1.3.6 起，在弹窗或通知栏点 **我马上去打** 会打开云之家并静默等待 5 分钟。打开应用不会生成打卡记录。若未能打开，应用会提示手动打开，仍保留下一次检查。
   - 若仍未检测到打卡，每隔 5 分钟弹窗并振动一次，静音模式下只弹窗。弹窗按设置的每轮时长自动收起。收到对应打卡通知、手动补录对应时段或达到本时段截止时间后结束。升级时如果当前时段已在旧版点过“我马上去打”，从升级后首次检查开始静默等待 5 分钟。
   - 选择 **5分钟后通知我** 会暂停 5 分钟，不打开云之家。首次选择时仍按系统情景模式再次提醒。在无声循环期间选择此项，后续继续无声提醒。有精确闹钟权限时使用一次性系统闹钟，系统可能显示下一次闹钟时间。
   - 从 1.3.8 起，弹窗同时显示本轮播放音量和系统闹钟档位。音量键每次调节本轮音量 10 个百分点，每轮结束后恢复初始值。2 秒内连按 3 次音量减可停止本次声音和振动，弹窗保留。按音量加可恢复，仍遵循系统情景模式和无声跟进规则。
   - 本轮音量已达 100% 时，如果声音仍然很小，松开后再按音量加可调高系统闹钟音量。此操作会影响其他闹钟。也可以通过弹窗或设置页进入系统声音设置，手动调整闹钟音量。应用不会自行提高或降低系统音量。
   - 收到对应时段打卡通知后自动停止响铃、释放全部资源并清除提醒通知；到截止时间闹钟也会自动停止
5. **业务日**：凌晨 0 点到 02:30 之间算前一天，这样 23:30 之后的提醒和 00:xx 的下班补卡都能正确归属。
6. **重启恢复**：`BootReceiver` 在开机 / 应用更新后重新注册全部闹钟并拉起前台服务；若此时正处于未打卡提醒窗口内会立即补响。
7. **先打卡后授权/安装的回填**：`onListenerConnected` 会扫描通知栏中仍然存在的通知（`activeNotifications`，并在 1.5 秒后补扫一次），若发现云之家打卡成功通知会立即补记录、清除原通知、停止正在进行的响铃并刷新状态栏。前提是该打卡通知还留在通知栏；如果已被手动划掉、被原应用撤回，或在部分新系统/ROM 上绑定前通知不返回，则无法补录（系统不提供历史通知读取能力）。
8. **手动补录**：记录页右上角“＋ 手动新增”可选择上班/下班时段、打卡时间与地点并保存为记录（来源标记“手动新增”）；保存后同步更新当日状态、清除“稍后提醒”，并通知服务刷新状态栏、停止对应时段的未打卡警报、重排下一次定时任务。

---

## 二、目录结构

```
CloudCheckinGuard/
├─ settings.gradle.kts / build.gradle.kts / gradle.properties
├─ gradlew / gradlew.bat / gradle/wrapper/…
└─ app/
   ├─ build.gradle.kts
   └─ src/main/
      ├─ AndroidManifest.xml
      ├─ res/…（主题、图标、通知小图标）
      └─ java/com/warmguard/checkin/
         ├─ MainActivity.kt                  单 Activity + 三个 Tab
         ├─ data/
         │  ├─ Models.kt                     Config / DayState / CheckInRecord
         │  ├─ ConfigStore.kt                设置持久化
         │  └─ RecordStore.kt                状态、记录、最近通知缓存
         ├─ service/
         │  ├─ CheckInNotificationListener.kt  通知监听 + 解析 + 去重 + 清除原通知 + 权限断开提示
         │  ├─ GuardService.kt               前台守护服务（事件驱动，无常驻轮询）
         │  ├─ AlarmScheduler.kt             每日定时任务注册（AlarmManager）
         │  ├─ AlarmReceiver.kt              定时任务广播接收
         │  ├─ PanicController.kt            响铃/震动/亮屏/按需 WakeLock
         │  └─ BootReceiver.kt               开机 / 更新后恢复闹钟并自启动
         ├─ ui/
         │  ├─ Theme.kt / Components.kt      暖心配色与通用控件
         │  ├─ HomeScreen.kt                 首页：今日状态、倒计时、权限引导
         │  ├─ RecordsScreen.kt              打卡记录时间线 + 手动新增打卡记录（选时段/时间/地点）
         │  └─ SettingsScreen.kt             全部自定义项
         └─ util/
            ├─ TimeUtil.kt / Notifier.kt / OemCompat.kt
```

---

## 三、构建（本机环境已装好，已编译通过）

本机已安装（2026-12-18）：
- **JDK 17**：`E:\AndroidDev\jdk-17`（Temurin 17.0.21.1，已写入用户环境变量 `JAVA_HOME`）
- **Android SDK**：`E:\AndroidDev\sdk`（platform-tools、platforms;android-35、build-tools;35.0.0、已接受全部 license，已写入 `ANDROID_HOME` / `ANDROID_SDK_ROOT`）
- **Gradle 8.9**：由 gradle wrapper 自动下载，缓存目录 `E:\AI_Data\gradle`（沿用系统已有的 `GRADLE_USER_HOME`）
- 项目内 `local.properties` 已指向 `E:/AndroidDev/sdk`

本地正式签名 APK 为 `dist/缺卡终结者-v1.3.9.apk`（约 11 MB，包名 `com.warmguard.checkin`，应用名“缺卡终结者”，targetSdk 35，versionCode 14 / versionName 1.3.9）。
- Keystore：`keystore/queKaRelease.jks`（alias `quekaz`，RSA 2048，有效期至 2056 年），密码配置在根目录 `keystore.properties`（两者已在 `.gitignore` 中排除，不进入 GitHub；GitHub Actions 通过仓库 Secrets 注入签名）
- 证书：`CN=QueKaZhongJieZhe, OU=Personal, O=Personal, L=Huaihua, ST=Hunan, C=CN`，APK 使用 v2 签名方案
- 正式版与旧 debug 版签名不同。已安装 1.1.0 及以后同签名正式版的用户可直接覆盖安装，命令为 `adb install -r "dist/缺卡终结者-v1.3.9.apk"`。卸载旧 debug 版会清空应用内记录。
- 请妥善保存 `keystore/queKaRelease.jks` 与 `keystore.properties`，以后升级必须用同一签名

重新编译（Git Bash，旧终端需重开以继承新的环境变量）：

```bash
cd CloudCheckinGuard
./gradlew.bat assembleRelease   # 产出 app/build/outputs/apk/release/app-release.apk
```

**方式 A：Android Studio（推荐）**

1. 安装 Android Studio Ladybug（2024.2）或更新版本（自带 JDK 17+ 与 Android SDK）。
2. `File → Open` 选择 `CloudCheckinGuard` 目录，等待 Gradle Sync（首次会联网下载 Gradle 8.9、AGP 8.7.2、Compose 依赖）。
3. `Build → Build App Bundle(s) / APK(s) → Build APK(s)`。
4. 产物：`app/build/outputs/apk/release/app-release.apk`（正式签名），传到手机安装（或 `adb install -r app-release.apk`）。

**方式 B：命令行**

```powershell
# 需要：JAVA_HOME 指向 JDK 17+；ANDROID_HOME 指向 Android SDK（已装 platform-tools / platforms;android-35 / build-tools;35.x）
cd CloudCheckinGuard
.\gradlew.bat assembleDebug
```

> 说明：首次构建（Gradle 8.9 + AGP 8.7.2 + Compose 依赖下载）耗时约 6 分半，`assembleDebug` 已实测 BUILD SUCCESSFUL；后续增量构建会快很多。

---

## 四、首次使用 · 权限设置（缺一不可）

打开 App 后按 **首页 → "让守护更稳一点"** 的卡片逐项开启（点击就直接跳到对应系统页面）：

| 权限 | 作用 | 不开的后果 |
| --- | --- | --- |
| 通知使用权 | 识别监控列表中应用的打卡通知 | 无法自动记录 |
| 通知权限（Android 13+） | 显示状态与提醒通知 | 看不到状态栏提示 |
| 全屏通知（Android 14+） | 允许锁屏显示打卡提醒 | 可通过提醒通知操作 |
| 电池优化 → 无限制 | 防止后台被冻结 | 可能延迟或漏掉提醒 |
| 精确闹钟 | 深度休眠时准点触发上下班检查（Android 13+ 默认允许，首页可核对） | 提醒可能被系统延后 |
| 自启动 / 后台运行 | 开机自启、被杀后恢复 | 重启手机后不再守护 |
| 最近任务锁定（手动） | 防止一键清理杀掉服务 | 同上 |

国产 ROM 额外手动确认：

- **小米 / Redmi（HyperOS）**：应用信息 → 自启动 允许；省电策略 → 无限制；最近任务下拉 → 锁定
- **华为 / 荣耀**：应用启动管理 → 改为手动管理，打开"自启动、关联启动、后台活动"
- **OPPO / 一加 / Realme**：耗电管理 → 允许自启动、允许后台运行 / 完全允许后台行为
- **vivo / iQOO**：电池 → 后台耗电管理 → 允许后台高耗电；i管家 → 自启动管理
- 通知使用权在各家系统里的位置名称略有不同（"通知使用权 / 通知读取权限 / 设备与隐私"），用首页按钮跳转最省事

---

## 五、如何测试（不用真的等到 8:11）

**方法 1　手动测试提醒**

在“设置 → 手动测试提醒”点“立即测试”。即使已打卡、守护已暂停或不在提醒时段，也能测试当前系统情景模式、弹窗、通知按钮、响铃、振动和音量键。测试不写入打卡记录，不会让真实提醒静音。真实提醒到点时优先处理。

测试持续 30 秒。点“我马上去打”会打开云之家并结束测试，不启动真实循环。点“5分钟后通知我”会单独安排下一次测试。弹窗中 2 秒内连按 3 次音量减可停止本次声音和振动。要验证微信、云之家通知读取，请使用下面的通知测试。

**方法 2　用 adb 验证监控范围**

保持默认监控列表，确认 `com.android.shell` 不在列表中，再执行下面的命令。

```bash
adb shell cmd notification post -S bigtext -t "云之家消息提示" tag "打卡成功"
```

该通知应留在系统通知栏。应用内的最近通知、打卡记录和当日状态均应保持不变。

**方法 3　查看监控应用的通知**

设置页的“监控应用的最近通知”显示监听连接状态和监控应用最近 6 条新通知的摘要，包括未匹配关键词的通知。补扫的旧通知不会加入这个列表。连接后可用列表中的应用发一条普通通知，核对包名和匹配结果。

从最近任务划掉应用再打开，若通知使用权仍开启，应用会自动尝试重连。约 18 秒后仍未收到系统的连接确认，就会停止本轮重试。此时可以在“设置 → 监控应用的最近通知”点“重试连接”，并检查系统是否允许自启动和后台运行。系统清理进程期间，已被划掉或撤回的通知无法补录。

---

## 六、自定义项一览（设置 Tab）

- **打卡时间窗口**：上班开始 / 截止 / 未打卡提醒 / 提醒截止；下班开始 / 截止 / 未打卡提醒 / 提醒截止（点击弹 24 小时时间选择器，"次日"时间会自动保留）
- **提醒方式**可设置每轮时长（3–60 秒）、间隔（0–60 秒）、声音（闹钟、铃声或蜂鸣）和初始播放音量（10–100%）。
- **监控与保活**：守护总开关；清除云之家原通知；记录后发确认通知；开机自启动（平时不做后台轮询，到点由系统闹钟唤醒）
- **识别规则** 支持多个包名和关键词。留空包名列表将停止自动识别所有应用。如果只需要云之家，请移除微信 `com.tencent.mm`。升级后首次加载配置和修改列表时会清除范围外的通知缓存和打卡记录中的相关通知原文，保留已有打卡记录及状态。
- **清空记录**　记录页和设置页共用确认弹窗。确认后永久清空历史记录，同时重置本业务日的打卡、停止提醒、静音和暂停状态。已开启守护且处于提醒时段时，会立即重新提醒。监听服务重连时跳过清空前发布的旧通知。

---

## 八、自动更新（GitHub 仓库 + Actions）

- 仓库地址：<https://github.com/helloword4381/quekazhongjiezhe>
- 工作流：`.github/workflows/build-apk.yml`，推送 `main` 后自动使用 Secrets 中的正式 keystore 构建 `assembleRelease`，校验签名后把 APK 复制为 `release/QuKaZhongJieZhe.apk`，并生成 `release/version.json`（versionName / versionCode / md5 / downloadUrl）提交回仓库，同时创建 GitHub Release。
- 客户端（`update/UpdateManager.kt`）：
  1. 启动时静默检查、设置页“检查更新”可手动检查；按 `versionCode` 判断是否有新版本。
  2. 依次尝试 raw.githubusercontent → jsDelivr → ghfast 代理三个源读取 `release/version.json`。
  3. 点击“下载更新”后断点续传下载 APK，校验 MD5 通过才进入“下载完成”；下载失败会自动切换下一个源。
  4. 点击“立即安装”：首次需要在系统里允许“安装未知应用”，随后通过 FileProvider 调起系统安装器覆盖升级（同签名，打卡记录与设置保留）。
- 发布新版本流程：修改 `app/build.gradle.kts` 的 `versionCode`（必须递增）与 `versionName` → 提交并推送到 `main` → 等 Actions 构建完成（约几分钟）→ 已装旧版的手机打开应用会自动弹出新版本提示。
- 仓库 Secrets：`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`（已配置，对应本地 `keystore/queKaRelease.jks`）。

---

## 七、省电说明与已知限制

- 平时前台服务只维持常驻通知，**不轮询、不持有 WakeLock**；只有打卡通知回调、系统闹钟到点、用户操作这三类事件才会唤醒逻辑。耗电只发生在真正确认未打卡并响铃的警报期间（此时按需持有 WakeLock，结束立即释放）。
- 提醒依赖"云之家确实发出了通知"。如果云之家被关了通知权限，或者打卡是静默完成的，本应用无法感知。
- 使用其他应用时，系统可能显示横幅。点击通知打开弹窗后才可使用音量键快捷操作。锁屏未弹出时，检查通知权限、全屏通知和“未打卡提醒”通知渠道。
- 声音和振动受系统闹钟音量、振动设置和勿扰模式限制。
- "自启动""最近任务锁定"等设置无法由应用自动检测，首页以中性按钮呈现，需要手动完成一次。
- 本应用只读取通知内容做本地记录，不联网、不上传任何数据。
