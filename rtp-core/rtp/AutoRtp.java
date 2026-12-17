package rtp;

import static rtp.Rtp.*;

import java.util.*;
import java.util.regex.*;

/** One stream per instance. Never infer AVC/HEVC solely from a dynamic payload type. */
public final class AutoRtp {
  private AutoRtp() {}

  private static Codec nal(byte[] b, int i, int end) {
    if (end - i < 4) return null;
    int h = u(b, i), second = u(b, i + 1);
    // AVC SPS: nonzero nal_ref_idc and reserved_zero_2bits.
    if ((h == 0x67 || h == 0x47 || h == 0x27) && second >= 44 && (b[i + 2] & 3) == 0)
      return Codec.H264;
    // HEVC base-layer VPS or SPS, temporal_id_plus1 = 1.
    if (second == 1
        && ((h == 64 && end - i >= 6 && word(b, i + 4) == 65535)
            || (h == 66 && (b[i + 2] & 14) != 14))) return Codec.H265;
    return null;
  }

  /** 探测已压缩访问单元。只有普通切片且缺少参数集时返回 null。 */
  public static Codec detect(byte[] frame) {
    if (frame.length >= 4 && word(frame, 0) == 0xffd8 && word(frame, frame.length - 2) == 0xffd9)
      return Codec.MJPEG;
    int start = 0;
    for (int i = 2; i < frame.length; i++) {
      if (frame[i] == 1 && frame[i - 1] == 0 && frame[i - 2] == 0) {
        Codec c = nal(frame, start, i - 2);
        if (c != null) return c;
        start = i + 1;
      }
    }
    return nal(frame, start, frame.length);
  }

  /** 从首个有效访问单元锁定编码。源切换或编码改变时新建实例。 */
  public static final class Sender {
    private final int ssrc, seq, mtu;
    private Codec codec;
    private Rtp.Sender sender;

    public Sender() {
      this(new Random().nextInt(), new Random().nextInt(), 1200);
    }

    public Sender(int ssrc, int seq, int mtu) {
      this.ssrc = ssrc;
      this.seq = seq;
      this.mtu = mtu;
    }

    public Codec codec() {
      return codec;
    }

    /** SDP mapping after the first successful encode. */
    public String rtpmap() {
      if (codec == null)
        throw new IllegalStateException("Encode the first frame before requesting SDP");
      return "a=rtpmap:"
          + (codec == Codec.MJPEG ? "26 JPEG" : codec == Codec.H264 ? "96 H264" : "98 H265")
          + "/90000";
    }

    /** timestamp 以 90 kHz 为单位。无法识别时抛出异常，不消耗发送序号。 */
    public List<byte[]> encode(byte[] frame, int timestamp) {
      if (sender == null) {
        Codec c = detect(frame);
        if (c == null)
          throw new IllegalArgumentException("Need Annex B SPS/VPS or a complete JPEG");
        Rtp.Sender candidate =
            new Rtp.Sender(c, c == Codec.MJPEG ? 26 : c == Codec.H264 ? 96 : 98, ssrc, seq, mtu);
        List<byte[]> packets = candidate.encode(frame, timestamp);
        codec = c;
        sender = candidate;
        return packets;
      }
      return sender.encode(frame, timestamp);
    }
  }

  /** 仅处理裸视频 RTP 的编码特征。MP2T 包应直接交给 TsJitterBuffer。 */
  private static Codec probe(Packet p) {
    byte[] b = p.payload;
    if (p.pt == 26) return Codec.MJPEG;
    if (b.length > 8
        && word(b, 0) == 0
        && word(b, 2) == 0
        && u(b, 4) <= 1
        && ((u(b, 5) > 0 && u(b, 5) < 100)
            || (u(b, 5) >= 128 && b.length > 140 && word(b, 8) == 0 && word(b, 10) == 128)))
      return Codec.MJPEG;
    Codec c = nal(b, 0, b.length);
    if (c != null) return c;
    int h = u(b, 0);
    if ((h & 31) == 24 && h < 128 && b.length >= 7) {
      int n = word(b, 1);
      if (n >= 4 && n <= b.length - 3 && nal(b, 3, n + 3) == Codec.H264) return Codec.H264;
    }
    if (h == 96 && b.length >= 8 && b[1] == 1) {
      int n = word(b, 2);
      if (n >= 4 && n <= b.length - 4 && nal(b, 4, n + 4) == Codec.H265) return Codec.H265;
    }
    if ((h & 31) == 28
        && h < 128
        && b.length >= 5
        && u(b, 1) == 135
        && u(b, 2) >= 44
        && (b[3] & 3) == 0) return Codec.H264;
    if (h == 98 && b.length >= 6 && b[1] == 1 && (u(b, 2) == 160 || u(b, 2) == 161))
      return Codec.H265;
    return null;
  }

  private static final Pattern MAP = Pattern.compile("(?i)^a=rtpmap:(\\d+)\\s+([^/]+)/90000\\s*$");

  private static Codec mapping(String sdp, int pt) {
    if (sdp == null || sdp.trim().isEmpty()) return null;
    boolean video = true;
    Codec result = null;
    for (String line : sdp.split("\\r?\\n")) {
      line = line.trim();
      if (line.startsWith("m=")) video = line.startsWith("m=video ");
      Matcher m = MAP.matcher(line);
      if (!video || !m.matches() || Integer.parseInt(m.group(1)) != pt) continue;
      String name = m.group(2).toUpperCase(Locale.ROOT);
      Codec c;
      if (name.equals("H264")) c = Codec.H264;
      else if (name.equals("H265") || name.equals("HEVC")) c = Codec.H265;
      else if (name.equals("JPEG") || name.equals("MJPEG")) c = Codec.MJPEG;
      else throw new IllegalStateException("Unsupported video encoding: " + name);
      if (result != null && result != c) throw new IllegalStateException("Ambiguous SDP video PT");
      result = c;
    }
    return result;
  }

  /** 优先使用视频 SDP 映射，未知时仅保留有界探测窗口，避免错误流长期占用内存。 */
  public static final class Receiver {
    private final String sdp;
    private final long delay;
    private final ArrayDeque<byte[]> waiting = new ArrayDeque<>();
    private int bytes, pt, ssrc;
    private long since;
    private Codec codec;
    private Rtp.Receiver receiver;

    public Receiver() {
      this(null, 50);
    }

    public Receiver(String sdp, long delayMs) {
      if (delayMs < 0) throw new IllegalArgumentException("Negative jitter delay");
      this.sdp = sdp;
      delay = delayMs;
    }

    public Codec codec() {
      return codec;
    }

    public long lost() {
      return receiver == null ? 0 : receiver.lost;
    }

    public long droppedFrames() {
      return receiver == null ? 0 : receiver.droppedFrames;
    }

    public List<Frame> offer(byte[] raw, long now) {
      if (receiver != null) return receiver.offer(raw, now);
      Packet p = new Packet(raw);
      Codec found = null;
      if (waiting.isEmpty()) {
        pt = p.pt;
        ssrc = p.ssrc;
        since = now;
        found = mapping(sdp, pt);
      } else check(p.pt == pt && p.ssrc == ssrc);
      if (found == null) found = probe(p);
      if (found == null) {
        while (waiting.size() >= 128 || bytes + raw.length > 1024 * 1024)
          bytes -= waiting.removeFirst().length;
        waiting.addLast(raw.clone());
        bytes += raw.length;
        return poll(now);
      }
      codec = found;
      receiver = new Rtp.Receiver(codec, pt, ssrc, delay, 256, 4 * 1024 * 1024);
      List<Frame> out = new ArrayList<>();
      // Replay only the access unit being detected. Drop older undecodable pictures.
      while (!waiting.isEmpty()) {
        byte[] old = waiting.removeFirst();
        if (new Packet(old).timestamp == p.timestamp) out.addAll(receiver.offer(old, now));
      }
      bytes = 0;
      out.addAll(receiver.offer(raw, now));
      return out;
    }

    /** 释放到期帧。首个未知包到达后持续三秒未识别会清空探测窗口并报错。 */
    public List<Frame> poll(long now) {
      if (receiver != null) return receiver.poll(now);
      if (!waiting.isEmpty() && now - since >= 3000) {
        waiting.clear();
        bytes = 0;
        throw new IllegalStateException("Unknown RTP codec: supply video SDP or request SPS/VPS");
      }
      return Collections.emptyList();
    }
  }
}
