import java.nio.file.*;
import java.util.*;
import rtp.*;

public class NativeTest {
  public static void main(String[] args) throws Exception {
    for (Rtp.Codec codec : Rtp.Codec.values()) {
      byte[] sample = Files.readAllBytes(Paths.get("build/input." + codec));
      Rtp.Receiver rx = new Rtp.Receiver(codec, 96, 42, 0, 8, 4000000);
      List<Rtp.Frame> frames = new ArrayList<>();
      for (byte[] p : new Rtp.Sender(codec, 96, 42, 0, 1200).encode(sample, 0))
        frames.addAll(rx.offer(p, 0));
      for (FfmpegDecoder.Format fmt : FfmpegDecoder.Format.values()) {
        List<byte[]> results = new ArrayList<>();
        try (FfmpegDecoder d =
            new FfmpegDecoder(
                codec,
                fmt,
                (pixels, w, h, t) -> {
                  if (w != 320
                      || h != 240
                      || t != 0
                      || pixels.length != (fmt == FfmpegDecoder.Format.RGBA ? 307200 : 115200))
                    throw new AssertionError();
                  results.add(pixels);
                })) {
          d.submit(frames.get(0));
          d.finish();
        }
        if (results.size() != 1) throw new AssertionError();
        Files.write(Paths.get("build/" + codec + "." + fmt), results.get(0));
        System.out.println(codec + " -> " + fmt + " OK");
      }
    }
  }
}
