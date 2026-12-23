# EDITROOM-mc-chappy 1.0.0-dev004

Eclipse IDE から OpenAI Codex を使うプラグイン「MC-Chappy」の評価用プレリリースです。安定版ではありません。

> OpenAI・Eclipse Foundation の公式製品ではない独立したプラグインです。

## 1.0.0-dev003 からの変更

- 「About Eclipse IDE」で、提供元が `update it, Inc.` で同じアイコンを使う対応版 editroom-subclipse と、ひとつのボタンにまとまります。MC-Chappy 単体でもボタンは表示されます。
- この版は About 表示の調整です。プラグインの機能、製品・機能の識別子、エディター内のアイコンは変更していません。

## 確認していただきたいこと

- About Eclipse IDE でアイコンを押すと、導入した対象製品の機能が一覧に出ること。
- 既存の評価版では旧アイコンが残る場合があります。確認時は新規の Eclipse か、旧版を取り除いた環境を使ってください。

不具合は [Issues](https://github.com/updateit-co-jp/editroom-mc-chappy/issues) へ、OS と Eclipse のバージョン、MC-Chappy のバージョン（`1.0.0.dev004`）を添えてお知らせください。

## 動作要件

- Java 21 以上で動作する Eclipse IDE（ビルドの基準は 2025-06）
- OpenAI Codex CLI と、その利用に必要なアカウント

## 配布物

| ファイル | 用途 |
| --- | --- |
| `editroom-mc-chappy-update-site-1.0.0-dev004.zip` | Eclipse の **Install New Software > Add > Archive** から導入 |
| `editroom-mc-chappy-dropins-1.0.0-dev004.zip` | `dropins/` を使った手動導入 |
| `editroom-mc-chappy-zero-network-installer-1.0.0-dev004.zip` | 更新サイトに接続せずに導入するスクリプト付き |

各 ZIP に SHA-256 ファイルが付きます。導入方法は [インストール手順](https://github.com/updateit-co-jp/editroom-mc-chappy/blob/v1.0.0-dev004/docs/install.md) を参照してください。
