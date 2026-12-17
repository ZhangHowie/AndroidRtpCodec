import static rtp.Rtp.Codec.*;

import java.nio.file.*;
import java.util.*;
import rtp.Rtp.*;

public class Test {
  static void verify(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  static Receiver receiver(Codec c) {
    return new Receiver(c, 96, 42, 30, 1024, 4000000);
  }

  static byte[] packet(int seq, int ts, int... data) {
    byte[] p = new byte[12 + data.length];
    p[0] = -128;
    p[1] = (byte) 224;
    p[2] = (byte) (seq >> 8);
    p[3] = (byte) seq;
    p[7] = (byte) ts;
    p[11] = 42;
    for (int i = 0; i < data.length; i++) p[i + 12] = (byte) data[i];
    return p;
  }

  public static void main(String[] args) throws Exception {
    for (Codec c : Codec.values()) {
      byte[] b = Files.readAllBytes(Paths.get("build/input." + c));
      Sender sender = new Sender(c, 96, 42, 65534, 300);
      List<byte[]> packets = sender.encode(b, -900);
      verify(packets.size() > 3);
      for (int i = 0; i < packets.size(); i++) {
        Packet p = new Packet(packets.get(i));
        verify(
            packets.get(i).length <= 300
                && p.seq == ((65534 + i) & 65535)
                && p.marker == (i + 1 == packets.size())
                && p.timestamp == -900);
      }
      Receiver r = receiver(c);
      Collections.shuffle(packets, new Random(7));
      for (byte[] p : packets) verify(r.offer(p, 0).isEmpty());
      r.offer(packets.get(0), 1);
      verify(r.duplicates == 1 && r.poll(29).isEmpty());
      List<Frame> frames = r.poll(30);
      verify(frames.size() == 1 && frames.get(0).ptsUs == 0);
      Files.write(Paths.get("build/output." + c), frames.get(0).bytes);
      r.offer(packets.get(0), 31);
      verify(r.late == 1);
      packets = sender.encode(b, 0);
      packets.remove(1);
      for (byte[] p : packets) r.offer(p, 40);
      verify(r.poll(70).isEmpty() && r.lost == 1 && r.droppedFrames == 1);
      for (byte[] p : sender.encode(b, 900)) r.offer(p, 80);
      verify(r.poll(110).get(0).ptsUs == 20000);
      System.out.println(c + " round trip, loss recovery and wrap OK");
    }
    Receiver r = receiver(H264);
    r.offer(packet(3, 0, 24, 0, 2, 103, 1, 0, 2, 104, 2), 0);
    verify(
        Arrays.equals(
            r.poll(30).get(0).bytes, new byte[] {0, 0, 0, 1, 103, 1, 0, 0, 0, 1, 104, 2}));
    r.offer(packet(4, 1, 28, 65, 1), 31);
    r.offer(packet(5, 2, 24, 0, 9, 1), 31);
    verify(r.poll(61).isEmpty() && r.droppedFrames == 2);
    r = receiver(H265);
    r.offer(packet(0, 0, 96, 1, 0, 3, 64, 1, 7, 0, 3, 66, 1, 8), 0);
    verify(r.poll(30).get(0).bytes.length == 14);
    try {
      new Packet(new byte[11]);
      throw new AssertionError();
    } catch (IllegalArgumentException expected) {
    }
    byte[] raw = packet(0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 65, 7, 0, 2);
    raw[0] = (byte) 177;
    verify(Arrays.equals(new Packet(raw).payload, new byte[] {65, 7}));
    System.out.println("Aggregation, malformed input and extended headers OK");
  }
}
