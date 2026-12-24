# MC-Chappy 公開ページ

構成、レイアウト、CSS は [editroom-subclipse の公開ページ](https://updateit-co-jp.github.io/editroom-subclipse/)にそろえ、色とマークだけを製品ごとに変えています。フッターの「Shared EDITROOM footer」は、EDITROOM の全サイトで同じ内容にします。

- `index.html`: トップ。製品の紹介と、できること
- `install/`: 導入ガイド。安定版と評価版に共通の手順
- `prerelease/`: 評価版の更新サイトの URL、版、配布物。新しい評価版を公開したら、版とリンクを更新します
- `updates/stable/`: 安定版の入口。最初の安定版を公開した後に作成し、公開済みの最新の安定版を参照します
- `updates/preview/`: 評価版の入口。公開済みの最新の評価版を参照します
- `updates/<tag>/`: 版ごとの固定先。GitHub Release の更新サイト ZIP を参照し、ZIP の中身はここに複製しません。p2 の索引は公開後に変更しません
- `mark.svg` / `favicon.svg`: 製品アイコンと同じ図形。前者は青い背景用、後者はブラウザーのタブ用
- `banner.png`: SNS 共有用。`artwork/banner.svg` を 1280×640 で書き出します

安定版を公開したら、トップと導入ガイドの「安定版はまだ公開されていません」を安定版の案内に差し替えます。安定版と評価版の更新サイトは分けます。

EDITROOM のロゴはシリーズを示す会社のブランド資産で、ソフトウェアの MIT ライセンスの対象外です。
