# EDITROOM-mc-chappy 1.0.0-dev003

Eclipse IDE から OpenAI Codex を使うプラグイン「MC-Chappy」の評価用プレリリースです。安定版ではありません。

> OpenAI・Eclipse Foundation の公式製品ではない独立したプラグインです。

## 1.0.0-dev002 からの変更

- 入力欄のモード・モデル・推論レベルの選択欄が、候補の長さに合わせて広がるようにしました。画面が狭いときは選択欄が折り返されます。([#1](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/1))
- 既存の Subclipse に加え、editroom-subclipse の JavaHL を使って SVN の履歴や差分を参照できます。SVN の設定画面と操作結果には、使った製品名が表示されます。JavaHL は同梱していません。([#2](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/2))

## 確認していただきたいこと

- お使いの Eclipse での新規導入・更新と、再起動後の設定および履歴の表示
- 長いモデル名や、ビューの幅を狭くしたときの選択欄の表示
- editroom-subclipse／Subclipse と JavaHL をお使いの場合は、設定画面の **利用可否** と、SVN の履歴・差分の表示

不具合は [Issues](https://github.com/updateit-co-jp/editroom-mc-chappy/issues) へ、OS、Eclipse のバージョン、MC-Chappy のバージョン（`1.0.0.dev003`）を添えてお知らせください。

## 動作要件

- Java 21 以上で動作する Eclipse IDE（ビルドの基準は 2025-06）
- OpenAI Codex CLI（プラグインから取得可能）と、その利用に必要なアカウント

## 配布物

| ファイル | 用途 |
| --- | --- |
| `editroom-mc-chappy-update-site-1.0.0-dev003.zip` | Eclipse の **Install New Software > Add > Archive** から導入する p2 アーカイブ |
| `editroom-mc-chappy-dropins-1.0.0-dev003.zip` | `dropins/` を使った手動導入 |
| `editroom-mc-chappy-zero-network-installer-1.0.0-dev003.zip` | 更新サイトに接続せずに導入するスクリプト付き |

各 ZIP に SHA-256 ファイルが付きます。手順は [Eclipse へのインストール](https://github.com/updateit-co-jp/editroom-mc-chappy/blob/v1.0.0-dev003/docs/install.md) を参照してください。

## 確認範囲

GitHub Actions の Linux 環境でビルドし、3種類の配布物の構造、ライセンス表示と内部バージョンを検査します。変更のレビューでは Linux の Eclipse 4.36 で入力欄の表示と、editroom-subclipse / JavaHL を使ったローカル SVN の履歴・差分・コミットを確認しました。Windows と macOS での本リリースの導入は、自動検査の対象外です。
