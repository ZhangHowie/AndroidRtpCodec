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
    q = new TsJitterBuffer(10, 2);
    check(q.offer(packet(1, 1, 104), 0));
    check(q.offer(packet(2, 1, 104), 0));
    check(!q.offer(packet(3, 1, 104), 0));
    check(q.poll(0)[1] == 1);
    System.out.println("MP2T validation, jitter, sequence wrap, loss and capacity OK");
  }
}
