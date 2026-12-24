# EDITROOM-mc-chappy 1.0.0-dev007

Eclipse IDE から OpenAI Codex を使うプラグイン「MC-Chappy」の評価用プレリリースです。安定版 1.0.0 に向けたリリース候補で、安定版ではありません。

> OpenAI・Eclipse Foundation の公式製品ではない独立したプラグインです。

## 公開版 1.0.0-dev006 からの変更

- 表を含む会話の表示領域が変わると、表の配置処理が繰り返し呼び出されて `StackOverflowError` が起きる問題を修正しました。配置中の再入を防ぎ、収まらない表を折り返します。([#33](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/33))
- 言語名のないコードブロックのコピーボタンを枠内の右上に配置し、発言全体が1つのコードブロックの場合は重複するコピーボタンを省きました。コードブロックと表のコピー結果も表示します。([#34](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/34))

## 確認していただきたいこと

- 表を含む会話を開き、ビューの幅を繰り返し変更しても Eclipse が停止しないこと
- コードブロックでのボタンの配置、横スクロール時の表示とコピーの動作
- SVN 連携など dev006 までに改善した機能も含めた通常の利用

不具合は [Issues](https://github.com/updateit-co-jp/editroom-mc-chappy/issues) へ、OS、Eclipse の版、MC-Chappy の版（`1.0.0.dev007`）を添えてお知らせください。

## 動作要件

- Java 21 以上で動作する Eclipse IDE（ビルドの基準は 2025-06）
- OpenAI Codex CLI と、その利用に必要なアカウント

## 配布物

| ファイル | 用途 |
| --- | --- |
| `editroom-mc-chappy-update-site-1.0.0-dev007.zip` | Eclipse の **Install New Software > Add > Archive** から導入する p2 アーカイブ |
| `editroom-mc-chappy-dropins-1.0.0-dev007.zip` | `dropins/` を使った手動導入 |
| `editroom-mc-chappy-zero-network-installer-1.0.0-dev007.zip` | 更新サイトに接続せずに導入するスクリプト付き |

各 ZIP に SHA-256 ファイルが付きます。導入方法は [インストール手順](https://github.com/updateit-co-jp/editroom-mc-chappy/blob/v1.0.0-dev007/docs/install.md) を参照してください。配布物には JAR 署名を行っていません。オフライン導入用の ZIP でも、Codex CLI の取得やオンラインサービスの利用は別途接続が必要です。

## 確認範囲

GitHub Actions の Linux 環境でビルドし、3 種類の配布物の構造、内部バージョンとチェックサムを検査します。表の配置とコード表示の修正は Linux 環境で検証しています。Windows と macOS の実機での動作、新規インストール後の実モデルを使った応答は未確認です。
