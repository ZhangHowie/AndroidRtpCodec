package rtp;

/** 一次采样的不可变副本。累计值按播放会话重置；未知时间和未识别 PT 用 -1。 */
public final class MiracastStats {
  public final long elapsedMs, intervalMs, firstPacketMs, firstVideoMs, firstAudioMs, silenceMs;
  public final long received,
      accepted,
      lost,
      duplicates,
      late,
      invalid,
      foreign,
      overflow,
      reordered;
  public final long tsPackets, continuityErrors, transportErrors, payloadBytes;
  public final int pt, queueDepth, queuePeak;
  public final double jitterMs, payloadKbps, packetsPerSecond;
  public final long bufferedMs, droppedVideoFrames, audioUnderruns, rebuffers;
  public final String state, video, audio, videoDecoder, audioDecoder;

  MiracastStats(SessionDiagnostics d, TsJitterBuffer.Stats t, long now, long buffered) {
    elapsedMs = now - d.start;
    intervalMs = now - d.previous;
    firstPacketMs = t.firstArrival < 0 ? -1 : t.firstArrival - d.start;
    firstVideoMs = d.firstVideo;
    firstAudioMs = d.firstAudio;
    silenceMs = now - (t.lastArrival < 0 ? d.start : t.lastArrival);
    received = t.received;
    accepted = t.accepted;
    lost = t.lost;
    duplicates = t.duplicates;
    late = t.late;
    invalid = t.invalid;
    foreign = t.foreign;
    overflow = t.overflow;
    reordered = t.reordered;
    tsPackets = t.tsPackets;
    continuityErrors = t.continuityErrors;
    transportErrors = t.transportErrors;
    pt = t.pt;
    queueDepth = t.depth;
    queuePeak = t.peak;
    jitterMs = t.jitterMs;
    payloadBytes = t.payloadBytes;
    // 仅统计入队成功的 TS 载荷，按实际采样间隔计算十进制 kb/s。
    payloadKbps = intervalMs > 0 ? (payloadBytes - d.bytes) * 8.0 / intervalMs : 0;
    packetsPerSecond = intervalMs > 0 ? (accepted - d.packets) * 1000.0 / intervalMs : 0;
    bufferedMs = buffered;
    droppedVideoFrames = d.drops;
    audioUnderruns = d.underruns;
    rebuffers = d.rebuffers;
    state = d.state;
    video = d.video;
    audio = d.audio;
    videoDecoder = d.videoDecoder;
    audioDecoder = d.audioDecoder;
  }
}
