# AndroidRtpCodec

**0.0.3 · 开发预览版**。Android Miracast Sink 媒体接收库。使用 `MiracastPlayer` 播放 RTP 承载的 MPEG-TS 音视频。另保留 `RtpPlayer` 处理直接封装 H.264、H.265 或 MJPEG 的裸视频 RTP。两种载荷的分包规则不同。

[真机诊断与 Issue 报告](docs/diagnostics.md) · [Miracast 音视频播放](#miracast-音视频播放) · [裸视频播放器](#裸视频播放器) · [封装与解封装](#封装与解封装) · [Android App 验收](#android-app-验收)

## 模块与版本

四个 AAR 共用 [VERSION](VERSION) 中的版本号。已撤下此前的预览包，升级时请移除旧坐标和本地重复的 JAR、AAR。库最低 API 21，测试 App 最低 API 26。

| 模块 | 职责 | 依赖 |
| --- | --- | --- |
| rtp-miracast | RTP/MP2T、TS 解复用、WFD LPCM、音视频同步与播放 | rtp-core、Media3 ExoPlayer 1.5.1 |
| rtp-core | RTP 包解析、自动识别、封装、重排、解封装、统一解码接口 | 无 |
| rtp-android | 播放线程、UDP 收包、系统解码、故障回退 | rtp-miracast | RTP/MP2T、TS 解复用、WFD LPCM、音视频同步与播放 | rtp-core、Media3 ExoPlayer 1.5.1 |
| rtp-core |
| rtp-ffmpeg | FFmpeg JNI 软件解码、Surface 渲染与像素输出 | rtp-miracast | RTP/MP2T、TS 解复用、WFD LPCM、音视频同步与播放 | rtp-core、Media3 ExoPlayer 1.5.1 |
| rtp-core |

在 `settings.gradle.kts` 的 `dependencyResolutionManagement.repositories` 中保留 google() 和 mavenCentral()，并加入公开 Maven 源。

```kotlin
maven {
    url = uri("https://raw.githubusercontent.com/ZhangHowie/AndroidRtpCodec/maven/")
    content { includeGroup("io.github.zhanghowie") }
}
```

Miracast 接收端在应用模块的 `build.gradle.kts` 中只需声明以下依赖。

```kotlin
dependencies {
    implementation("io.github.zhanghowie:rtp-miracast:0.0.3")
}
```

## Miracast 音视频播放

[MiracastPlayer](rtp-miracast/src/main/java/rtp/MiracastPlayer.java) 接收已完成会话协商的明文 RTP/MP2T。应用负责 Wi-Fi Direct、WFD 发现、RTSP 消息和端口协商。这个模块不处理 HDCP、加密内容、RTCP、UIBC、重传或 RTSP over TCP 的交织帧头。请勿把裸 H.264 RTP、整个 UDP/IP 头或 RTCP 数据传进来。

```text
UDP 端口 / 应用传入 RTP
    ↓  校验 RTP v2，按 SSRC、PT 和序号重排
TsJitterBuffer → TsSource（按序输出 188 字节 TS 包）
    ↓
Media3 TsExtractor（PAT → PMT → PID → PES，展开 33 位 PTS）
    ├─ AVC / HEVC → MediaCodec → Surface
    ├─ AAC / AC-3 → 设备音频解码器 → AudioTrack
    └─ WFD LPCM → 去 PES 私有头、转换字节序 → AudioTrack
```

**传输与播放使用不同的时钟。** RTP 序号决定交付顺序，RTP Marker 不作为帧结束标记。视频和音频共享同一 PTS 时间基准。Media3 负责按播放时钟调度画面。支持的压缩格式取决于设备。单节目 TS 需要 PAT、PMT、带时间戳的 PES 和可解码的关键帧。WFD LPCM 支持私有流类型 `0x83`、`0xA0` 头、16 位双声道大端 PCM，优先验证 48 kHz。44.1 kHz、HEVC 和 AC-3 尚未通过本项目的 Miracast 设备测试。

### 接入与线程

Manifest 需要 `android.permission.INTERNET`。在主线程、Surface 有效时创建播放器。宽高、音视频编码及 PID 从流中解析。以下代码中的 `port` 为 RTSP 协商的本地 RTP 端口。

```java
MiracastPlayer player = new MiracastPlayer(context, surface,
    new MiracastPlayer.Listener() {
        @Override public void onInfo(MiracastPlayer.Info event, String detail) {
            android.util.Log.i("WFD", event + " " + detail);
        }
        @Override public void onError(Exception error) {
            android.util.Log.e("WFD", "媒体播放失败", error);
        }
    });
player.play(port);
```

如果应用已持有 UDP socket，则改为主线程调用 `player.play()`，收包线程逐包调用 `player.offer(rtpDatagram)`。只传本次收到的有效字节。不要在同一会话中混用两种输入。参见 [测试 App](android-test/src/main/java/test/rtp/PlayerActivity.java)。

| 接口或事件 | 行为 |
| --- | --- |
| `play(port)` / `play()` | 启动 UDP 监听或应用推包。启动和停止只在主线程调用。 |
| `offer(byte[])` | 推包模式使用，可跨线程。返回 true 代表已入队。首个有效包锁定 PT 和 SSRC。 |
| `lost()` / `rejected()` | 本次会话跳过的序号数和拒绝包数。停止后清零。 |
| `isPlaying()` | 主线程读取 Media3 实际播放状态，缓冲时为 false。 |
| `stop()` / `close()` | 关闭接收、释放音视频资源。应用先 stop 再释放 Surface。再次播放创建新会话。 |
| `STARTED` / `TRACKS` | 输入就绪 / 已选择的音视频 MIME 类型。 |
| `FIRST_VIDEO` / `AUDIO_PLAYING` | 视频渲染器输出首帧 / 音频播放位置开始推进。后者不能证明扬声器实际有声。 |
| `onError` / `STOPPED` | 播放器错误 / 会话停止。所有 Miracast 回调都在 Android 主线程。 |

[TsJitterBuffer](rtp-core/rtp/TsJitterBuffer.java) 接受 PT 33 或动态 PT 96–127，逐个检查 TS 同步字节。每个 RTP 载荷必须是 188 字节的整数倍。默认窗口为 50 ms，队列上限 512 包。延迟还包括解复用、播放器缓冲和设备解码。无数据或未收到 PAT/PMT 时可能持续等待，上层会话应管理超时。重连或切换 SSRC 时需先 stop。

[WfdTracks](rtp-miracast/src/main/java/rtp/WfdTracks.java) 将标准轨道交给 Media3，单独处理 WFD LPCM。

### 日志、配置和码流监控

通过 `MiracastConfig.Builder` 配置重排、Media3 缓冲、采样和日志。可选 `Listener.onStats(MiracastStats)` 默认每秒报告入队码率、抖动、丢包、TS 连续错误、轨道、视频丢帧及音频欠载。停止后通过 `getStatistics()` 读取末次快照，或在主线程调用 `exportDiagnostics()` 保存 JSON。默认只保留本次会话最近 120 条样本及 120 条事件，不自动写文件或上传。

[字段含义和排查步骤](docs/diagnostics.md) · [提交播放问题](https://github.com/ZhangHowie/AndroidRtpCodec/issues/new?template=miracast.yml)

### Media3 依赖和源码构建

使用 Maven 坐标时，应用只需声明 `rtp-miracast`。Gradle 根据发布元数据自动解析 `rtp-core`、`media3-exoplayer` 和相关运行时依赖。请保留 `google()`、`mavenCentral()` 和上方的 GitHub Maven 源。不要关闭传递依赖或使用只下载 AAR 的 `@aar` 写法。单独复制 AAR 到 libs 会丢失依赖元数据。

[库模块的 build.gradle](rtp-miracast/build.gradle) 通过 `implementation` 引入 Media3。应用如要直接调用 Media3 自身的 API，应显式声明所用组件。使用 MiracastPlayer 公共接口不需要这一步。

源码开发使用 JDK 17、Gradle 8.9 和 Android SDK 35。可在 Android Studio 单独打开 `rtp-miracast`。在仓库根目录运行 `gradle -p rtp-miracast publishReleasePublicationToStagingRepository`，可在 `rtp-miracast/build/repo` 检查生成的 AAR、POM、源码包和 Gradle 模块元数据。完整发布脚本 `stage-maven.sh` 使用相同的 Gradle 任务，并从同一批暂存的核心库解析依赖。

## 裸视频播放器

处理直接封装的裸视频 RTP 时使用 `io.github.zhanghowie:rtp-android:0.0.3`，FFmpeg 软件解码另加 `io.github.zhanghowie:rtp-ffmpeg:0.0.3`。仅需处理 RTP 数据时引入 `io.github.zhanghowie:rtp-core:0.0.3`。

所有 Java 接口在 `rtp` 包中。每个 `RtpPlayer` 同时处理一路视频。使用 Android 网络接口需要在 Manifest 声明 `android.permission.INTERNET`。

| 接口 | 参数与行为 |
| --- | --- |
| `RtpPlayer(surface, width, height, listener)` | 使用系统解码。surface 由应用持有，宽高是视频像素尺寸。播放器自动识别编码。 |
| `RtpPlayer(factory, listener)` | 识别后调用 `factory.create(codec)` 创建解码器。适合软件解码、像素回调或自定义回退。 |
| `play(port)` / `play(port, sdp)` | 异步监听本机 UDP 端口 1–65535。可传视频 SDP 文本。端口冲突通过 onError 报告。 |
| `play()` / `play(sdp)` | 启动应用推包模式。已有网络层时使用，可选传入 SDP。重复启动前先 stop。 |
| `offer(packet)` | 推入一份完整 RTP 数据报。true 表示已复制并入队。队列满、未启动、UDP 模式或输入为空引用、超长时返回 false。格式在播放线程检查。 |
| `isPlaying()` | 是否存在尚未进入停止流程的播放会话。不能据此判断是否已经出图。 |
| `stop()` | 停止收包并释放解码器。外部线程调用会等待播放线程退出。停止后可重新 play。 |
| `close()` | 等同于 stop。应用负责释放自己创建的 Surface。 |

在 `surfaceCreated` 后启动，在 `surfaceDestroyed` 前停止。应用退到后台时也应停止不再需要的会话。可参考 [PlayerActivity](android-test/src/main/java/test/rtp/PlayerActivity.java)。

```java
RtpPlayer.Listener listener = new RtpPlayer.Listener() {
    @Override public void onInfo(RtpPlayer.Info event, String detail) {
        android.util.Log.i("RTP", event + " " + detail);
    }
    @Override public void onError(Exception error) {
        android.util.Log.e("RTP", "播放异常", error);
    }
};
RtpPlayer player = new RtpPlayer(surface, videoWidth, videoHeight, listener);
player.play(5004);
```

### 回调

回调运行在播放线程。使用 View.post 更新界面，避免在回调里同步等待主线程。应用推包模式的队列上限为 256 包。两种模式均使用 50 ms 固定抖动缓冲。

| 回调或事件 | 含义 |
| --- | --- |
| `onInfo(STARTED, detail)` | 输入已就绪，detail 为 push 或 UDP 端口信息。 |
| `DETECTED` | 识别到 H264、H265 或 MJPEG，尚未保证解码器初始化成功。 |
| `FIRST_SUBMITTED` | 首次向解码器提交帧，detail 为相对时间戳，单位微秒。实际显示应在 Surface 上验证。 |
| `LOSS` | 累计推断缺包数 lost 或丢帧数 droppedFrames 有变化。 |
| `STOPPED` | 会话已退出，正常停止和异常终止都会触发。 |
| `onError(Exception)` | 畸形 RTP 头、不同 PT 或 SSRC 通常跳过该包继续。端口绑定失败、识别超时、未处理的解码异常会结束会话。 |

## 封装与解封装

`AutoRtp.Sender` 与 `AutoRtp.Receiver` 都有状态。每路流各创建一次，单线程复用，切换流或编码时重新创建。

| 发送接口 | 含义 |
| --- | --- |
| `new AutoRtp.Sender()` | 随机 SSRC 和初始序号，默认单个 RTP 包上限 1200 字节。 |
| `new AutoRtp.Sender(ssrc, seq, mtu)` | 自定义流标识、起始序号和包长上限。包长包含 RTP 头，不含 UDP/IP 头。 |
| `encode(accessUnit, timestamp90k)` | 输入一帧已压缩数据，输出按序排列的 `List<byte[]>`。每项对应一个 UDP 载荷。时间戳取 90 kHz 时钟低 32 位，可用 `(int)(ptsUs * 9L / 100L)`。 |
| `codec()` / `rtpmap()` | 前者在识别前返回 null。后者在首次成功封装后生成一行 SDP 映射，提前调用会抛异常。 |
| `AutoRtp.detect(frame)` | 检查原始压缩帧，识别证据不足时返回 null。 |

| 接收接口 | 含义 |
| --- | --- |
| `new AutoRtp.Receiver()` | 自动识别 PT、SSRC 和编码，默认等待 50 ms。 |
| `new AutoRtp.Receiver(sdp, delayMs)` | 传入 SDP 文本或 null，指定非负抖动等待毫秒数。 |
| `offer(packet, nowMs)` | 输入一个 RTP 包，返回本次可释放的零至多帧。时间使用 `SystemClock.elapsedRealtime()`。 |
| `poll(nowMs)` | 无数据时也应约每 5 ms 调用，处理返回的全部帧。RtpPlayer 已自动执行。 |
| `codec()`、`lost()`、`droppedFrames()` | 读取识别结果、累计推断缺包数和累计丢弃帧数。 |
| `Rtp.Frame.bytes` | 解封装后的 Annex B 访问单元或完整 JPEG。 |
| `Rtp.Frame.timestamp`、`ptsUs` | RTP 原始时间戳与相对首个输出帧的微秒时间。 |

### 识别条件和限制

- H.264/H.265 建议首帧携带 Annex B 参数集和关键帧。自动发送端依赖 SPS 或 VPS，无法识别时抛出异常。JPEG 需提供完整图片。发送 PT 默认依次为 96、98、26。
- 接收端优先使用 SDP 的 `a=rtpmap`，随后检查静态 PT 26、参数集、部分聚合或分片头及 JPEG 头。动态 PT 没有固定编码含义。仅收到普通切片时可能无法识别。SDP 不会注入 fmtp 中的参数集。
- 识别前最多缓存 128 包或 1 MiB。识别后仅回放相同时间戳的缓存包。收到未知编码数据后约 3 秒仍无法识别会抛异常。未收到任何数据时不会触发此超时。
- 自动接收端重排上限为 256 包，单帧上限为 4 MiB。缺口跨帧时可能额外丢弃下一帧。需要自定义上限时使用 `Rtp.Receiver(codec, pt, ssrc, delayMs, capacity, maxFrameBytes)`。手动发送接口为 `Rtp.Sender(codec, pt, ssrc, initialSeq, maxPacketBytes)`。
- H.264 支持单 NAL、STAP-A 接收、FU-A。H.265 支持单 NAL、AP 接收、FU，不支持 DONL。MJPEG 限 RFC 2435 类型 0/1，发送要求标准 Huffman 表、基线 4:2:2 或 4:2:0，宽高为 8 的倍数且各不超过 2048。不支持渐进 JPEG、重启标记或量化表缓存。
- 网络层应分离音频、RTCP 和不同视频源。库未实现 RTSP 会话协商、SRTP、重传、音画同步或自适应抖动延迟。

## 解码接口

`VideoDecoder` 由播放线程使用。直接调用时在同一工作线程执行 `submit(frame)`、`drain()` 和 `close()`。submit 返回 false 表示暂时无法接收，请先 drain 再重试同一帧。drain 取出已有输出。close 释放资源。

| 实现 | 用途 |
| --- | --- |
| `SurfaceDecoder(codec, width, height, surface)` | H.264/H.265 使用系统 MediaCodec，具体软硬件实现由设备决定。MJPEG 使用 BitmapFactory 与 Canvas。 |
| `FfmpegDecoder(codec, surface)` | FFmpeg 软件解码并直接渲染，宽高来自码流。可用 `new RtpPlayer(c -> new FfmpegDecoder(c, surface), listener)`。 |
| `FfmpegDecoder(codec, format, output)` | 同步调用 `onFrame(pixels, width, height, ptsUs)`，输出紧密排列的 YUV420P、NV12 或 RGBA。不要在回调中重入解码器。 |
| `FfmpegDecoder.finish()` | 有限流结束时输出延迟帧，之后不再提交数据。 |
| `FallbackDecoder(codec, width, height, surface, factory)` | 系统初始化失败或运行中抛出 IllegalStateException 时切换一次。factory 根据异常创建替代解码器，isFallback() 返回是否已切换。运行中失败的帧会丢弃，应用需请求带参数集的新关键帧。无法检测静默黑屏。 |

FFmpeg 7.1.3 以 LGPL 2.1+ 动态链接，包含 arm64-v8a、armeabi-v7a、x86_64。软件解码限制为 4096 × 2304 的像素总数。分发时请保留许可和[对应源码](https://github.com/ZhangHowie/AndroidRtpCodec/tree/maven/sources)。可用 [构建脚本](rtp-ffmpeg/build-native.sh) 重新编译并替换动态库，注意应用内同名库冲突。

## Android App 验收

以 [android-test](android-test) 中实际依赖公开 Maven AAR 的 Android App 为验收入口。Android Studio 打开此目录，使用 Gradle 8.9、JDK 17、compileSdk 35。测试 App 提供 UDP 5004 监听、播放、停止和事件显示，从 Miracast 码流读取视频尺寸。

[MiracastTest](android-test/src/androidTest/java/test/rtp/MiracastTest.java) 使用[合成的 TS 样本](tests/miracast-fixtures.py)，分别验证 AVC + AAC 应用推包及 AVC + LPCM 本地 UDP。测试反序发送相邻 RTP 包、跨越序号回绕，并检查音频轨道、音频时钟推进、首帧、缺包计数及停止事件。合成样本不能覆盖厂商投屏实现和 HDCP。

[裸视频设备测试](android-test/src/androidTest/java/test/rtp/PlaybackTest.java) 在 App 进程内对三种格式分别运行系统解码与 FFmpeg。每项测试封装样本、反序推包、检查识别与停止回调，并用 PixelCopy 读取 Surface 检查图像变化范围。该检查仅能排除无输出或纯色输出，不能证明像素完全正确。可在 Android Studio 中对连接的设备运行 PlaybackTest。结果见 [Android App 工作流](https://github.com/ZhangHowie/AndroidRtpCodec/actions/workflows/device.yml)。

发布验收还需在目标真机覆盖实际 UDP 流、丢包恢复、前后台切换、Surface 重建、反复启停、软硬解回退和长时间播放。桌面测试仅辅助检查协议与 JNI。
