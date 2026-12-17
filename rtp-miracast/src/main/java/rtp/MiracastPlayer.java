package rtp;

import android.content.Context;
import android.os.*;
import android.view.Surface;
import androidx.media3.common.*;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.exoplayer.*;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.*;
import androidx.media3.extractor.ts.TsExtractor;

/**
 * Miracast Sink 媒体层。调用方完成 WFD/RTSP 协商并提供未加密 RTP/MP2T。 除 offer 和统计外，生命周期方法及回调都在主线程执行。Surface 由调用方释放。
 */
public final class MiracastPlayer implements AutoCloseable {
  public enum Info {
    STARTED,
    TRACKS,
    FIRST_VIDEO,
    AUDIO_PLAYING,
    STOPPED
  }

  public interface Listener {
    /** STARTED 表示输入就绪。FIRST_VIDEO 与 AUDIO_PLAYING 分别来自实际渲染和音频时钟。 */
    void onInfo(Info event, String detail);

    /** 播放失败后释放会话；应用可在 STOPPED 后重新启动。 */
    void onError(Exception error);

    /** 主线程定时回调，不要在此阻塞或执行文件 IO。 */
    default void onStats(MiracastStats stats) {}
  }

  private final Context context;
  private final Surface surface;
  private final Listener listener;
  private final Handler main = new Handler(Looper.getMainLooper());
  private volatile TsSource source;
  private ExoPlayer player;
  private final MiracastConfig config;
  private SessionDiagnostics diagnostics;
  private volatile MiracastStats latest;
  private final Runnable tick =
      new Runnable() {
        public void run() {
          ExoPlayer current = player;
          if (current == null) return;
          latest = diagnostics.sample(current);
          main.postDelayed(this, config.intervalMs);
          listener.onStats(latest);
        }
      };

  /** 最近一次采样，可从其他线程读取。首次采样前返回 null。停止后保留末次快照。 */
  public MiracastStats getStatistics() {
    return latest;
  }

  /** 主线程主动生成当前或上次会话的 JSON，库不自动写文件或上传。 */
  public String exportDiagnostics() {
    checkThread();
    if (diagnostics == null) throw new IllegalStateException("No playback session");
    return diagnostics.report();
  }

  public MiracastPlayer(Context context, Surface surface, Listener listener) {
    this(context, surface, new MiracastConfig.Builder().build(), listener);
  }

  public MiracastPlayer(
      Context context, Surface surface, MiracastConfig config, Listener listener) {
    if (config == null || listener == null || surface == null)
      throw new IllegalArgumentException("Missing player argument");
    this.config = config;
    this.context = context.getApplicationContext();
    this.surface = surface;
    this.listener = listener;
  }

  /** 启动推包模式。已由 RTSP 层绑定端口时使用，不要再次绑定。 */
  public void play() {
    start(0);
  }

  /** 监听协商好的本地 UDP 端口，仅接收媒体 RTP。 */
  public void play(int port) {
    if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid UDP port");
    start(port);
  }

  private static void checkThread() {
    if (Looper.myLooper() != Looper.getMainLooper())
      throw new IllegalStateException("Use Android main thread");
  }

  private void start(int port) {
    checkThread();
    if (player != null) throw new IllegalStateException("Already playing");
    if (!surface.isValid()) throw new IllegalArgumentException("Invalid Surface");
    // 控制解复用后的缓存；与 RTP 排序时间窗分开配置。
    DefaultLoadControl load =
        new DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                config.minBufferMs, config.maxBufferMs, config.startBufferMs, config.resumeBufferMs)
            .build();
    ExoPlayer session = new ExoPlayer.Builder(context).setLoadControl(load).build();
    player = session;
    TsSource input =
        new TsSource(
            port,
            config,
            () ->
                main.post(
                    () -> {
                      if (player == session)
                        listener.onInfo(Info.STARTED, port == 0 ? "push" : "UDP " + port);
                    }));
    source = input;
    latest = null;
    SessionDiagnostics d = new SessionDiagnostics(config, input);
    diagnostics = d;
    main.postDelayed(tick, config.intervalMs);
    // 单节目 PAT/PMT 将 PID 映射到音视频轨道。共享 33 位 PTS 展开器，
    // 由 Media3 以音频播放时钟调度画面，不能给每条轨单独归零。
    ExtractorsFactory factory =
        () ->
            new Extractor[] {
              new TsExtractor(
                  TsExtractor.MODE_SINGLE_PMT, new TimestampAdjuster(0), new WfdTracks())
            };
    ProgressiveMediaSource media =
        new ProgressiveMediaSource.Factory(() -> input, factory)
            .createMediaSource(MediaItem.fromUri("rtp://localhost/live.ts"));
    session.addListener(
        new Player.Listener() {
          @Override
          public void onPlayerError(PlaybackException error) {
            if (player != session) return;
            try {
              d.failed(error);
              listener.onError(error);
            } finally {
              if (player == session) stop();
            }
          }

          @Override
          public void onPlaybackStateChanged(int state) {
            if (player == session) d.playbackState(state);
          }

          @Override
          public void onTracksChanged(Tracks tracks) {
            if (player != session) return;
            d.video = d.audio = "";
            StringBuilder selected = new StringBuilder();
            for (Tracks.Group g : tracks.getGroups())
              for (int i = 0; i < g.length; i++)
                if (g.isTrackSelected(i)) {
                  d.track(g.getTrackFormat(i));
                  selected.append(g.getTrackFormat(i).sampleMimeType).append(' ');
                }
            d.event(MiracastConfig.Level.INFO, "TRACKS " + d.video + " " + d.audio);
            if (selected.length() > 0) listener.onInfo(Info.TRACKS, selected.toString().trim());
          }

          @Override
          public void onRenderedFirstFrame() {
            if (player != session) return;
            if (d.firstVideo < 0) d.firstVideo = SystemClock.elapsedRealtime() - d.start;
            d.event(MiracastConfig.Level.INFO, "FIRST_VIDEO");
            listener.onInfo(Info.FIRST_VIDEO, "");
          }
        });
    session.addAnalyticsListener(
        new AnalyticsListener() {
          @Override
          public void onAudioPositionAdvancing(EventTime t, long startMs) {
            if (player != session) return;
            if (d.firstAudio < 0) d.firstAudio = SystemClock.elapsedRealtime() - d.start;
            d.event(MiracastConfig.Level.INFO, "AUDIO_PLAYING");
            listener.onInfo(Info.AUDIO_PLAYING, Long.toString(startMs));
          }

          @Override
          public void onDroppedVideoFrames(EventTime t, int count, long elapsedMs) {
            if (player == session) d.drops += count;
          }

          @Override
          public void onAudioUnderrun(EventTime t, int size, long duration, long elapsed) {
            if (player == session) d.underruns++;
          }

          @Override
          public void onVideoDecoderInitialized(
              EventTime t, String name, long when, long duration) {
            if (player == session) d.videoDecoder = name;
          }

          @Override
          public void onAudioDecoderInitialized(
              EventTime t, String name, long when, long duration) {
            if (player == session) d.audioDecoder = name;
          }
        });
    session.setVideoSurface(surface);
    session.setMediaSource(media);
    session.prepare();
    session.play();
  }

  /** 传入一份完整 RTP 数据报，支持网络线程调用。false 表示未入队。 */
  public boolean offer(byte[] packet) {
    TsSource s = source;
    return s != null
        && s.port == 0
        && packet != null
        && s.queue.offer(packet, SystemClock.elapsedRealtime());
  }

  /** 当前会话已推断的 RTP 缺包数。 */
  public long lost() {
    TsSource s = source;
    return s == null ? 0 : s.queue.lost();
  }

  /** 当前会话拒绝的重复、迟到、无效或溢出包数。 */
  public long rejected() {
    TsSource s = source;
    return s == null ? 0 : s.queue.rejected();
  }

  /** 是否已进入实际播放状态，缓冲时为 false。 */
  public boolean isPlaying() {
    checkThread();
    return player != null && player.isPlaying();
  }

  /** 停止接收并释放声音、视频及网络资源。重复调用安全。 */
  public void stop() {
    checkThread();
    if (player == null) return;
    TsSource old = source;
    source = null;
    ExoPlayer session = player;
    main.removeCallbacks(tick);
    old.cancel();
    diagnostics.state = "STOPPED";
    diagnostics.event(MiracastConfig.Level.INFO, "STOPPED");
    latest = diagnostics.sample(session);
    player = null;
    session.release();
    listener.onInfo(Info.STOPPED, "");
  }

  @Override
  public void close() {
    stop();
  }
}
