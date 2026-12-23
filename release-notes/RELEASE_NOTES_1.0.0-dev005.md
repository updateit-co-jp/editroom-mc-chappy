# EDITROOM-mc-chappy 1.0.0-dev005

Eclipse IDE から OpenAI Codex を使うプラグイン「MC-Chappy」の評価用プレリリースです。安定版ではありません。

> OpenAI・Eclipse Foundation の公式製品ではない独立したプラグインです。

## 公開版 1.0.0-dev003 からの変更

- SVN の作業コピーで、フォルダーとその配下の差分を取得できます。追加済みで未コミットの項目はその状態を区別して表示し、差分の取得とコミットができるようにしました。([#4](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/4)、[#5](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/5))
- Multiple のチーム返信を同時刻に受け取ったときも登録順を保ちます。チームの進捗通知は実行中の会話に表示されます。([#6](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/6)、[#7](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/7))
- 同じファイルを並行して編集したときや、編集中のファイルが外部で変更・削除されたときに、変更を失いにくくしました。([#8](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/8))
- 保存した変更の比較が履歴から消える問題を修正しました。([#9](https://github.com/updateit-co-jp/editroom-mc-chappy/pull/9))
- 試用版 dev004 の About 表示の変更も含みます。対応版の editroom-subclipse と一緒に導入した場合、About Eclipse IDE では同じ提供元のボタンにまとまります。

## 確認していただきたいこと

- 普段の環境とは別の Eclipse で、フォルダーの SVN 差分と、追加済みファイルの状態・差分が正しく表示されること
- Multiple の並行実行で返信・進捗が正しい会話に表示されること
- 同時編集時の動作と、Eclipse の再起動後も保存した変更の比較を開けること

不具合は [Issues](https://github.com/updateit-co-jp/editroom-mc-chappy/issues) へ、OS、Eclipse の版、MC-Chappy の版（`1.0.0.dev005`）を添えてお知らせください。

## 動作要件

- Java 21 以上で動作する Eclipse IDE（ビルドの基準は 2025-06）
- OpenAI Codex CLI と、その利用に必要なアカウント

## 配布物

| ファイル | 用途 |
| --- | --- |
| `editroom-mc-chappy-update-site-1.0.0-dev005.zip` | Eclipse の **Install New Software > Add > Archive** から導入する p2 アーカイブ |
| `editroom-mc-chappy-dropins-1.0.0-dev005.zip` | `dropins/` を使った手動導入 |
| `editroom-mc-chappy-zero-network-installer-1.0.0-dev005.zip` | 更新サイトに接続せずに導入するスクリプト付き |

各 ZIP に SHA-256 ファイルが付きます。導入方法は [インストール手順](https://github.com/updateit-co-jp/editroom-mc-chappy/blob/v1.0.0-dev005/docs/install.md) を参照してください。オフライン導入用の ZIP でも、Codex CLI の取得やオンラインサービスの利用は別途接続が必要です。

## 確認範囲

GitHub Actions の Linux 環境でビルドし、3種類の配布物の構造、内部バージョンとチェックサムを検査します。Windows と macOS の実機、新規インストール後の実モデルを使った応答は、このリリースワークフローの検査対象外です。
