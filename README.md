# BtBattery 5.0.1

BtBattery 在应用和通知卡片里显示已连接蓝牙耳机的电量，也可以在屏幕顶部显示电池贴片。应用无需 Root，没有联网权限。最低 Android 8，使用 Android 17 SDK 编译，版本 5.0.1 继续以 targetSdk 34 运行。

## 手机设置

1. 打开「耳机电量」，点「启动监听」并允许「附近设备」。支持自动选择耳机，也可以在「目标耳机」锁定设备或优先选择 SHEYIN X5。
2. 如需顶部贴片，授予悬浮窗权限。贴片使用单色电池轮廓和数字，并自动计算尺寸和位置。可选的无障碍对齐功能读取系统状态栏图标的边界。系统未给出可用坐标或状态栏留不下空间时，贴片在状态栏与挖孔下方居中显示。横屏时隐藏。贴片里的 ~ 表示当前连接中上一次读数，— 表示仍在等待耳机上报。
3. 在「通知卡片设置」允许通知，可选择三种卡片图标。卡片及其状态栏通知图标的可见性由系统控制。
4. 「设备检测诊断」显示目标耳机、当前或最近一次读数、电量来源、读取时间以及贴片和通知的状态。耳机断开时旧值仅作历史参考，重新连接后会重新确认。耳机可通过系统电量广播、HFP 扩展或标准 BLE 电量服务上报。部分耳机只提供单个数值或以 10% 为单位上报。
5. 「自动恢复监听」允许应用在开机、覆盖更新或系统回收进程后尝试恢复。手动停止后需要用户重新启动。小米的自启动和省电入口会随系统版本变化，入口失效时会打开应用详情。

## 用 GitHub Actions 构建

推送至 `main` 会运行 [Build APK](https://github.com/fomodj/BtBattery/actions/workflows/build.yml)。成功后，从该次运行的 **Artifacts** 下载并解压所需 APK。JDK、Gradle 和 Android SDK 由 GitHub 安装。

| 产物 | 用途 |
| --- | --- |
| `BtBattery-5.0.1-APK` | 已签名，解压后安装 `app-debug.apk`，桌面显示「耳机电量」。包名为 `com.example.btbattery`，临时调试证书可能随构建变化。 |
| `BtBattery-5.0.1-Unsigned` | 正式包名 `com.example.btbattery`、版本代码 `8`。签名后才能安装。 |
| `BtBattery-5.0.1-Upgrade` | 手动构建并勾选 `sign_release` 后生成。工作流会检查证书 SHA-256 与旧版一致。 |

## 覆盖安装旧版

先比对手机上旧版 APK 的签名证书，再选用对应的签名密钥库。可以用 Android SDK 的 `apksigner verify --print-certs 旧版.apk` 查看 SHA-256 指纹。证书指纹用于核验，签名需要原私钥。仓库早期的 Actions 只构建调试包。若当时使用的是临时运行器生成的调试密钥，且未备份该密钥，就无法用相同证书签发覆盖包。全新安装可直接使用已签名 APK。5.0 的独立预览版可在新包验证成功后卸载。

如果持有旧签名密钥，可在 GitHub 仓库的 **Settings → Secrets and variables → Actions** 下配置：

- Secrets `BTBATTERY_KEYSTORE_BASE64`、`BTBATTERY_STORE_PASSWORD`、`BTBATTERY_KEY_ALIAS`、`BTBATTERY_KEY_PASSWORD`。
- Variable `BTBATTERY_CERT_SHA256`，填旧 APK 的签名证书 SHA-256 指纹。

从 **Run workflow** 勾选 `sign_release`。也可在自己的签名环境用旧私钥签署未签名包。建议保留旧 APK 和签名密钥库的备份。

## 开发

`gradle :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease`。使用 JDK 17、Gradle 9.3.1、Android 平台 37.0 和 Build Tools 36.0.0。

`patch_left_follow.py` 是旧版的历史脚本。新版已在源码中实现自动对齐，请勿对新版运行该脚本。
