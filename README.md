# 静墨输入法 (SilentInk IME)

**零联网 · 零日志 · 零审查 · 全离线一体化 Android 定制输入法**

`io.silentink.ime` · `Android 10+ (API 29+)` · `arm64-v8a` · `GPLv3`

---

## 核心隐私与安全红线

1. **APK 级零联网硬保证**
   - `AndroidManifest.xml` 仅申请 `VIBRATE`（振动反馈）与 `RECORD_AUDIO`（纯本地离线语音识别）两项本地权限。
   - 使用 `tools:node="remove"` 在清单合并阶段硬性剔除 `INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`AD_ID` 等一切联网或追踪权限。
   - CI 流水线在打包后自动执行 `scripts/audit_apk.py` 调用 `aapt2 dump permissions` 进行产物门禁检查，出现任何网络权限即直接构建失败。
2. **严格零日志与防泄露**
   - 全项目源码禁止使用 `android.util.Log`，且 Release R8 配置硬剥离一切日志调用；`librime` JNI 层显式禁用文件日志（`traits.log_dir = nullptr`）。
   - 禁止系统云备份与设备迁移（`android:allowBackup="false"` + `data_extraction_rules.xml`）。
   - **默认全局无痕模式（零落盘）**；按需开启本地学习时仅通过 Android Keystore `AES-256-GCM` 加密存放于 `noBackupFilesDir`，工具栏与设置页均提供**一键彻底粉碎（覆写随机字节 + 零填充 + 删除）**。
   - **密码框 / 无痕输入框自动静音保护** + 可选 **`FLAG_SECURE` 防截屏/防录屏模式**。
   - **纯内存剪贴板**：自动识别并过滤验证码、私钥、`JWT/Bearer Token` 及 `vless://` / `vmess://` / `trojan://` / `ss://` / `hy2://` 等敏感代理链接，支持定时销毁与熄屏自动清空。
   - 内置**应用内隐私零日志自检看板**，随时实时核验本机 APK 声明权限与数据占用。
3. **零审查词库**
   - 100% 本地词库与端侧推理，无云端联想、无敏感词过滤列表。
   - All-in-One 发布包内置无删减开源 **雾凇拼音（Rime Ice）** 全量词库、英文词库与形码方案，并支持通过 Android 系统文件选择器（SAF，无需存储权限）离线导入任意 `.yaml` / `.dict.yaml` / `.txt` / `.gram` / `.zip` 自定义词库并热重载。

---

## 模块架构

```text
SilentInkIME/
├── app/                   # InputMethodService、加密配置中心、隐私自检看板与设置 App
├── core-privacy/          # AES-256-GCM Keystore 保险库、DataShredder、纯内存敏感剪贴板、权限自检
├── engine-rime/           # librime C++ JNI 桥接（禁用日志）+ 9 种方案管理 + 离线兜底解码 + SAF 词库导入
├── engine-glide/          # 26 键 SHARK2 几何滑行输入解码引擎
├── engine-voice/          # sherpa-onnx 端侧纯离线语音识别（纯内存 PCM，用后即焚）
├── engine-handwriting/    # 端侧纯离线 CJK 手写笔画识别引擎
├── ui-keyboard/           # Jetpack Compose Material You / OLED 主题、26键/9宫格/编程布局、单手/悬浮/分离、全套面板
├── scripts/
│   ├── fetch_offline_assets.py  # 构建期一键拉取雾凇全量词库、SenseVoice 离线语音模型与手写库
│   └── audit_apk.py             # 源码 + 编译后 APK 零联网/零日志/零备份自动审计脚本
└── .github/workflows/
    └── build-all-in-one-apk.yml # GitHub Actions 全自动构建并校验 All-in-One arm64-v8a APK
```

---

## 内置完整功能清单

- **9 套离线输入方案**：雾凇全拼（中英混输）、9 宫格 T9 拼音、小鹤双拼、微软双拼、自然码双拼、五笔 86、仓颉五代、五笔画、纯英文 / 编程符号增强布局
- **现代日常套件**：纯内存剪贴板（置顶/敏感过滤/定时销毁/熄屏清空/一键粉碎）、Emoji/颜文字/中英文与数理符号面板、文本编辑面板（方向键/选择/全选/剪贴复制粘贴/行首行尾）、空格左右滑动移光标、左滑退格整词删除、加密自定义短语
- **高级形态与多模态**：Material You 动态取色 + OLED 纯黑等 5 套主题、标准/左手单手/右手单手/悬浮/拇指分离形态、按键上滑输数字符号、顶部独立数字行、26 键滑行输入、纯离线端侧语音输入、纯离线手写输入

---

## 如何获取 / 构建 All-in-One APK

### 方式一：GitHub Actions 全自动云端编译（推荐，无需本地配 Android 环境）
1. 将本仓库推送到你自己的 GitHub 仓库（公开或私有均可）。
2. 打开仓库的 **Actions** 页面，运行 **Build SilentInk All-in-One Offline APK** 工作流。
3. 工作流会自动完成：源码零日志静态审计 → 拉取雾凇全量词库与离线语音/手写模型 → 跑通单元测试 → 编译 `arm64-v8a` Release 全量包 → 使用 `aapt2` 验证产物 APK 零联网权限 → 在 Artifacts 下载 `SilentInk-IME-arm64-v8a-AllInOne-APK`。

### 方式二：Android Studio 本地构建
```bash
# 1. 拉取离线全量词库与端侧 AI 模型（仅在开发机构建前运行一次）
python scripts/fetch_offline_assets.py

# 2. 运行源码零联网/零日志审计
python scripts/audit_apk.py --source-only

# 3. 使用 Android Studio 打开工程或命令行编译 arm64-v8a Release APK
./gradlew :app:assembleRelease

# 4. 对产物 APK 执行独立零联网权限审计
python scripts/audit_apk.py --apk app/build/outputs/apk/release/app-release.apk
```
