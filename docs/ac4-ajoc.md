# AC-4 A-JOC 解码与播放验证

使用 [Chromium 测试库说明](https://github.com/chromium/chromium/blob/main/media/test/data/README.md)列出的杜比[原始码流](https://raw.githubusercontent.com/chromium/chromium/main/media/test/data/ac4-ajoc.ac4)和[分片 MP4](https://raw.githubusercontent.com/chromium/chromium/main/media/test/data/ac4-only-ajoc-frag.mp4)。MediaInfo 报告 Object Audio Main、A-JOC 17.0 (10.0 object core)，帧率 30000/1001。模块文件检测识别 A-JOC。

## 在电脑上重封装

需要 Python 3 和 PATH 中可用的 ffprobe。仅适用于本地未加密、单音轨、时间戳连续且从零开始的 AC-4 分片 MP4。输入上限 256 MiB，整文件在内存中处理。不支持视频、多音轨、编辑列表、扩展长度箱或在线流。输出路径必须尚不存在。

```sh
python3 tools/ac4_flatten.py ac4-only-ajoc-frag.mp4 fixed.mp4
```

工具保留 ac-4 样本描述和 dac4，复制压缩样本并按原时基重建普通 MP4 索引，不重新编码。也用杜比 Holi 5.1、5.1.4 和 IMS 三个片源测试，结果与先前已实测的普通 MP4 逐字节相同。

## PJZ110 4.0.24 蓝牙 A2DP

- 原始流保留 AC40 同步头后直接送入 c2.dolby.ac4.decoder。64 个包解出 102502 帧 48 kHz PCM16，输出 12 路，只有下标 2 有效。
- 原分片 MP4 通过 Android MediaExtractor 提取 64 个包，首包 4279 字节，以 800F 开头。解码器输出零帧，静音 MediaPlayer 播放位置停在零。此结果只针对该系统、该样本和该播放路径。
- 普通 MP4 在同一手机提取的首包 4286 字节，以 AC40 开头。解码帧数和有效下标与原始流一致。两份 PCM 的 SHA-256 均为 `8418b232e3da30cc9ed4df9fdf3311532ab467b16a88d32e7287fc5feb016c9f`。
- tests/Ac4Channels.java 对原始流直接传文件路径，对上述 MP4 传文件路径和第二个参数 `ajoc`。tests/AndroidPlayer.java 第二参数 `loop` 用于短片静音循环。普通 MP4 在六秒内持续推进，两次 route-check 均显示 48 kHz 7.1.4、renderer=dolby、spat=1。
- 本次没有替换系统提取器。测试证明可以解码该真实样本并送入杜比空间渲染器。没有测量移动对象方位，也未证明所有流媒体播放器均能使用相同链路。
