# 平板发起的 Codex 图片任务

电脑端需要 Windows、Python 3.11 或更高版本、cryptography 和已登录的 Codex CLI。在项目目录执行以下两条命令，安装依赖并启动服务。

```powershell
python -m pip install cryptography
python tools/codex_photo_bridge.py
```

电脑和平板使用同一可信局域网。服务使用 TCP 38746 处理图片、UDP 38746 自动发现。仅在自己的专用网络允许本地访问。首次在平板的资源库打开「连接电脑」，输入电脑用户目录下 %LOCALAPPDATA%\PersonalAssistantCodex\pairing.txt 中的配对码。地址留空自动发现，也可填写同目录 address.txt 中的局域网地址。配对码需保密，切勿提交或分享。如需撤销已有设备授权，停止电脑服务后将 pairing.txt 移到安全备份位置，重启服务再重新配对。

- 在平板资源库中选中图片，点击索引，选择 Codex，可同时选本机 OCR。
- 全部索引会处理待补建的资源，包含可读回收站和以后新增的文件。停止按钮可以结束队列。
- 在平板搜索后点击 Codex 复核，确认后由电脑复核前十张可用候选图片，并在原列表内排序。
- 图片与视频抽帧会经电脑发送给 Codex，消耗当前账号额度。电脑需保持唤醒、在线和登录状态。仅连接测试不会上传图库。
- 电脑任务服务与平板原有 API 渠道独立。服务使用临时目录、只读 Codex 任务及配对校验。调试版的 USB 转发可作为备用连接。

## 渠道与费用

在 API 渠道内配对电脑，并分别选择聊天与搜索模型、文件索引渠道。普通输入只检索本地，手动点击智能搜索才改写检索词。选择 Codex 时图片分类下可确认复核候选原图。电脑端由 Codex CLI 处理聊天、智能搜索和图片或视频帧描述，消耗登录账号额度。文件索引选 Codex 只生成一次画面描述。OCR 可单独在平板运行。支持的文档正文和 PDF 前 12 页本地读取。

电脑端语音转写使用本机 CPU，不经过 Codex CLI。单文件上限 20 MB，保存最多 16000 个字符。需先安装依赖并下载公开模型，服务不自动下载模型或切换到其他渠道。以服务使用的 Python 运行。

```powershell
$base = "$env:LOCALAPPDATA\PersonalAssistantCodex"
python -m pip install --target "$base/speech" faster-whisper==1.2.1
python -m pip install --target "$base/speech-compat" --no-deps av==16.1.0
python -c "import sys,os;sys.path.insert(0,os.path.join(os.environ['LOCALAPPDATA'],'PersonalAssistantCodex','speech'));from huggingface_hub import snapshot_download;snapshot_download('Systran/faster-whisper-tiny',revision='d90ca5fe260221311c53c58e660288d3deb8d356',local_dir=os.path.join(os.environ['LOCALAPPDATA'],'PersonalAssistantCodex','speech-model'),allow_patterns=['config.json','tokenizer.json','model.bin','vocabulary.txt'])"
```
