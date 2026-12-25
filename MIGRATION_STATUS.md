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

「分析を一時停止」でデコーダを解放し、確定した連続区間の観測と読み取り専用の入力を保持する。画面を離れた後も「分析を再開」で続ける。「分析を中止」または完了後に録画や範囲を変更できる。変更すると古い結果を破棄する。回転時は ViewModel に結果と保存待ちを保持する。画面終了・プロセス終了後は再分析が必要。権限が切れたときは「録画を選ぶ」から開き直す。

「厳選アプリ用の分析ファイルを保存」で端末内のフォルダを選ぶ。Android 標準のローカルストレージで、新規ファイルの識別と名前変更ができる場合のみ対応する。元動画と異なる空の一時ファイルを作成し、書き込み・同期・全バイト照合後に固有名の JSON に変更する。中止・失敗時は同一性を確認できる未完ファイルだけを削除する。強制終了や権限失効で削除できなかった場合は保存先の `*.pending.json` を確認する。厳選アプリで対象試合の「録画を振り返る」から完成した JSON を開き、映像は分析に使った録画を選ぶ。JSON に元ファイル名・動画・音声は含まない。

アプリ内の一覧は Android 10 以降で同じアプリが `Movies/GO Clips` に保存した公開済みの動画を表示する。#149 のライブ録画もこの保存先を使う。ライブ録画機能自体の移植は今回の範囲外。

#### 合成素材での確認

```sh
./gradlew :app:testDebugUnitTest --tests '*BattleRecording*' --tests '*BattleClip*' --tests '*BattleHud*' --tests '*BattleReviewExport*'
bash tools/generate_battle_clip_fixture.sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.pokemonivreader.BattleClipExporterInstrumentationTest
```

旧版 `02a0d64` での記録は単体10件合格。HP・ゲージの輪郭、候補が重なる箇所の不明、時刻と欠測を残す JSON、半開区間を確認した。API 37 エミュレーターの機器テスト1件が合格。合成 MP4 の1件目の観測で一時停止し、再開後の4件の PTS・フレーム番号・観測値が連続実行と一致した。HP は元素材の塗り幅 78/98 と 50/98 に対し、両側とも誤差30‰以内だった。照合用の素材 ID は元 MP4 の全バイトから計算した値と一致した。音声付きクリップを別保存し、原本のバイトが一致し、保存一覧からそのクリップを開くと全尺の開始・終了が表示された。

#### レビュー修正と検証範囲

- 修正前の合成例で空の HP 枠を不明と判定し、赤い残像を含む 50% を 69.4% と判定した。同じ例を含む修正後の単体22件とデバッグ用アプリ・機器試験のビルドが合格。短い書き込み、書き込み停止、容量不足相当の例外、チャンク間の取消を単体で検証した。
- 対応範囲は縦横を回転補正した幅÷高さ 0.418〜0.482、20分・18万フレーム・4 GiB 以内の端末内のシーク可能な録画。プレビュー表示用の比率補正は分析に使わない。映像先頭 PTS を基準とし、v2 の clock[2] にその値、points に元 PTS と選択開始からの相対 µs を残す。B フレームは表示順に索引を作り、復号した対象 PTS が揃う場合に対応。負・重複時刻、非ゼロの映像開始より音声が早い場合、照合不能な編集や欠落は安全のため分析を保留する。
- Web #399 `eb5256f` の JS と Python の入力検証に、非ゼロ開始の合成 JSON（4・2400・4096点）を通した。元時刻を 1 µs ずらした例は拒否された。最大 24 万文字。重要場面は最初・最後と、750 ms 以内で 10 ポイント以上変わった HP 候補の先頭10件。欠測をまたいだ変化を作らない。
- HP は枠と連続する塗り幅、ゲージは片側以上の HP 枠と読み取り値がある場合に、独立した輪郭と内部の水平境界から推定する。単色だけでは 0% と 100% を区別できないため不明とする。中央に1個なら第1欄。重なる候補や読めない項目は不明。単一色の被弾残像、装飾、遮蔽、端末ごとの色差は誤検出し得る。技・エネルギー・ターンの確定や音声解析は行わない。
- 機器試験には同じ URI の拒否・回転・保存待ち・取消・原本一致の検査を追加した。実機での保存先権限失効・容量不足・長時間負荷・発熱・音声同期と、独立30試合の6項目各95%は未判定。不明を分母に残し、調整素材・人の注記を自動認識の独立採点から除外する。

#### 再レビュー後の回帰確認

- 画面停止または Surface 破棄でプレビューの参照・再生状態を破棄し、復帰時は新しい画面部品の準備完了後に操作を許可する。Robolectric で同じ Activity の停止・再開、解放後の遅れた準備完了、Surface 単独の破棄、シーク中の状態例外を確認。回転時の保存待ちとは別に、同一 Activity の保存待ち・停止・復帰・取消を機器試験に追加した。
- PTS は投入した順序と照合し、一度受信した時刻の再出力を拒否する。対象の最後の表示時刻までに必要な復号順の入力を渡したら EOS を送り、出力を最後まで照合する。保存後の再読込も短い転送を繰り返し、途中 EOF・内容不一致は公開しない。
- 合成例で、旧版が赤の濃淡を合算して 13.3% とした箇所、HP 表示のない円を 39.3% とした箇所、灰色の円を 0%・100% とした箇所を不明に変更。ゲージの縦半径と下端からの距離は表示幅を基準に補正する。均一な赤の残像や PvE 画面との区別、異なる画面比での実精度は未確認。
- 上記コマンドの単体30件が合格し、デバッグ版と機器試験をビルドした。機器試験は未実行。安定稼働する Android 10 以上の試験端末で、読み取りアプリ「厳選アプリ用の分析ファイルを保存」から標準の端末内フォルダを開き、取消後の再生・シーク、別アプリからの復帰、保存後の再読込を要確認。容量不足・権限失効では成功を表示せず、原動画と既存ファイルの内容が変わらないことを確認する。

## BOX CP partial recovery

- Public Draft PR #47 was based on an earlier main. Ported its partial BOX collection and IV-to-BOX return flow onto main after #64, with the approved bounded CP recognition and additive checkpoint fields.
- #52 already supplied the individual-operation GO-window path. Partial BOX recollection uses the current BOX frame path and dismisses its input panel before the requested frame.
- #63 and #64 supply the current BOX selection behavior. The bottom TAG indicator and selected-card detection remain in that path.
