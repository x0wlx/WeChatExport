# WeChatExport

面向 Android 微信的自用 LSPosed 模块（基于 libxposed API 102，包名 `io.github.x0wlx.wxexport`），用于快速导出个人聊天记录。

## 功能特性
- **全量 / 指定人导出**：支持一键导出全部会话，也支持在界面中按备注 / 昵称 / wxid 搜索并多选指定联系人或群聊导出。
- **多格式输出**：每个会话同时生成 **HTML**（气泡排版 + 总目录 `index.html`）、**TXT**（纯文本）与 **JSON**（结构化数据），打包为单个 ZIP 文件。
- **纯文字 + 语音转文字**：专注纯文字极速导出，分页流式读取避免大群聊内存溢出；自动提取微信 `VoiceTransText` 表与 `message.transContent` 中的语音转文字结果（以及 `voiceinfo` 语音时长），同时完整解析群聊发言人、引用回复、文件、链接卡片、转账、红包与系统提示。
- **双引擎兼容**：在微信主进程内优先直接复用已打开的活跃数据库（支持 WCDB 1 与 WCDB 2 `MicroMsg.NewDB`），无需猜测密钥、无锁冲突；同时内置密钥推导与双通道钩子兜底。

## 实测环境
- **微信版本**：Android 微信 **8.0.81**（实测通过）
- **运行框架**：支持 **libxposed API 101/102** 的新版 LSPosed（如 LSPosed 2.x / Vector 等）
- **系统版本**：Android 8.0+（实测 Android 14）

## 触发入口
1. **自动触发**：强行停止并重新打开微信后，模块会在后台自动挂载并同步联系人列表；距离上次成功导出超过冷却时间（默认 6 小时）时自动执行一次导出。
2. **手动触发**：打开桌面上的 **「微信记录导出」** 图标：
   - 点击 **「选择联系人」** 勾选需要导出的联系人/群聊（不选或清空则默认导出全部会话）；
   - 点击 **「立即导出」** 即可无视冷却时间立刻开始导出，界面底部实时显示运行日志与进度。

## 实际保存路径
导出结果与运行日志默认保存在：
```text
内部存储/Documents/微信导出/
├── 微信记录_纯文字_全部_YYYYMMDD_HHMMSS.zip
└── log.txt
```
> 若系统限制写入 `Documents`，模块会自动依次回退至 `内部存储/Download/微信导出/` 或 `Android/data/com.tencent.mm/files/微信导出/`，并在界面上显示实际路径。

## LSPosed 安装步骤
1. 在 Releases 页面下载并安装 `WeChatExport-v2.3.apk`；
2. 打开 **LSPosed** → **模块** → 找到 **「微信记录导出」** 并启用，确认作用域中已勾选 **「微信」**；
3. 进入系统设置对微信执行 **强行停止**，然后重新打开微信；
4. 打开桌面上的 **「微信记录导出」**，顶部显示 `● 已挂载微信` 后即可选人或点击 **「立即导出」**。

## 从源码构建
需安装 JDK 17 与 Android SDK（`build-tools 35.0.0`、`platforms/android-35`）：

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
bash build.sh
```
编译产物位于 `build/WeChatExport-v2.3.apk`。

## 免责声明
本项目仅供个人备份自有聊天记录及 Android / Xposed 技术学习研究使用。请严格遵守当地法律法规与相关平台用户协议，**严禁**用于任何未经授权的数据窃取、隐私侵犯或商业用途；因使用本项目产生的任何后果均由使用者自行承担。

## 开源协议
本项目遵循 [GNU General Public License v3.0 (GPL-3.0)](LICENSE) 协议开源。
