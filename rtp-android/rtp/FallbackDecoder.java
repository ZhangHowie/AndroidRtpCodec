package rtp;

import java.io.IOException;

/** One-way switch. Supply an independent keyframe with parameter sets after a runtime failure. */
public final class FallbackDecoder implements VideoDecoder {
  public interface Factory {
    VideoDecoder create(Exception failure);
  }

  private final Factory fallback;
  private VideoDecoder current;
  private boolean switched;
  private boolean closed;

  public FallbackDecoder(
      Rtp.Codec codec, int width, int height, android.view.Surface surface, Factory fallback) {
    if (fallback == null) throw new IllegalArgumentException("Missing decoder factory");
    this.fallback = fallback;
    try {
      current = new SurfaceDecoder(codec, width, height, surface);
    } catch (IOException | IllegalStateException | IllegalArgumentException e) {
      switchToSoftware(e);
    }
  }

  private void switchToSoftware(Exception e) {
    switched = true;
    if (current != null) current.close();
    current = fallback.create(e);
    if (current == null) throw new IllegalStateException("No fallback decoder", e);
  }

  public boolean isFallback() {
    return switched;
  }

  public boolean submit(Rtp.Frame frame) {
    if (closed) throw new IllegalStateException("Decoder closed");
    try {
      return current.submit(frame);
    } catch (IllegalStateException e) {
      if (switched) throw e;
      switchToSoftware(e);
      // The failed frame may depend on hardware reference frames. Drop it.
      return true;
    }
  }

  public void drain() {
    if (closed) throw new IllegalStateException("Decoder closed");
    try {
      current.drain();
    } catch (IllegalStateException e) {
      if (switched) throw e;
      switchToSoftware(e);
    }
  }

  public void close() {
    if (!closed) current.close();
    closed = true;
  }
}
