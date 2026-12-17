package rtp;

import android.view.Surface;

/** Single-threaded JNI decoder. Do not reenter from the output callback. */
public final class FfmpegDecoder implements VideoDecoder {
  static {
    System.loadLibrary("rtpdecoder");
  }

  public enum Format {
    YUV420P,
    NV12,
    RGBA
  }

  /** 回调运行在提交帧的线程。pixels 是独立的紧密排列字节数组，时间单位为微秒。 */
  public interface Output {
    void onFrame(byte[] pixels, int width, int height, long ptsUs);
  }

  private final Output callback;
  private final long[] info = new long[3];
  private long handle;
  private boolean ended;

  /** 软件解码到指定像素格式。调用方不要在回调中递归提交帧。 */
  public FfmpegDecoder(Rtp.Codec codec, Format format, Output output) {
    if (output == null) throw new IllegalArgumentException("Missing output callback");
    callback = output;
    handle = open(codec.ordinal(), format.ordinal(), null);
  }

  /** 将解码结果直接写入 ANativeWindow，窗口原始所有权仍属于应用。 */
  public FfmpegDecoder(Rtp.Codec codec, Surface surface) {
    if (surface == null || !surface.isValid())
      throw new IllegalArgumentException("Invalid Surface");
    callback = null;
    handle = open(codec.ordinal(), Format.RGBA.ordinal(), surface);
  }

  public boolean submit(Rtp.Frame frame) {
    if (handle == 0 || ended) throw new IllegalStateException("Decoder ended");
    send(handle, frame.bytes, frame.ptsUs);
    drain();
    return true;
  }

  public void drain() {
    if (handle == 0) throw new IllegalStateException("Decoder closed");
    while (handle != 0) {
      byte[] pixels = receive(handle, info);
      if (pixels == null) return;
      if (callback != null) callback.onFrame(pixels, (int) info[0], (int) info[1], info[2]);
    }
  }

  /** Send EOF and deliver delayed frames. No further submissions are allowed. */
  public void finish() {
    if (handle == 0 || ended) return;
    ended = true;
    send(handle, null, 0);
    drain();
  }

  public void close() {
    if (handle != 0) release(handle);
    handle = 0;
  }

  private static native long open(int codec, int format, Object surface);

  private static native void send(long handle, byte[] data, long pts);

  private static native byte[] receive(long handle, long[] info);

  private static native void release(long handle);
}
