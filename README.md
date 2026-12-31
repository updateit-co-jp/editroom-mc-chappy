# MC-Chappy 公開ページ

構成、レイアウト、CSS は [editroom-subclipse の公開ページ](https://updateit-co-jp.github.io/editroom-subclipse/)にそろえ、色とマークだけを製品ごとに変えています。フッターの「Shared EDITROOM footer」は、EDITROOM の全サイトで同じ内容にします。

- `index.html`: トップ。製品の紹介と、できること
- `install/`: 導入ガイド。安定版と評価版に共通の手順
- `prerelease/`: 評価版の更新サイトの URL、版、配布物。新しい評価版を公開したら、版とリンクを更新します
- `updates/stable/`: 安定版の入口。公開済みの最新の安定版（現在は `v1.0.0.release`）を参照します
- `updates/preview/`: 評価版の入口。公開済みの最新の評価版を参照します
- `updates/<tag>/`: 版ごとの固定先。GitHub Release の更新サイト ZIP を参照し、ZIP の中身はここに複製しません。p2 の索引は公開後に変更しません
- `mark.svg` / `favicon.svg`: 製品アイコンと同じ図形。前者は青い背景用、後者はブラウザーのタブ用
- `banner.png`: SNS 共有用。`artwork/banner.svg` を 1280×640 で書き出します

安定版を公開したら、トップと導入ガイドの版と配布物を更新します。安定版と評価版の更新サイトは分けます。

EDITROOM のロゴはシリーズを示す会社のブランド資産で、ソフトウェアの MIT ライセンスの対象外です。

## 英語版を更新する

日本語 HTML が正本です。英語版は `en/` に同じページ構成で生成し、出力をそのままコミットします。GitHub Pages でのビルドや、閲覧時の JavaScript・翻訳 API は必要ありません。ヘッダーで同じページの表示言語を切り替えられます。

1. 日本語 HTML を編集し、`tools/en.json` に対応する英訳を記入します。キーは日本語の段落・見出し・UI 文言です。リンクや強調のタグに対応する `{0}`、`{1}` などの目印は英訳にも残してください。版や配布物を更新するときは、英訳の版・注意事項も合わせます。日本語だけの文書・リリースノートへのリンクには、リンクテキスト内に `(in Japanese)`（リリースページでは `(notes in Japanese)` など）を添えます。英語版の文書ができたら、リンクテキストと対応する検査（`test_japanese_resource_labels`）を更新します。
2. このブランチのルートで以下を実行します（Python 3.9 以上・標準ライブラリのみ）。

   ```sh
   python3 -B tools/localize.py
   python3 -B tools/localize.py --check
   python3 -B tools/test_pages.py
   ```

3. 日本語と生成された英語の差分を確認します。不足する英訳や古い生成物は検査に失敗します。新しいページは既存のヘッダーと同じ構造の `ディレクトリ/index.html` として追加します。日本語側から削除したページに対応する英語版は、意図を確認してから手動で削除してください。
4. SNS 用画像の原稿を変更した場合は、`artwork/banner.svg` と `en/artwork/banner.svg` の両方を更新し、それぞれの `banner.png` を 1280×640 で書き出します。

`en/updates/…/` はブラウザー用の英語案内です。Eclipse に貼り付ける p2 URL は、表示言語にかかわらず従来の `updates/…/` のままです。版ごとの p2 索引や配布物は複製しません。
