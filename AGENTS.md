# Android development repository authority

This file applies to all AI coding assistants and automation operating in this repository.

## Canonical source
- The **only current Android development source of truth** is `jagaimoUK/PokemonIVReader-public-ci`, development branch `main`.
- Before planning, editing, testing or pushing code, verify the full repository owner/name and the current branch. For a local checkout, run `bash tools/assert_canonical_repo.sh`. For GitHub tools, pass `repository_full_name: "jagaimoUK/PokemonIVReader-public-ci"` explicitly.
- Do not infer repository authority from the project name, previous conversation, a local folder name, or a PR number.
- `jagaimoUK/PokemonIVReader` is the historical PRIVATE Android source and signed-release backup. `jagaimoUK/PokemonIVReader-public` is the historical PRIVATE publication staging repo. Do not create or merge Android feature PRs in those repos by default.
- `jagaimoUK/pokemoniv` is a different Web application repository. Only work on it for explicitly requested Web work.
- Never bulk-merge or cherry-pick old PRs/branches: the Public initial commit already includes most current code, and unrelated old commits can reintroduce excluded assets or obsolete functionality. Compare actual features and port only demonstrated gaps to this repository. Track decisions in `MIGRATION_STATUS.md`.

- 作業開始時は対象SHAと最新版のルールを区別し、リモート `main:AGENTS.md` と対象ブランチの追加制約を確認する。

## 最新情報・成果物・承認の確認（両アプリ共通）

- **変わり得る情報は回答時に正本を再取得**：進捗・稼働版・担当・共有状況・成果物・承認状況など、他のAIや本人が更新できる情報については、その回答に必要な範囲を最新の正本から取得する。作業場所・担当・再開地点はNotionの既存タスクDB、技術進捗・コード・CIはGitHubや対象実行環境、成果物・共有状況は実際の保存先と共有先、承認は本人の最新の明示指示・確認可能な承認記録と現行規則を根拠とする。過去の取得結果やチャットの記憶を現在値とみなさず、再確認を求められたら必ず再取得する。
- **確認した段階だけを報告**：成果物の作成、作成報告、共有手続き、共有先に成果物本体が存在すること、対象者が閲覧できること、実表示・動作確認は別の状態。報告やリンクだけで本体の存在・閲覧・動作を証明したとみなさない。必要に応じて対象版・確認時刻・確認先・未確認範囲を示し、取得できない場合は「未確認」と記載する。取得失敗・権限不足・検索で見つからないことを、存在しない証拠と混同しない。
- 確認は回答・作業判断に必要な対象と時点に限る。同じ時点・範囲の有効な取得結果は再利用し、変更のない固定資料や無関係な機能の再確認、短間隔ポーリング、承認の取り直しを増やさない。再確認の明示依頼や新しい更新情報があれば該当正本を取り直す。確認不能でも安全な独立作業は続け、未確認事項を根拠に危険な操作をしない。既存の禁止・個別の承認条件・旧Railwayの定例確認省略は維持する。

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
- 操作時の有効な取得済み情報は再利用する。二次的情報の欠落だけで正常な処理を停止させない。AIの回答に必要な現在値の再取得は「最新情報・成果物・承認の確認」に従う。
- 相談時は、①確認内容、②防ぐ問題、③実際に発生した問題か理論上のリスクか、④速度・操作性への影響、⑤省略の具体的リスク、⑥廃止・簡略化・既存情報の再利用などの代替案、⑦推奨案と根拠を説明する。未測定の時間・頻度は断定しない。
- 重要な判断は一問ずつ、関連する軽微な判断はまとめてよい。前提が変わらない限り承認済み仕様の再承認を求めず、廃止済みのチェックを別名・別処理で復活させない。選択肢ごとに精度・速度・使用量節約の3軸で推奨モデル、思考量、実行環境を明記する。
- 作業対象の未承認チェックは必要性と影響範囲を調査し、維持・簡略化・廃止を相談して決める。理由を確認せず削除せず、無関係な機能を毎回網羅調査しない。
- 秘密情報の漏洩、データ消失、不可逆操作を防ぐ必須対策は例外とし、必要性と影響を説明する。開発時の単体・回帰テスト、静的検査は承認対象外。
- 共通ルールは各リポジトリの main:AGENTS.md、承認済みチェックの具体条件は機能別仕様書を正本とし、作業開始時に最新版を確認する。

## 開発AIへの次回指示・引き継ぎ

- 「次にCodexへ送る指示」や他の開発AIへの指示は、原則として一つの文章をコピーするだけで開始できる形式とし、コピーする範囲を明示する。
- AGENTS.mdへの追加、仕様書の作成、確定仕様、実装条件、検証条件はその文章に含めるか、取得可能な正本URLとGit参照を明記する。追加でコピーが必要なら、その旨と対象を明示する。
- **UI変更前に設計・文言の正本を実際に読む**：対象リポジトリの最新 `DESIGN.md`・`UX-WRITING.md`（配置先が異なる場合は確認済みの正本）と、Notion「UI・UX設計｜DESIGN.md・画面レビューの共通基準」および対象画面の採用済み設計を取得し、画面の意図・設計・文言・操作結果・変更しない範囲を照合する。ファイルが未整備、アクセス不可、仕様が競合する場合はその旨と未確認の範囲を示し、採用済みNotion基準等の確認できる正本を使う。未承認案を確定仕様扱いせず、重大な判断が残る場合だけ確認する。非公開の参照・画像は公開リポジトリ・PR・ログに載せない。
- **UIパターン自体を選ぶ場合の事前比較**：目的・利用場面・制約を整理し、信頼できる設計指針と関連実例を必要最小限調査して複数案の利点・欠点・採用理由を比較する。採用済み仕様の微調整に一律の再調査は要求しない。任意のヘルプが通常作業を妨げず、重要操作を発見・実行できる通常の入口があるかを実画面で確認する。表示・文言の具体基準は上記の設計・UX文言の正本へ置き、未承認案を実装条件にしない。
- **モックアップの品質改善は意図の具体化と反復を優先**：目的・利用者・操作順・期待結果・変更対象と保持範囲を明確にし、現行案と採用済み案を比較する。具体的な指摘 → 限定修正（採用済みの良い点を保持） → 実際の表示・必要な操作の再確認を繰り返す。重要な参考事例は本人の意図と照合し、既存モックや受入条件を活用する。モデル変更だけに頼らず、設計に共通化できる指摘を既存の共通設計基準・UXライティング・受入条件へ反映し、適切なモデル選定は維持する。
- UI開発の指示には採用モック本体への閲覧可能な参照を含め、担当AIの閲覧可否を確認する。実装後は採用モックと実装画面を照合し、受入条件の結果を記録する。
- **モックアップ共有を毎回実施**：新規提示・改訂ごとに、本人の追加指示を待たず該当する既存Notion設計・引継ぎページへ同じ版のモック本体を共有する。画面ID・版・採否・変更点を記録し旧版を保持する。操作可能なモックは自己完結HTML等の原本を添付し、静止画モックは画像を添付する。直接添付できない場合は既に承認された非公開共有先に原本を保存し、Notionに閲覧可能なリンクを記載する。文章や静止画だけで操作可能な原本の共有を済ませない。
- **共有確認と終了報告**：保存後にNotionを再取得して版と添付・リンクの存在を確認し、原本を再取得できる場合は内容を照合する。担当AIの閲覧可否、実表示・実操作の確認範囲を区別する。毎回の提示時にNotionの共有先リンクと共有結果（添付済み／代替共有済み／未共有、再取得確認済み／未確認）を報告する。接続・権限・容量等で共有できない場合は原本を保全し、原因と再開手順を記録する。共有失敗で安全なレビューを止めず、成功扱いもしない。非公開情報の公開や共有権限の無断変更は禁止。
- **保存済みモックの再提示**：対象画面・版の原本を先に再取得し、本人が指定した表示方式（埋込み等）で利用可能な原本を提示する。提示物の完結・原本との一致・実表示・主要操作を別々に確認する。指定方式に対応できない、または簡易再現を用いる場合は、原本と同一のものと称さず、差分・未対応操作・未確認範囲を明示して原本を保持する。
- ユーザーの操作と開発AIの担当作業を区別する。別のAIや新規チャットに過去の会話が自動で渡ると仮定しない。

個体検索・名前入力・タグ自動化の開発前には [個体自動操作の照合仕様](docs/automation-check-policy.md) の最新版を必ず読む。

## 開発指示書の共有保管と進行中リンク管理ルール（2026-12-02 追加）

- 複数工程・複数セッション・複数リポジトリにまたがる開発指示書を作成または受領した場合は、チャット履歴だけに留めず、**必ず GitHub の共有可能な場所（原則 `docs/` 配下）へ配置し、`main:AGENTS.md` にリンクを記載する**（Antigravity / Codex 等の別セッションからも確実に参照できるようにするため）。
- 対象の開発が完了したと判断した時は、**必ずユーザーに確認したうえで `AGENTS.md` から該当リンクを外す**（指示書ファイル自体は履歴として残す）。

### 進行中の開発指示書（Web 側正本参照）

- **ミミッキュ「ばけのかわ」統合改善（全6工程：Phase 1〜6）**
  - 指示書正本（Web）：https://github.com/jagaimoUK/pokemoniv/blob/main/docs/mimikyu-disguise-integration-spec.md
  - 進行状況・関連ブランチの正本：https://github.com/jagaimoUK/pokemoniv/blob/main/AGENTS.md
  - 読み取りアプリ連携要件は同指示書 第9章 を参照し、Web 側の変更だけで既存契約を満たせる場合は不要な Android 改修を行わない。

- **読み取りアプリのBOX CP未認識・部分再収集**
  - [承認済み開発指示・機能別仕様](docs/automation-check-policy.md#box-cp未認識部分再収集)
  - 読み取りアプリのBOX CP収集・個体値読み取りを変更するときは、この節と担当PRの最新引き継ぎを確認する。

## AI間の作業場所・再開地点の共有（2026-12-02）

厳選アプリと読み取りアプリ、ChatGPT・Codex・Antigravityに共通して適用する。Notionの既存「ポケモンアプリプロジェクト管理所」内のタスクデータベースを作業場所の正本とし、別の作業管理DBを新設しない。

- 作業開始・再開・中断・他のAI/チャットへの移動・工程終了時に、接続済みのNotionで管理所を検索し、機能・対象PR・親子関係から該当する既存タスクを特定する。複数候補がある場合は勝手に別タスクを更新しない。作業ごとに同じ行を更新し、無関係な行や既存ステータス・優先度・「今やる」・親子関係を変更しない。
- 更新するプロパティは「現在のAI」（ChatGPT / Codex / Antigravity / 未確認）、「現在のチャット名」、「現在のチャットURL」、「再開地点」、「作業場所確認日」。再開地点には次の具体的な1作業と必要なPR引き継ぎへの参照を記録する。確認日は実際に場所を確認した時点とする。
- チャット名・URLは実際に取得・確認できたものだけを記録する。取得できない場合は未確認と明記し、URL欄は空欄とする。ローカル環境などでURLがない場合は確認済みのセッションID、実行環境、検索語を再開地点または履歴に記録する。古いチャットのURLを新しいチャットのURLとして残さない。アプリのチャット名を変更できる機能がなければ改名したと報告しない。
- 作業場所が変わるときは、上書き前の場所をタスク本文の「作業場所・引き継ぎ履歴」に追記する。日付・AI・確認済みのチャット名/URL（またはセッションID）・重要な決定/検証・再開の手掛かりのみを記録し、全会話を転記しない。移動予定や推奨AIと実際の移動を区別する。並行作業は別の既存サブタスク等で区別し、他の担当の現在地を勝手に上書きしない。
- Notionの作業場所は技術進捗の正本ではない。GitHub PRの既存 `[AI-HANDOFF v1]`・`[PROJECT-STATUS v1]` を維持し、最新コード・HEAD・テスト結果と照合する。
- Notionの接続・権限・対象DBが利用できない場合は、記録未実施と理由を報告し、ユーザーが転記できる最小限の情報をチャットに示す。安全な開発を不必要に停止させず、Notion更新のための短間隔ポーリングや重複更新を行わない。
- 各AI環境でNotionへの認可と本ルールの読み込みが必要。公開リポジトリ、PRコメント、公開ログにNotionの非公開ページ/チャットURL、セッションID、認証情報、実ユーザーデータを記載しない。Notion接続は承認済みの方法を使用し、接続の追加・認証情報の変更・共有公開を無断で行わない。ChatGPT接続PvPoke MCPの使用禁止は維持する。

## 旧Railway連携の再確認省略（2026-12-02）

- ユーザーは旧RailwayのGitHub連携を解除済みと報告し、今後の再確認は不要と明示した。旧Railwayに関する定例確認・プラグイン接続要求・解除確認待ちを省略する（上記の旧Railway再確認に関するルールに優先）。ただし、新たな連携再開を示す具体的な情報が出た場合は報告する。本番デプロイの承認・現行環境の安全確認・データ保護は維持する。
