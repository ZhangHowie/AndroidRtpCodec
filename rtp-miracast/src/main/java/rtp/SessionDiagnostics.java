package rtp;

import static rtp.MiracastConfig.Level.*;

import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import java.util.*;
import org.json.*;

/** 仅由 Android 主线程维护。报告采用字段白名单，不复制异常消息、URI、SSRC、端口或码流。 */
final class SessionDiagnostics {
  final long start = SystemClock.elapsedRealtime();
  final MiracastConfig config;
  final TsJitterBuffer queue;
  final String input;
  final ArrayDeque<String> events = new ArrayDeque<>();
  final ArrayDeque<MiracastStats> samples = new ArrayDeque<>();
  long previous = start,
      bytes,
      packets,
      firstVideo = -1,
      firstAudio = -1,
      drops,
      underruns,
      rebuffers;
  String video = "",
      audio = "",
      videoDecoder = "",
      audioDecoder = "",
      state = "STARTING",
      error = "";
  boolean silent, ready, noTracks;

  SessionDiagnostics(MiracastConfig config, TsSource source) {
    this.config = config;
    queue = source.queue;
    input = source.port == 0 ? "push" : "udp";
    event(INFO, "START " + input);
  }

  void event(MiracastConfig.Level level, String detail) {
    if (config.logLevel.ordinal() < level.ordinal()) return;
    String line = "+" + (SystemClock.elapsedRealtime() - start) + "ms " + level + " " + detail;
    if (events.size() == config.historySize) events.removeFirst();
    events.addLast(line);
    if (config.logcat)
      Log.println(
          level == ERROR
              ? Log.ERROR
              : level == WARN ? Log.WARN : level == INFO ? Log.INFO : Log.DEBUG,
          "RtpMiracast",
          line);
  }

  void playbackState(int value) {
    if (value == Player.STATE_BUFFERING && ready) rebuffers++;
    if (value == Player.STATE_READY) ready = true;
    state =
        value == Player.STATE_BUFFERING
            ? "BUFFERING"
            : value == Player.STATE_READY
                ? "READY"
                : value == Player.STATE_ENDED ? "ENDED" : "IDLE";
    event(INFO, state);
  }

  void track(Format f) {
    String mime = f.sampleMimeType;
    if (mime == null) return;
    if (mime.startsWith("video/")) video = mime + " " + f.width + "x" + f.height;
    if (mime.startsWith("audio/"))
      audio = mime + " " + f.sampleRate + "Hz " + f.channelCount + "ch";
  }

  void failed(PlaybackException e) {
    error = e.getErrorCodeName();
    Throwable cause = e.getCause();
    if (cause != null) error += " " + cause.getClass().getSimpleName();
    event(ERROR, error);
  }

  MiracastStats sample(ExoPlayer player) {
    TsJitterBuffer.Stats transport = queue.stats();
    long now = SystemClock.elapsedRealtime();
    MiracastStats s = new MiracastStats(this, transport, now, player.getTotalBufferedDuration());
    MiracastStats last = samples.peekLast();
    if (config.silenceMs > 0 && !state.equals("STOPPED")) {
      boolean idle = s.silenceMs >= config.silenceMs;
      if (idle != silent) event(idle ? WARN : INFO, idle ? "NO_VALID_RTP" : "RTP_RESUMED");
      silent = idle;
      boolean waiting =
          !idle
              && s.firstPacketMs >= 0
              && s.elapsedMs - s.firstPacketMs >= config.silenceMs
              && video.isEmpty()
              && audio.isEmpty();
      if (waiting && !noTracks) event(WARN, "NO_SELECTED_TRACKS");
      noTracks = waiting;
    }
    if (s.lost + s.continuityErrors + s.transportErrors + s.overflow + s.invalid
        > (last == null
            ? 0
            : last.lost
                + last.continuityErrors
                + last.transportErrors
                + last.overflow
                + last.invalid))
      event(
          WARN,
          "TRANSPORT lost="
              + s.lost
              + " cc="
              + s.continuityErrors
              + " tei="
              + s.transportErrors
              + " full="
              + s.overflow
              + " invalid="
              + s.invalid);
    if (s.droppedVideoFrames + s.audioUnderruns
        > (last == null ? 0 : last.droppedVideoFrames + last.audioUnderruns))
      event(WARN, "OUTPUT drops=" + s.droppedVideoFrames + " underruns=" + s.audioUnderruns);
    event(
        DEBUG,
        "kbps=" + (long) s.payloadKbps + " queue=" + s.queueDepth + " bufferedMs=" + s.bufferedMs);
    previous = now;
    bytes = s.payloadBytes;
    packets = s.accepted;
    if (samples.size() == config.historySize) samples.removeFirst();
    samples.addLast(s);
    return s;
  }

  // 显式字段名保证 R8 混淆后导出格式稳定。只在应用主动导出时生成 JSON。
  String report() {
    try {
      JSONObject cfg =
          new JSONObject()
              .put("jitterMs", config.jitterMs)
              .put("capacity", config.capacity)
              .put("minBufferMs", config.minBufferMs)
              .put("maxBufferMs", config.maxBufferMs)
              .put("startBufferMs", config.startBufferMs)
              .put("resumeBufferMs", config.resumeBufferMs)
              .put("intervalMs", config.intervalMs)
              .put("silenceMs", config.silenceMs)
              .put("historySize", config.historySize)
              .put("level", config.logLevel.name())
              .put("logcat", config.logcat);
      JSONArray history = new JSONArray();
      for (MiracastStats s : samples) {
        history.put(
            new JSONObject()
                .put("elapsedMs", s.elapsedMs)
                .put("intervalMs", s.intervalMs)
                .put("state", s.state)
                .put("received", s.received)
                .put("accepted", s.accepted)
                .put("pt", s.pt)
                .put("payloadBytes", s.payloadBytes)
                .put("payloadKbps", s.payloadKbps)
                .put("packetsPerSecond", s.packetsPerSecond)
                .put("lost", s.lost)
                .put("reordered", s.reordered)
                .put("duplicates", s.duplicates)
                .put("late", s.late)
                .put("overflow", s.overflow)
                .put("invalid", s.invalid)
                .put("foreign", s.foreign)
                .put("jitterMs", s.jitterMs)
                .put("queueDepth", s.queueDepth)
                .put("queuePeak", s.queuePeak)
                .put("tsPackets", s.tsPackets)
                .put("ccErrors", s.continuityErrors)
                .put("tei", s.transportErrors)
                .put("silenceMs", s.silenceMs)
                .put("bufferedMs", s.bufferedMs)
                .put("rebuffers", s.rebuffers)
                .put("videoDrops", s.droppedVideoFrames)
                .put("audioUnderruns", s.audioUnderruns));
      }
      return new JSONObject()
          .put("schema", 1)
          .put("version", io.github.zhanghowie.rtpmiracast.BuildConfig.LIB_VERSION)
          .put("sdk", Build.VERSION.SDK_INT)
          .put("model", Build.MODEL)
          .put("manufacturer", Build.MANUFACTURER)
          .put("abi", Build.SUPPORTED_ABIS[0])
          .put("input", input)
          .put("config", cfg)
          .put("video", video)
          .put("audio", audio)
          .put("videoDecoder", videoDecoder)
          .put("audioDecoder", audioDecoder)
          .put("firstVideoMs", firstVideo)
          .put("firstAudioMs", firstAudio)
          .put("firstPacketMs", samples.isEmpty() ? -1 : samples.getLast().firstPacketMs)
          .put("error", error)
          .put("events", new JSONArray(events))
          .put("samples", history)
          .toString(2);
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
  }
}
