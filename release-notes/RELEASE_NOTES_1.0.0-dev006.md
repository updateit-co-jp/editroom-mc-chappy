# EDITROOM-mc-chappy 1.0.0-dev006

Eclipse IDE から OpenAI Codex を使うプラグイン「MC-Chappy」の評価用プレリリースです。安定版 1.0.0 に向けたリリース候補で、安定版ではありません。

> OpenAI・Eclipse Foundation の公式製品ではない独立したプラグインです。

## 公開版 1.0.0-dev005 からの変更

### SVN 連携

- 改名前のフォルダーの履歴から正しい差分を取得し、SVN 管理状態、管理外ファイルへのエラー案内を修正しました。([#11](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/11)、[#13](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/13))
- 空ファイルの追加・削除、テキストとバイナリが混在する差分、実際のバイト変更、大きなファイルの差分を改善しました。欠落したファイルと削除予定のファイルを区別し、URL 差分でも追加・削除ノードのプロパティ変更を出力します。([#16](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/16)、[#27–31](https://github.com/updateit-co-jp/editroom-mc-chappy/pulls?q=is%3Apr+is%3Amerged))
- SVN cat で BOM 付き UTF-16 の本文を取得し、ローカルの SVN blame で文字コードと作業コピーの履歴を扱う処理を修正しました。([#18](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/18)、[#28](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/28))

### ファイル操作と会話

- Eclipse の文字コードを尊重し、ファイル編集で未編集部分を保ちます。既知のハードリンクを分離する編集を防ぎ、ユーザー属性を保持します。検索時の文字コード、件数制限の表示、長い行の読み取りも改善しました。([#14](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/14)、[#24](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/24)、[#25](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/25))
- 複数ビューの利用時に会話の作業プロジェクトとモデル設定が失われる問題、Linux の GTK 環境で履歴ダイアログを開くと Eclipse が終了する問題を修正しました。([#17](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/17)、[#21](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/21))

### 導入とリリース

- オフライン更新で対象ファイルを検査してから切り替えるようにし、失敗時に旧版を保持する処理を追加しました。([#20](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/20))
- 安定版と開発版の更新サイトの導入案内を分け、同じタグのリリースを上書きしない仕組みを追加しました。([#15](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/15)、[#23](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/23))
- 実 CLI と Eclipse の回帰試験を改善しました。([#19](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/19)、[#26](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/26))

## 確認していただきたいこと

- SVN CLI と editroom-subclipse（JavaHL）を使用した SVN 状態、履歴、差分、プロパティの表示
- 日本語などを含むファイルの検索・編集、複数ビューの利用、会話履歴の表示と復元
- 新規導入と更新、オフライン導入、実際の Eclipse での Codex CLI との連携

不具合は [Issues](https://github.com/updateit-co-jp/editroom-mc-chappy/issues) へ、OS、Eclipse の版、MC-Chappy の版（`1.0.0.dev006`）を添えてお知らせください。

## 動作要件

- Java 21 以上で動作する Eclipse IDE（ビルドの基準は 2025-06）
- OpenAI Codex CLI と、その利用に必要なアカウント

## 配布物

| ファイル | 用途 |
| --- | --- |
| `editroom-mc-chappy-update-site-1.0.0-dev006.zip` | Eclipse の **Install New Software > Add > Archive** から導入する p2 アーカイブ |
| `editroom-mc-chappy-dropins-1.0.0-dev006.zip` | `dropins/` を使った手動導入 |
| `editroom-mc-chappy-zero-network-installer-1.0.0-dev006.zip` | 更新サイトに接続せずに導入するスクリプト付き |

各 ZIP に SHA-256 ファイルが付きます。導入方法は [インストール手順](https://github.com/updateit-co-jp/editroom-mc-chappy/blob/v1.0.0-dev006/docs/install.md) を参照してください。配布物には JAR 署名を行っていません。オフライン導入用の ZIP でも、Codex CLI の取得やオンラインサービスの利用は別途接続が必要です。

## 確認範囲

GitHub Actions の Linux 環境でビルドし、3 種類の配布物の構造、内部バージョンとチェックサムを検査します。Windows と macOS の実機、新規インストール後の実モデルを使った応答は、このリリースワークフローの検査対象外です。
