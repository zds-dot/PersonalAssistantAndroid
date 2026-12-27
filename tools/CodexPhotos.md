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
