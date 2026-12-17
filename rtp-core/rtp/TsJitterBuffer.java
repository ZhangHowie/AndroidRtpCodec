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

  /** delayMs 为等待乱序包的时间，capacity 为最多保留的 RTP 数据报数。 */
  public TsJitterBuffer(long delayMs, int capacity) {
    if (delayMs < 0 || capacity < 2 || capacity > 4096) throw new IllegalArgumentException();
    this.delay = delayMs;
    this.capacity = capacity;
  }

  /** 根据 TS 同步字节校验载荷，允许协商后的动态 PT。首个有效包锁定 SSRC 和 PT。 */
  public synchronized boolean offer(byte[] raw, long nowMs) {
    Rtp.Packet p;
    try {
      p = new Rtp.Packet(raw);
    } catch (IllegalArgumentException e) {
      return reject();
    }
    if ((p.pt != 33 && p.pt < 96) || p.payload.length % 188 != 0) return reject();
    for (int i = 0; i < p.payload.length; i += 188) if (p.payload[i] != 0x47) return reject();
    if (!bound) {
      ssrc = p.ssrc;
      pt = p.pt;
      next = p.seq;
      bound = true;
    }
    if (ssrc != p.ssrc || pt != p.pt) return reject();
    // 将 16 位序号映射到离 next 最近的周期，允许 65535 → 0 跨界乱序。
    long seq = next + (short) (p.seq - (int) next);
    if ((started && seq < next) || packets.containsKey(seq) || packets.size() >= capacity)
      return reject();
    packets.put(seq, new Entry(p.payload, nowMs));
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
