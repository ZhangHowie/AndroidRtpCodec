# AndroidRtpCodec

Java 8 视频 RTP 库和单帧命令行工具，附 Android API 21+ Surface 解码适配器。发送端输入已压缩的帧，输出带 RTP 头的字节数组。网络传输、会话协商和视频压缩由调用方负责。

## Android AAR 接入

最低 API 21。公开 Maven 目录托管于本仓库的 [maven 分支](https://github.com/ZhangHowie/AndroidRtpCodec/tree/maven)，无需令牌。在 `settings.gradle.kts` 的现有仓库列表中添加以下 Maven 源。

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://raw.githubusercontent.com/ZhangHowie/AndroidRtpCodec/maven/")
            content { includeGroup("io.github.zhanghowie") }
        }
    }
}
```

在应用模块 `build.gradle.kts` 中按需选择。升级时删除旧的 `android-rtp-codec:1.0.0` 和本地旧 JAR/AAR，避免重复类。

```kotlin
dependencies {
    implementation("io.github.zhanghowie:rtp-android:1.2.0")
    implementation("io.github.zhanghowie:rtp-ffmpeg:1.2.0")
}
```

| AAR | 用途 | 依赖 |
| --- | --- | --- |
| rtp-core | Rtp.Sender、Rtp.Receiver、VideoDecoder 接口 | 无 |
| rtp-android | SurfaceDecoder、FallbackDecoder | rtp-core |
| rtp-ffmpeg | FfmpegDecoder、FFmpeg 7.1.3 JNI | rtp-core |

只处理 RTP 时单独引入 `io.github.zhanghowie:rtp-core:1.2.0`。仅使用系统解码或仅使用软件解码时保留对应的一行即可。两个解码模块各自通过 POM 引入核心。手动下载 AAR 时需同时放入核心。旧版 1.0.0 仍可用。

## 自动播放（推荐，1.2.0）

Java 示例使用 `import rtp.*;`。只用系统解码时引入 rtp-android 即可。使用有效的 Surface 和视频尺寸创建播放器，以下两种输入方式任选其一。

```java
RtpPlayer.Listener listener = new RtpPlayer.Listener() {
    @Override public void onInfo(RtpPlayer.Info event, String detail) {
        android.util.Log.i("Player", event + " " + detail);
    }
    @Override public void onError(Exception error) {
        android.util.Log.e("Player", "播放异常", error);
    }
};
RtpPlayer player = new RtpPlayer(surface, 1920, 1080, listener);
player.play(5004);  // 监听本地 UDP 端口，需要 android.permission.INTERNET
// 有视频 SDP 时改用 player.play(5004, sdp)
```

已有网络层时改用推包模式。

```java
player.play(); // 或 player.play(sdp)
boolean accepted = player.offer(packet); // 每个完整 RTP 数据报调用一次，无需传入编码
```

在 Surface 销毁之前调用 `player.stop()`。也可调用 `close()`。可在停止后重新 play。每次播放使用新会话，固定 50 ms 抖动缓冲。推包队列最多 256 包，队列满、输入不合法、UDP 模式或已停止时 offer 返回 false。播放器不释放外部 Surface。stop 在外部线程调用时等待播放线程退出，回调中不要阻塞或同步等待 UI 线程。

- 回调在播放线程执行。STARTED 表示输入就绪，DETECTED 返回编码名称，FIRST_SUBMITTED 表示首次向解码器提交帧，不保证已显示。LOSS 报告累计丢包和丢帧，STOPPED 表示停止。UI 更新请切换到主线程。
- 畸形包或不同 SSRC/PT 会回调 onError 并跳过。端口绑定失败、识别超时、解码异常会回调 onError 并停止。单次会话只接收一路视频，切换流请先停止。请在网络层过滤音频、RTCP 和其他流。
- 仅用 FFmpeg 时引入两个模块，构造方式改为 `new RtpPlayer(c -> new FfmpegDecoder(c, surface), listener)`，无需宽高。系统优先、故障转软件时使用 `new RtpPlayer(c -> new FallbackDecoder(c, width, height, surface, error -> new FfmpegDecoder(c, surface)), listener)`。切换后应用应请求新关键帧。

## 自动封装与解封装

```java
AutoRtp.Sender tx = new AutoRtp.Sender();
List<byte[]> packets = tx.encode(accessUnit, timestamp90k);
String mapping = tx.rtpmap(); // 首次成功后可通过信令发给接收端

AutoRtp.Receiver rx = new AutoRtp.Receiver(); // 或 new AutoRtp.Receiver(sdp, 50)
List<Rtp.Frame> ready = rx.offer(packet, android.os.SystemClock.elapsedRealtime());
// 网络空闲时每约 5 ms 轮询，也要处理返回的完整帧
List<Rtp.Frame> pending = rx.poll(android.os.SystemClock.elapsedRealtime());
```

每路流复用各自的 tx、rx。发送端首帧需含 Annex B SPS/VPS 或完整 JPEG，无法识别则抛异常，可等参数集到达后重试。发送默认 PT 分别为 96、98、26，使用随机 SSRC 和初始序号。接收端优先使用视频 SDP 的 a=rtpmap，其次识别静态 PT 26 或检查参数集与 JPEG 头。动态 PT 没有固定编码含义。无 SDP 时的探测属于启发式，无法保证识别任意切片。等待期间最多缓存 128 个包或 1 MiB，识别后只回放同时间戳的缓存包。收到未识别数据后 3 秒仍无结果时抛出 IllegalStateException。无包时不计识别超时。SDP 只映射编码，不注入 fmtp 参数集，解码仍需带内参数集和关键帧。

以下为需要自行控制编码、解码器或重排参数时使用的底层接口。

## 解码接口（Java）

使用 `import rtp.*;`。每路流在工作线程创建一次解码器，使用同一个实例处理后续帧。完整的 [Playback.java](examples/Playback.java) 展示网络事件、超时轮询、解码和资源释放。示例中的自动回退需要同时引入两个解码模块。

```java
Rtp.Codec codec = Rtp.Codec.H264; // H265 或 MJPEG
Playback playback = Playback.automatic(codec, 96, ssrc, width, height, surface,
    () -> requestKeyFrame()); // 应用通过自己的信令通知发送端
// 每收到一个完整的 RTP 数据报
playback.receive(packet);
// 无数据时由同一个线程约每 5 ms 调用
playback.receive(null);
// 停止播放时在 finally 中执行
playback.close();
```

也可直接使用统一的 VideoDecoder 接口。按需选择以下一种构造方式，配合下文的 UDP 循环使用。

```java
// 系统解码。MediaCodec 具体选择硬件还是软件由设备决定，MJPEG 使用 BitmapFactory
VideoDecoder system = new SurfaceDecoder(codec, width, height, surface);
// FFmpeg 软件解码，直接写到 Surface。不要与其他解码器同时使用同一 Surface
VideoDecoder software = new FfmpegDecoder(codec, surface);
```

FallbackDecoder 在系统初始化失败或运行中抛出 IllegalStateException 时释放系统解码器并调用软件工厂一次。运行中出错的帧会被丢弃，建议暂停向解码器送帧直到收到带参数集的关键帧。切换不处理静默黑屏。Surface 失效时应重建播放链路。

若需要原始像素，使用回调构造方式。以下示例处理有限帧序列。像素数组独立、按行紧密排列，时间戳单位为微秒。回调同步执行，不要重入解码器。

```java
try (FfmpegDecoder decoder = new FfmpegDecoder(codec, FfmpegDecoder.Format.NV12,
        (pixels, w, h, ptsUs) -> processPixels(pixels, w, h, ptsUs))) {
    for (Rtp.Frame frame : frames) decoder.submit(frame);
    decoder.finish(); // 仅流结束时调用，输出延迟帧
}
```

可选 YUV420P（Y、U、V 三平面）、NV12（Y 和交错 UV）或 RGBA。软件解码限制为 4096 × 2304 的像素总数。包含 arm64-v8a、armeabi-v7a 和 x86_64。若应用已有同名 FFmpeg 动态库，应先统一版本和构建选项。

## 快速试用

在 Linux 或 macOS 上安装 JDK 17 和 zip，在项目根目录运行以下命令。测试还需要 FFmpeg（含 libx264、libx265）和 Python 3 的 Pillow。

```bash
./build.sh
./tests/test.sh
java -jar build/rtp-tool.jar pack H264 build/input.H264 sample.rtp
java -jar build/rtp-tool.jar unpack H264 sample.rtp restored.h264
ffmpeg -i restored.h264 -frames:v 1 restored.png
```

命令行每次处理一帧，格式可选 H264、H265、MJPEG。输出路径必须尚不存在。文件使用 RFC 4571 分帧，每个 RTP 包前有两个字节的大端长度。CLI 使用 1200 字节的包长上限、初始序号 0、时间戳 0 和随机 SSRC。连续流请复用下面的 Sender。

## 发送

```java
import rtp.Rtp;
import java.net.*;
import java.security.SecureRandom;

SecureRandom rng = new SecureRandom();
int ssrc = rng.nextInt();
int base = rng.nextInt();
Rtp.Sender sender = new Rtp.Sender(Rtp.Codec.H264, 96, ssrc, rng.nextInt(), 1200);
// 每个 accessUnit 调用一次，ptsUs 为相对首帧的微秒时间
int timestamp = base + (int)(ptsUs * 9L / 100L);
for (byte[] packet : sender.encode(accessUnit, timestamp)) {
    socket.send(new DatagramPacket(packet, packet.length, destination));
}
```

每次传入一个完整访问单元，最后一个包置 Marker 位。最大包长含 12 字节 RTP 头，不含 IP、UDP 或加密开销。视频时钟为 90 kHz。PT 和 SSRC 应与接收端约定，可用 `new Rtp.Packet(raw)` 读取首包的字段。不同流各自创建实例。

## Android 接收与显示

```bash
ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar" ./build.sh
```

把平台版本改为本机已安装的版本。默认输出 build/rtp-core.aar、build/rtp-android.aar 和 CLI JAR。网络接收需要 INTERNET 权限。

```java
// 在工作线程使用。Surface 有效期间复用解码器和接收器。
Rtp.Receiver rx = new Rtp.Receiver(Rtp.Codec.H264, 96, ssrc, 50, 256, 4 * 1024 * 1024);
try (rtp.SurfaceDecoder decoder =
         new rtp.SurfaceDecoder(Rtp.Codec.H264, width, height, surface)) {
    socket.setSoTimeout(5);
    byte[] buffer = new byte[65535];
    DatagramPacket datagram = new DatagramPacket(buffer, buffer.length);
    while (!Thread.currentThread().isInterrupted() && surface.isValid()) {
        java.util.List<Rtp.Frame> frames;
        try {
            datagram.setLength(buffer.length);
            socket.receive(datagram);
            byte[] raw = java.util.Arrays.copyOf(buffer, datagram.getLength());
            frames = rx.offer(raw, android.os.SystemClock.elapsedRealtime());
        } catch (java.net.SocketTimeoutException idle) {
            frames = rx.poll(android.os.SystemClock.elapsedRealtime());
        } catch (IllegalArgumentException invalidPacket) {
            continue;
        }
        for (Rtp.Frame frame : frames) {
            while (!decoder.submit(frame)) {
                if (Thread.currentThread().isInterrupted() || !surface.isValid()) return;
            }
        }
        decoder.drain();
    }
}
```

- Receiver 最后三项是固定等待毫秒数、包数上限和单帧字节上限。按序号排序，到达等待期限或队列满时释放队首。无新包时也要调用 poll。延迟根据网络情况调整，实例仅供单线程使用。
- 处理 16 位序号及 32 位时间戳回绕。序号跳变超过半个序号空间、SSRC 变化或发送端重启时应重建实例。lost、late、duplicates、droppedFrames 分别统计推断缺包、迟到、队列内重复和丢弃帧。缺口跨帧时保守丢弃可能受损的下一帧。流开始前缺失的包无法可靠检测。
- H.264/H.265 输出 Annex B。启动时需在码流内提供 SPS/PPS 或 VPS/SPS/PPS 和可独立解码的关键帧。丢包后参考帧可能损坏，应用可请求新关键帧。解码能力取决于设备。submit 返回 false 时重试同一帧，drain 立即显示可用输出，不负责音画同步。close 释放解码器，不释放 Surface，也不等待流尾延迟帧。
- MJPEG 使用 BitmapFactory 和 Canvas，需可供 CPU 绘制的 Surface。切换渲染方式时重建 Surface。高负载时建议将网络和解码分线程，用有界队列传递完整帧。

## 协议范围

| 格式 | 发送 | 接收 |
| --- | --- | --- |
| H.264 / RFC 6184 | Annex B 或单个裸 NAL，单包及 FU-A | 单包、STAP-A、FU-A |
| H.265 / RFC 7798 | Annex B 或单个裸 NAL，单包及 FU | 单包、AP、FU，无 DONL |
| MJPEG / RFC 2435 | 基线 JPEG，类型 0/1，Q=255 | 类型 0/1，Q=1–99 或首包显式携带两张 8 位量化表 |

JPEG 发送要求 4:2:2 或 4:2:0、标准 Huffman 表、常规 YCbCr 分量编号、宽高为 8 的倍数且各不超过 2048。不支持渐进、优化 Huffman、重启标记或量化表缓存。重建 JPEG 时不保留 EXIF 等元数据。AVCC/HVCC 长度前缀输入须先转成 Annex B。

当前不含 RTSP、RTCP、RTX、FEC、SRTP 或自适应延迟。测试脚本对真实单帧进行乱序、重复、缺包和回绕测试，并用 FFmpeg 比较往返前后的解码像素。Android 设备播放需另行验证。

## 编译 FFmpeg 与发布

在 Linux 上使用 JDK 17、Android NDK r27d、make、gcc、curl、xz、Python 3。设置 JAVA_HOME、ANDROID_NDK_HOME 和 ANDROID_JAR。以下命令从项目根目录执行。

```bash
tests/test.sh
for abi in host arm64-v8a armeabi-v7a x86_64; do
  rtp-ffmpeg/build-native.sh "$abi"
done
WITH_FFMPEG=1 ./build.sh
tests/aar.sh
tests/auto.sh
tests/native.sh
tests/modules.sh
# 相邻目录应为已检出的 maven 分支，版本号仅作示例
./stage-maven.sh ../maven-repo 1.2.1
```

FFmpeg 使用 LGPL 2.1+ 动态链接构建。随包附有许可证，提供[对应源码和构建脚本](https://github.com/ZhangHowie/AndroidRtpCodec/tree/maven/sources)。可设置 FFMPEG_ARCHIVE 为该源码压缩包的绝对路径。按上面的命令重新构建即可替换动态库，再将 AAR 重新打包进应用。分发应用时请保留许可声明并遵守 LGPL。维护者需检查生成的 Maven 目录再提交和推送。发布脚本拒绝覆盖旧版本。
