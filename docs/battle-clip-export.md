# Existing battle recording: save one match (#162, first Android slice)

Android 10 or newer: open the reading app, choose **対戦録画を切り出す**, and select a playable
recording. Preview and set **ここを開始** just before battle and **ここを終了** after the result.
**保存する範囲を確認** displays the actual copy range. **1試合を別保存** creates a new MP4 in
Movies / GO Clips. The existing recording is never opened for writing. The optional playback
button opens that newly published file. The picker and media handling do not add storage permissions,
a second screen projection, live analysis, cloud transfer, or changes to OCR/session state.

The Android extractor and MP4 muxer copy encoded video and one audio track without re-encoding.
A video must start at a sync sample, so a requested cut can widen to the preceding and following
keyframes. Both tracks retain their relative presentation timestamps on a shared offset. An absent
audio track is shown as silent. Unsupported codec/container combinations, encrypted/incomplete
samples, or writes that fail do not publish a completed result. Use the displayed actual range,
not a frame-exact trim promise. A run interrupted by a configuration change does not resume copying;
reopen the interval confirmation without discarding the chosen start and end.

Tests: JVM tests cover interval bounds and shared offsets. The Android instrumentation test uses
a wholly synthetic, 4-second H.264/AAC test fixture. It checks a 1.1–2.8 s input range spanning two
one-second GOPs, playback-track metadata and the byte-for-byte original. The fixture uses ffmpeg
testsrc2 (64×96, 10fps, 4 s), sine (600Hz, 48kHz), intra cadence 10, no B frames; no real captures.
The normal public CI JVM run is not a device playback check.

Not yet implemented: automatic start/end detection, live pre-roll capture, and the A/B device
battery, heat, frame-loss and capture/OCR coexistence comparison. This slice is selectable manual
export, not verification of automatic battle boundaries.
