package test.rtp;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.os.*;
import android.view.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import rtp.*;

@RunWith(AndroidJUnit4.class)
public class PlaybackTest {
  @Test
  public void systemAvc() throws Exception {
    render("H264", false);
  }

  @Test
  public void systemHevc() throws Exception {
    render("H265", false);
  }

  @Test
  public void systemJpeg() throws Exception {
    render("MJPEG", false);
  }

  @Test
  public void softwareAvc() throws Exception {
    render("H264", true);
  }

  @Test
  public void softwareHevc() throws Exception {
    render("H265", true);
  }

  @Test
  public void softwareJpeg() throws Exception {
    render("MJPEG", true);
  }

  private void render(String format, boolean software) throws Exception {
    ByteArrayOutputStream data = new ByteArrayOutputStream();
    try (InputStream in =
        InstrumentationRegistry.getInstrumentation()
            .getTargetContext()
            .getAssets()
            .open("input." + format)) {
      byte[] block = new byte[4096];
      for (int n; (n = in.read(block)) != -1; ) data.write(block, 0, n);
    }
    try (ActivityScenario<PlayerActivity> scenario =
        ActivityScenario.launch(PlayerActivity.class)) {
      AtomicReference<Surface> target = new AtomicReference<>();
      for (int i = 0; i < 100 && target.get() == null; i++) {
        scenario.onActivity(
            a -> {
              Surface s = a.video.getHolder().getSurface();
              if (s.isValid()) target.set(s);
            });
        Thread.sleep(30);
      }
      Surface surface = target.get();
      assertNotNull(surface);
      AtomicReference<Exception> failure = new AtomicReference<>();
      AtomicReference<String> detected = new AtomicReference<>();
      CountDownLatch stopped = new CountDownLatch(1);
      RtpPlayer.Listener listener =
          new RtpPlayer.Listener() {
            public void onInfo(RtpPlayer.Info event, String detail) {
              if (event == RtpPlayer.Info.DETECTED) detected.set(detail);
              if (event == RtpPlayer.Info.STOPPED) stopped.countDown();
            }

            public void onError(Exception e) {
              failure.compareAndSet(null, e);
            }
          };
      try (RtpPlayer player =
          software
              ? new RtpPlayer(c -> new FfmpegDecoder(c, surface), listener)
              : new RtpPlayer(surface, 320, 240, listener)) {
        AutoRtp.Sender sender = new AutoRtp.Sender();
        player.play();
        for (int i = 0; i < 12 && failure.get() == null; i++) {
          List<byte[]> packets = sender.encode(data.toByteArray(), 3000 * i);
          Collections.reverse(packets);
          for (byte[] p : packets) assertTrue(player.offer(p));
          Thread.sleep(80);
        }
        if (failure.get() != null) throw failure.get();
        assertEquals(format, detected.get());
        boolean visible = false;
        for (int attempt = 0; attempt < 25 && !visible; attempt++) {
          Bitmap copy = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888);
          BlockingQueue<Integer> result = new LinkedBlockingQueue<>();
          PixelCopy.request(surface, copy, result::offer, new Handler(Looper.getMainLooper()));
          if (Integer.valueOf(PixelCopy.SUCCESS).equals(result.poll(2, TimeUnit.SECONDS))) {
            int min = 255, max = 0;
            for (int x = 0; x < 64; x++)
              for (int y = 0; y < 48; y++) {
                int value = copy.getPixel(x, y) & 255;
                min = Math.min(min, value);
                max = Math.max(max, value);
              }
            visible = max - min > 20;
          }
          Thread.sleep(100);
        }
        assertTrue("No image on Surface", visible);
        player.stop();
        assertFalse(player.isPlaying());
        assertTrue(stopped.await(2, TimeUnit.SECONDS));
        if (failure.get() != null) throw failure.get();
      }
    }
  }
}
