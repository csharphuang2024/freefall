# Freefall 中文版（DeepSeek API / 本地 GGUF）

这是 `csharphuang2024/freefall` 的安卓中文改版，基于 `colonelpanic8/freefall`。保留原有 ChatGPT Skydive 模式，同时新增：

- **全中文界面**：主页、设置、悬浮控制球、通知、错误提示、操作日志均已汉化，应用名显示为「Freefall 中文版」。
- **DeepSeek API 调用**：设置 → AI 引擎 → DeepSeek，可配置 API Key（Keystore 加密保存）、接口地址（默认 `https://api.deepseek.com`）、模型名称（`deepseek-chat` / `deepseek-reasoner`，也可填其他 OpenAI 兼容接口）。模型通过界面控件树理解当前屏幕，并用 JSON 动作控制手机（点击、点击文字、滑动、滚动、输入中文、按键、等待、屏幕标注）。
- **本地 GGUF 模型**：APK 内置 llama.cpp（`libfreefall_llm.so`，arm64-v8a，CPU 推理），设置 → AI 引擎 → 本地 GGUF 中可直接选择手机上的 `.gguf` 文件并导入应用私有目录，随后离线加载，无需 Termux 或外部服务。可调上下文长度、CPU 线程数和最大回复 Token。
- **界面控件树读取**：通过 Shizuku 的 UiAutomation 读取当前窗口文本/描述/可点击控件及坐标，供模型判断界面；点击文字动作会直接定位控件中心。
- **直接按应用名打开应用**：新增 `open_app` 动作，通过 PackageManager 查询已安装应用（支持中文应用名、包名及常见别名，如「吃鸡/PUBG」→「和平精英」），无需在桌面找图标；简单的「打开××」指令可直接一步启动。
- **中文输入支持**：对非 ASCII 文本，通过无障碍 `ACTION_SET_TEXT` 写入当前聚焦输入框。
- **原 ChatGPT 模式保留**：仍可登录 ChatGPT 使用原版 Skydive WebRTC 实时会话。

## 使用步骤

1. 安装 APK（构建产物为 debug 签名，包名 `io.github.colonelpanic8.freefall.debug`）。
2. 打开 Freefall，点右上角设置。
3. 在「AI 引擎」选择 DeepSeek 或本地 GGUF：
   - **DeepSeek**：填入 API Key，确认接口地址和模型名称后点「保存 DeepSeek 配置」。
   - **本地 GGUF**：点「选择 GGUF 模型文件」选取 `.gguf`（例如 Qwen3-4B Q4_K_M），等待导入完成后按需调整上下文长度（默认 4096，建议 4096–8192）、CPU 线程（默认 4）和最大回复 Token（默认 768）并保存。
4. 启用屏幕控制：Shizuku 方式需要点击「允许 Shizuku」授权（推荐）；也可配置本地 Portal。首次使用悬浮标注需要允许「显示在其他应用上层」。
5. 回到主页，在输入框输入指令并发送（或点右下角语音按钮用系统语音识别输入）。会话会保持，可继续追问，直到点「结束 Freefall」。

## 说明与限制

- DeepSeek 官方文本模型和内置 GGUF 均为文本推理，默认不发送截图，而是通过 Shizuku 读取界面控件树（文本模型无法理解游戏/纯图片界面）。DeepSeek 设置中可手动开启「发送屏幕截图」，仅当所填接口/模型支持图片输入时可用。
- 本地 GGUF 为纯文本模型（暂不支持多模态图片/视觉）；推荐使用支持中文指令和 JSON 输出的模型（Qwen3 等）。本地推理速度取决于手机 CPU、模型大小和上下文长度。
- 实时麦克风串流仅适用于原 ChatGPT 模式；DeepSeek / 本地 GGUF 模式使用文字输入或系统语音识别按钮。
- 语音按钮使用系统 `SpeechRecognizer`（`RECOGNIZE_SPEECH` 界面不存在时不再报“未安装应用”）。部分机型（如荣耀）自带的语音服务不向第三方应用开放，应用会自动尝试其他可用的语音识别服务；若仍不可用，请先点击输入框，再用输入法键盘上的语音输入按钮，或在系统设置 → 语音输入中切换可用的语音识别服务。
- 内置 llama.cpp 版本固定为 v1.2.0；云端构建工作流 `.github/workflows/android-cn.yml` 会自动拉取源码并用 NDK 编译 arm64-v8a。本地构建前可先执行 `scripts/android/fetch-llama.sh`。
