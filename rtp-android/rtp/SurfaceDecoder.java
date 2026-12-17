package rtp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;

/** API 21+. Use on a worker thread. The caller owns the Surface. */
public final class SurfaceDecoder implements VideoDecoder {
  private final Surface surface;
  private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
  private MediaCodec decoder;
  private boolean closed;

  /** 由应用持有 Surface。MediaCodec 接收带内参数集，MJPEG 走 BitmapFactory。 */
  public SurfaceDecoder(Rtp.Codec codec, int width, int height, Surface surface)
      throws IOException {
    if (surface == null || !surface.isValid() || codec == null)
      throw new IllegalArgumentException("Invalid decoder configuration");
    this.surface = surface;
    if (codec == Rtp.Codec.MJPEG) return;
    String mime = codec == Rtp.Codec.H264 ? "video/avc" : "video/hevc";
    decoder = MediaCodec.createDecoderByType(mime);
    try {
      decoder.configure(MediaFormat.createVideoFormat(mime, width, height), surface, null, 0);
      decoder.start();
    } catch (RuntimeException e) {
      decoder.release();
      throw e;
    }
  }

  /** Retry the same frame if the codec is temporarily full. */
  public boolean submit(Rtp.Frame frame) {
    drain();
    if (decoder == null) {
      Bitmap bitmap = BitmapFactory.decodeByteArray(frame.bytes, 0, frame.bytes.length);
      if (bitmap == null) throw new IllegalArgumentException("Bad JPEG");
      try {
        Canvas canvas = surface.lockCanvas(null);
        try {
          canvas.drawBitmap(
              bitmap, null, new Rect(0, 0, canvas.getWidth(), canvas.getHeight()), null);
        } finally {
          surface.unlockCanvasAndPost(canvas);
        }
      } finally {
        bitmap.recycle();
      }
      return true;
    }
    // 短暂等待输入槽。没有槽位时让调用方稍后重试，不能把该帧当作已消费。
    int index = decoder.dequeueInputBuffer(5000);
    if (index < 0) return false;
    ByteBuffer input = decoder.getInputBuffer(index);
    if (input == null || input.capacity() < frame.bytes.length) {
      close();
      throw new IllegalStateException("Access unit exceeds codec input capacity");
    }
    input.clear();
    input.put(frame.bytes);
    decoder.queueInputBuffer(index, 0, frame.bytes.length, frame.ptsUs, 0);
    drain();
    return true;
  }

  /** Call periodically, including when no new packets arrive. */
  public void drain() {
    if (closed) throw new IllegalStateException("Decoder closed");
    while (decoder != null) {
      int index = decoder.dequeueOutputBuffer(info, 0);
      if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return;
      if (index >= 0) decoder.releaseOutputBuffer(index, info.size > 0);
    }
  }

  @Override
  public void close() {
    if (!closed && decoder != null) decoder.release();
    closed = true;
  }
}
