# lockScreenHurry 技术说明

本文对应 `0.3.0` / `cn.lockscreen.hurry` 实现，更新于 2026-12-04。

## 工程与状态所有权

工程是单 Android app 模块，使用 Kotlin、Jetpack Compose 和 Material 3。AGP `9.4.1` 提供内置 Kotlin，Compose 编译器插件锁定 `2.5.0`，Gradle 为 `9.8.1`。Compose BOM `2026.12.00` 管理界面库版本，DataStore 为 `1.3.0`。Compose UI 1.13.1 的 AAR 元数据要求编译 SDK 37.1。[Kotlin Gradle 兼容表](https://kotlinlang.org/docs/gradle-configure-project.html) · [Compose BOM](https://developer.android.com/develop/ui/compose/bom) · [DataStore 发布记录](https://developer.android.com/jetpack/androidx/releases/datastore)

| 部分 | 职责 |
| --- | --- |
| `GuardEngine` | 纯 Kotlin 状态转换和单调时钟截止时间 |
| `GuardService` | 系统事件监听、PIN 校验入口、前台通知和副作用调度 |
| `GuardRuntime` | 当前进程中的服务实际状态，以 StateFlow 提供给界面 |
| `ChallengeOverlay` | 系统解锁后的 Compose 悬浮确认层及其生命周期 |
| `AlarmPlayer` | 本地循环提示音、音频焦点、振动和资源释放 |
| `AlarmSoundImporter` | 通过系统文件选择器导入、限制大小、校验并复制音频到私有目录 |
| `SecurityStore` | DataStore 事务、Android Keystore PIN 校验、失败限速及中断记录 |
| `MainActivity` / `MainViewModel` | 用户可见页面、权限跳转和设置状态 |
| `LiquidGlass` | Compose 按钮及面板的 AGSL 材质底层、触控高光和弹簧形变 |

正常路径为 `DISARMED → WAITING_FOR_LOCK → ARMED → CHALLENGE → VERIFIED`；确认超时或完整错误 PIN 达到上限进入 `ALARM`，正确 PIN 可转到 `VERIFIED`。再次真正锁定后回到 `ARMED`。结束整晚守护须另外验证 PIN，随后进入 `DISARMED` 并停止服务。

默认六秒的开始输入期限使用 `SystemClock.elapsedRealtime()`，由服务持有，可配置 3–30 秒。服务在剩余整数秒变化和实际截止时唤醒，期限变动时取消上一次计时任务。输入到达时先检查是否已到期限；过期输入不能延后报警。首次实际输入仅一次将剩余时间补足到 4 位 PIN 的 10 秒或 6 位 PIN 的 15 秒；原剩余时间更长时保留原值。PIN 仅接受 4 / 6 位 ASCII 数字并保留前导零，不能通过系统指纹替代。

在解锁验证中，最后一位提交时，服务立即取已有期限与「提交时刻加开始输入期限」的较早值。异步校验期间继续倒计时，结果返回时再次核对是否到期。尝试关闭守护时输错，即使尚未开始解锁挑战，也会从该次提交的时刻起计算重试上限。达到错误次数上限则立即报警。

Home 由系统处理。Activity 收到用户主动离开提示、验证层失焦、屏幕关闭或任务被移除时，服务取当前期限与离开上限的较早值。离开上限默认 5 秒，可选 3–30 秒。离开后第一次输入也无法越过离开时的有效期限。关闭守护的 PIN 校验与 Home 同时发生时，失败重试会沿用实际离开时刻。若 Home 切换了底层应用但验证层仍在前台，服务继续执行原有期限。页面重建、重复解锁和返回都不会续时。[Android Home 键定义](https://developer.android.com/reference/android/view/KeyEvent#KEYCODE_HOME)

每次开启守护冻结 `pinLength`、`maxAttempts`、`backgroundSeconds` 和初始确认时间。`confirmationDurationMillis` 保存原始冻结时间，`totalDurationMillis` 是包含首次补时的进度分母，允许非整秒；成功确认并再次解锁后恢复原始确认时间。失败计数在所有活动阶段生效，包括尝试结束守护的对话框，默认 3 次、可配置 1–5 次；取消对话框不清零，成功确认或成功停止后清零。

服务启动请求同步标记 `starting`，初始化完成前禁止修改规则，防止服务与界面采用不同 PIN 长度。状态快照包含规则、补时标记、失败数和后台期限，并验证字段完整性；旧版快照没有新字段时兼容原默认规则，不改变旧截止时间。

准备页与启动入口共用系统状态检查。应用权限或守护通知渠道关闭时，界面分别提供授权或设置入口。已有活动守护采用服务冻结的规则显示首页摘要。设置读取失败可重新订阅；正在进行的解锁验证优先显示。[Android 通知渠道设置](https://developer.android.com/develop/ui/compose/notifications/channels)

## 锁定与解锁事件

服务运行期间动态注册 `ACTION_SCREEN_OFF`、`ACTION_SCREEN_ON` 和 `ACTION_USER_PRESENT`，结合 `KeyguardManager` 核对设备是否实际锁定。屏幕关闭后只做一段有时限的锁定核对，不整夜轮询。若系统设置了较长的锁定延时，应改为立即锁定，并用通知中的实际状态核实已经设防。

`ACTION_USER_PRESENT` 表示用户在设备唤醒后可使用设备的系统事件；它不携带解锁人的身份或指纹信息。`ACTION_USER_UNLOCKED` 描述用户的凭据加密存储解锁，不能代替每次锁屏解锁事件。参见 [Intent 官方定义](https://developer.android.com/reference/android/content/Intent#ACTION_USER_PRESENT) 和 [ACTION_USER_UNLOCKED](https://developer.android.com/reference/android/content/Intent#ACTION_USER_UNLOCKED)。

动态 receiver 使用 `RECEIVER_EXPORTED` 以兼容由 SystemUI 发送的系统事件，只监听上述系统受保护 action，不能增加不受保护的自定义命令。服务本身 `exported=false`；Launcher Activity 不接受通过外部 Intent 开始或免验证结束守护。

## 前台服务与确认层

用户在可见界面点击开启后调用 `startForegroundService`。守护阶段使用 `specialUse`，Manifest 声明具体用途；报警时追加 `mediaPlayback` 类型。前台通知保持可见且仅能返回应用，没有停止 action。`specialUse` 的声明符合类型机制，但不代表已通过任何应用商店审核。参见 [前台服务类型](https://developer.android.com/develop/background-work/services/fgs/service-types#special-use)。

系统解锁后使用用户明确授予的 `SYSTEM_ALERT_WINDOW` 权限显示 `TYPE_APPLICATION_OVERLAY`，不通过任意后台 Activity 弹出实现，也不依赖无障碍服务、Device Admin 或 full-screen intent。悬浮层和敏感 PIN 页设置 `FLAG_SECURE`。系统仍有权隐藏、调整或压住应用悬浮层，它不具备系统锁屏的安全等级。参见 [TYPE_APPLICATION_OVERLAY](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#TYPE_APPLICATION_OVERLAY)。

悬浮层创建失败时显示错误状态，并保留通知中的应用入口；服务计时继续。这能保留提醒意图，不能承诺系统遮挡或权限变化时仍有可见输入框。

## Android 17 声音行为

本版通过 `MediaPlayer` 以 `USAGE_ALARM` 循环播放内置 WAV 或导入的本地音频，同时请求闹钟用途的振动。试听 5 秒，真正报警持续至正确 PIN 确认或进程被系统停止。开启前、试听时和报警启动时会检查闹钟音量、通道静音和可读取的勿扰规则。来电静音可与闹钟发声并存。系统声音设置和本应用内的音量键可用于手动调整响度。[Android 勿扰模式定义](https://developer.android.com/reference/android/app/NotificationManager#INTERRUPTION_FILTER_NONE)

音频通过系统 `OpenDocument` 选择器导入，限定 `content:` URI，最多 30 MiB。复制时按实际字节数再次检查大小，并以音轨检查和播放器准备结果校验可播放性，不只相信扩展名。文件复制到应用私有 `alarm_sounds` 目录，再在同目录原子发布；无需长期保留原文件 URI 权限。新文件和设置事务成功后才清理旧副本，取消或失败会清理本次未提交产物。播放和清理只接受受控目录内的导入文件，拒绝目录穿越和指向目录外的软链接。

自选文件不存在、准备失败或播放错误时尝试内置声音回退；音频与振动独立尝试。试听结束、离开界面或停止报警会统一释放播放器、振动及音频焦点；旧播放实例的错误回调不能在停止后重新响起。回退机制不等于能绕过系统音量、音频设备或后台播放限制。

Android 17 对后台音频要求非 `shortService` 的前台服务；target 37 的后台播放还要求该服务具备 while-in-use 能力。正常路径由用户在可见界面主动启动服务，并在播放时使用 `mediaPlayback`。本版没有请求精确闹钟权限。API 调用未抛异常也不等于扬声器确实发声，必须核验实际可闻声音。参见 [Android 17 后台音频限制](https://developer.android.com/about/versions/17/changes/bg-audio)。

系统回收后重建服务的生命周期与用户主动开启不同。即使实现尝试恢复提醒，也不能据此承诺重建后仍能播放声音；这部分需单独验证，不能沿用正常启动的结论。

## PIN 与存储

Preferences DataStore 保存主题、PIN 位数、确认秒数、错误上限、后台秒数、音频路径与显示名，以及随机盐、PIN 校验值、失败次数、重试期限及守护快照；不会明文保存 PIN。PIN 校验使用 Android Keystore 中不可导出的 HMAC-SHA-256 密钥，结合每次新生成的 32 字节随机盐计算校验值，并使用恒定时间比较；不是用 AES 保存可还原的 PIN。密钥不要求系统生物识别授权，独立 PIN 是本应用的确认条件。Keystore 能力不等于所有设备都提供同一硬件安全等级，参见 [Android Keystore](https://developer.android.com/privacy-and-security/keystore)。

存储层防穷举限速与守护报警阈值分开：前三次校验失败不等待，后续重试逐步限速至最多 30 秒；该失败记录持久化，进程重建不会免费重置。守护层另外按用户配置的 1–5 次完整错误触发报警。新建、校验和改码共享互斥锁；修改需要旧 PIN，成功提交前保留旧凭据。尚未设置 PIN 时可以直接选位数；已有 PIN 改成 4 / 6 位时，长度、随机盐和校验值在同一 DataStore 事务中替换。旧版未存长度的凭据按 4 位验证，升级不重建密钥。已有凭据部分缺失、密钥丢失或读盘失败会显式报错，不自动当成首次使用或清空数据。

备份在 Manifest 中关闭，并配置云备份/设备迁移排除规则。不同 OEM 的迁移行为仍需真机核对，不能把此声明视为所有迁移渠道的绝对保证。敏感输入只在界面当前内存流程中使用，离开设置页会取消编辑并清除候选值。

测试代码只属于 `test` / `androidTest` source set。**Release APK 不得内置固定或测试 PIN、测试用 DataStore 文件或测试设备密钥；用户安装后首次自行设置。** 签名 keystore 用于 APK 签名，与运行时 Android Keystore 中的 PIN 密钥是两套独立用途。

## Compose 视觉与动效

首页的夜色状态卡呈现当前阶段、下一步和主操作，规则摘要与铃声入口位于其下。规则与铃声分开显示，设置页标题和分页固定，切换分页分别保留滚动位置。横向窗口为状态摘要和键盘分配独立空间，小窗口支持垂直滚动。验证超时后继续使用同一输入缓冲区，离开事件使两种验证入口清除部分输入。敏感数字只存在于当前组合内存中。

`LiquidGlass` 使用 Android 13 起提供的 `RuntimeShader` / AGSL 与 Compose `ShaderBrush`，对程序生成的静止底纹做边缘法线偏折、聚光和阴影模拟；文字和图标单独叠在材质之上，不参加模糊或折射。它不采样真实后方窗口，不是 iOS 系统 Liquid Glass 材质，也不承诺与 Apple 系统效果完全一致。着色器创建失败时回退到可读渐变材质，业务不依赖 GPU 特效。API 范围参见 [Android AGSL 官方说明](https://developer.android.com/develop/ui/views/graphics/agsl)。

## 存活、功耗与中断

平时只保留前台服务及事件监听，没有联网、定位或常驻唤醒锁。真实锁定核对和确认期间使用有超时的短时唤醒锁；确认锁覆盖初始期限与一次补时的最大总和。熄屏到期时先启动播放器，再释放确认锁，循环播放期间由播放器保持唤醒。正常等待、频繁锁屏/解锁和持续报警的耗电不同，尚未给出真机整夜电量数据。

`START_STICKY` 是系统允许时的重建请求，不是永不被杀的保证。服务重建读取到未结束守护时，会保守进入提醒状态，避免悄悄重新给出默认六秒或配置窗口；重新打开应用但服务未运行时，界面标记为中断，要求 PIN 确认记录。当前没有 `BOOT_COMPLETED` 自动守护路径。

系统“强行停止”、运行中应用“停止”、卸载、清除数据、关机和权限撤销都超出普通第三方应用的防护能力。Android 系统停止前台服务应用时会移除进程、停止媒体并移除通知，而且不必调用应用回调。应用内 PIN 无法限制这些系统入口。参见 [系统停止行为](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping)。

## 验证范围

本版在独立 Android 16 / API 36 模拟器执行仪器测试，在独立 Android 17 / API 37 模拟器验证签名 Release 的真实锁屏、解锁、静音报警及 PIN 确认。测试前核对 AVD 名称与 serial。

单元测试覆盖状态机与 PIN 限速，包括校验耗时、错误重试和后台期限。设备测试覆盖安全存储、真实锁屏解锁、本地音频导入、闹钟播放和 Compose 界面。静音加 Home 的用例同时检查服务阶段、系统活动播放器的 `USAGE_ALARM` 和正确 PIN 后的播放结束。

尚未验证小米 17 Ultra 国行澎湃 OS 的后台保活、悬浮层限制、锁定延时、睡眠/勿扰模式、实际外放、长时间待机耗电和整夜守护。其他 Android 版本也不能直接继承 API 37 模拟器的验证结果。Huawei WATCH GT 6 链路不在本版实现范围。
