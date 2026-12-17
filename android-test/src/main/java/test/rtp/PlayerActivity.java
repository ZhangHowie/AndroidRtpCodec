package test.rtp;

import android.app.Activity;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import rtp.MiracastPlayer;

public final class PlayerActivity extends Activity implements SurfaceHolder.Callback {
  public SurfaceView video;
  private TextView status;
  private MiracastPlayer player;

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    LinearLayout layout = new LinearLayout(this);
    layout.setOrientation(LinearLayout.VERTICAL);
    video = new SurfaceView(this);
    video.getHolder().addCallback(this);
    layout.addView(video, new LinearLayout.LayoutParams(-1, 0, 1));
    status = new TextView(this);
    status.setText("Miracast · RTP/MP2T · UDP 5004");
    layout.addView(status);
    Button start = new Button(this);
    start.setText("播放 UDP 5004");
    start.setOnClickListener(v -> play());
    layout.addView(start);
    Button stop = new Button(this);
    stop.setText("停止");
    stop.setOnClickListener(v -> stop());
    layout.addView(stop);
    setContentView(layout);
  }

  private void play() {
    if (!video.getHolder().getSurface().isValid()) return;
    stop();
    player =
        new MiracastPlayer(
            this,
            video.getHolder().getSurface(),
            new MiracastPlayer.Listener() {
              public void onInfo(MiracastPlayer.Info event, String detail) {
                status.post(() -> status.setText(event + " " + detail));
              }

              public void onError(Exception error) {
                status.post(() -> status.setText(error.toString()));
              }
            });
    player.play(5004);
  }

  private void stop() {
    if (player != null) player.stop();
    player = null;
  }

  @Override
  protected void onPause() {
    stop();
    super.onPause();
  }

  public void surfaceDestroyed(SurfaceHolder h) {
    stop();
  }

  public void surfaceCreated(SurfaceHolder h) {}

  public void surfaceChanged(SurfaceHolder h, int format, int w, int height) {}
}
