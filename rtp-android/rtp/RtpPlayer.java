package rtp;

import static rtp.Rtp.*;

import android.view.Surface;
import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** One active RTP stream. Callbacks run on the playback thread. Caller owns the Surface. */
public final class RtpPlayer implements AutoCloseable {
  public enum Info {
    STARTED,
    DETECTED,
    FIRST_SUBMITTED,
    LOSS,
    STOPPED
  }

  /** 回调运行于播放工作线程。FIRST_SUBMITTED 仅代表提交，不保证画面已显示。 */
  public interface Listener {
    void onInfo(Info event, String detail);

    void onError(Exception error);
  }

  public interface Factory {
    VideoDecoder create(Codec detected) throws IOException;
  }

  private final Listener listener;
  private final Factory factory;
  private volatile Session active;

  public RtpPlayer(Surface surface, int width, int height, Listener listener) {
    this(codec -> new SurfaceDecoder(codec, width, height, surface), listener);
  }

  public RtpPlayer(Factory factory, Listener listener) {
    if (factory == null || listener == null)
      throw new IllegalArgumentException("Missing factory or listener");
    this.factory = factory;
    this.listener = listener;
  }

  /** 推包模式，使用 offer 输入完整的裸视频 RTP 数据报。 */
  public void play() {
    play(null);
  }

  public void play(String sdp) {
    start(0, sdp);
  }

  /** UDP 模式，端口由本会话独占。接收 MPEG-TS 请使用 MiracastPlayer。 */
  public void play(int port) {
    play(port, null);
  }

  public void play(int port, String sdp) {
    if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid UDP port");
    start(port, sdp);
  }

  private synchronized void start(int port, String sdp) {
    if (active != null) throw new IllegalStateException("Already playing");
    active = new Session(port, sdp);
    active.start();
  }

  public boolean isPlaying() {
    Session s = active;
    return s != null && !s.stopping;
  }

  /** false means stopped, in UDP mode or full. Data is copied. */
  public boolean offer(byte[] packet) {
    Session s = active;
    if (s == null || s.stopping || s.port != 0 || packet == null || packet.length > 65535)
      return false;
    return s.queue.offer(packet.clone());
  }

  /** 外部线程停止时等待解码器释放。回调线程只设置停止标志，避免等待自身。 */
  public void stop() {
    Session s = active;
    if (s == null) return;
    s.stopping = true;
    if (s == Thread.currentThread()) return;
    s.interrupt();
    boolean interrupted = false;
    while (s.isAlive()) {
      try {
        s.join();
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }

  @Override
  public void close() {
    stop();
  }

  /** 每次播放使用全新的接收器和队列，防止上次会话的迟到包混入。 */
  private final class Session extends Thread {
    final int port;
    final AutoRtp.Receiver receiver;
    final BlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(256);
    volatile boolean stopping;
    VideoDecoder decoder;
    boolean submitted;
    long lost, dropped;

    Session(int port, String sdp) {
      super("RtpPlayer");
      this.port = port;
      receiver = new AutoRtp.Receiver(sdp, 50);
    }

    @Override
    public void run() {
      try (DatagramSocket socket = port == 0 ? null : new DatagramSocket(port)) {
        if (socket != null) socket.setSoTimeout(5);
        DatagramPacket packet = new DatagramPacket(new byte[65535], 65535);
        if (!stopping) listener.onInfo(Info.STARTED, port == 0 ? "push" : "UDP " + port);
        while (!stopping) {
          byte[] raw = null;
          if (socket == null) raw = queue.poll(5, TimeUnit.MILLISECONDS);
          else {
            packet.setLength(packet.getData().length);
            try {
              socket.receive(packet);
              raw = Arrays.copyOf(packet.getData(), packet.getLength());
            } catch (SocketTimeoutException idle) {
              /* release jitter buffer */
            }
          }
          if (stopping) break;
          long now = System.nanoTime() / 1000000L;
          List<Frame> frames;
          try {
            frames = raw == null ? receiver.poll(now) : receiver.offer(raw, now);
          } catch (IllegalArgumentException invalid) {
            listener.onError(invalid);
            continue;
          }
          if (decoder == null && receiver.codec() != null) {
            listener.onInfo(Info.DETECTED, receiver.codec().name());
            if (stopping) break;
            decoder = factory.create(receiver.codec());
            if (decoder == null) throw new IllegalStateException("No decoder");
          }
          if (receiver.lost() != lost || receiver.droppedFrames() != dropped) {
            lost = receiver.lost();
            dropped = receiver.droppedFrames();
            listener.onInfo(Info.LOSS, "lost=" + lost + ", droppedFrames=" + dropped);
          }
          for (Frame frame : frames) {
            while (!stopping && !decoder.submit(frame)) decoder.drain();
            if (stopping) break;
            if (!submitted) {
              submitted = true;
              listener.onInfo(Info.FIRST_SUBMITTED, Long.toString(frame.ptsUs));
            }
          }
          if (!stopping && decoder != null) decoder.drain();
        }
      } catch (Exception e) {
        if (!stopping) listener.onError(e);
      } finally {
        stopping = true;
        try {
          if (decoder != null) decoder.close();
        } catch (Exception error) {
          listener.onError(error);
        } finally {
          synchronized (RtpPlayer.this) {
            active = null;
          }
          listener.onInfo(Info.STOPPED, "");
        }
      }
    }
  }
}
