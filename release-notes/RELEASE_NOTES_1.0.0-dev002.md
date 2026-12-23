# EDITROOM-mc-chappy 1.0.0-dev002

Eclipse IDE から OpenAI Codex を使うプラグイン「MC-Chappy」の、**安定版 1.0.0 の候補版**です。問題が見つからなければ、この内容をもとに 1.0.0 を公開します。評価用のプレリリースであり、安定版ではありません。

> OpenAI・Eclipse Foundation の公式製品ではない独立したプラグインです。

## 1.0.0-dev001 からの変更

- MC-Chappy ビューのアイコンに埋め込まれた名称を「MC-Chappy」に統一
- 導入手順などの文書を整理

機能と動作は 1.0.0-dev001 と同じです。

## 確認していただきたいこと

- お使いの OS と Eclipse での導入、または 1.0.0-dev001 からの更新
- MC-Chappy ビューの表示と、Codex CLI への接続
- 会話、承認操作、変更ファイルの差分表示
- Eclipse を再起動したあとの、設定とスレッド履歴の表示

問題は [Issues](https://github.com/updateit-co-jp/editroom-mc-chappy/issues) へお寄せください。OS、Eclipse のバージョン、MC-Chappy のバージョン（`1.0.0.dev002`）を添えていただけると助かります。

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
| `editroom-mc-chappy-update-site-1.0.0-dev002.zip` | Eclipse の「Install New Software」から導入する p2 アーカイブ |
| `editroom-mc-chappy-dropins-1.0.0-dev002.zip` | `dropins/` に手動で展開 |
| `editroom-mc-chappy-zero-network-installer-1.0.0-dev002.zip` | 更新サイトに接続しない導入スクリプト付き |

各 ZIP に SHA-256 ファイルが付きます。Eclipse 上のバージョンは `1.0.0.dev002` と表示されます。手順は [Eclipseへのインストール](https://github.com/updateit-co-jp/editroom-mc-chappy/blob/main/docs/install.md) を参照してください。

## 確認範囲

GitHub Actions の Linux 環境でビルドし、配布物の構造、ライセンス表示、内部のバージョンを検査しています。Windows と macOS の実機への導入は、このリリースの自動検査には含まれません。
