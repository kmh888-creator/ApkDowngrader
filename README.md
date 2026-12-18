# APK 降级安装器 (ApkDowngrader)

选一个**旧版 APK**，把它覆盖安装到设备上已存在的新版应用上——即“用旧包替换新包”。
通过 **Shizuku** 或 **Root(su)** 以 shell 身份执行 `pm install -r -d`，无需电脑、无需每次接 ADB。

## 能做什么

- **选包即装**：从任意位置选一个 APK（文件管理器、下载目录、U 盘都行），自动读取包名、版本号。
- **版本比对**：自动显示设备上已安装的版本，并判定这是降级、升级还是同版本重装。
- **签名预检**：比对所选 APK 与已安装应用的证书 SHA-256，提前告诉你这次覆盖能不能成功。
- **关键开关**：
  - `-d` 允许版本回退（降级的核心，默认开）
  - `-g` 授予全部运行时权限
  - 安装后自动 `am force-stop`
- **还原预装版**：一键 `pm uninstall --user 0` + `cmd package install-existing`，把系统应用退回出厂版本。
- **实时日志**：完整输出 pm 的返回结果，失败时给出成因提示。

## 为什么需要 Shizuku / Root

Android 不允许普通应用给自己以外的包安装 APK。本工具借用 Shizuku（shell 身份）或 Root 调用系统 `pm` 命令，
**不修改系统、不破解签名**，只是把 ADB 里那条命令搬到手机上随时执行。

| 场景 | 命令 |
| --- | --- |
| 覆盖安装并允许降级 | `pm install -r -d -S <size>`（APK 流向 stdin） |
| 兼容回退路径 | `cat > /data/local/tmp/x.apk` + `pm install -r -d <path>` |
| 还原预装版 | `pm uninstall --user 0 <pkg>` + `cmd package install-existing --user 0 <pkg>` |

## 使用步骤

1. 装好本 APK，启动 Shizuku（无线调试或 Root 授权），或直接给 Root。
2. 点「选择 APK」，挑一个旧版本安装包。
3. 看中间卡片：版本号变化方向 + 签名是否一致。
4. 点「替换安装」→ 确认 → 等待 `Success`。

## ⚠️ 必须知道的限制

- **签名必须一致**。系统应用的官方旧版通常同签名，可以直接降级；若签名不同，系统会返回
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，这是 Android 的安全机制，本工具不会绕过。
- **降级可能丢数据兼容性**。部分应用（如系统组件、数据库结构变更的应用）降级后可能闪退，需在系统设置里清除该应用数据。
- **系统应用被卸载/替换的风险自担**。核心系统应用请谨慎操作，出问题可用「还原预装版」或进 Recovery 修复。
- 部分机型/系统对 `pm install -S` 支持不佳，代码里已内置落到 `/data/local/tmp` 再安装的回退路径。

## 从源码构建

环境：JDK 17、Android SDK（compileSdk 34 / build-tools 34.0.0）、Gradle 8.7。

```bash
gradle :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

## License

MIT，详见 [LICENSE](LICENSE)。与任何厂商无关，仅供个人设备维护使用。
