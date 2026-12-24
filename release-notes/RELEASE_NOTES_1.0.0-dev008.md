# EDITROOM-mc-chappy 1.0.0-dev008

Eclipse IDE から OpenAI Codex を使うプラグイン「MC-Chappy」の評価用プレリリースです。安定版 1.0.0 に向けたリリース候補で、安定版ではありません。

> OpenAI・Eclipse Foundation の公式製品ではない独立したプラグインです。

## 公開版 1.0.0-dev007 からの変更

- SVN CLI による注釈（blame）で、改行以外の区切り文字を含む本文の行と、著者・リビジョンの対応がずれる問題を修正しました。
- 注釈と本文の取得中に別のコミットがあっても同一リビジョンを参照し、認証が必要な URL にも対応します。行の対応を保証できない場合は誤った結果を返さずエラーにします。
- SVN の cat とワークスペースの検索・読み取りでも行の区切りを揃えました。JavaHL での注釈には変更がありません。([#35](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/35))

## 確認していただきたいこと

- SVN CLI と JavaHL の両方を使った注釈・履歴・差分などの取得
- 日本語や特殊文字を含むファイルの検索・読み取り、およびリポジトリーアクセス時の認証
- dev007 までに修正した会話の表の表示、コードブロックのコピーを含む通常の利用

不具合は [Issues](https://github.com/updateit-co-jp/editroom-mc-chappy/issues) へ、OS、Eclipse の版、MC-Chappy の版（`1.0.0.dev008`）を添えてお知らせください。

## 動作要件

- Java 21 以上で動作する Eclipse IDE（ビルドの基準は 2025-06）
- OpenAI Codex CLI と、その利用に必要なアカウント

## 配布物

| ファイル | 用途 |
| --- | --- |
| `editroom-mc-chappy-update-site-1.0.0-dev008.zip` | Eclipse の **Install New Software > Add > Archive** から導入する p2 アーカイブ |
| `editroom-mc-chappy-dropins-1.0.0-dev008.zip` | `dropins/` を使った手動導入 |
| `editroom-mc-chappy-zero-network-installer-1.0.0-dev008.zip` | 更新サイトに接続せずに導入するスクリプト付き |

各 ZIP に SHA-256 ファイルが付きます。導入方法は [インストール手順](https://github.com/updateit-co-jp/editroom-mc-chappy/blob/v1.0.0-dev008/docs/install.md) を参照してください。配布物には JAR 署名を行っていません。オフライン導入用の ZIP でも、Codex CLI の取得やオンラインサービスの利用は別途接続が必要です。

## 確認範囲

GitHub Actions の Linux 環境でビルドし、3 種類の配布物の構造、内部バージョンとチェックサムを検査します。SVN CLI の注釈修正は Linux x86_64 の SVN 1.14.5 と Eclipse 4.36 を使った試験で確認しています。認証は svn:// で確認済みです。Windows と macOS の実機での動作、HTTP(S) リポジトリーでの認証、新規インストール後の実モデルを使った応答は未確認です。
