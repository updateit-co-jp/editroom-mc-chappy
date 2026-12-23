# EDITROOM-mc-chappy 1.0.0-dev001

Eclipse IDE から OpenAI Codex を使うプラグイン「MC-Chappy」の、公開リポジトリでの最初の開発プレリリースです。評価用であり、安定版ではありません。

> OpenAI・Eclipse Foundation の公式製品ではない独立したプラグインです。

## 主な機能

- Eclipse のビューでの会話、スレッド履歴、進捗表示
- Agent / Multiple / Plan の3つのモード
- 変更ファイルの一覧と、Eclipse の比較エディターでの差分確認
- 承認操作と、書き込み先を Working Projects に限定するアクセス制御
- Codex CLI の取得・管理、または導入済み CLI の利用
- Managed SVN CLI / Subclipse による SVN の履歴・差分の読み取り

## 動作要件

- Java 21 以上で動作する Eclipse IDE（ビルドの基準は 2025-06）
- OpenAI Codex CLI（プラグインから取得可能）と、その利用に必要なアカウント

## 配布物

| ファイル | 用途 |
| --- | --- |
| `editroom-mc-chappy-update-site-1.0.0-dev001.zip` | Eclipse の「Install New Software」から導入する p2 アーカイブ |
| `editroom-mc-chappy-dropins-1.0.0-dev001.zip` | `dropins/` に手動で展開 |
| `editroom-mc-chappy-zero-network-installer-1.0.0-dev001.zip` | 更新サイトに接続しない導入スクリプト付き |

各 ZIP に SHA-256 ファイルが付きます。Eclipse 上のバージョンは `1.0.0.dev001` と表示されます。

## 導入時の注意

- 旧「Codex for Eclipse」とは製品 ID が異なります。上書き更新はできないため、旧版をアンインストールしてから新規に導入してください。旧版の設定とプラグイン側の履歴は引き継ぎません。
- 開発版どうしの設定の互換性は保証しません。

## 確認範囲

GitHub Actions の Linux 環境でビルドし、配布物の構造、ライセンス表示、内部のバージョンを検査しています。Windows と macOS の実機への導入は、このリリースの自動検査には含まれません。
