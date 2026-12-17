package rtp;

/** Single worker thread. Retry the same access unit when submit returns false. */
public interface VideoDecoder extends AutoCloseable {
  boolean submit(Rtp.Frame frame);

  void drain();

  @Override
  void close();
}
