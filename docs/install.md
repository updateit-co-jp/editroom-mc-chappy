# Eclipseへのインストール

[公式 Releases](https://github.com/updateit-co-jp/editroom-mc-chappy/releases) で対象版を選んでください。以下の `<version>` は選んだ版に読み替えます。安定版も JAR は未署名です。配布元と ZIP の SHA-256 を確認してから導入してください。

## 推奨: ゼロネットワークインストーラー

インストール中に登録済みupdate siteへ問い合わせたくない場合は、次を使用します。

```text
dist/editroom-mc-chappy-zero-network-installer-<version>.zip
```

1. Eclipseを終了する
2. ZIPを任意のディレクトリへ展開する
3. OSに対応するスクリプトを実行する

macOS:

```bash
./install-macos.command "/Applications/Eclipse.app"
```

Linux:

```bash
./install-linux.sh /opt/eclipse
```

Windows PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File .\install-windows.ps1 -EclipsePath "C:\eclipse"
```

スクリプトはp2を起動せず、次の配下へローカルコピーします。

```text
<Eclipse>/dropins/mc-chappy/eclipse/features/
<Eclipse>/dropins/mc-chappy/eclipse/plugins/
```

削除時は同梱の`uninstall-*`スクリプトを使用します。

## 手動dropins導入

1. Eclipseを終了します。
2. **手動で更新する場合**は、以前の `dropins/mc-chappy/` をフォルダーごとEclipseのインストール先の外に退避します。上書き展開すると、ファイル名に旧バージョンを含むJARが残ります。他のプラグインのフォルダーは移動しないでください。
3. 次のZIPをインストール先の `dropins/`（macOSの場合は `Eclipse.app/Contents/Eclipse/dropins/`）へ展開します。ZIPの最上位は `mc-chappy/` です。
4. `dropins/mc-chappy/eclipse/plugins/` と `dropins/mc-chappy/eclipse/features/` があることを確認し、Eclipseを起動します。

```text
dist/editroom-mc-chappy-dropins-<version>.zip
```

ドロップインZIPとゼロネットワークインストーラーは、会話フォントも含めて一括でインストールします。

## p2 による導入（更新サイトURLまたはローカルArchive）

1. `Help > Install New Software...`
2. 「Add...」で、導入したい版に合わせて次の方法を選びます。
   - **安定版の ZIP**: [公式 Releases](https://github.com/updateit-co-jp/editroom-mc-chappy/releases) で公開済みの安定版を選び、Assets の `update-site` ZIP と同名の `.sha256` ファイルを取得します。ZIP の SHA-256 の一致を確認し、「Archive...」で展開せずに選びます。安定版がまだ公開されていない場合は導入できません。
   - **安定版の更新サイト**: 安定版をリリースし、安定版の更新サイトも公開された後に、Location に `https://updateit-co-jp.github.io/editroom-mc-chappy/updates/stable/` を入力します。更新サイトの公開状況は[公式導入ページ](https://updateit-co-jp.github.io/editroom-mc-chappy/install/)で確認してください。安定版の Release のみ公開済みの場合は上の Archive を使用します。
   - **開発版（評価用）**: 評価したい版の ZIP を Archive で選ぶか、Location に `https://updateit-co-jp.github.io/editroom-mc-chappy/updates/preview/` を入力します。preview は安定版の更新サイトではありません。

   p2 Archive のファイル名（ローカルビルドでは `dist/` 配下）:

   ```text
   dist/editroom-mc-chappy-update-site-<version>.zip
   ```

3. 「EDITROOM-mc-chappy」を選択します。同梱書体も使う場合は、「EDITROOM-mc-chappy - Optional Fonts」の「UDEV Gothic NF」も選択してインストールし、Eclipse を再起動します。

更新サイトURLから本体だけを選ぶと、フォントはダウンロードされません。ローカルArchiveには両方が入っていますが、インストール対象は選べます。本体の導入後は、同じ画面でフォントだけを追加できます。初回に両方必要な場合は、本体とフォントの両方にチェックを入れてください。フォントがない場合、WebViewには Eclipse の MC-Chappy 設定で選んだ会話フォントが使われます。

本体を更新しても、フォントの使用設定は保持されます。ゼロネットワークインストーラーで更新する場合は、フォントも同時に更新されます。

インストール対象IU:

```text
jp.updateit.editroom.mcchappy.feature.feature.group
jp.updateit.editroom.mcchappy.fonts.feature.feature.group  (任意)
```

`Contact all update sites during install to find required software`をOFFにすると、通常はローカルArchiveと導入済みprofileだけで解決します。ただし、外部通信を確実に禁止する場合はゼロネットワークインストーラーを使用してください。

再起動後、次からViewと設定画面を開けます。

```text
Window > Show View > Other... > MC-Chappy > MC-Chappy
Window > Preferences > MC-Chappy
```
