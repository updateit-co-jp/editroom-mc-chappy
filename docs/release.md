# リリースとバージョン

EDITROOM シリーズの [editroom-subclipse](https://github.com/updateit-co-jp/editroom-subclipse) と同じ規則を使います。

| 種類 | Git タグ | 配布ファイルの版 | Eclipse 上の版 | GitHub Release |
| --- | --- | --- | --- | --- |
| 開発版 | `v1.0.0-dev001`〜`v1.0.0-dev999` | `1.0.0-dev001` | `1.0.0.dev001` | Pre-release |
| 安定版 | `v1.0.0.release` | `1.0.0` | `1.0.0.release` | 通常の Release |

- 開発版の番号は3桁のゼロ埋めです。`dev1`、`dev000`、`dev1000` などは受け付けません。
- タグの数値部分は、ルートの `pom.xml` の製品バージョン（`1.0.0-SNAPSHOT` の `1.0.0`）と一致させます。開発版の番号を進めるだけなら、`pom.xml` とマニフェストは変更しません。
- Eclipse の p2 は修飾子を文字列として比較します。`dev001` < `dev002` < … < `dev999` < `release` の順になるため、安定版は同じ数値の開発版より新しいと判断されます。修飾子を空にすると開発版より古い扱いになるので、安定版でも `release` を付けます。

## リリースの手順

1. `release-notes/RELEASE_NOTES_<配布ファイルの版>.md` と `CHANGELOG.md` を更新し、`main` に反映します。
2. GitHub Actions の「Release Build」を手動実行し、`planned_tag` に予定のタグを指定します。タグも Release も作らずに、ビルドと検査だけを行います。
3. `main` 上の同じコミットにタグを付けて push します。
4. ワークフローが ZIP と SHA-256 を検査し、GitHub Release の**下書き**に添付します。
5. 担当者がノート・配布物・チェックサムを確認し、手動で公開します。安定版も JAR 署名は行いません。公開済みのタグとファイルは差し替えず、修正は次の番号で出します。
6. Release 公開後、GitHub Pages に公開した版の固定更新サイト `/updates/<tag>/` を追加します。安定版は `/updates/stable/`、開発版は `/updates/preview/` の参照先と対応する案内を更新します。以前の固定サイトや、もう一方の入口は変更しません。
7. 更新サイトの公開後、その URL から新しい Eclipse に本体を導入し、リリースした内部バージョンと一致することを確認します。未公開の安定版を導入可能とは案内しません。

手元で同じ版のビルドを作る場合:

```bash
./mvnw -B -ntp clean verify -DforceContextQualifier=dev001 -Dcodex.release.version=1.0.0-dev001
```

指定を省くと、修飾子はビルド日時、配布ファイルの版は `1.0.0` になります。これは手元での確認用で、配布には使いません。
