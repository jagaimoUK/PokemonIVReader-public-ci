# Legacy Android development reconciliation (2026-11-19)

**Canonical new Android repository:** `jagaimoUK/PokemonIVReader-public-ci`, branch `main`.

The public project began with one independent root commit copied from the private Android source around `feature/evolution-prev-subprev-20261118` (`ec2095afa63e939b334bfe927881af4e95b8bcd1`), with sensitive/nonpublic assets and old Git history excluded. The public CI run `44526374659` passed all applicable jobs on its initial imported source. This is not an on-device verification or signed APK release.

## Old Private PR disposition

- **Old #27** (species-name queries and IME search preservation): ancestry of old #28; its corresponding source is included in Public snapshot. Do not re-merge.
- **Old #28** (`prev` / `subprev`, tag-protection reservations): baseline for imported Public source. Old Draft remains unmerged by design. Real-device safety and signed-upgrade checks remain.
- **Old #2–5, #7–15**: head commits are ancestors of old #28. Their source history is represented in the new snapshot; do not batch-merge.
- **Old #1** (history deletion button placement): head diverged, but the current Public MainActivity already has confirmation-based `confirmDeleteAll` and matching button. Treat as implemented unless a concrete UI gap is shown.
- **Old #6** (per-IV/CP favorite checks): diverged; compare exact current search semantics when modifying favorites/cleanup. Do not import old implementation blindly.
- **Old #16** (thumb-area button placement): diverged; assess current layout against real device needs before porting, rather than restoring an obsolete layout.
- **Old #17** (direct Web handoff and clipboard masking): diverged; current Public code has `ReaderWebTransfer.send`, `厳選アプリへ送る` and `ClipboardCopy`. Do not add obsolete `ReaderUiEnhancements` without identifying a missing requirement.
- **Old #18** (overlapping overlay UI/window screenshot): diverged; current Public code has `pauseVisualOverlay`, `captureGameScreen` and `takeScreenshotOfWindow`. Avoid re-applying old screenshot logic.
- **Old `experiment/catch-assist-20261107`**: contains three non-ancestral commits concerning older v1.5.68 search confirmation/release notes. Keep as historical until a concrete missing behavior is confirmed.
- **Old `feature/android-safe-full-backup-20261102`**: ancestor of imported development source; no full-branch merge required.

These classifications compare Git ancestry or identifiable code paths; they **do not certify full behavioral equivalence** or justify deleting old branches. Remaining old PRs stay as historical reference until explicitly closed after a per-feature review.

## Release and continuity

The old private signed APK workflow is retained for now. Public's normal CI only compiles/tests. A new manual signing workflow is proposed for Public and can publish a prerelease **only after** protected Environment secrets are configured and source/version/certificate checks pass. This is not yet a verified signed release. See `SIGNED_RELEASE_SETUP.md`. Before transferring signing, configure protected secrets/environment, verify certificate + application ID, use a higher versionCode, and test an update **without uninstalling**. Do not copy key material into Git or expose it in Actions logs.

**Rule for future work:** inspect the Public repository first; open an old PR only if needed to recover a specific missing behavior. Commit fixes to Public `main` through a PR when appropriate.


## Saved battle recording analysis

- Uses the current saved-video picker and `BattleClipActivity`. Draft #149 at `9003bab` is a separate live recording path. Its recorder, audio, queue and projection changes are outside the saved-recording implementation.
- The existing scanner proposes intervals and the exporter saves separate clips. The analysis path records decoded frame presentation times and writes selected-interval observations to the Web-compatible `battle_video_review_v2` JSON on request.

### 保存済み対戦録画の分析

読み取りアプリで「対戦録画を分析・切り出す」を開き、「保存済みの試合を開く」から別保存した試合を選ぶ。この場合はクリップ全体を初期範囲にする。元の録画や別アプリの動画は「録画を選ぶ」で開く。「ここを開始」「ここを終了」で範囲を調整する。複数試合を含む録画は「対戦区間を見つける」で候補を表示し、対象の試合を選ぶ。「選んだ範囲を分析」で、結果の場面から元の録画位置へ戻れる。動画を分けて保存するときは「保存する範囲を確認」「1試合を別保存」を使う。

選んだ範囲の分析中は「分析を一時停止」「分析を再開」を使う。停止時はデコーダを解放し、読み取り済みの観測を同じ画面のメモリに残す。再開は最後の観測より前の復号可能なフレームから読み直し、記録済みの観測を重ねない。範囲や録画を変更すると直前の分析は中止される。録画の読み取り権限を失った場合は「録画を選ぶ」から開き直す。保存は別ファイルへの書き込みで、空き容量が足りない場合も分析結果と元録画を保持する。

「厳選アプリ用の分析ファイルを保存」で作成した JSON を、厳選アプリで対象試合の「録画を振り返る」から開く。映像を開く場合は分析した元動画を選ぶ。別保存したクリップを使う場合は、そのクリップを読み取りアプリで開いて分析する。JSON は選択範囲の時刻と観測を持ち、元ファイル名・動画・音声は含まない。

アプリ内の一覧は Android 10 以降で同じアプリが `Movies/GO Clips` に保存した公開済みの動画を表示する。#149 のライブ録画もこの保存先を使う。ライブ録画機能自体の移植は今回の範囲外。

#### 合成素材での確認

```sh
./gradlew :app:testDebugUnitTest --tests '*BattleRecordingObservationsTest' --tests '*BattleClipPlanTest' --tests '*BattleClipSignalsTest'
bash tools/generate_battle_clip_fixture.sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.pokemonivreader.BattleClipExporterInstrumentationTest
```

単体テスト10件が合格。HP・ゲージの輪郭、候補が重なる箇所の不明、時刻と欠測を残す JSON、半開区間を確認した。API 37 エミュレーターの機器テスト1件が合格。合成 MP4 の1件目の観測で一時停止し、再開後の4件の PTS・フレーム番号・観測値が連続実行と一致した。HP は元素材の塗り幅 78/98 と 50/98 に対し、両側とも誤差30‰以内だった。照合用の素材 ID は元 MP4 の全バイトから計算した値と一致した。音声付きクリップを別保存し、原本のバイトが一致し、保存一覧からそのクリップを開くと全尺の開始・終了が表示された。

#### 残る確認

9:20 に近い縦画面の読取を対象にしている。先頭 PTS が非ゼロの素材と、映像の時刻を照合できない形式では、再生と既存の切り出しを使う。HP は画面上の割合で、ゲージは輪郭から読んだ表示量。技・エネルギー・ターンの復元、音声の解析、対戦区間検出の一時停止、画面を閉じた後の途中再開、Android から Web への直接起動は未対応。物理端末での実録画の精度、長い素材の速度・発熱、複数試合の区間検出や場面ジャンプの通し操作は別に確認が必要。権限拒否や容量不足は書き込み経路を点検した。障害注入は未実施。

## BOX CP partial recovery

- Public Draft PR #47 was based on an earlier main. Ported its partial BOX collection and IV-to-BOX return flow onto main after #64, with the approved bounded CP recognition and additive checkpoint fields.
- #52 already supplied the individual-operation GO-window path. Partial BOX recollection uses the current BOX frame path and dismisses its input panel before the requested frame.
- #63 and #64 supply the current BOX selection behavior. The bottom TAG indicator and selected-card detection remain in that path.
