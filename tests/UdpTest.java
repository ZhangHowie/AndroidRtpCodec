import java.net.*;
import java.nio.file.*;
import java.util.concurrent.*;
import rtp.*;

public class UdpTest {
  public static void main(String[] args) throws Exception {
    for (Rtp.Codec codec : Rtp.Codec.values()) {
      BlockingQueue<String> events = new LinkedBlockingQueue<>();
      int port;
      try (DatagramSocket temp = new DatagramSocket(0)) {
        port = temp.getLocalPort();
      }
      try (RtpPlayer player =
              new RtpPlayer(
                  c ->
                      new FfmpegDecoder(
                          c,
                          FfmpegDecoder.Format.NV12,
                          (pixels, w, h, t) -> events.add(c + " " + w + "x" + h)),
                  new RtpPlayer.Listener() {
                    public void onInfo(RtpPlayer.Info event, String detail) {
                      if (event == RtpPlayer.Info.STARTED || event == RtpPlayer.Info.STOPPED)
                        events.add(event.name());
                    }

                    public void onError(Exception e) {
                      events.add(e.toString());
                    }
                  });
          DatagramSocket tx = new DatagramSocket()) {
        player.play(port);
        if (!"STARTED".equals(events.poll(2, TimeUnit.SECONDS))) throw new AssertionError();
        AutoRtp.Sender sender = new AutoRtp.Sender();
        byte[] sample = Files.readAllBytes(Paths.get("build/input." + codec));
        for (int i = 0; i < 4; i++) {
          for (byte[] p : sender.encode(sample, i * 3000))
            tx.send(new DatagramPacket(p, p.length, InetAddress.getByName("127.0.0.1"), port));
          Thread.sleep(30);
        }
        String first = events.poll(3, TimeUnit.SECONDS);
        if (!(codec + " 320x240").equals(first)) throw new AssertionError("UDP: " + first);
        player.stop();
        if (!events.contains("STOPPED")) throw new AssertionError();
        System.out.println("UDP -> " + first + " NV12 OK");
      }
    }
  }
}
