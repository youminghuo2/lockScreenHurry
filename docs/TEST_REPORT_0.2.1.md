# 0.2.1 设置切换闪烁修复报告

日期：2026-10-26。项目：`D:\workspace\lockScreenHurry`。

## 修复结果

修复设置保存时整组玻璃按钮、滑杆瞬间变灰和内容上下跳动的问题。原实现把短暂保存与持续禁用共用同一个视觉状态，同时插入一行保存提示；旧 UI 的回归场景出现约 90 像素的控件下移。

本版把交互禁用与视觉变灰分开：保存期间仍阻止重复操作，控件保持原配色和透明度；保存提示复用标题上方的单行位置，不增加页面高度。守护中或中断尚未确认时，设置仍禁用并显示对应提示。按钮按压形变和材质动效保留。

## 本次执行结果

环境：专用 AVD `lockScreenHurry_API_37`，`emulator-5554`，Android 17 / API 37，Preview SDK 0，1080 × 2424，420 dpi，字体缩放 1.0。

| 检查 | 结果 | 证据与范围 |
| --- | --- | --- |
| Debug、设备测试 APK、Release 构建 | 通过 | 最终应用构建成功，Release 已压缩并签名 |
| JVM 单元测试 | 29/29 通过 | GuardEngine 25 项、PinPolicy 4 项，无失败或跳过 |
| Android 17 界面测试 | 7/7 通过 | 包含原有 PIN、主题及设置交互测试，以及新增浅色、深色保存回归测试 |
| 保存时布局与颜色稳定 | 通过 | 固定保存状态，比较未改动的 6 位胶囊与时间滑杆：屏幕坐标不变，截图裁剪像素相同；保存期间仍不可点击，完成后恢复 |
| 旧版问题复现 | 已复现并修复 | 修复前两个保存场景均触发位置变化断言；最终版本通过对应检查 |
| 签名版本覆盖安装 | 通过 | Release 0.2.0 → 0.2.1，`adb install -r` 成功，没有清除 Release 数据 |
| 升级后 PIN 与配置保留 | 通过 | 原 PIN 可通过“先验证原 PIN”；4 位、输错 2 次、10 秒配置保留；取消修改 PIN 后原配置仍在 |
| Release 实际操作与持久化 | 通过 | 深浅色模式分别操作次数胶囊和时间预设；设回 3 次、6 秒后重启进程，配置仍保留 |
| 静态检查 | 0 错误、5 警告 | 全部为已有依赖可升级提示；本次没有升级依赖 |
| APK 签名 | 通过 | APK Signature Scheme v2 校验通过，与 0.2.0 / AiMarket 使用同一证书 |

截图测试会清除无障碍坐标缓存，并等待面板入场后的控件位置连续稳定，再比较保存前后的画面，避免把缓存的动画中间坐标误判为布局跳动。测试没有关闭生产动效，也没有放宽位置或像素断言。

主要命令：

```powershell
.\gradlew.bat assembleDebug assembleDebugAndroidTest testDebugUnitTest lintDebug assembleRelease --console=plain
adb -s emulator-5554 shell am instrument -w -r -e class cn.lockscreen.hurry.ui.NightGuardUiTest cn.lockscreen.hurry.test/androidx.test.runner.AndroidJUnitRunner
apksigner verify --verbose --print-certs app\build\outputs\apk\release\app-release.apk
```

证据保存在交付目录 `lockScreenHurry-0.2.1-evidence`：最终构建日志、UI 测试日志、两份单元测试 XML、Lint XML、Release 操作结果及深浅色设置截图。开发专用模拟器保留了本次测试 PIN；测试数据不在 APK 中。

## 限制与建议

- 本次聚焦设置闪烁及覆盖安装，没有重跑 0.2.0 的全部服务、音频导入和系统停止场景；历史执行结果见 `TEST_REPORT_0.2.0.md`，不作为本版已执行项。
- 5 条 Lint 警告不影响本次构建，建议在独立依赖维护任务中评估升级与兼容性。
- 尚未在小米 17 Ultra 澎湃 OS 真机验证本次修复，也未测整夜耗电。
- 最低系统仍是 Android 13 / API 33。当前连接的 Huawei BTKZ_W00 平板为 Android 12 / API 31，本版不能安装；如需支持，需单独完成旧系统材质与依赖兼容适配。

## 交付包

- 文件：`lockScreenHurry-0.2.1-signed.apk`
- 包名：`cn.lockscreen.hurry`
- versionName / versionCode：`0.2.1` / `3`
- minSdk / targetSdk：`33` / `37`
- 大小：2,240,976 字节
- APK SHA-256：`7D49D8E23E2B39A1A395C051C1791C53E2EFA65DC06CFA00048CC8157C6DF165`
- 证书 SHA-256：`594d3a60348ad1990daa51d0c898d56dad139c3ced4f616dd022d26d3fc63242`
- 桌面位置：`C:\Users\Administrator\Desktop\lockScreenHurry-0.2.1-signed.apk`
- 工作区副本：`C:\Users\Administrator\Documents\Codex\2026-10-23\wo-x\outputs\lockScreenHurry-0.2.1-signed.apk`

## 变更文件与归档

`LiquidGlass.kt` 增加独立视觉禁用参数；`GuardSettingsDialogs.kt` 固定保存提示位置并稳定保存期间的按钮和滑杆配色；`NightGuardUiTest.kt` 增加两项画面回归测试；`app/build.gradle.kts` 更新版本；README 与本报告记录本次修复。

保留原注释，新增职责注释为中文；文件以 UTF-8 保存，保留原文件 BOM 与行尾约定。仅精确暂存本次涉及的源码、版本和文档文件；未提交或推送。签名凭据、证书私钥、构建产物与测试日志没有加入 Git。
