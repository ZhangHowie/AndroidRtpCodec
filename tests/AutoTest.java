import static rtp.Rtp.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import rtp.*;

public class AutoTest {
  static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  public static void main(String[] args) throws Exception {
    for (Codec c : Codec.values()) {
      byte[] sample = Files.readAllBytes(Paths.get("build/input." + c));
      AutoRtp.Sender tx = new AutoRtp.Sender(33, 65534, 500);
      List<byte[]> packets = tx.encode(sample, 9000);
      check(tx.codec() == c);
      Collections.reverse(packets);
      AutoRtp.Receiver rx = new AutoRtp.Receiver();
      for (byte[] p : packets) {
        p[1] = (byte) ((p[1] & 128) | 104);
        rx.offer(p, 0);
      }
      check(rx.codec() == c);
      List<Frame> ready = rx.poll(51);
      check(ready.size() == 1 && ready.get(0).timestamp == 9000);
      check(Arrays.equals(ready.get(0).bytes, Files.readAllBytes(Paths.get("build/output." + c))));
      BlockingQueue<String> events = new LinkedBlockingQueue<>();
      RtpPlayer p =
          new RtpPlayer(
              codec ->
                  new VideoDecoder() {
                    public boolean submit(Frame f) {
                      events.add(codec.name());
                      return true;
                    }

                    public void drain() {}

                    public void close() {
                      events.add("close");
                    }
                  },
              new RtpPlayer.Listener() {
                public void onInfo(RtpPlayer.Info event, String message) {
                  events.add(event.name());
                }

                public void onError(Exception e) {
                  events.add("error");
                }
              });
      for (int round = 0; round < 2; round++) {
        p.play();
        check(p.offer(new byte[2]));
        for (byte[] b : packets) check(p.offer(b));
        for (String e : new String[] {"STARTED", "error", "DETECTED", c.name(), "FIRST_SUBMITTED"})
          check(e.equals(events.poll(2, TimeUnit.SECONDS)));
        p.stop();
        check(!p.isPlaying() && !p.offer(packets.get(0)));
        check("close".equals(events.poll()) && "STOPPED".equals(events.poll()));
      }
      System.out.println(c + " auto, replay, callbacks OK");
    }
    byte[] slice =
        new Sender(Codec.H264, 112, 4, 1, 1200).encode(new byte[] {65, 1, 2, 3}, 0).get(0);
    AutoRtp.Receiver rx = new AutoRtp.Receiver();
    rx.offer(slice, 0);
    check(rx.codec() == null);
    try {
      rx.poll(3000);
      throw new AssertionError();
    } catch (IllegalStateException expected) {
    }
    rx = new AutoRtp.Receiver("m=video 0 RTP/AVP 112\r\na=rtpmap:112 H264/90000\r\n", 0);
    check(rx.offer(slice, 0).size() == 1 && rx.codec() == Codec.H264);
    System.out.println("SDP and unknown stream timeout OK");
  }
}
