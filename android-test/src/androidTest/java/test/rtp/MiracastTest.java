package test.rtp;

import static org.junit.Assert.*;

import android.content.Context;
import android.view.Surface;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import rtp.MiracastPlayer;

/** 使用公开 AAR，验证经过 RTP、TS 和 Android 渲染器后的声音和图像事件。 */
@RunWith(AndroidJUnit4.class)
public class MiracastTest {
  @Test
  public void aacPush() throws Exception {
    render("av-aac.ts", false, "audio/mp4a-latm");
  }

  @Test
  public void lpcmUdp() throws Exception {
    render("av-lpcm.ts", true, "audio/raw");
  }

  private void render(String name, boolean udp, String mime) throws Exception {
    Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    List<byte[]> packets = new ArrayList<>();
    try (InputStream in = context.getAssets().open(name)) {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] tmp = new byte[8192];
      for (int n; (n = in.read(tmp)) != -1; ) bytes.write(tmp, 0, n);
      byte[] ts = bytes.toByteArray();
      for (int pos = 0; pos < ts.length; pos += 1316) {
        int count = Math.min(1316, ts.length - pos);
        // PT=33，每包最多七个 TS 包。Marker 保持为零，序号故意跨过 65535。
        packets.add(
            ByteBuffer.allocate(12 + count)
                .putShort((short) 0x8021)
                .putShort((short) (65530 + packets.size()))
                .putInt(packets.size() * 300)
                .putInt(1234)
                .put(ts, pos, count)
                .array());
      }
    }
    for (int i = 0; i + 1 < packets.size(); i += 2) Collections.swap(packets, i, i + 1);
    try (ActivityScenario<PlayerActivity> scenario = ActivityScenario.launch(PlayerActivity.class);
        DatagramSocket tx = new DatagramSocket()) {
      AtomicReference<MiracastPlayer> player = new AtomicReference<>();
      CountDownLatch ready = new CountDownLatch(1),
          video = new CountDownLatch(1),
          audio = new CountDownLatch(1);
      List<String> events = new CopyOnWriteArrayList<>();
      AtomicReference<Exception> failure = new AtomicReference<>();
      MiracastPlayer.Listener listener =
          new MiracastPlayer.Listener() {
            public void onInfo(MiracastPlayer.Info info, String detail) {
              events.add(info + " " + detail);
              if (info == MiracastPlayer.Info.STARTED) ready.countDown();
              if (info == MiracastPlayer.Info.FIRST_VIDEO) video.countDown();
              if (info == MiracastPlayer.Info.AUDIO_PLAYING) audio.countDown();
            }

            public void onError(Exception e) {
              failure.set(e);
              ready.countDown();
            }
          };
      for (int i = 0; i < 100 && player.get() == null; i++) {
        scenario.onActivity(
            a -> {
              Surface s = a.video.getHolder().getSurface();
              if (!s.isValid()) return;
              MiracastPlayer p = new MiracastPlayer(a, s, listener);
              player.set(p);
              if (udp) p.play(14504);
              else p.play();
            });
        Thread.sleep(30);
      }
      assertNotNull(player.get());
      try {
        assertTrue(ready.await(8, TimeUnit.SECONDS));
        // 乱序按包对注入，避免模拟器休眠时间超出 50 ms 重排窗口。平均发包速率不变。
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        int sent = 0;
        for (byte[] raw : packets) {
          if (failure.get() != null) throw failure.get();
          if (udp)
            tx.send(new DatagramPacket(raw, raw.length, loopback, 14504));
          else assertTrue(player.get().offer(raw));
          if (++sent % 2 == 0) Thread.sleep(udp ? 8 : 24);
        }
        boolean rendered = video.await(6, TimeUnit.SECONDS) && audio.await(6, TimeUnit.SECONDS);
        if (failure.get() != null) throw failure.get();
        assertTrue(events.toString(), rendered);
        assertTrue(events.toString(), events.toString().contains(mime));
        assertEquals(0, player.get().lost());
      } finally {
        scenario.onActivity(a -> player.get().stop());
      }
      assertTrue(events.toString().contains("STOPPED"));
    }
  }
}
