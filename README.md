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

在应用模块 `build.gradle.kts` 中添加依赖。

```kotlin
dependencies {
    implementation("io.github.zhanghowie:android-rtp-codec:1.0.0")
}
```

也可[下载 AAR](https://raw.githubusercontent.com/ZhangHowie/AndroidRtpCodec/maven/io/github/zhanghowie/android-rtp-codec/1.0.0/android-rtp-codec-1.0.0.aar) 离线使用。请移除旧版 rtp-android.jar，避免重复类。库使用 Android MediaCodec 和 BitmapFactory，没有打包 FFmpeg 或 JNI 库。FFmpeg 仅用于桌面测试。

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

把平台版本改为本机已安装的版本。离线接入时将 `build/android-rtp-codec.aar` 放进应用的 `app/libs/`，在 app 的 Gradle dependencies 中加入 `implementation(files("libs/android-rtp-codec.aar"))`，与 Maven 依赖二选一。网络接收需要 INTERNET 权限。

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

## 维护 Maven 目录

在根目录执行 `tests/test.sh`、设置 ANDROID_JAR 后执行 `./build.sh`，再执行 `tests/aar.sh` 验证包内代码。将 maven 分支单独检出到相邻目录，使用 `./stage-maven.sh ../maven-repo 1.0.1` 生成新版本（版本号仅为示例）。脚本需要 Python 3，会生成 AAR、源码包、POM、版本元数据和校验文件，拒绝覆盖已有版本。检查后在该目录提交并推送 maven 分支。
