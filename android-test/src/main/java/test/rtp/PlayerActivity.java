package test.rtp;

import android.app.*;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import rtp.*;

/** 真实设备排障入口。报告由用户通过系统文件选择器保存，不申请存储权限。 */
public final class PlayerActivity extends Activity implements SurfaceHolder.Callback {
  public SurfaceView video;
  private TextView status, stats;
  private MiracastPlayer player;
  private String pendingReport;
  private int port = 5004, jitter = 50, capacity = 512, interval = 1000;
  private boolean debug;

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
    stats = new TextView(this);
    stats.setText("播放时显示码率、丢包、缓冲和音视频状态");
    stats.setTextSize(12);
    stats.setMinLines(5);
    layout.addView(stats);
    LinearLayout controls = new LinearLayout(this);
    layout.addView(controls);
    button(controls, "设置", v -> settings());
    button(controls, "播放", v -> play());
    button(controls, "停止", v -> stop());
    button(controls, "导出", v -> export());
    setContentView(layout);
  }

  private void button(LinearLayout row, String name, View.OnClickListener listener) {
    Button b = new Button(this);
    b.setText(name);
    b.setOnClickListener(listener);
    row.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
  }

  private EditText number(LinearLayout form, String title, int value) {
    TextView label = new TextView(this);
    label.setText(title);
    form.addView(label);
    EditText field = new EditText(this);
    field.setInputType(InputType.TYPE_CLASS_NUMBER);
    field.setText(String.valueOf(value));
    form.addView(field);
    return field;
  }

  private void settings() {
    LinearLayout form = new LinearLayout(this);
    form.setOrientation(LinearLayout.VERTICAL);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(form);
    EditText p = number(form, "UDP 端口（1–65535）", port);
    EditText j = number(form, "重排等待 ms（0–5000）", jitter);
    EditText c = number(form, "队列包数（2–4096）", capacity);
    EditText t = number(form, "采样周期 ms（250–10000）", interval);
    CheckBox logs = new CheckBox(this);
    logs.setText("DEBUG 并写入 Logcat");
    logs.setChecked(debug);
    form.addView(logs);
    new AlertDialog.Builder(this)
        .setTitle("下次播放生效")
        .setView(scroll)
        .setNegativeButton("取消", null)
        .setPositiveButton(
            "保存",
            (d, w) -> {
              try {
                int np = Integer.parseInt(p.getText().toString()),
                    nj = Integer.parseInt(j.getText().toString());
                int nc = Integer.parseInt(c.getText().toString()),
                    nt = Integer.parseInt(t.getText().toString());
                if (np < 1 || np > 65535) throw new IllegalArgumentException();
                config(nj, nc, nt, logs.isChecked());
                port = np;
                jitter = nj;
                capacity = nc;
                interval = nt;
                debug = logs.isChecked();
                status.setText("下次播放 · UDP " + port + " · 重排 " + jitter + " ms");
              } catch (IllegalArgumentException e) {
                status.setText("参数超出范围，已保留原设置");
              }
            })
        .show();
  }

  private MiracastConfig config(int j, int c, int t, boolean verbose) {
    return new MiracastConfig.Builder()
        .jitterBuffer(j, c)
        .monitoring(t, Math.max(3000, t), 120)
        .logging(verbose ? MiracastConfig.Level.DEBUG : MiracastConfig.Level.INFO, verbose)
        .build();
  }

  private void play() {
    if (!video.getHolder().getSurface().isValid()) return;
    stop();
    stats.setText("等待输入");
    player =
        new MiracastPlayer(
            this,
            video.getHolder().getSurface(),
            config(jitter, capacity, interval, debug),
            new MiracastPlayer.Listener() {
              boolean failed;

              public void onInfo(MiracastPlayer.Info event, String detail) {
                if (!failed) status.setText(event + " " + detail);
              }

              public void onError(Exception error) {
                failed = true;
                status.setText("播放失败 · " + error.getClass().getSimpleName() + " · 请导出报告");
              }

              public void onStats(MiracastStats s) {
                stats.setText(
                    String.format(
                        Locale.ROOT,
                        "%s · %.0f kb/s · %.0f 包/s · 静默 %d ms%n丢 %d 乱序 %d 重复 %d 迟到 %d 溢出 %d%n抖动"
                            + " %.1f ms · 队列 %d · 缓冲 %d ms%nTS 连续错误 %d · 视频丢帧 %d · 音频欠载 %d%n%s %s",
                        s.state,
                        s.payloadKbps,
                        s.packetsPerSecond,
                        s.silenceMs,
                        s.lost,
                        s.reordered,
                        s.duplicates,
                        s.late,
                        s.overflow,
                        s.jitterMs,
                        s.queueDepth,
                        s.bufferedMs,
                        s.continuityErrors,
                        s.droppedVideoFrames,
                        s.audioUnderruns,
                        s.video,
                        s.audio));
              }
            });
    player.play(port);
  }

  private void stop() {
    if (player != null) player.stop();
  }

  private void export() {
    if (player == null) {
      status.setText("请先播放并复现问题");
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle("保存本次诊断报告")
        .setMessage("将停止播放。报告含设备型号、系统版本、解码器和运行统计，不包含音视频内容。提交前请自行检查。")
        .setNegativeButton("取消", null)
        .setPositiveButton(
            "选择文件",
            (d, w) -> {
              stop();
              pendingReport = player.exportDiagnostics();
              startActivityForResult(
                  new Intent(Intent.ACTION_CREATE_DOCUMENT)
                      .addCategory(Intent.CATEGORY_OPENABLE)
                      .setType("application/json")
                      .putExtra(Intent.EXTRA_TITLE, "miracast-diagnostics.json"),
                  1);
            })
        .show();
  }

  @Override
  protected void onActivityResult(int request, int result, Intent intent) {
    super.onActivityResult(request, result, intent);
    if (request != 1) return;
    String report = pendingReport;
    pendingReport = null;
    if (result != RESULT_OK || intent == null || intent.getData() == null) return;
    if (report == null) {
      status.setText("会话已重建，请重新采集");
      return;
    }
    Uri target = intent.getData();
    new Thread(
            () -> {
              try {
                try (OutputStream out = getContentResolver().openOutputStream(target, "wt")) {
                  if (out == null) throw new IOException();
                  out.write(report.getBytes(StandardCharsets.UTF_8));
                }
                status.post(() -> status.setText("已保存报告，提交前请检查内容"));
              } catch (IOException | RuntimeException e) {
                status.post(() -> status.setText("保存失败，请重新选择位置"));
              }
            },
            "RtpReport")
        .start();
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
