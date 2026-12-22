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

1. 安装 APK（构建产物为已签名 release 版，不显示“可调试应用/16KB 对齐”系统提示，包名仍为 `io.github.colonelpanic8.freefall.debug`，可直接覆盖旧版并保留数据）。
2. 打开 Freefall，点右上角设置。
3. 在「AI 引擎」选择 DeepSeek 或本地 GGUF：
   - **DeepSeek**：填入 API Key，确认接口地址和模型名称后点「保存 DeepSeek 配置」。
   - **本地 GGUF**：点「选择 GGUF 模型文件」选取 `.gguf`（例如 Qwen3-4B Q4_K_M），等待导入完成后按需调整上下文长度（默认 4096，建议 4096–8192）、CPU 线程（默认 4）和最大回复 Token（默认 768）并保存。
4. 启用屏幕控制：Shizuku 方式需要点击「允许 Shizuku」授权（推荐）；也可配置本地 Portal。首次使用悬浮标注需要允许「显示在其他应用上层」。
5. 回到主页，在输入框输入指令并发送（或点右下角语音按钮用系统语音识别输入）。会话会保持，可继续追问，直到点「结束 Freefall」。

## 不启用 Shizuku 时

- 选择 DeepSeek 或本地 GGUF 时，未启动 Shizuku / Portal 也能使用**纯对话模式**：输入框正常显示，可以文字提问、语音输入（DeepSeek 语音识别），也可以直接说「打开某应用」按应用名启动应用。
- 纯对话模式下 AI 看不到屏幕，不能点击、滑动或在其他应用里输入；需要读屏和操作手机时再启用 Shizuku（推荐）或本地 Portal 即可。
- 启用屏幕控制后会自动使用完整模式；应用内会显示「纯对话模式」或「当前引擎」状态。

## 语音与步数说明

- 「最大操作步数」默认 20 步（设置 → AI 会话可调 1–50）。每个模型回合算 1 步，达到上限会暂停并提示，会话不会关闭，发送「继续」或新指令可以接着做；追求长任务可把上限调大。
- DeepSeek / 本地 GGUF 模式下，只要「实时麦克风与后台语音」开关打开、已授予麦克风权限且保存了 DeepSeek API Key：会话运行期间最小化 Freefall 后，应用会在前台服务里后台监听麦克风，检测到一段话（约 0.6 秒静音结束）后自动上传 DeepSeek 语音识别并把识别文字作为追问发送，不需要打开应用或点击按钮。通知栏会显示「后台聆听中」。回到应用前台时会自动停止后台录音，改用右下角语音按钮。后台语音使用 DeepSeek ASR，因此本地 GGUF 对话也需要 DeepSeek API Key。

## 说明与限制

- DeepSeek 官方文本模型和内置 GGUF 均为文本推理，默认不发送截图，而是通过 Shizuku 读取界面控件树（文本模型无法理解游戏/纯图片界面）。DeepSeek 设置中可手动开启「发送屏幕截图」，仅当所填接口/模型支持图片输入时可用。
- 本地 GGUF 为纯文本模型（暂不支持多模态图片/视觉）；推荐使用支持中文指令和 JSON 输出的模型（Qwen3 等）。本地推理速度取决于手机 CPU、模型大小和上下文长度。
- 实时麦克风串流仅适用于原 ChatGPT 模式；DeepSeek / 本地 GGUF 模式的右下角语音按钮改为应用内直接录音（16 kHz WAV），录音时显示红色录音条、计时和音量条，停止后调用 DeepSeek 语音识别接口（`/v1/tools/asr`）转文字并发送。语音转文字需要设置里保存有效的 DeepSeek API Key（即使当前对话模型选择本地 GGUF 也可使用）；如未填写会明确提示。
- 语音按钮不再依赖系统 `SpeechRecognizer` / 荣耀语音服务（本机不支持第三方调用），改为应用自己录音并上传 DeepSeek ASR；这样不再出现“未安装语音识别应用”或“没有麦克风权限”的误报。
- 内置 llama.cpp 版本固定为 v1.2.0；云端构建工作流 `.github/workflows/android-cn.yml` 会自动拉取源码并用 NDK 编译 arm64-v8a。本地构建前可先执行 `scripts/android/fetch-llama.sh`。
