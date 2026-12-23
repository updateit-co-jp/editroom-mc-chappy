# EDITROOM-mc-chappy

**MC-Chappy** は、Eclipse IDE の中から [OpenAI Codex](https://github.com/openai/codex) を使うためのプラグインです。Codex App Server と接続し、Eclipse の View 上で会話、ファイル変更の確認、承認操作ができます。

> OpenAI・Eclipse Foundation の公式製品ではない独立したプラグインです。

開発版: **1.0.0-dev001**（安定版 1.0.0 は未公開）。版の付け方は [リリースとバージョン](docs/release.md) を参照してください。

旧名称は「Codex for Eclipse」です。パッケージと製品IDを変更したため、旧版からの上書き更新や設定・プラグイン側の履歴の移行には対応していません。[旧版をアンインストールしてから新規導入](docs/install.md#旧版からの切り替え)してください。

## 主な機能

- **MC-Chappy ビュー**: スレッド履歴、会話、Thinking の進捗表示、バックグラウンド実行
- **Agent / Multiple / Plan モード**: Multiple では複数のワーカーエージェントとアドバイザーが並列に作業します（[MULTIPLE_AGENTS.md](docs/MULTIPLE_AGENTS.md)）
- **Changed Files**: スレッド全体・リクエスト単位のファイル変更を A / D / M で一覧し、Eclipse の比較エディタで開く
  - 設定 → MC-Chappy → 表示 →「会話内の変更ファイルのパス」で、会話の Changed Files の表示を切り替えられます。既定は「プロジェクト名 / ファイル名」で、同じ一覧で同一プロジェクトの同名ファイルが重複した場合だけ「プロジェクト名 / ルートからの相対パス」に展開します。常に相対パス、または常に絶対パス（OS のフルパス）も選べます。
  - 変更は表示中の会話や履歴から開き直した会話にも反映します。プロジェクトを特定できない場合は相対パスを推測せず、短い表示を維持します。絶対パスにはローカルのユーザー名などが含まれる場合があります。コピー内容、差分、Explorer の対象は変わりません。
  - 「Explorerで表示」の表示先は、設定 → MC-Chappy → 表示で Project Explorer（既定）または Package Explorer を選択できます。選択したビューが利用できない場合はもう一方を開きます。
- **Eclipse 連携**: Working Projects の範囲制御、ワークスペース READ ツール、Java 向け IDE Tool（JDT がある場合）
- **承認とサンドボックス**: 承認プロンプトの切り替え、ファイルシステムアクセスの制限（[FILESYSTEM_ACCESS_POLICY_0.8.7.md](docs/FILESYSTEM_ACCESS_POLICY_0.8.7.md)）
- **Codex CLI の管理**: 公式 GitHub Releases から SHA-256 検証付きで取得、または既存の CLI を使用
- **SVN 連携**: Managed SVN CLI / Subclipse による履歴・差分の読み取り（[SVN_RUNTIME.md](docs/SVN_RUNTIME.md)）

### 履歴から会話を開き直す

通常の会話ビューは、CLI に保存された直近 20 ターンを最大 4 ターンずつ取得し、コマンドやツールの詳細を実行時と同じ形式で表示します。経過時間や通知は詳細に残し、操作の件数には含めません。「会話のみ」を選ぶと操作は非表示です。それ以前のターンもスレッド履歴で確認できます。

スレッド履歴の「会話」は「実行時の会話ビューを再現する」が既定でオンです。入力にプラグインが付けたと判定できる作業範囲や自動指示を除き、質問・回答を表示します。対応する完全なターンでは、記録済みの操作を回答の前で開閉できます。「長いツール出力を折りたたむ」をオフにすると、記録された操作の内容も展開します。検索結果は、現在の表示形式のテキストで該当箇所を選択します。

- 自動指示を含む CLI の内容や、ツールの出力を省略せず調べるには、再現と折りたたみを両方オフにします。「原文」は選択中の形式の Markdown などをテキストで表示する切り替えです。切り替えても保存済みの履歴や送信内容は変更しません。
- 古い項目単位の履歴など、ターン全体の操作をまとめられない場合は、各項目を残します。全体の操作は「操作」タブで確認できます。記録のない操作の件数や詳細は推測しません。
- タグ名を文章やコード例で使っただけでは非表示にしません。プラグインの生成文と同じ内容を同じ位置に手入力した場合は、保存済みのテキストだけでは区別できません。未知の形式や途中で切れた指示は、そのまま残ることがあります。

プラグインから実行した場合は、並列操作の開始順と CLI の履歴だけでは再現できない表示内容を、ワークスペース内に補足保存します。コマンドやツールの出力が表示内容に含まれる場合があります。上限はワークスペースごとに 2,000 ターンかつ 32 MiB です。MC-Chappy の設定で「操作順と不足する表示内容をワークスペースに保存する」をオフにすると、この補足データを削除します。CLI の履歴は削除しません。

過去の会話、CLI 単体で実行した会話、別のワークスペースで開いた会話、補足データがない場合は、CLI に残る範囲と順序で表示します。存在しない操作や失われた出力は推測しません。

## はじめに

1. [Eclipse へインストール](docs/install.md)（ゼロネットワークインストーラー、dropins、p2 Archive）
2. [Codex CLI を設定](docs/codex-cli-setup.md)（既定はプラグイン管理 CLI）
3. `Window > Show View > Other... > MC-Chappy > MC-Chappy` で View を開く

## 5時間の利用枠

送信ボタン横のゲージは、5時間枠の**残りの割合**です。左クリックで再取得、右クリックのメニューで ChatGPT の使用量設定を開けます。ツールチップには最終更新時刻とリセット予定が表示されます。

ChatGPT で接続してゲージを表示している間は、最後の取得要求から5分以上たつと次の確認時（毎分またはビューにフォーカスしたとき）に再取得します。更新中は `...`、失敗時は `!` を表示します。失敗しても直前に取得できた値はツールチップで確認できます。

## ドキュメント

| 内容 | 場所 |
| --- | --- |
| ドキュメント一覧 | [docs/index.md](docs/index.md) |
| インストール | [docs/install.md](docs/install.md) |
| Codex CLI の初期設定 | [docs/codex-cli-setup.md](docs/codex-cli-setup.md) |
| ビルドと検証 | [docs/build.md](docs/build.md) |
| 開発用 Eclipse への導入 | [docs/development.md](docs/development.md) |
| リリースとバージョン | [docs/release.md](docs/release.md) |
| 変更履歴 | [CHANGELOG.md](CHANGELOG.md) / [release-notes/](release-notes/) |
| トラブルシューティング | [docs/ECLIPSE_LOG_TROUBLESHOOTING.md](docs/ECLIPSE_LOG_TROUBLESHOOTING.md) |

## EDITROOM シリーズ

update it, Inc. がメンテナンスする OSS です。

- **MC-Chappy**（このリポジトリ）: Eclipse から OpenAI Codex を使うプラグイン — [公式ページ](https://updateit-co-jp.github.io/editroom-mc-chappy/)
- [editroom-subclipse](https://github.com/updateit-co-jp/editroom-subclipse): Eclipse 用の Subversion プラグイン — [公式ページ](https://updateit-co-jp.github.io/editroom-subclipse/)
- [trac moon](https://github.com/updateit-co-jp/editroom-tracmoon): Trac をもとにしたプロジェクト管理ツール — [公式ページ](https://updateit-co-jp.github.io/editroom-tracmoon/)

## ライセンス

自前のコードは [MIT](LICENSE)、Codex プロトコルの投影スキーマと生成 DTO は [Apache-2.0](LICENSES/Apache-2.0.txt) です。帰属表示は [NOTICE](NOTICE)、別途取得するランタイムの条件は [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) を参照してください。

EDITROOM のロゴ、update it, Inc. のロゴと名称は MIT ライセンスの対象外です。ソースや配布物に含まれていても、これらを独自の製品やサービスの表示に使う許可を与えるものではありません。
