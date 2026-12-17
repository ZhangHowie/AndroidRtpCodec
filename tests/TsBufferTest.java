import java.nio.ByteBuffer;
import rtp.TsJitterBuffer;

/** 这里只检验 RTP 传输层。轨道和音画输出在 MiracastTest 中验证。 */
public final class TsBufferTest {
  static byte[] packet(int seq, int ssrc, int pt) {
    byte[] b =
        ByteBuffer.allocate(12 + 376)
            .put((byte) 128)
            .put((byte) pt)
            .putShort((short) seq)
            .putInt(0)
            .putInt(ssrc)
            .array();
    b[12] = b[200] = 0x47;
    b[13] = (byte) seq;
    return b;
  }

  static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  public static void main(String[] args) {
    TsJitterBuffer q = new TsJitterBuffer(50, 8);
    byte[] malformed = packet(0, 1, 33);
    malformed[200] = 0;
    check(!q.offer(malformed, 0));
    check(!q.offer(new byte[3], 0));
    check(!q.offer(packet(0, 1, 0), 0));
    check(q.offer(packet(0, 1, 33), 0));
    check(q.offer(packet(65535, 1, 33), 1));
    check(!q.offer(packet(0, 1, 33), 2));
    check(!q.offer(packet(1, 2, 33), 2));
    check(q.poll(50) == null);
    check(q.poll(51)[1] == -1);
    check(q.poll(51)[1] == 0);
    check(q.offer(packet(2, 1, 33), 52));
    check(q.poll(102)[1] == 2 && q.lost() == 1);
    check(!q.offer(packet(1, 1, 33), 103) && q.rejected() == 6);
    TsJitterBuffer.Stats a = q.stats();
    check(
        a.received == 9
            && a.accepted == 3
            && a.invalid == 3
            && a.duplicates == 1
            && a.foreign == 1
            && a.late == 1);
    check(
        a.reordered == 1
            && a.peak == 2
            && a.depth == 0
            && a.tsPackets == 6
            && a.payloadBytes == 1128);
    q = new TsJitterBuffer(10, 2);
    check(q.offer(packet(1, 1, 104), 0));
    check(q.offer(packet(2, 1, 104), 0));
    check(!q.offer(packet(3, 1, 104), 0));
    check(q.poll(0)[1] == 1);
    check(q.stats().overflow == 1);
    q = new TsJitterBuffer(0, 4);
    // 固定时钟增量跨过 32 位回绕。注入一次 TS CC 跳变和一次传输错误。
    for (int i = 0; i < 3; i++) {
      byte[] p = packet(i, 3, 33);
      ByteBuffer.wrap(p).putInt(4, -900 + i * 900);
      p[13] = 0;
      p[14] = 1;
      p[15] = (byte) (16 + i * 2);
      if (i == 2) p[13] = (byte) 128;
      p[201] = 31;
      p[202] = (byte) 255;
      check(q.offer(p, i * 10));
      q.poll(i * 10);
    }
    check(
        q.stats().jitterMs == 0
            && q.stats().continuityErrors == 1
            && q.stats().transportErrors == 1);
    byte[] p = packet(3, 3, 33);
    ByteBuffer.wrap(p).putInt(4, 1800);
    check(q.offer(p, 46) && q.stats().jitterMs == 1.0);
    System.out.println("MP2T validation, jitter, sequence wrap, loss and capacity OK");
  }
}
