# WeChatExport

面向 Android 微信 8.0.81 的自用 LSPosed 模块（基于 libxposed API 102），用于快速导出聊天记录（纯文字 + 语音转文字）。

## 特性
- **现代 Xposed API 102**：使用 `META-INF/xposed/` 标准声明，支持新版 LSPosed。
- **优先复用微信进程内活跃库**：支持 WCDB 1 (`SQLiteDatabase`) 与 WCDB 2 (`MicroMsg.NewDB` / `wcdb.core.Database`)，并内置 8.0.81 密钥推导（`IMEISave` / `KeyInfo.bin` + UIN 校验）与双通道兜底钩子。
- **全量纯文字 + 语音转文字**：分页流式查询（避开大 BLOB 溢出），同时提取 `VoiceTransText` 表与 `message.transContent` 字段，输出 HTML / TXT / JSON。
- **选人导出与卡片式 UI**：支持按备注/昵称/wxid 搜索并多选联系人或群聊，支持一键「立即导出」与实时日志查看。

## 构建
需配置 JDK 17 与 Android SDK Build-Tools 35 / Platform 35：

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
bash build.sh
```

构建产物位于 `build/WeChatExport-v2.3.apk`。
