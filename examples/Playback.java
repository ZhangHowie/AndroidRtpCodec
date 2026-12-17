import android.os.SystemClock;
import android.view.Surface;
import java.util.List;
import rtp.*;

/** Use a single worker thread for network events, timer ticks and close(). */
public final class Playback implements AutoCloseable {
  private final Rtp.Receiver receiver;
  private final VideoDecoder decoder;

  public static Playback automatic(
      Rtp.Codec codec, int pt, int ssrc, int w, int h, Surface surface, Runnable requestKeyFrame) {
    return new Playback(
        codec,
        pt,
        ssrc,
        new FallbackDecoder(
            codec,
            w,
            h,
            surface,
            cause -> {
              requestKeyFrame.run();
              return new FfmpegDecoder(codec, surface);
            }));
  }

  public Playback(Rtp.Codec codec, int pt, int ssrc, VideoDecoder decoder) {
    this.decoder = decoder;
    receiver = new Rtp.Receiver(codec, pt, ssrc, 50, 256, 4 * 1024 * 1024);
  }

  /** Pass one exact UDP payload or null on a 5 ms receive timeout. */
  public void receive(byte[] packet) throws InterruptedException {
    long now = SystemClock.elapsedRealtime();
    List<Rtp.Frame> ready = packet == null ? receiver.poll(now) : receiver.offer(packet, now);
    for (Rtp.Frame frame : ready) {
      while (!decoder.submit(frame)) {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
      }
    }
    decoder.drain();
  }

  public void close() {
    decoder.close();
  }
}
