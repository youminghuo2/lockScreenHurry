# lockScreenHurry

这是一个原生 Android 应用：睡前手动开启，手机真正锁定后开始守护；再次解锁时，默认在 **6 秒内开始输入独立 PIN**。首次输入会一次性补足输入时间，超时或完整输错达到上限后，手机循环播放提示音并振动。正确确认后可以继续使用手机，再次锁屏后继续守护；早上输入 PIN 结束本晚守护，白天照常使用系统指纹。界面已移除原品牌文字。

当前版本 `0.3.0`，包名 `cn.lockscreen.hurry`，最低 Android 13 / API 33，编译 SDK 37.1，目标 SDK 37。本版使用手机本地提醒，尚未接入 Huawei WATCH GT 6。

## 使用

1. 首次安装后，由本人设置并再次确认 PIN。默认 4 位，可在设置中选择 6 位；它与手机锁屏密码独立，请记牢。**交付 APK 不预置测试 PIN，也不包含模拟器的应用数据。**
2. 打开“睡前准备”，查看系统锁屏、守护通知、悬浮确认层和警报声音四项的实际状态。点缺少的项目即可进入对应的系统设置，全部就绪后可在此直接开始守护。来电可以静音。警报与试听都使用系统闹钟音量，在本应用按音量键可调节。若闹钟已静音或当前勿扰规则屏蔽闹钟，请按提示调整后再开启。
3. 想用自己的音乐，点首页“报警声音”，或在“设置 → 报警声音 → 选择手机里的音乐或铃声”选择可播放的本地音频文件，例如已保存到手机的《八千里路明月照（氛围版）》。点“试听 5 秒”确认曲首和实际输出位置。连接蓝牙耳机时，声音可能从耳机播放。
4. 点“开始守护”，再按电源键锁屏。应用会等待系统真正锁定；仅仅熄屏不等于已锁定。建议将手机的自动锁定延时设为立即，并关闭会让手机持续保持解锁的功能。
5. 解锁后 6 秒完全没有输入即报警。首次输入可以为 4 位 PIN 补足 10 秒、6 位 PIN 补足 15 秒。完整输错一次，从最后一位提交起最多再等 6 秒，已有期限更早就按原期限；累计输错 3 次立即报警。尝试关闭守护时输错也进入限时重试。以上为默认配置。
6. 在守护首页按返回可离开应用，服务继续运行。早上点“结束本晚守护”并验证 PIN。停止后释放服务、声音、振动和临时唤醒锁。

通知只提供返回应用的入口，没有免验证停止按钮。修改 PIN 需要先结束守护并验证原 PIN。

Home 手势由 Android 处理。验证层仍显示时原倒计时继续；检测到主动离开、验证层失焦或重新锁屏时，默认最多再等 5 秒。服务取已有期限和离开期限的较早者，返回桌面、切回应用或重复输错都不会续时。若离开时只剩 1 秒，返回后输入第一位也仍然只剩原有时间。倒计时转为报警时可以接着输完当前 PIN，离开验证页则清空已输的数字。输入正确 PIN 后停止本次提醒，再次锁屏后继续守护。

## 设置与外观

| 设置 | 默认值 | 可选范围或行为 |
| --- | --- | --- |
| PIN 位数 | 4 位 | 4 / 6 位；已有 PIN 改位数时须验证旧 PIN，再设置并确认新 PIN |
| 开始输入期限 | 6 秒 | 3–30 秒，同时作为完整输错后的重试上限；首次实际输入只补时一次 |
| 输错报警次数 | 3 次 | 1–5 次完整错误 PIN；取消关闭对话框不清除累计错误 |
| 离开验证期限 | 5 秒 | 3–30 秒；与当前截止时间取更早者，返回不会撤销或重置 |
| 报警铃声 | 内置铃声 | 可从系统文件选择器导入本地音频，最大 30 MiB；试听 5 秒 |

报警规则与铃声在每次开启守护时冻结，修改需要先结束守护；主题可直接切换。音频导入会校验可播放性并复制到应用私有目录，成功保存后才清理旧副本；原文件之后移动或删除不影响已导入副本。自选铃声无法播放时尝试回退到内置声音，实际声音仍受系统闹钟音量和音频输出策略影响。

设置与守护记录使用 Preferences DataStore。PIN 不明文保存，也没有默认值；应用将随机盐与 Android Keystore 中的 HMAC-SHA-256 密钥结合生成校验值。旧版已设置的 4 位 PIN 可以继续使用，改位数时须先验证旧 PIN。

设置即时保存。写入期间拦截重复操作，标题旁显示进度，按钮与滑杆保留位置和配色。守护进行中或上次中断尚未确认时，规则和铃声只可查看。

首页把当前守护阶段和下一步操作放在同一张状态卡中，下方列出本晚生效的开始输入期限、错误次数上限与离开期限。浅色和深色外观均可在左上角切换。设置分为“验证规则”和“报警声音”，顶部关闭按钮与分页位置固定，长内容可单独滚动。横向空间充足时，首页并排展示状态与规则，PIN 页并排展示说明与数字键盘。

## 澎湃 OS 安装后的检查

本项目尚未在 **小米 17 Ultra 国行澎湃 OS** 上实测。下列是需要检查的设置项，名称和入口以实际 ROM 为准，不把其他小米机型的操作路径视为本机已确认：

- 允许本应用通知及“显示在其他应用上层”；如果 ROM 另外提供“后台弹出界面”，也需检查。
- 检查后台自启动，并将本应用的省电策略设为允许持续后台运行或“无限制”；可在最近任务中锁定本应用。
- 允许闹钟类声音在睡眠/勿扰模式下播放，确认实际外放；应用不会自动调高系统音量或修改勿扰规则。
- 先实测“开启 → 锁屏 → 解锁 → 未输入超过配置期限报警 → PIN 确认”，并检查首次输入补时、输错上限和离开验证期限，再实测一整晚。省电设置不能保证进程永不被停止。

小米官方提供了其他机型的[后台自启动说明](https://www.mi.com/global/support/faq/details/KA-497677/)，仅能确认存在这类厂商设置，不能替代小米 17 Ultra 当前 ROM 的验证。

## 能力边界

这是解锁后的提醒工具，不能替代系统锁屏，也不能识别是谁、用哪根手指或哪种方式解锁。普通应用不能阻止系统设置中的“强行停止”、系统运行中应用的“停止”、卸载、清除数据、关机或权限撤销。它们可能直接中断声音和守护；PIN 保护的关闭入口仅指本应用自身的界面和通知。**强行停止后不能保证报警，后台倒计时不能绕过系统停止应用的能力。** [Android 官方说明系统停止前台服务应用的行为](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping)。

前台服务降低了后台被回收的风险，仍不能保证持续存活。守护中断后会保留上次未结束的记录；重新打开时需 PIN 确认，不能把持久记录当成仍在运行。没有开机自动恢复承诺，也没有整夜耗电百分比结论。技术细节见 [TECHNICAL_NOTES.md](docs/TECHNICAL_NOTES.md)。

## Windows 构建

当前工程锁定 AGP `9.4.1`、Gradle `9.8.1`、Kotlin Compose 插件 `2.5.0`、Compose BOM `2026.12.00`、Preferences DataStore `1.3.0`。使用 AGP 内置 Kotlin，Java/Kotlin 字节码目标为 17。这组 AGP 和 Gradle 处于 Kotlin 2.5.0 的完整支持范围。[Kotlin Gradle 兼容表](https://kotlinlang.org/docs/gradle-configure-project.html)

本机已有 Android SDK `C:\Users\Administrator\AppData\Local\Android\Sdk`、稳定平台 `android-37.1` 和 Build Tools 37。Compose UI 1.13.1 的 AAR 要求编译 SDK 至少为 37.1。`local.properties` 配置 `sdk.dir`，属于忽略的本机文件。Gradle 启动器使用 Microsoft JDK 21；`gradle/gradle-daemon-jvm.properties` 实际指定 **Daemon JVM 25**，本机 Android Studio 的 JBR 25 可用。JVM criteria 优先于 `JAVA_HOME`，见 [Gradle Daemon 文档](https://docs.gradle.org/current/userguide/gradle_daemon.html#sec:daemon_jvm_criteria)。

在 PowerShell 中运行：

```powershell
Set-Location -LiteralPath 'D:\workspace\lockScreenHurry'
$env:JAVA_HOME = 'C:\Program Files\Microsoft\jdk-21.0.12.101-hotspot'
$env:JAVA_TOOL_OPTIONS = '-Djava.net.preferIPv4Stack=true -Djdk.net.unixdomain.tmpdir=D:\workspace\lockScreenHurry'
.\gradlew.bat testDebugUnitTest lintDebug assembleRelease --no-daemon --stacktrace
```

第二个 JVM 参数用于本机 `Unable to establish loopback connection` 问题，为 JDK 的 Unix-domain socket 指定已存在的目录；仅设置 IPv4 在本机不足以解决。以上变量只影响当前 PowerShell 及其子进程。换机器时应替换 JDK、SDK 和项目路径，使用已有的可写目录。

## 签名与安装

Release 构建读取项目根目录的本机 `signing.properties`，包含 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`。当前 `storeFile` 指向 `signing/zykj.jks`；证书和凭据文件均受 `.gitignore` 忽略，不能提交到 Git。密码由授权维护者在本机配置，文档不提供其内容；必要的非 ASCII 字符按 Java Properties 格式转义。

签名文件就绪时，预期产物为 `app/build/outputs/apk/release/app-release.apk`。缺少签名配置时构建不能视为可交付的已签名 APK；交付前须验证 APK 签名、包名与版本。Debug 与 Release 默认签名不同，不能假设能够相互覆盖安装，也不要为解决签名冲突擅自清除用户数据。

0.3.0 的仪器测试使用独立 API 36 AVD，签名 Release 的静音、Home 和解锁验证使用独立 API 37 AVD。以下命令用 `emulator-5554` 举例，运行前请核对 serial 与 AVD 名称。

```powershell
$adb = 'C:\Users\Administrator\AppData\Local\Android\Sdk\platform-tools\adb.exe'
& $adb -s emulator-5554 emu avd name
& $adb -s emulator-5554 shell getprop ro.build.version.sdk
& $adb -s emulator-5554 shell getprop ro.build.version.preview_sdk
& 'C:\AndroidTools\android.exe' run --device=emulator-5554 --apks='D:\workspace\lockScreenHurry\app\build\outputs\apk\release\app-release.apk' --activity=cn.lockscreen.hurry.MainActivity
```

0.3.0 已通过 33 项单元测试和 API 36 上的 38 项仪器测试。实测了从 0.2.2 覆盖安装后使用原 PIN、通知渠道单独关闭的引导、横屏以及 1.5 倍字体下的完整键盘。API 37 签名 Release 在来电静音时，无输入到期、熄屏期间到期和完整输错后按 Home 均启动了未静音的闹钟播放器。超时前已输入两位时，继续输完正确 PIN 即可停止播放。小米真机的外放响度和整夜待机仍需在该机验证。[0.2.1 测试报告](docs/TEST_REPORT_0.2.1.md) · [0.2.0 测试报告](docs/TEST_REPORT_0.2.0.md)
