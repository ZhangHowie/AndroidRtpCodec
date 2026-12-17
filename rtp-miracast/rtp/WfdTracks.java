package rtp;

import android.util.SparseArray;
import androidx.media3.common.*;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.*;
import androidx.media3.extractor.ts.*;
import java.nio.ByteOrder;

/** 保留 Media3 对 AVC、HEVC、AAC、AC-3 的标准 PES 处理。 WFD 使用私有 stream_type 0x83 传输 LPCM，需要另行去掉四字节音频头。 */
final class WfdTracks implements TsPayloadReader.Factory {
  private final DefaultTsPayloadReaderFactory standard =
      new DefaultTsPayloadReaderFactory(DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS);

  @Override
  public SparseArray<TsPayloadReader> createInitialPayloadReaders() {
    return standard.createInitialPayloadReaders();
  }

  @Override
  public TsPayloadReader createPayloadReader(int type, TsPayloadReader.EsInfo info) {
    return type == 0x83 ? new PesReader(new Pcm()) : standard.createPayloadReader(type, info);
  }

  /** 一个 PES 可跨多个 TS 包。仅在末尾发布完整样本，避免丢包后左右声道错位。 */
  private static final class Pcm implements ElementaryStreamReader {
    private final byte[] buffer = new byte[65536];
    private TrackOutput track;
    private int length, rate;
    private long pts;

    @Override
    public void createTracks(ExtractorOutput out, TsPayloadReader.TrackIdGenerator ids) {
      ids.generateNewId();
      track = out.track(ids.getTrackId(), C.TRACK_TYPE_AUDIO);
    }

    @Override
    public void seek() {
      length = 0;
      pts = C.TIME_UNSET;
    }

    @Override
    public void packetStarted(long timeUs, int flags) {
      length = 0;
      pts = timeUs;
    }

    @Override
    public void consume(ParsableByteArray data) throws ParserException {
      int n = data.bytesLeft();
      if (n > buffer.length - length)
        throw ParserException.createForMalformedContainer("Oversized LPCM PES", null);
      data.readBytes(buffer, length, n);
      length += n;
      if (length >= 4) {
        // A0 | AU 数 | emphasis | 量化位宽(2)、采样率(3)、声道数减一(3)
        int fmt = buffer[3] & 255;
        if ((buffer[0] & 255) != 0xa0 || (fmt != 0x11 && fmt != 0x09))
          throw ParserException.createForUnsupportedContainerFeature(
              "Expected WFD LPCM 16-bit stereo");
        int hz = fmt == 0x11 ? 48000 : 44100;
        if (hz != rate) {
          rate = hz;
          track.format(
              new Format.Builder()
                  .setSampleMimeType(MimeTypes.AUDIO_RAW)
                  .setPcmEncoding(C.ENCODING_PCM_16BIT)
                  .setChannelCount(2)
                  .setSampleRate(rate)
                  .build());
        }
      }
    }

    @Override
    public void packetFinished(boolean eof) {
      int size = length - 4;
      if (pts == C.TIME_UNSET || size <= 0 || size % 4 != 0) return;
      // 48 kHz 的一个 AU 是 80 个双声道样本；收到半包时不能交给 AudioTrack。
      if (rate == 48000 && size != (buffer[1] & 255) * 80 * 4) return;
      // 网络大端转换为 Android AudioTrack 本机字节序。
      if (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN)
        for (int i = 4; i < length; i += 2) {
          byte t = buffer[i];
          buffer[i] = buffer[i + 1];
          buffer[i + 1] = t;
        }
      ParsableByteArray pcm = new ParsableByteArray(buffer, length);
      pcm.setPosition(4);
      track.sampleData(pcm, size);
      track.sampleMetadata(pts, C.BUFFER_FLAG_KEY_FRAME, size, 0, null);
      seek();
    }
  }
}
