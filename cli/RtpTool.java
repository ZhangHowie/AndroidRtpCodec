import java.io.*;
import java.nio.file.*;
import java.util.*;
import rtp.Rtp.*;

/** One access unit per invocation, RFC 4571 length-prefixed RTP on disk. */
public final class RtpTool {
  public static void main(String[] args) throws IOException {
    if (args.length != 4 || !(args[0].equals("pack") || args[0].equals("unpack"))) {
      System.err.println("RtpTool pack|unpack H264|H265|MJPEG input output");
      System.exit(2);
    }
    Codec codec = Codec.valueOf(args[1].toUpperCase(Locale.ROOT));
    Path input = Paths.get(args[2]), output = Paths.get(args[3]);
    if (args[0].equals("pack")) {
      Sender sender =
          new Sender(codec, codec == Codec.MJPEG ? 26 : 96, new Random().nextInt(), 0, 1200);
      List<byte[]> packets = sender.encode(Files.readAllBytes(input), 0);
      try (DataOutputStream stream =
          new DataOutputStream(Files.newOutputStream(output, StandardOpenOption.CREATE_NEW))) {
        for (byte[] p : packets) {
          stream.writeShort(p.length);
          stream.write(p);
        }
      }
      System.out.println(packets.size() + " packets");
    } else {
      Receiver receiver = null;
      List<Frame> frames = new ArrayList<>();
      try (DataInputStream stream =
          new DataInputStream(new BufferedInputStream(Files.newInputStream(input)))) {
        int high;
        while ((high = stream.read()) != -1) {
          int length = high * 256 + stream.readUnsignedByte();
          if (length == 0) continue;
          byte[] raw = new byte[length];
          stream.readFully(raw);
          if (receiver == null) {
            Packet p = new Packet(raw);
            receiver = new Receiver(codec, p.pt, p.ssrc, 1, 4096, 32 * 1024 * 1024);
          }
          frames.addAll(receiver.offer(raw, 0));
          if (frames.size() > 1) throw new IOException("Expected one frame");
        }
      }
      if (receiver == null) throw new IOException("No packets");
      frames.addAll(receiver.poll(1));
      if (frames.size() != 1
          || receiver.lost != 0
          || receiver.droppedFrames != 0
          || receiver.late != 0) throw new IOException("Expected one complete frame");
      Files.write(output, frames.get(0).bytes, StandardOpenOption.CREATE_NEW);
    }
  }
}
