package rtp;

import java.util.TreeMap;

/**
 * 单路 RTP/MP2T 排序缓冲。每个载荷包含整数个 188 字节 TS 包。 RTP 时间戳反映传输时间，Marker 不代表视频帧尾，播放时间由 PES 中的 PTS 决定。 offer 与
 * poll 使用同一个单调毫秒时钟，可以分别在网络线程和播放器线程调用。
 */
public final class TsJitterBuffer {
  private static final class Entry {
    final byte[] bytes;
    final long arrival;

    Entry(byte[] bytes, long arrival) {
      this.bytes = bytes;
      this.arrival = arrival;
    }
  }

  private final TreeMap<Long, Entry> packets = new TreeMap<>();
  private final int capacity;
  private final long delay;
  private boolean bound, started;
  private int ssrc, pt;
  private long next, lost, rejected;
  private long received,
      accepted,
      payloadBytes,
      duplicates,
      late,
      invalid,
      foreign,
      overflow,
      reordered;
  private long highest,
      lastArrival = -1,
      firstArrival = -1,
      tsPackets,
      continuityErrors,
      transportErrors;
  private int lastTimestamp, peak;
  private double jitterTicks;
  // PID 取值为 13 位。每个 PID 独立检查 continuity_counter，不缓存音视频数据。
  private final byte[] continuity = new byte[8192];

  /** 原子读取计数器。未绑定时 pt 为 -1，时间使用调用方传入的单调时钟。 */
  public static final class Stats {
    public final long received,
        accepted,
        payloadBytes,
        lost,
        duplicates,
        late,
        invalid,
        foreign,
        overflow,
        reordered;
    public final long lastArrival, firstArrival, tsPackets, continuityErrors, transportErrors;
    public final int pt, depth, peak;
    public final double jitterMs;

    private Stats(TsJitterBuffer q) {
      received = q.received;
      accepted = q.accepted;
      payloadBytes = q.payloadBytes;
      lost = q.lost;
      duplicates = q.duplicates;
      late = q.late;
      invalid = q.invalid;
      foreign = q.foreign;
      overflow = q.overflow;
      reordered = q.reordered;
      lastArrival = q.lastArrival;
      firstArrival = q.firstArrival;
      tsPackets = q.tsPackets;
      continuityErrors = q.continuityErrors;
      transportErrors = q.transportErrors;
      pt = q.bound ? q.pt : -1;
      depth = q.packets.size();
      peak = q.peak;
      jitterMs = q.jitterTicks / 90.0;
    }
  }

  public synchronized Stats stats() {
    return new Stats(this);
  }

  // 仅在重排后检查 TS，防止把已修复的乱序误报为连续计数错误。
  private void inspect(byte[] b) {
    for (int i = 0; i < b.length; i += 188) {
      tsPackets++;
      int pid = ((b[i + 1] & 31) << 8) | (b[i + 2] & 255);
      if ((b[i + 1] & 128) != 0) {
        transportErrors++;
        continuity[pid] = 0;
        continue;
      }
      if (pid == 8191) continue; // 空包不参与连续性检查
      int flags = b[i + 3] & 255;
      if ((flags & 32) != 0 && (b[i + 4] & 255) > 0 && (b[i + 5] & 128) != 0) continuity[pid] = 0;
      if ((flags & 16) == 0) continue; // 只有 adaptation field 时 CC 不递增
      int cc = flags & 15;
      // 存储上一个 CC + 1，零表示未知。相同 CC 可能是重发。
      int prev = continuity[pid] - 1;
      if (prev >= 0 && cc != prev && cc != ((prev + 1) & 15)) continuityErrors++;
      continuity[pid] = (byte) (cc + 1);
    }
  }

  /** delayMs 为等待乱序包的时间，capacity 为最多保留的 RTP 数据报数。 */
  public TsJitterBuffer(long delayMs, int capacity) {
    if (delayMs < 0 || capacity < 2 || capacity > 4096) throw new IllegalArgumentException();
    this.delay = delayMs;
    this.capacity = capacity;
  }

  /** 根据 TS 同步字节校验载荷，允许协商后的动态 PT。首个有效包锁定 SSRC 和 PT。 */
  public synchronized boolean offer(byte[] raw, long nowMs) {
    received++;
    if (raw == null) {
      invalid++;
      return reject();
    }
    Rtp.Packet p;
    try {
      p = new Rtp.Packet(raw);
    } catch (IllegalArgumentException e) {
      invalid++;
      return reject();
    }
    if ((p.pt != 33 && p.pt < 96) || p.payload.length % 188 != 0) {
      invalid++;
      return reject();
    }
    for (int i = 0; i < p.payload.length; i += 188)
      if (p.payload[i] != 0x47) {
        invalid++;
        return reject();
      }
    if (!bound) {
      ssrc = p.ssrc;
      pt = p.pt;
      next = p.seq;
      bound = true;
    }
    if (ssrc != p.ssrc || pt != p.pt) {
      foreign++;
      return reject();
    }
    // 将 16 位序号映射到离 next 最近的周期，允许 65535 → 0 跨界乱序。
    long seq = next + (short) (p.seq - (int) next);
    if (started && seq < next) {
      late++;
      return reject();
    }
    if (packets.containsKey(seq)) {
      duplicates++;
      return reject();
    }
    if (packets.size() >= capacity) {
      overflow++;
      return reject();
    }
    if (accepted == 0) {
      firstArrival = nowMs;
      highest = seq;
    } else {
      if (seq < highest) reordered++;
      highest = Math.max(highest, seq);
      // RFC 3550 到达间隔抖动估算。时间戳先以 int 做差，处理 90 kHz 时钟回绕。
      double d = (nowMs - lastArrival) * 90.0 - (p.timestamp - lastTimestamp);
      jitterTicks += (Math.abs(d) - jitterTicks) / 16.0;
    }
    lastTimestamp = p.timestamp;
    lastArrival = nowMs;
    accepted++;
    payloadBytes += p.payload.length;
    packets.put(seq, new Entry(p.payload, nowMs));
    peak = Math.max(peak, packets.size());
    next = Math.min(next, seq);
    return true;
  }

  private boolean reject() {
    rejected++;
    return false;
  }

  /** 只输出到期或满队列的队首。缺口不补零，交由 TS 连续计数器检测损坏的 PES。 */
  public synchronized byte[] poll(long nowMs) {
    if (packets.isEmpty()) return null;
    long seq = packets.firstKey();
    Entry e = packets.get(seq);
    if (packets.size() < capacity && nowMs - e.arrival < delay) return null;
    started = true;
    lost += seq - next;
    next = seq + 1;
    packets.remove(seq);
    inspect(e.bytes);
    return e.bytes;
  }

  /** 已跳过的 RTP 序号数。 */
  public synchronized long lost() {
    return lost;
  }

  /** 重复、迟到、队列溢出、其他流或格式错误的包数。 */
  public synchronized long rejected() {
    return rejected;
  }
}
