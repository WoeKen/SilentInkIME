# 静墨输入法 (SilentInk IME)

**零联网 · 零日志 · 零审查 · 全离线一体化 Android 定制输入法**

`io.silentink.ime` · `Android 10+ (API 29+)` · `arm64-v8a` · `GPLv3`

---

## 核心隐私与安全红线

1. **APK 级零联网硬保证**
   - `AndroidManifest.xml` 仅申请 `VIBRATE`（振动反馈）与 `RECORD_AUDIO`（纯本地离线语音识别）两项本地权限。
   - 使用 `tools:node="remove"` 在清单合并阶段硬性剔除 `INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`AD_ID` 等一切联网与追踪权限。
   - GitHub Actions 每次打包后自动执行 `scripts/audit_apk.py` 调用 `aapt2 dump permissions` 强校验门禁。
2. **严格零日志与防泄露**
   - 全项目源码零 `android.util.Log`，Release 构建通过 R8 彻底剥离日志调用。
   - 禁止系统云备份与设备迁移（`android:allowBackup="false"` + `data_extraction_rules.xml`）。
   - **默认全局无痕模式（零落盘）**；按需切至**本地加密学习模式**时使用硬件 Keystore `AES-256-GCM` 加密存放于 `noBackupFilesDir`，支持随时随机覆写一键粉碎。
   - **分应用增强隔离**：内置 SHA-256 哈希匹配规则（不以明文暴露第三方敏感应用名），切入浏览器、隐私通讯与密码工具类应用时自动锁死无痕、`FLAG_SECURE` 防截屏并禁用剪贴板捕获；支持密码框随机乱序数字键盘防肩窥。
   - **纯内存剪贴板**：默认按需读取（避免 Android 12+ 频繁弹出系统剪贴板提醒），自动拦截一次性验证码、私钥、令牌与敏感协议链接，支持阅后即焚、定时销毁与熄屏自动清空。
   - **离线加密换机备份 (`.sibak`)**：采用 PBKDF2-SHA256 (12 万次) + AES-256-GCM 口令加密导出/恢复短语与配置，零云端依赖。
3. **零审查全量离线输入**
   - 内置无删减开源 **雾凇拼音（Rime Ice）** 全量词库（`8105` + `base` + `ext` + `en_dicts`）+ 完整五笔 86 + 20,000+ 五笔画词库。
   - 对数概率 Beam-3 Viterbi 中文长句解码、音节分空格显示、简拼、模糊音、部分选词续打、单字母联想与 100% 离线下一词联想栏。
   - 内置 `sherpa-onnx` SenseVoice int8 端侧离线中英语音识别（`AssetManager` 零拷贝直读，纯内存 PCM 用后即焚）与懒加载端侧离线 CJK 手写识别。

---

## 手机端实时自动更新（无需给输入法加联网权限）

为严守输入法本体 **0 网络权限**，推荐使用开源的 **[Obtainium](https://github.com/ImranR98/Obtainium)** 追踪本仓库的 GitHub Releases：

1. 在手机上安装 Obtainium，点击「添加应用」；
2. 填入仓库地址：`https://github.com/WoeKen/SilentInkIME`；
3. 开启后台检查更新即可——每次本仓库发布新版本（或推送 `main` 更新 `nightly` 预发布），手机会自动收到新版提醒并支持同证书一键覆盖安装，绝不丢失本地加密配置。

也可以直接用手机浏览器打开本仓库的 **Releases** 页面下载最新 `SilentInk-IME-v*-arm64-all-in-one.apk`。

---

## 本地构建与独立审计

```bash
# 1. 拉取离线全量词库与端侧 AI 模型（仅构建机运行）
python3 scripts/fetch_offline_assets.py

# 2. 运行源码零联网/零日志审计
python3 scripts/audit_apk.py --source-only

# 3. 编译 arm64-v8a Release APK 并执行全量单元测试与 Lint
gradle testDebugUnitTest :app:lintRelease :app:assembleRelease --no-daemon

# 4. 对编译出的 APK 执行独立 aapt2 零联网权限审计
python3 scripts/audit_apk.py --apk app/build/outputs/apk/release/app-release.apk
```
