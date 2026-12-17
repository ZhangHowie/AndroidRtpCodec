package rtp;

import static rtp.Rtp.*;

import java.io.ByteArrayOutputStream;

final class Assembler {
  final ByteArrayOutputStream buf = new ByteArrayOutputStream();
  final Codec codec;
  int fu = -1;
  private final Jpeg jpeg = new Jpeg();

  Assembler(Codec codec) {
    this.codec = codec;
  }

  void clear() {
    buf.reset();
    fu = -1;
    jpeg.offset = 0;
  }

  private void prefix() {
    buf.write(0);
    buf.write(0);
    buf.write(0);
    buf.write(1);
  }

  void add(byte[] p) {
    if (codec == Codec.MJPEG) {
      jpeg.add(p, buf);
      return;
    }
    boolean avc = codec == Codec.H264;
    int h = avc ? 1 : 2;
    check(p.length >= h && p[0] >= 0 && (avc || (p[1] & 7) != 0));
    int type = avc ? p[0] & 31 : (p[0] >> 1) & 63;
    int aggregate = avc ? 24 : 48;
    if (type == (avc ? 28 : 49)) {
      check(p.length > h + 1);
      int t = p[h] & (avc ? 31 : 63);
      check(avc ? t > 0 && t < 24 && (p[h] & 32) == 0 : t < 48);
      int header = avc ? (p[0] & 224) | t : (((p[0] & 129) | (t << 1)) << 8) | u(p, 1);
      boolean start = p[h] < 0, end = (p[h] & 64) != 0;
      if (start) {
        check(fu == -1 && !end);
        fu = header;
        prefix();
        if (!avc) buf.write(header >> 8);
        buf.write(header);
      } else check(fu == header);
      buf.write(p, h + 1, p.length - h - 1);
      if (end) fu = -1;
      return;
    }
    check(fu == -1);
    if (type == aggregate) {
      int i = h, count = 0;
      while (i < p.length) {
        check(i + 2 <= p.length);
        int n = word(p, i);
        i += 2;
        check(n >= h && i + n <= p.length && p[i] >= 0);
        int t = avc ? p[i] & 31 : (p[i] >> 1) & 63;
        check(avc ? t > 0 && t < 24 : t < 48 && (p[i + 1] & 7) != 0);
        prefix();
        buf.write(p, i, n);
        i += n;
        count++;
      }
      check(count >= (avc ? 1 : 2));
    } else {
      check(type < aggregate && (!avc || type != 0));
      prefix();
      buf.write(p, 0, p.length);
    }
  }
}
