package rtp;

import android.net.Uri;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.datasource.*;
import java.io.*;
import java.net.*;
import java.util.Arrays;

/** 将 UDP 或上层推包转成 Media3 需要的顺序字节流。每次播放独占一个实例。 */
final class TsSource extends BaseDataSource {
  final TsJitterBuffer queue;
  final int port;
  private final DatagramPacket datagram = new DatagramPacket(new byte[65535], 65535);
  private volatile boolean stopped;
  private volatile DatagramSocket socket;
  private Uri uri;
  private byte[] chunk;
  private int offset;
  private final Runnable ready;

  TsSource(int port, MiracastConfig config, Runnable ready) {
    super(true);
    queue = new TsJitterBuffer(config.jitterMs, config.capacity);
    this.port = port;
    this.ready = ready;
  }

  @Override
  public long open(DataSpec spec) throws IOException {
    if (stopped || spec.position != 0) throw new IOException("Live TS cannot seek");
    transferInitializing(spec);
    if (port != 0) {
      socket = new DatagramSocket(port);
      socket.setSoTimeout(5);
    }
    uri = spec.uri;
    transferStarted(spec);
    ready.run();
    // 直播流不提供长度，避免解复用器尝试跳到尾部搜索 PCR。
    return C.LENGTH_UNSET;
  }

  @Override
  public Uri getUri() {
    return uri;
  }

  /** Loader 线程调用。短超时确保队尾即使在网络静默时也能按期输出。 */
  @Override
  public int read(byte[] dst, int at, int count) throws IOException {
    if (count == 0) return 0;
    while (!stopped && (chunk == null || offset == chunk.length)) {
      if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
      chunk = queue.poll(SystemClock.elapsedRealtime());
      offset = 0;
      if (chunk != null) break;
      if (port == 0) {
        try {
          Thread.sleep(3);
        } catch (InterruptedException e) {
          throw new InterruptedIOException();
        }
      } else {
        try {
          datagram.setLength(datagram.getData().length);
          socket.receive(datagram);
          queue.offer(
              Arrays.copyOf(datagram.getData(), datagram.getLength()),
              SystemClock.elapsedRealtime());
        } catch (SocketTimeoutException idle) {
          /* 返回循环检查队首 */
        } catch (SocketException e) {
          if (!stopped) throw e;
        }
      }
    }
    if (stopped) return C.RESULT_END_OF_INPUT;
    int n = Math.min(count, chunk.length - offset);
    System.arraycopy(chunk, offset, dst, at, n);
    offset += n;
    bytesTransferred(n);
    return n;
  }

  /** 先解除 receive 阻塞，再在主线程释放播放器。 */
  void cancel() {
    stopped = true;
    DatagramSocket s = socket;
    if (s != null) s.close();
  }

  @Override
  public void close() {
    if (socket != null) socket.close();
    if (uri != null) {
      uri = null;
      transferEnded();
    }
  }
}
