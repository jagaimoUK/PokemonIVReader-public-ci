# Android development repository authority

This file applies to all AI coding assistants and automation operating in this repository.

## 開始時の参照と利用量記録（すべてのAI・直接起動を含む）

- この規則は Dot 経由だけでなく、本人が直接開いた Codex・Claude Code・Antigravity その他のAIにも適用する。チャット間で文脈が自動継承されるとは考えない。Codex・Antigravityはroot AGENTS.md、Claudeは同じrootのCLAUDE.md（AGENTS.mdをimport）を入口とする。実際の読込は各環境で確認し、読込不能なら明示的に正本だけ参照する。
- 着手前に対象リポジトリ・ブランチ・タスクID・対象SHA・既存担当・最新承認・完了条件を照合する。現在の規則は標準ブランチ、コードの基準は対象SHA。既存監査の証跡を再利用し、作業単位で必要な資料だけ読む。問題は原因特定→修正→回帰検証→必要な独立レビューまで進める。計画・部分実装・CI開始を完了としない。
- 変更の判断はファイル数ではなく影響範囲（仕様・保存データ・互換性・公開/配布/本番・権限・不可逆性）で行う。承認済みの同一目的の修正と回帰テストは必要最小限の変更で続け、無関係な変更を分離する。個別の承認・安全条件は維持する。承認範囲外・不明・重大リスクなら、必要な判断と影響を示して実行前に承認を求める。正本と証拠で解消できない不明点は、必要な選択肢・根拠・推奨案を提示する（三択固定は不要）。
- 同一原因で2回失敗したらその経路の反復を止め、原因の根拠・別仮説・最小回帰試験を定め、必要に応じ独立レビューする。再開条件と結果を正本に記録し、承認内の独立工程は継続する。
- 認可済みNotionで対象子ページの直リンクが既知なら先に参照する。不明・不通なら[ポケモンアプリプロジェクト管理所](https://app.notion.com/p/41aefd5378b180188cb6dee4aef9fe66)を直接参照し、入口も不通なら認可済み接続が利用できる場合のみ名前検索する。機能・PR・親子関係で担当タスクを一意に特定し、親の最新状態・承認、対象の子ページ/論点、証跡の必要箇所だけ照合する。関係のない子ページや履歴を読み込まない。作業対象・工程・依頼内容が変わり、新たに該当する資料がある場合は、その資料だけ確認する。タスクを一意に特定できないときはNotion書込を保留する。本人承認済みの上記入口URLのみ本ファイルに掲載し、ほかの非公開Notion URLは公開GitHubに置かない。Notion未接続・権限不足・検索不成功なら未確認を明記し、認可済みの最小限の代替資料を利用する。依存工程だけ保留し、安全に独立して進められる作業を続ける。未承認のアクセス権追加、公開、別アカウントへの送信はしない。最新の承認・保留をPRや本人の最新指示など認可済みの別経路でも確認できない場合は、マージ・配布・本番反映などの副作用を保留し、読取・隔離合成試験等のみ進める。
- 実行の開始・終了/中断時に、既存タスクの「使用量等メモ」へ JST時刻、タスクID・実行ID、作業種別・重さ、実行AI・実モデル・思考量・Fast/Standard・環境、実行時間、取得できた公式枠の前後値（枠名/残量/単位）、トークン（取得可能な場合）と費用・追加課金有無、結果を簡潔に記録する。長時間の作業は区切りでも記録する。開始時に実行IDを付け、終了・中断は同じ実行IDの1行を更新する。並行作業では既存担当別行または実行IDを使い、他の記録を上書きしない。競合を防げない場合は私用の再開記録に保留し、重複計上せず転記する。記録できない値は「不明」、指定だけのモデルは「指定・実効未確認」。公式値が取得できない場合も実行を止めず、後で確認できる証跡のみ残す。
- 並行実行の公式残量差はアカウントの区間合計と明記し、単独実行と確認できる区間の差だけをタスクの参考値にする。丸め・反映遅延・他作業を区別し、リセットをまたぐ差は無効。個別消費の順位は同じ枠・条件で帰属が確認できた測定値のみ。Codex/Work、Dot、Claude、Gemini、API費用・クレジットは別勘定。使用量のために追加課金・認証変更・高頻度ポーリングしない。ログは非公開の既存管理所へ。接続不能時は既存の本人向け非公開引き継ぎに必要な最小メモを残し、公開PRには残高や非公開情報を書かない。
- 公式の利用量を取得できない環境は、Notionの記録と再開地点にその旨を残す。記録だけのために本人/他AIからの引き継ぎを待たない。短い作業は既存の一行ログを再利用し、定型処理の重複記録を避ける。タスク・モデル・環境を勝手に変更せず、未確認事項のために安全な独立作業を停止させない。

- Web/Android連携に必要な場合は、[Web側共通AGENTS.md](https://github.com/jagaimoUK/pokemoniv/blob/main/AGENTS.md) の対象索引から該当資料を参照する。Web mainに新索引が未導入なら、現行Web mainの対象機能の見出し・リンクを使用し、未承認のDraftを正本としない。Androidの開発正本・署名・配布規則はこのファイルを優先する。Android本ファイルも原則24,000 UTF-8バイト以下を維持し、追加は必要な資料へのリンクを優先する（文書変更時の実行例：`python -c "from pathlib import Path; n=len(Path('AGENTS.md').read_bytes()); print(n); assert n<=24000"`）。

## Canonical source
- The **only current Android development source of truth** is `jagaimoUK/PokemonIVReader-public-ci`, development branch `main`.
- Before planning, editing, testing or pushing code, verify the full repository owner/name and the current branch. For a local checkout, run `bash tools/assert_canonical_repo.sh`. For GitHub tools, pass `repository_full_name: "jagaimoUK/PokemonIVReader-public-ci"` explicitly.
- Do not infer repository authority from the project name, previous conversation, a local folder name, or a PR number.
- `jagaimoUK/PokemonIVReader` is the historical PRIVATE Android source and signed-release backup. `jagaimoUK/PokemonIVReader-public` is the historical PRIVATE publication staging repo. Do not create or merge Android feature PRs in those repos by default.
- `jagaimoUK/pokemoniv` is a different Web application repository. Only work on it for explicitly requested Web work.
- Never bulk-merge or cherry-pick old PRs/branches: the Public initial commit already includes most current code, and unrelated old commits can reintroduce excluded assets or obsolete functionality. Compare actual features and port only demonstrated gaps to this repository. Track decisions in `MIGRATION_STATUS.md`.

## Release and security gates
- Use Public GitHub Actions for debug build/unit/regression tests; do not assert a test succeeded unless its exact run passed. Avoid duplicate CI runs.
- Normal Public CI does NOT publish installable APKs. A separate manual owner-only signed APK workflow is available, but it needs explicitly configured Environment secrets, version checks and a reviewed `main` branch; never run it on PRs or feature branches. Never claim a release-signed installed app was updated without a successful signed build and device installation.
- Never commit signing keys, passwords, tokens, private data or Pokémon GO button pixel crops. Keep original Android `applicationId`, certificate-compatible signing process and installed data intact.
- Do not store actual user data in tests/logs; prefer synthetic fixtures.
- Protect history, settings, OCR/recognition learning, tags, pending work and backup/restore compatibility. Fail closed on uncertain destructive automation.
- Do **not** use the ChatGPT-connected PvPoke MCP, including indirect tool calls.
- Never alter the original Private repos, production deployments, signing secrets or repository visibility without explicit authorization.

## PR, CI, and APK release batching policy (2026-11-27)
- **Batch related small fixes into 1 PR**: Group related small fixes for the same feature/screen (2–4 items) into a single feature branch and PR, separating each fix into its own logical commit so issues can be bisected or reverted cleanly while running Public CI only once.
- **Separate unrelated changes**: Keep distinct domains (e.g., CI/workflow changes vs. app features, or Web vs. Android) in separate PRs.
- **Signed APK batching**: Merge eligible changes after exact-HEAD CI and required reviews. For APK-relevant changes, use the existing `android-signed-release.yml` on reviewed `main` after CI passes, without asking again unless the owner opted out or put release on hold. Bundle related ready fixes where practical; skip app-unrelated changes such as docs-only PRs. Verify the signing certificate, installed-app identity, version and release asset before reporting distribution. Report on-device installation separately.
- **No manual version-bump commits**: `android-signed-release.yml` auto-resolves `versionCode` / `versionName` via `github.run_number` (`ANDROID_VERSION_CODE` / `ANDROID_VERSION_NAME` env overrides in `app/build.gradle.kts`) and runs `:app:assembleRelease` + signing/certificate verification without re-running unit tests already verified by PR CI.

### 通常リリースの事前許可とAI間の引き継ぎ

- 本人が依頼した変更について、本人がその案件で「マージしない」「APK不要」「本番反映しない」「Draft維持」「後で承認する」などと指定していない限り、この規則を通常のマージ・署名APK配布・本番反映の事前許可として扱う。製品と変更範囲に当てはまる工程だけ進め、関係ないPR・古いDraft・別製品をまとめて実行しない。後続の個別指示を優先する。
- Dotなどから引き継ぐ場合は対象PR・対象コミット・許可された工程・禁止や保留の有無を共有する。この事前許可の範囲内、または本人からの案件別承認が確認できる場合は、別チャットという理由だけで本人に同じ承認を取り直さない。承認の履歴や非公開情報を公開ログに載せない。
- CI、GitHubの必須レビュー、プラットフォームや実行環境の承認は維持し、迂回しない。権限・認証情報・署名鍵・公開範囲の変更、新規課金や想定外の費用、データ削除・不可逆変更、既存の承認済み配備先以外への配備は事前許可の対象外。必要なときだけ本人に、止まった工程と必要な操作を伝える。
- Androidの配布は現行のPublicリポジトリ・既存署名ワークフローだけを使う。このリポジトリからWeb本番配備やPrivateリポジトリの変更は行わない。

## 本人が実装理由を説明できるようにする

- 目標は、AIが書いたコードでも、本人が「何を守るコードか」「なぜこの方法を選んだか」「別案をなぜ選ばなかったか」「何をテストで確認し、何が未確認か」を自分の言葉で説明し、問題点を指摘できること。
- 重要な変更の報告では、レビュー価値が最も高い1箇所を選び、差分のリンクまたはファイル名・関数名とともに、守る仕様・採用理由・比較した別案とそのトレードオフを簡潔に示す。問題が出そうな入力や状況を1つ挙げ、確認済みの結果と未検証の仮説を区別する。実際には比較していない案やテストを、比較・実施済みとして書かない。
- 本人が練習を希望したときは、模範解答を先に示さず「なぜこの書き方にしたと思う？」など、該当差分に即した問いを1つ出す。本人の言葉を尊重し、コードと食い違う点、根拠が足りない点、必要なら最小の再現テストを返す。
- 学習の回答を待って開発・検証・承認済みの配布を止めない。この補助はCI、必須レビュー、データ保護や配備の条件を置き換えない。文書だけの変更や定型修正に、追加の練習や説明を義務付けない。

## User-facing test & operation instructions (2026-11-23)
- When guiding the user through physical device tests or manual operations, **do not omit subjects or objects**: explicitly state **which app** (`厳選アプリ (Web)` / `読み取りアプリ (Android)` / `Pokémon GO`), **which screen/collapsible/input/button**, and **where/what exact label or UI change indicates pass vs. block/conflict**.
- Focus concretely on points where the user could get stuck or confuse apps/screens, rather than making every trivial step verbose.

## UX and automation check policy (2026-11-29)
- **Prioritize operational comfort over redundant checks**: When designing or modifying in-app checks and automation guards (e.g., search result verification, overlay layout, pre-tap/pre-write checks), require only the **minimum necessary verification** to proceed safely rather than exhaustive multi-signal confirmation.
- **Do not stall on secondary or occluded signals**: If primary evidence (such as card count, HP bars, or CP/IV match) is sufficient, proceed smoothly without blocking on occluded/secondary UI elements (e.g., header count covered by an overlay button). Keep destructive-action fail-closed guards (bulk transfer `#send`, `#tallest` protection, `prev` reset safety, user data/settings preservation) intact.

## Cross-app Mega and IV-selection design (documentation proposal, 2026-11-25)

- Canonical requirements and verification plan (15 user-decided questions): Web repository `docs/mega-iv-selection-cross-app-design.md`.
- After the Web documentation PR is merged, use the canonical **main** URL: https://github.com/jagaimoUK/pokemoniv/blob/main/docs/mega-iv-selection-cross-app-design.md
- Before that merge, use the verified **Draft branch** URL: https://github.com/jagaimoUK/pokemoniv/blob/docs/mega-iv-cross-app-spec-20261125/docs/mega-iv-selection-cross-app-design.md
- For IV recognition, nickname/tag automation, candidate history, Web sync, Mega CP, and relevant selection work, **read sections 2, 3, 5 and 8 of this document** and compare them with the latest code and the target PR's latest [AI-HANDOFF v1] before acting.
- The canonical design lives in the Web repository; do not copy it and create a second drifting specification in Android. This pointer does **not** change Android repository authority or weaken existing safety gates.
- Verify whether this pointer exists in Android `main:AGENTS.md` before claiming it is in force. The Web design document may be on `main` or only in Draft PR #131; fetch the actual referenced version. Do not claim it is automatically loaded by unrelated new sessions.

## 操作性を阻害するチェックの事前合意ルール

読み取りアプリと厳選アプリに共通して適用する。

- 操作を停止・遅延させるチェックを独自に追加・厳格化しない。追加撮影、再認識、再試行、待機、確認ダイアログ、追加のユーザー操作を伴うチェックは、実装前に対話で相談し、承認を得る。
- 有効な取得済み情報は再利用する。二次的情報の欠落だけで正常な処理を停止させない。
- 相談時は、①確認内容、②防ぐ問題、③実際に発生した問題か理論上のリスクか、④速度・操作性への影響、⑤省略の具体的リスク、⑥廃止・簡略化・既存情報の再利用などの代替案、⑦推奨案と根拠を説明する。未測定の時間・頻度は断定しない。
- 重要な判断は一問ずつ、関連する軽微な判断はまとめてよい。前提が変わらない限り承認済み仕様の再承認を求めず、廃止済みのチェックを別名・別処理で復活させない。選択肢ごとに精度・速度・使用量節約の3軸で推奨モデル、思考量、実行環境を明記する。
- 作業対象の未承認チェックは必要性と影響範囲を調査し、維持・簡略化・廃止を相談して決める。理由を確認せず削除せず、無関係な機能を毎回網羅調査しない。
- 秘密情報の漏洩、データ消失、不可逆操作を防ぐ必須対策は例外とし、必要性と影響を説明する。開発時の単体・回帰テスト、静的検査は承認対象外。
- 共通ルールは各リポジトリの main:AGENTS.md、承認済みチェックの具体条件は機能別仕様書を正本とし、作業開始時に最新版を確認する。

## 開発AIへの次回指示・引き継ぎ

- 「次にCodexへ送る指示」や他の開発AIへの指示は、原則として一つの文章をコピーするだけで開始できる形式とし、コピーする範囲を明示する。
- AGENTS.mdへの追加、仕様書の作成、確定仕様、実装条件、検証条件はその文章に含めるか、取得可能な正本URLとGit参照を明記する。追加でコピーが必要なら、その旨と対象を明示する。
- モックアップを用いたUI開発の指示には、開発AIが閲覧可能なモックアップの共有リンク、またはNotionに添付した画像への参照を含める。閲覧可否を確認し、実装後は完成画面と照合する。非公開情報を無断で共有しない。
- ユーザーの操作と開発AIの担当作業を区別する。別のAIや新規チャットに過去の会話が自動で渡ると仮定しない。

個体検索・名前入力・タグ自動化の開発前には [個体自動操作の照合仕様](docs/automation-check-policy.md) の最新版を必ず読む。

## 開発指示書の共有保管と進行中リンク管理ルール（2026-12-02 追加）

- 複数工程・複数セッション・複数リポジトリにまたがる開発指示書を作成または受領した場合は、チャット履歴だけに留めず、**必ず GitHub の共有可能な場所（原則 `docs/` 配下）へ配置し、`main:AGENTS.md` にリンクを記載する**（Antigravity / Codex 等の別セッションからも確実に参照できるようにするため）。
- 対象の開発が完了したと判断した時は、**必ずユーザーに確認したうえで `AGENTS.md` から該当リンクを外す**（指示書ファイル自体は履歴として残す）。

### 進行中の開発指示書（Web 側正本参照）
- **録画分析**　[保存済み録画からの分析と検証](MIGRATION_STATUS.md#saved-battle-recording-analysis)。作業版 `feat/recording-analysis-1225`。実機および独立した実動画の検証は継続中。

- **ミミッキュ「ばけのかわ」統合改善（全6工程：Phase 1〜6）**
  - 指示書正本（Web）：https://github.com/jagaimoUK/pokemoniv/blob/main/docs/mimikyu-disguise-integration-spec.md
  - 進行状況・関連ブランチの正本：https://github.com/jagaimoUK/pokemoniv/blob/main/AGENTS.md
  - 読み取りアプリ連携要件は同指示書 第9章 を参照し、Web 側の変更だけで既存契約を満たせる場合は不要な Android 改修を行わない。

- **読み取りアプリのBOX CP未認識・部分再収集**
  - [承認済み開発指示・機能別仕様](docs/automation-check-policy.md#box-cp未認識部分再収集)
  - 読み取りアプリのBOX CP収集・個体値読み取りを変更するときは、この節と担当PRの最新引き継ぎを確認する。

## AI間の作業場所・再開地点の共有（2026-12-02）

厳選アプリと読み取りアプリ、ChatGPT・Codex・Antigravityに共通して適用する。Notionの既存「ポケモンアプリプロジェクト管理所」内のタスクデータベースを作業場所の正本とし、別の作業管理DBを新設しない。

- 作業開始・再開・中断・他のAI/チャットへの移動・工程終了時に、上記のNotion参照手順で該当する既存タスクを特定する。複数候補がある場合は勝手に別タスクを更新しない。作業ごとに同じ行を更新し、無関係な行や既存ステータス・優先度・「今やる」・親子関係を変更しない。
- 更新するプロパティは「現在のAI」（ChatGPT / Codex / Antigravity / 未確認）、「現在のチャット名」、「現在のチャットURL」、「再開地点」、「作業場所確認日」。再開地点には次の具体的な1作業と必要なPR引き継ぎへの参照を記録する。確認日は実際に場所を確認した時点とする。
- チャット名・URLは実際に取得・確認できたものだけを記録する。取得できない場合は未確認と明記し、URL欄は空欄とする。ローカル環境などでURLがない場合は確認済みのセッションID、実行環境、検索語を再開地点または履歴に記録する。古いチャットのURLを新しいチャットのURLとして残さない。アプリのチャット名を変更できる機能がなければ改名したと報告しない。
- Notionは冒頭に現行仕様・再開地点・完了条件、根拠・旧案/履歴は子ページへ。共通証拠は一か所に置きリンクし、採用と未採用を区別する。詳しい型は管理所の書き方ページを参照する。
- 作業場所が変わるときは、上書き前の場所をタスク本文の「作業場所・引き継ぎ履歴」に追記する。日付・AI・確認済みのチャット名/URL（またはセッションID）・重要な決定/検証・再開の手掛かりのみを記録し、全会話を転記しない。移動予定や推奨AIと実際の移動を区別する。並行作業は別の既存サブタスク等で区別し、他の担当の現在地を勝手に上書きしない。
- Notionの作業場所は技術進捗の正本ではない。GitHub PRの既存 `[AI-HANDOFF v1]`・`[PROJECT-STATUS v1]` を維持し、最新コード・HEAD・テスト結果と照合する。
- Notionの接続・権限・対象DBが利用できない場合は、記録未実施と理由を報告し、ユーザーが転記できる最小限の情報をチャットに示す。安全な開発を不必要に停止させず、Notion更新のための短間隔ポーリングや重複更新を行わない。
- 各AI環境でNotionへの認可と本ルールの読み込みが必要。上記承認済み入口URLの本ファイルへの掲載を除き、公開リポジトリ、PRコメント、公開ログにNotionの非公開ページ/チャットURL、セッションID、認証情報、実ユーザーデータを記載しない。Notion接続は承認済みの方法を使用し、接続の追加・認証情報の変更・共有公開を無断で行わない。ChatGPT接続PvPoke MCPの使用禁止は維持する。

## 旧Railway連携の再確認省略（2026-12-02）

- ユーザーは旧RailwayのGitHub連携を解除済みと報告し、今後の再確認は不要と明示した。旧Railwayに関する定例確認・プラグイン接続要求・解除確認待ちを省略する（上記の旧Railway再確認に関するルールに優先）。ただし、新たな連携再開を示す具体的な情報が出た場合は報告する。本番デプロイの承認・現行環境の安全確認・データ保護は維持する。
