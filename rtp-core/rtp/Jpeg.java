package rtp;

import static rtp.Rtp.*;

import java.io.ByteArrayOutputStream;
import java.util.*;

/** RFC 2435 types 0 and 1, baseline JPEG with standard Huffman tables. */
final class Jpeg {
  private static byte[] hex(String s) {
    byte[] b = new byte[s.length() / 2];
    for (int i = 0; i < b.length; i++)
      b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
    return b;
  }

  private static final byte[] HUFF =
      hex(
          "0000010501010101010100000000000000000102030405060708090a0b100002010303020403050504040000017d01020300041105122131410613516107227114328191a1082342b1c11552d1f02433627282090a161718191a25262728292a3435363738393a434445464748494a535455565758595a636465666768696a737475767778797a838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae1e2e3e4e5e6e7e8e9eaf1f2f3f4f5f6f7f8f9fa0100030101010101010101010000000000000102030405060708090a0b1100020102040403040705040400010277000102031104052131061241510761711322328108144291a1b1c109233352f0156272d10a162434e125f11718191a262728292a35363738393a434445464748494a535455565758595a636465666768696a737475767778797a82838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae2e3e4e5e6e7e8e9eaf2f3f4f5f6f7f8f9fa");
  private static final byte[] BASE =
      hex(
          "00100b0c0e0c0a100e0d0e1211101318281a181616183123251d283a333d3c3933383740485c4e404457453738506d51575f626768673e4d71797064785c656763011112121815182f1a1a2f634238426363636363636363636363636363636363636363636363636363636363636363636363636363636363636363636363636363");
  private static final byte[] SCAN = hex("03010002110311003f00");
  int offset;
  private int format;

  private static void requireBytes(byte[] b, int i, byte[] expected) {
    check(i + expected.length <= b.length);
    for (byte x : expected) check(b[i++] == x);
  }

  /** 解析基线 JPEG 的 SOF、DQT 和 SOS，仅传输扫描数据。首片携带量化表，后续片以扫描区起点计算偏移。 */
  static void split(byte[] b, int limit, List<byte[]> out) {
    check(b.length > 4 && word(b, 0) == 0xffd8 && word(b, b.length - 2) == 0xffd9);
    int w = 0, h = 0, type = -1, tables = 0, seen = 0, pos = 2;
    byte[] quant = new byte[128];
    while (true) {
      check(pos + 4 <= b.length && b[pos] == -1);
      int tag = u(b, pos + 1), len = word(b, pos + 2);
      int i = pos + 4;
      pos += 2 + len;
      check(len >= 2 && pos <= b.length);
      if (tag == 0xdb) {
        while (i < pos) {
          int id = u(b, i++);
          check(id <= 1 && i + 64 <= pos);
          System.arraycopy(b, i, quant, id * 64, 64);
          tables |= 1 << id;
          i += 64;
        }
      } else if (tag == 0xc4) {
        while (i < pos) {
          int id = u(b, i);
          int k = id == 0 ? 0 : id == 16 ? 29 : id == 1 ? 208 : id == 17 ? 237 : -1;
          int n = id < 16 ? 29 : 179;
          check(k >= 0 && i + n <= pos);
          for (int j = 0; j < n; j++) check(b[i++] == HUFF[k + j]);
          seen |= 1 << (id % 16 + 2 * (id / 16));
        }
      } else if (tag == 0xc0) {
        check(len == 17 && b[i] == 8 && b[i + 5] == 3 && b[i + 6] == 1);
        h = word(b, i + 1);
        w = word(b, i + 3);
        check(w > 0 && h > 0 && w <= 2048 && h <= 2048 && (w | h) % 8 == 0);
        check(b[i + 7] == 0x21 || b[i + 7] == 0x22);
        type = b[i + 7] - 0x21;
        requireBytes(b, i + 8, hex("00021101031101"));
      } else if (tag == 0xda) {
        check(len == 12 && type >= 0 && tables == 3 && (seen == 15 || seen == 0));
        requireBytes(b, i, SCAN);
        break;
      } else check((tag >= 224 && tag <= 239) || tag == 254);
    }
    int size = b.length - pos - 2;
    check(size > 0 && size <= 0xffffff);
    for (int i = pos; i < b.length - 2; i++) if (b[i] == -1) check(b[++i] == 0);
    for (int off = 0; off < size; ) {
      int head = off == 0 ? 140 : 8;
      int n = Math.min(size - off, limit - head);
      byte[] p = new byte[head + n];
      p[1] = (byte) (off >> 16);
      p[2] = (byte) (off >> 8);
      p[3] = (byte) off;
      p[4] = (byte) type;
      p[5] = -1;
      p[6] = (byte) (w / 8);
      p[7] = (byte) (h / 8);
      if (off == 0) {
        p[11] = (byte) 128;
        System.arraycopy(quant, 0, p, 12, 128);
      }
      System.arraycopy(b, pos + off, p, head, n);
      out.add(p);
      off += n;
    }
  }

  private static void segment(ByteArrayOutputStream buf, int tag, byte[] data) {
    buf.write(255);
    buf.write(tag);
    buf.write((data.length + 2) >> 8);
    buf.write(data.length + 2);
    buf.write(data, 0, data.length);
  }

  /** 仅接受连续的片偏移。首片还原采样格式、量化表和标准 Huffman 表，尾片由上层依据 Marker 补 EOI。 */
  void add(byte[] p, ByteArrayOutputStream buf) {
    check(p.length > 8 && (u(p, 1) << 16 | word(p, 2)) == offset);
    int fmt = (word(p, 4) << 16) | word(p, 6);
    int i = 8;
    if (offset == 0) {
      format = fmt;
      int q = u(p, 5), w = u(p, 6) * 8, h = u(p, 7) * 8;
      check(u(p, 4) <= 1);
      if (w == 0) w = 2048;
      if (h == 0) h = 2048;
      byte[] tables = BASE.clone();
      if (q >= 128) {
        check(p.length > 140 && word(p, 8) == 0 && word(p, 10) == 128);
        System.arraycopy(p, 12, tables, 1, 64);
        System.arraycopy(p, 76, tables, 66, 64);
        i = 140;
      } else {
        check(q > 0 && q < 100);
        int scale = q < 50 ? 5000 / q : 200 - 2 * q;
        for (int j = 1; j < 130; j++)
          if (j != 65)
            tables[j] = (byte) Math.max(1, Math.min(255, (u(BASE, j) * scale + 50) / 100));
      }
      buf.write(255);
      buf.write(216);
      segment(buf, 219, tables);
      segment(
          buf,
          192,
          new byte[] {
            8,
            (byte) (h >> 8),
            (byte) h,
            (byte) (w >> 8),
            (byte) w,
            3,
            1,
            (byte) (33 + p[4]),
            0,
            2,
            17,
            1,
            3,
            17,
            1
          });
      segment(buf, 196, HUFF);
      segment(buf, 218, SCAN);
    } else check(fmt == format);
    buf.write(p, i, p.length - i);
    offset += p.length - i;
  }

  static void finish(ByteArrayOutputStream buf) {
    buf.write(255);
    buf.write(217);
  }
}
