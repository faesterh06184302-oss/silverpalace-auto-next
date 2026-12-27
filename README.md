# 白银红藤助手 (silverpalace-auto-next)

纯 Kotlin 实现的《白银之城》「红藤秘弈」安卓独立自动化应用

## 主要特性

- **全栈纯 Kotlin**：`:core`（规则、策略、状态机）、`:vision-core`（无 OpenCV 依赖的手牌点数模板与 HSV 花色识别）、`:driver`（无障碍/录屏/Shizuku/ONNX OCR/`:runner` 保活）、`:app`（Jetpack Compose 控制台）
- **默认启用 `E_s` 新策略**：内置完整牌型评估、出牌/弃牌期望搜索与商店知情者估值/换卡逻辑，可在界面随时切换回旧策略
- **离线内置 OCR**：随包封入 PP-OCRv6 small ONNX 模型（首次运行释放至应用私有目录并校验 SHA-256），不依赖外部服务或联网
- **简繁中文兼容**：内置 OpenCC `TSCharacters.txt`（Apache-2.0）字符映射表与常见术语规则，自动将繁体中文 OCR 输出归一化为简体中文
- **双通道截屏与无闪烁悬浮球**：默认使用免弹窗的无障碍截屏，悬浮急停球停靠在左下角安全区并自动从 OCR 中过滤，无需每帧隐藏；可选开启 `MediaProjection`「高速录屏」绕过无障碍每秒 1 张的截屏限流
- **完整推关与领奖**：自动进关、按体力上限调整最大可负担领奖倍率、通关后自动切换至下一个未通关角色（含库拉蒂月亮/羽毛牌组识别）

## 当前已标定设备

- `2688×1216` 横屏（nubia NX741J，Android 16）
- `2340×1080` 横屏（HONOR NTH-AN00，1080×2340 竖屏 @ 480dpi，Android 14；由 2688×1216 标定按轴比例派生，手牌字形模板同步重采样）
- 其他分辨率（例如平板或 16:9 / 20:9 手机）适配将在后续版本补充

## 编译与安装

可直接从 [GitHub Releases](https://github.com/Shimizu233/silverpalace-auto-next/releases) 下载预编译的 `arm64-v8a` APK，或按以下步骤从源码构建

需要 JDK 21 与 Android SDK（`compileSdk 36`，`targetSdk 35`，`minSdk 26`，仅打包 `arm64-v8a`）

```bash
./gradlew :core:test :vision-core:test :driver:testDebugUnitTest
./gradlew :app:assembleDebug :app:assembleRelease
```

安装到已开启 USB 调试的手机，并可选授予自愈与通知权限：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant io.github.silverpalace.auto android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant io.github.silverpalace.auto android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +io.github.silverpalace.auto
```

若使用侧载安装且 Android 13+ 限制了无障碍开关，可打开「应用详情 → 右上角 ⋮ → 允许受限制的设置」后再开启「白银红藤助手」无障碍服务

## 说明与日志

- **高速录屏开关区别**：关闭时使用无障碍截屏（免弹窗、系统硬限约 1 秒/张）；开启时通过系统 `MediaProjection` 建立虚拟屏抓帧（更低延迟，推荐在弹窗中选择「共享单个应用 → 白银之城」）
- **调试日志**：可在应用内「运行日志 → 复制日志」一键复制，debug 包也支持 `adb shell run-as io.github.silverpalace.auto cat files/runner.log` 与 `adb logcat -s SpRunner SpA11y SpProjection`

## 许可证

- 本仓库原创代码采用 **[MIT + NO CLAUDE License (MITNC-1.0)](LICENSE)**（`LicenseRef-MITNC-1.0`，属于 source-available 协议，非 OSI 定义的开源协议）
- 第三方算法来源、PP-OCRv6 模型（Apache-2.0）、OpenCC 字典（Apache-2.0）与构建依赖的原始版权及许可证声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
