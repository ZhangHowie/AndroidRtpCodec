package rtp;

import java.nio.ByteBuffer;
import java.util.*;

/** One sender or receiver per stream. Use a single thread per instance. */
public final class Rtp {
  private Rtp() {}

  public enum Codec {
    H264,
    H265,
    MJPEG
  }

  static int u(byte[] b, int i) {
    return b[i] & 255;
  }

  static int word(byte[] b, int i) {
    return u(b, i) * 256 + u(b, i + 1);
  }

  static void check(boolean ok) {
    if (!ok) throw new IllegalArgumentException("Malformed or unsupported video/RTP data");
  }

  /** RTP v2 数据报。payload 是独立副本，不包含 CSRC、扩展和尾部填充。 */
  public static final class Packet {
    public final int pt, seq, timestamp, ssrc;
    public final boolean marker;
    public final byte[] payload;

    public Packet(byte[] raw) {
      check(raw.length >= 12 && raw.length <= 65535 && u(raw, 0) >> 6 == 2);
      // CSRC 数量以 32 位字为单位，扩展头的长度字段不包含其自身四个字节。
      int start = 12 + 4 * (raw[0] & 15);
      if ((raw[0] & 16) != 0) {
        check(start + 4 <= raw.length);
        start += 4 + 4 * word(raw, start + 2);
      }
      int end = raw.length;
      if ((raw[0] & 32) != 0) {
        int pad = u(raw, end - 1);
        check(pad > 0);
        end -= pad;
      }
      check(start < end);
      pt = raw[1] & 127;
      marker = raw[1] < 0;
      seq = word(raw, 2);
      ByteBuffer header = ByteBuffer.wrap(raw);
      timestamp = header.getInt(4);
      ssrc = header.getInt(8);
      payload = Arrays.copyOfRange(raw, start, end);
    }
  }

  /** 将裸视频访问单元分成若干 RTP 包，不生成 Miracast 所需的 MPEG-TS。 */
  public static final class Sender {
    private final Codec codec;
    private final int pt, ssrc, limit;
    private int seq;

    /** maxPacketBytes 包含 12 字节 RTP 头。序号按包递增，同一帧内时间戳不变。 */
    public Sender(Codec codec, int pt, int ssrc, int initialSeq, int maxPacketBytes) {
      check(
          codec != null && pt >= 0 && pt < 128 && maxPacketBytes >= 161 && maxPacketBytes <= 65507);
      this.codec = codec;
      this.pt = pt;
      this.ssrc = ssrc;
      seq = initialSeq;
      limit = maxPacketBytes - 12;
    }

    /** Encode one access unit. Timestamp is the low 32 bits of a 90 kHz clock. */
    public List<byte[]> encode(byte[] frame, int timestamp) {
      List<byte[]> parts = new ArrayList<>();
      if (codec == Codec.MJPEG) Jpeg.split(frame, limit, parts);
      else {
        int start = -1;
        for (int i = 2; i < frame.length; i++) {
          if (frame[i] == 1 && frame[i - 1] == 0 && frame[i - 2] == 0) {
            int end = i - 2;
            while (end > 0 && frame[end - 1] == 0) end--;
            if (start >= 0) split(frame, start, end, parts);
            else check(end == 0);
            start = i + 1;
          }
        }
        split(frame, Math.max(0, start), frame.length, parts);
      }
      for (int i = 0; i < parts.size(); i++) {
        byte[] data = parts.get(i);
        parts.set(
            i,
            ByteBuffer.allocate(12 + data.length)
                .put((byte) 128)
                .put((byte) (pt | (i == parts.size() - 1 ? 128 : 0)))
                .putShort((short) seq++)
                .putInt(timestamp)
                .putInt(ssrc)
                .put(data)
                .array());
      }
      return parts;
    }

    /** 单个 NAL 超过载荷上限时改用 FU。每片重复指示头，只在首尾片设置 S/E 位。 */
    private void split(byte[] b, int pos, int end, List<byte[]> out) {
      boolean avc = codec == Codec.H264;
      int h = avc ? 1 : 2;
      check(end - pos >= h && b[pos] >= 0);
      int type = avc ? b[pos] & 31 : (b[pos] >> 1) & 63;
      check(avc ? type > 0 && type < 24 : type < 48 && (b[pos + 1] & 7) != 0);
      if (end - pos <= limit) {
        out.add(Arrays.copyOfRange(b, pos, end));
        return;
      }
      int first = pos;
      pos += h;
      while (pos < end) {
        int size = Math.min(limit - h - 1, end - pos);
        byte[] p = new byte[h + 1 + size];
        p[0] = (byte) (avc ? (b[first] & 224) | 28 : (b[first] & 129) | 98);
        if (!avc) p[1] = b[first + 1];
        p[h] = (byte) (type | (pos == first + h ? 128 : 0) | (pos + size == end ? 64 : 0));
        System.arraycopy(b, pos, p, h + 1, size);
        out.add(p);
        pos += size;
      }
    }
  }

  /** 完整访问单元，bytes 为 Annex B 或 JPEG。ptsUs 从首个成功输出的帧开始计时。 */
  public static final class Frame {
    public final byte[] bytes;
    public final int timestamp;
    public final long ptsUs;

    Frame(byte[] bytes, int timestamp, long ticks) {
      this.bytes = bytes;
      this.timestamp = timestamp;
      ptsUs = ticks * 100 / 9;
    }
  }

  /** 按 SSRC 和 PT 接收一路裸视频。单线程调用，网络空闲时也需要轮询。 */
  public static final class Receiver {
    private final TreeMap<Long, Packet> queue = new TreeMap<>();
    private final Map<Long, Long> arrivals = new HashMap<>();
    private final int pt, ssrc, capacity, maxBytes;
    private final long delay;
    private final Assembler assembler;
    private long next, ticks;
    private boolean started, haveTime, damaged, active;
    private int stamp, last;
    public long lost, late, duplicates, droppedFrames;

    /** delayMs 为乱序等待时间，capacity 限制缓存包数，maxFrameBytes 限制重组帧大小。 */
    public Receiver(Codec codec, int pt, int ssrc, long delayMs, int capacity, int maxFrameBytes) {
      check(
          codec != null
              && pt >= 0
              && pt < 128
              && delayMs >= 0
              && capacity >= 2
              && capacity <= 4096
              && maxFrameBytes > 0);
      this.pt = pt;
      this.ssrc = ssrc;
      delay = delayMs;
      this.capacity = capacity;
      maxBytes = maxFrameBytes;
      assembler = new Assembler(codec);
    }

    /** 输入完整 RTP 数据报和单调毫秒时间。返回本次已到期的零帧或多帧。 */
    public List<Frame> offer(byte[] raw, long nowMs) {
      Packet p = new Packet(raw);
      check(p.pt == pt && p.ssrc == ssrc);
      if (!started && queue.isEmpty()) next = p.seq;
      // 用有符号 16 位差值将回绕序号映射到相邻周期；发送端重启时应重建会话。
      long key = next + (short) (p.seq - (int) next);
      if (started && key < next) late++;
      else if (queue.containsKey(key)) duplicates++;
      else {
        queue.put(key, p);
        arrivals.put(key, nowMs);
        next = Math.min(next, key);
      }
      return poll(nowMs);
    }

    /** Call even during network silence, using the same monotonic clock as offer. */
    public List<Frame> poll(long nowMs) {
      List<Frame> out = new ArrayList<>();
      while (!queue.isEmpty()) {
        long key = queue.firstKey();
        if (queue.size() < capacity && nowMs - arrivals.get(key) < delay) break;
        started = true;
        boolean gap = key != next;
        if (gap) {
          lost += key - next;
          damaged = true;
        }
        next = key + 1;
        arrivals.remove(key);
        consume(queue.remove(key), out, gap);
      }
      return out;
    }

    /** 仅在 Marker 到达、没有缺口且 FU 已闭合时交付一帧。此规则不适用于 MP2T。 */
    private void consume(Packet p, List<Frame> out, boolean gap) {
      if (active && stamp != p.timestamp) {
        droppedFrames++;
        assembler.clear();
        // A gap across timestamps may include the beginning of this frame.
        damaged = gap;
      }
      active = true;
      stamp = p.timestamp;
      if (!damaged) {
        try {
          assembler.add(p.payload);
          if (p.marker && assembler.codec == Codec.MJPEG) Jpeg.finish(assembler.buf);
          check(assembler.buf.size() <= maxBytes);
        } catch (IllegalArgumentException e) {
          damaged = true;
        }
      }
      if (p.marker) {
        if (damaged || assembler.fu != -1 || assembler.buf.size() == 0) droppedFrames++;
        else {
          // 先用 int 相减处理 32 位回绕，再累加到 long，避免长期播放时溢出。
          if (haveTime) ticks += (stamp - last);
          haveTime = true;
          last = stamp;
          out.add(new Frame(assembler.buf.toByteArray(), stamp, ticks));
        }
        assembler.clear();
        damaged = active = false;
      }
    }
  }
}
