# EDITROOM-mc-chappy 1.0.0

MC-Chappy は、Eclipse で OpenAI Codex CLI と会話し、作業中のプロジェクトの変更を確認するプラグインです。update it, Inc. がメンテナンスする独立した OSS で、OpenAI や Eclipse Foundation の公式製品ではありません。

## 主な機能

- 会話とスレッド履歴を Eclipse のビューで表示。Agent / Multiple / Plan モードの選択、実行中の進捗確認、承認要求への応答に対応します。
- Working Projects で書き込み対象を選択し、変更したファイルを Eclipse の比較エディターで確認できます。
- JDT がある場合は Java 向け IDE ツールを使用できます。SVN 連携では利用可能なバックエンドを通じて作業コピーの履歴・差分を参照できます。

## 動作要件と同梱範囲

Java 21 以上で動く Eclipse IDE が必要です。ビルドの基準は Eclipse 2025-06 です。会話には別途 Codex CLI と認証が必要です。導入用 ZIP に Eclipse、JRE、Codex CLI、SVN クライアントは含まれません。オフラインインストーラーはプラグインをローカル導入するためのもので、Codex のサービスをオフラインで利用できるものではありません。

## 配布物と導入

| ファイル | 用途 |
| --- | --- |
| `editroom-mc-chappy-update-site-1.0.0.zip` | Eclipse の「Install New Software」→「Add」→「Archive」で選択 |
| `editroom-mc-chappy-dropins-1.0.0.zip` | Eclipse を終了し、手動で dropins に展開 |
| `editroom-mc-chappy-zero-network-installer-1.0.0.zip` | Eclipse を終了し、展開した ZIP の OS 別スクリプトで導入 |

一つの Eclipse にはいずれか一方式で導入してください。p2 版ではフォントを選択でき、Dropins 版とオフライン版には同梱されます。Eclipse 上の製品バージョンは `1.0.0.release` です。

安定版の JAR にも署名はありません。公式の GitHub Releases から取得し、展開前に ZIP の SHA-256 と同名の `.sha256` ファイルの値が一致することを確認してください。p2 の信頼確認では出所を確認し、全体の検証設定を無効にしないでください。

## 制限と旧版からの切り替え

旧「Codex for Eclipse」とは製品 ID が異なります。旧版をアンインストールしてから新規に導入してください。旧版のプラグイン設定・プラグイン側履歴は自動移行しません。ワークスペースや Codex CLI の会話データを削除する必要はありません。[導入ガイド](https://github.com/updateit-co-jp/editroom-mc-chappy/blob/v1.0.0/docs/install.md)に方式別の手順があります。

## 確認範囲

GitHub Actions の Linux 環境でビルドし、3種類の配布物の構造、内部バージョンとチェックサムを検査します。Windows と macOS の実機への導入、新規インストール後の実モデルを使った応答は、このリリースワークフローの検査対象外です。
