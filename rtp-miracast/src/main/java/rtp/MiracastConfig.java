package rtp;

/** 每个播放会话固定使用一份配置。所有时间均为毫秒，调整后重新创建播放器。 */
public final class MiracastConfig {
  public enum Level {
    OFF,
    ERROR,
    WARN,
    INFO,
    DEBUG
  }

  public final int jitterMs, capacity, minBufferMs, maxBufferMs, startBufferMs, resumeBufferMs;
  public final int intervalMs, silenceMs, historySize;
  public final Level logLevel;
  public final boolean logcat;

  private MiracastConfig(Builder b) {
    jitterMs = b.jitter;
    capacity = b.capacity;
    minBufferMs = b.min;
    maxBufferMs = b.max;
    startBufferMs = b.start;
    resumeBufferMs = b.resume;
    intervalMs = b.interval;
    silenceMs = b.silence;
    logLevel = b.level;
    logcat = b.logcat;
    historySize = b.history;
  }

  public static final class Builder {
    private int jitter = 50, capacity = 512, min = 300, max = 1200, start = 100, resume = 200;
    private int interval = 1000, silence = 3000, history = 120;
    private Level level = Level.INFO;
    private boolean logcat;

    /** RTP 排序时间窗与数据报上限，队列满时提前释放。 */
    public Builder jitterBuffer(int delayMs, int packets) {
      jitter = delayMs;
      capacity = packets;
      return this;
    }

    /** Media3 缓存目标、首次播放与重新缓冲阈值，独立于 RTP 重排。 */
    public Builder playbackBuffer(int minMs, int maxMs, int startMs, int resumeMs) {
      min = minMs;
      max = maxMs;
      start = startMs;
      resume = resumeMs;
      return this;
    }

    /** 统计周期、有效输入静默告警阈值（0 关闭）、各环形历史最大条数。 */
    public Builder monitoring(int intervalMs, int silenceMs, int historySize) {
      interval = intervalMs;
      silence = silenceMs;
      history = historySize;
      return this;
    }

    /** 日志等级控制事件记录。默认只保留会话内存记录，不写 Logcat。 */
    public Builder logging(Level level, boolean logcat) {
      this.level = level;
      this.logcat = logcat;
      return this;
    }

    public MiracastConfig build() {
      if (jitter < 0 || jitter > 5000 || capacity < 2 || capacity > 4096)
        throw new IllegalArgumentException("jitterBuffer: 0..5000 ms, 2..4096 packets");
      if (start < 0 || resume < 0 || min < Math.max(start, resume) || max < min || max > 60000)
        throw new IllegalArgumentException(
            "playbackBuffer: 0 <= start,resume <= min <= max <= 60000");
      if (interval < 250
          || interval > 10000
          || silence < 0
          || (silence > 0 && silence < interval)
          || history < 1
          || history > 600)
        throw new IllegalArgumentException(
            "monitoring: 250..10000 ms, silence 0 or >= interval, history 1..600");
      if (level == null) throw new IllegalArgumentException("Missing level");
      return new MiracastConfig(this);
    }
  }
}
