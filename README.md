# AndroidRtpCodec

**0.0.1 · 开发预览版**。面向 Android 的视频 RTP 封装、重排、解封装与播放库。输入为已编码的视频帧或 RTP 数据报。支持 H.264、H.265 和部分 MJPEG 码流。接口与行为仍可能变更。

[播放器](#播放器) · [封装与解封装](#封装与解封装) · [解码接口](#解码接口) · [Android-App-验收](#android-app-验收)

## 模块与版本

三个 AAR 共用 [VERSION](VERSION) 中的版本号。已撤下此前的预览包，升级时请移除旧坐标和本地重复的 JAR、AAR。库最低 API 21，测试 App 最低 API 26。

| 模块 | 职责 | 依赖 |
| --- | --- | --- |
| rtp-core | RTP 包解析、自动识别、封装、重排、解封装、统一解码接口 | 无 |
| rtp-android | 播放线程、UDP 收包、系统解码、故障回退 | rtp-core |
| rtp-ffmpeg | FFmpeg JNI 软件解码、Surface 渲染与像素输出 | rtp-core |

在 `settings.gradle.kts` 的 `dependencyResolutionManagement.repositories` 中加入公开 Maven 源。

```kotlin
maven {
    url = uri("https://raw.githubusercontent.com/ZhangHowie/AndroidRtpCodec/maven/")
    content { includeGroup("io.github.zhanghowie") }
}
```

应用模块的 `build.gradle.kts` 按功能选择依赖。使用播放器需要 rtp-android，调用 FFmpeg 时再加入 rtp-ffmpeg。只做 RTP 处理可单独使用 `io.github.zhanghowie:rtp-core:0.0.1`。

```kotlin
dependencies {
    implementation("io.github.zhanghowie:rtp-android:0.0.1")
    implementation("io.github.zhanghowie:rtp-ffmpeg:0.0.1")
}
```

## 播放器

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

以 [android-test](android-test) 中实际依赖公开 Maven AAR 的 Android App 为验收入口。Android Studio 打开此目录，使用 Gradle 8.9、JDK 17、compileSdk 35。测试 App 提供 UDP 5004 监听、播放、停止和事件显示，预设输入尺寸 320 × 240。

[设备测试](android-test/src/androidTest/java/test/rtp/PlaybackTest.java) 在 App 进程内对三种格式分别运行系统解码与 FFmpeg。每项测试封装样本、反序推包、检查识别与停止回调，并用 PixelCopy 读取 Surface 检查图像变化范围。该检查仅能排除无输出或纯色输出，不能证明像素完全正确。可在 Android Studio 中对连接的设备运行 PlaybackTest。结果见 [Android App 工作流](https://github.com/ZhangHowie/AndroidRtpCodec/actions/workflows/device.yml)。

发布验收还需在目标真机覆盖实际 UDP 流、丢包恢复、前后台切换、Surface 重建、反复启停、软硬解回退和长时间播放。桌面测试仅辅助检查协议与 JNI。
