# 読み取り診断ログの自動送信（タスク188）

正本は利用者の ChatGPT Wiki「エラーログ管理」。この文書は公開可能な実装契約と試験手順であり、非公開の台帳や実ログのURLは置かない。

## 1. 境界と既定値

Androidの失敗イベント → 機密情報を含まない構造化データ → Android内の永続送信待ち → 認証付きHTTPS受信 → Cloud Logging → 認可済みの読取専用取得 → Notion障害台帳。

- 自動送信は初期状態で無効。読み取りアプリの「診断ログの自動送信」で、管理者が用意したCloud RunのHTTPSオリジンと端末ごとに別発行の256-bit書込専用トークンを登録して初めて有効化する。オリジンの自動発見、非HTTPS、リダイレクト、他プロジェクトや既存連携トークンの自動流用は行わない。
- トークンはAPKに入れない。Android KeystoreのAES-GCMで暗号化し、バックアップ対象外に保管する。受信側にはSHA-256ダイジェストと端末の任意の短い識別子だけを登録する。ユーザー本人のメールや端末IDを識別子にしない。停止・URL/キー変更後は未送信分を消す。すでに送信中・受理済みのログは取り消さない。
- 許可する構造はアプリ同梱の diagnostics_contract.json。UUID、発生時刻、版・ビルド、API、schema、機能・段階・停止理由と、許可済みイベントコード、経過時間、反復回数、BOXの件数のみを送る。自由記述、座標、端末モデル、画像、認証、ポケモン名、検索式、CP・個体値を送らない。操作の有無を判別できる一方、手動共有にしかない詳細は復元できない。redacted=trueは意図的な除外、omittedEventsは実際に落としたイベント、受信時のmissing_chunksは分割欠損を示す。
- 既存の手動エクスポートとコピーは変更しない。読み取りやゲーム操作の完了は送信を待たない。バックグラウンドキューは40件／最大7日。ネットワーク接続を待ち、失敗時はWorkManagerでバックオフ。401/403などの設定不備では送信を保留する。利用者の明示停止などは自動送信対象外。
- データ保存はCloud Logging。Notionでは障害1件あたり1レコードとし、ログID、発生件数、状況、照合済みか、関連PRのみ記録（本文や認証値を複製しない）。同一障害への追加ログは既存行へ紐づけ、同じUUIDで件数を増やさない。

## 2. 受信・書込・取得

- POST /v1/diagnostics。認証を先に確認してから本文を受ける。JSONのみ、512 KiB以内。重複JSONキー、未知の項目、値域外、分割転送、圧縮本文を拒否。未認証には応答以外の処理をしない。端末ごとに1分120回の実行インスタンス内制限。
- 48 KiBのバイト列をBase64化する。順序、総数、バイト数、SHA-256、元の日時、機能・版を記録。GoogleのLogEntry上限は[約256 KiB](https://docs.cloud.google.com/logging/quotas)。受理成功回線が途切れてもログIDは再送時に不変。受信の直近重複は抑止、インスタンス再起動後の重複は安定insertIdと読取時の内容・順序照合で区別する。物理的な完全1回書込みや重複分の課金ゼロは保証しない。同IDの異なる内容は混ぜず読取失敗とする。
- Cloud Runの実行サービスアカウントはログ書込専用。Cloud Loggingの読取は別の認可済みアカウント／可能なら対象ログ専用のビューを使う。受信サービスのHTTPに読取APIは置かない。Googleのプラットフォーム認証で保護する場合、端末トークンとは別の認証が必要。アプリ層の認証受信を公開経路にする可否は別途確認する。既存のWeb本番とプレビューの設定・認証は変更しない。
- 管理作業では対象IDを限定した一覧から読み始め、件数と欠損を照合してから1件ずつ分析する。Notionの参照リンクはCloud Loggingを開く手掛かりで、読取権限そのものではない。権限がなければ「取得不可」。検索範囲を広げすぎ、ページ上限で全件取得できなかったときは「不完全」として条件を絞る。

例（認可済みの別実行環境でレポートを取得。PROJECT、OWNER、LOG_UUIDは新規の秘密値を表さない）:

    python tools/diagnostic_ingest/service.py index --project PROJECT --owner OWNER --hours 24 --feature BOX
    python tools/diagnostic_ingest/service.py fetch --project PROJECT --owner OWNER --log-id LOG_UUID --hours 24

標準出力の本文はアクセスが許可された個別AI作業・個人の端末内だけで扱う。公開PRや共有チャットへ出力しない。

## 3. ローカル試験と隔離Cloud Run準備

    python -m unittest discover -s tools/diagnostic_ingest -v
    ./gradlew :app:testDebugUnitTest
    docker build --file tools/diagnostic_ingest/Dockerfile --tag reader-diagnostic-ingest:local .

コンテナは非rootで起動し、GOOGLE_CLOUD_PROJECT と DIAGNOSTIC_TOKEN_DIGESTS が設定された時だけ受信する。秘密値はリポジトリ、Dockerビルド引数、APK、チャットに入れない。Cloud Runのデプロイ、IAM、端末キー発行、端末での送信設定、本番と署名APKは明示承認後。試験環境を作る際は本番と別サービス、最小0・最大1を初期候補とし、同時接続数と費用を確認。LogEntryの保存は最初30日を候補とし、既存バケットと公開範囲を実測する。予算アラートは支出を止めない。関連 [保存・料金](https://cloud.google.com/products/observability/pricing) / [Cloud Run認証](https://docs.cloud.google.com/run/docs/authenticating/end-users)。

切り戻す際はAndroidで自動送信を無効化して対象端末資格を取り消し、隔離サービスを止める。既存の手動ログ、読み取り履歴や既存保管ログには変更を加えない。決めた保存期間に従い、削除を行う場合は別途判断する。
