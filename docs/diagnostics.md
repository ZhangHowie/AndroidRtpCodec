# Miracast 真机排障

## 收集一次可复现的会话

1. 测试 App 的「设置」可修改本地 UDP 端口、重排等待时间、队列上限和采样周期。设置在下次播放时生效。第一次建议保留默认值。
2. 点「播放」，使用已完成 WFD/RTSP 协商的发送端送入未加密 RTP/MP2T。测试 App 仅负责接收媒体，不提供 WFD 发现。
3. 记下从播放开始到故障出现的秒数和持续时间。观察声音与画面是否同时中断。复现后尽快点「导出」，确认停止，再选 JSON 保存位置。已经停止也能导出。下一次播放会替换会话，进程被杀或 Activity 重建会丢失内存记录。
4. 检查设备型号等信息，按需删减后提交 [Miracast 播放问题](https://github.com/ZhangHowie/AndroidRtpCodec/issues/new?template=miracast.yml)。可将 JSON 改为 .txt 或压缩成 .zip。不要上传原始投屏、抓包、凭据或完整系统日志。

报告不会自动上传，不含 IP、端口、SSRC、设备序列号、原始音视频和异常消息。包含厂商、设备型号、Android API、ABI、库版本、解码器名称、轨道、配置、相对时间、错误码与异常类型。事件使用会话相对时间，不依赖两台设备的系统时间。报告不是崩溃转储。

## 集成

以下为 Java 示例。保持原有构造函数即可使用默认值。生命周期、回调、导出在主线程，offer 可以从网络线程调用。getStatistics 返回最近一次不可变快照，首次采样前为 null。

```java
MiracastConfig config = new MiracastConfig.Builder()
    .jitterBuffer(50, 512)
    .playbackBuffer(300, 1200, 100, 200)
    .monitoring(1000, 3000, 120)
    .logging(MiracastConfig.Level.INFO, false)
    .build();

MiracastPlayer player = new MiracastPlayer(context, surface, config,
    new MiracastPlayer.Listener() {
        @Override public void onInfo(MiracastPlayer.Info event, String detail) {
            status.setText(event + " " + detail);
        }
        @Override public void onError(Exception error) {
            status.setText(error.getClass().getSimpleName());
        }
        @Override public void onStats(MiracastStats s) {
            metrics.setText((long) s.payloadKbps + " kb/s · 丢包 " + s.lost
                + " · 缓冲 " + s.bufferedMs + " ms");
        }
    });
player.play(port);
```

复现后在主线程调用 `player.stop()`，再调用 `String json = player.exportDiagnostics()`。在工作线程把字符串保存到用户选择的位置。播放中也可导出最近的周期采样，无需停止；停止时会追加末次快照。首次 play 前导出抛出 IllegalStateException。监听器在 onError 中如需完整报告，可等 STOPPED 后再导出。参见 [测试 App 实现](../android-test/src/main/java/test/rtp/PlayerActivity.java)。

| 设置 | 参数顺序及范围 |
| --- | --- |
| jitterBuffer | 等待 0–5000 ms，队列 2–4096 个数据报。增大等待可能减少迟到，代价是更久的初始等待。 |
| playbackBuffer | Media3 最小、最大、起播、恢复缓冲时间。起播和恢复均在 0 与最小值之间，最大值不得小于最小值或超过 60000 ms。 |
| monitoring | 周期 250–10000 ms，静默阈值为 0 或至少一个周期，事件和采样各自上限 1–600 条。默认约两分钟，滚动覆盖。阈值 0 关闭静默和无轨道告警。 |
| logging | OFF、ERROR、WARN、INFO、DEBUG。第二个参数控制本库是否同时写 Logcat，默认关闭。OFF 关闭事件记录，仍保留统计、配置和最后的错误摘要。DEBUG 每周期追加统计。 |

需要排查短时故障时，先在测试 App 打开 DEBUG，然后仅查看该标签。
```sh
adb logcat -v threadtime -s RtpMiracast
```
Android 系统、第三方解码器和 Media3 自己的日志不受该开关控制。请在复现后关闭 DEBUG。

## 如何读报告

`schema=1` 的 `samples` 按时间升序，`events` 记录状态转换和异常。计数为会话累计值，比较两条采样的增量。首包、首帧与声音推进时间从调用 play 开始，未发生为 -1。它们不代表发送端到屏幕的延迟。

| 观察结果 | 优先核查 |
| --- | --- |
| NO_VALID_RTP、received 为 0 | 检查协商端口、网络绑定、推包逻辑和上层暂停。统计从库实际收到包开始，不能看见系统 Socket 之前的丢失。 |
| received 增长但 accepted 不增长 | invalid 表示 RTP 头、PT 或 TS 同步校验失败，foreign 表示 PT/SSRC 与已锁定的流不同。确认没有混入 RTCP、交织帧头或切换发送源。 |
| NO_SELECTED_TRACKS | 有有效输入但尚未选轨。确认 PAT、PMT、未加密 PES 和设备支持的编码。恢复输入会记录 RTP_RESUMED。 |
| reordered 增长而 lost、late 不增长 | 乱序包可能已正常重排。duplicates 仅统计队列内重复，已释放序号再次到达计入 late。overflow 表示入队时队列已满。 |
| lost 或 ccErrors、tei 增长 | lost 是超出重排等待后跳过的序号数。ccErrors 在重排后按 PID 检查携带载荷的 TS 连续计数跳变，tei 是 TS 错误指示位计数。三者不能直接相加作为丢包数。 |
| 缓冲减少，rebuffers、audioUnderruns 或 videoDrops 增长 | 对齐 payloadKbps、队列深度和解码器名。先检查输入是否持续，再对比不同设备的解码和渲染表现。 |

payloadKbps 是采样窗口内成功入队的 TS 载荷字节数乘 8 再除以实际毫秒数，包含音频、视频、表和填充，不能当作纯视频码率。packetsPerSecond 也只统计入队成功的 RTP 包。jitterMs 基于 90 kHz RTP 时间戳和接收顺序，按 RFC 3550 的 1/16 平滑公式估算；应用线程调度和上游缓冲也会影响这个值。queueDepth、queuePeak 为 RTP 包数，bufferedMs 为 Media3 的缓冲时长。静默只告警，不自动断开。对比配置时一次只改变一项。
