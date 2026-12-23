# ビルドと検証

## 前提条件

- JDK 21
- 初回ビルド時にMaven CentralおよびEclipse 2025-06 p2 repositoryへ接続できること
- macOS/Linux: `curl`または`wget`、`tar`、SHA-512計算コマンド
- Windows: PowerShell 5.1以降

Mavenは同梱Wrapperが**Maven 3.9.11**を取得します。システムMavenは使用しません。

## macOS/Linux

```bash
cd editroom-mc-chappy
./mvnw -B -ntp clean verify
```

## Windows (PowerShell / CMD)

PowerShell:

```powershell
cd editroom-mc-chappy
.\mvnw.cmd -version
.\mvnw.cmd -B -ntp clean verify
```

CMD:

```bat
cd editroom-mc-chappy
mvnw.cmd -version
mvnw.cmd -B -ntp clean verify
```

The v0.12.1 Windows wrapper fix corrects LF-only `.cmd` line endings and
replaces fragile CMD caret-continued `powershell -Command` expressions with
`tools/bootstrap-maven.ps1`. The bootstrap checks JDK 21+, downloads Maven
3.9.11 on first use, verifies its SHA-512 checksum, and preserves Maven
arguments and exit codes. `MAVEN_DISTRIBUTION_URL` may override the download URL
when a network mirror is required (the mirror must also serve `.sha512`).
現在のタグ向け[リリースワークフロー](../.github/workflows/release_build.yml)は、
Ubuntu上のJDK 21でMaven/Tychoを実行し、ZIPとSHA-256チェックサムをGitHub Releaseの
ドラフトへ添付します。このワークフローはWindows/macOSのネイティブ検証や、
実Codex CLIとの接続をリリース条件にしていません。必要に応じて各OSで個別に
検証してください。実CLI接続の手順は[末尾の実接続テスト](#codex-app-server-実接続テストv0136)を参照してください。

If the wrapper fails before Maven starts, inspect the explicit ERROR message.

## Git の改行コード設定（Windows）

リポジトリ直下の `.gitattributes` で、`*.cmd` と `*.bat` をチェックアウト時に CRLF、`mvnw` と `*.sh` を LF に固定しています。Git の格納形式は LF に正規化されます。開発環境の `core.autocrlf` に依存しません。

既存の Git リポジトリへこの設定を初めて導入するときは、`.gitattributes` 追加後に `git add --renormalize .` でインデックスを再正規化し、差分を確認してください。実際の作業ファイルを変換するにはコミット後に再チェックアウトします（未コミット変更は先に保存すること）。Windows では `git ls-files --eol mvnw.cmd` の `w/crlf` と `attr/text eol=crlf` を確認できます。

**注意:** ZIP などのアーカイブ経由で取得するときは、展開した `.cmd` の改行コードを検査してください。ローカルの `git archive` では `.gitattributes` に従った CRLF 変換を確認していますが、GitHub 等の自動生成 ZIP の動作は別途確認が必要です。確実なのは `git clone` で取得する方法、または `.cmd` が CRLF であることを検証した配布 ZIP です。

## 生成物

`1.0.0-dev001` の部分はリリースの版です。指定方法は [リリースとバージョン](release.md) を参照してください。

```text
releng/jp.updateit.editroom.mcchappy.repository/target/repository/
dist/editroom-mc-chappy-update-site-1.0.0-dev001.zip
dist/editroom-mc-chappy-update-site-1.0.0-dev001.zip.sha256
dist/editroom-mc-chappy-dropins-1.0.0-dev001.zip
dist/editroom-mc-chappy-dropins-1.0.0-dev001.zip.sha256
dist/editroom-mc-chappy-zero-network-installer-1.0.0-dev001.zip
dist/editroom-mc-chappy-zero-network-installer-1.0.0-dev001.zip.sha256
```

配布対象は次の5 Bundleです。Eclipse Platform/JDT本体は再配布しません。

```text
jp.updateit.editroom.mcchappy.core
jp.updateit.editroom.mcchappy.ui
jp.updateit.editroom.mcchappy.tools.eclipse
jp.updateit.editroom.mcchappy.svn.cli
jp.updateit.editroom.mcchappy.fonts
```

`jp.updateit.editroom.mcchappy.tools.eclipse`のJDT依存はoptionalです。導入先EclipseにJDTがある場合だけJava向けIDE Toolを利用します。

## Maven/Tycho起動エラー

Tycho 5.0.3はMavenの組み合わせによって`TargetPlatformArtifactResolver`または`TargetPlatformWorkspaceReader`の生成に失敗することがあります。必ず同梱Wrapperを使用してください。

```bash
./mvnw -version
```

期待値:

```text
Apache Maven 3.9.11
Java version: 21
```

## 検証

ソース単体の検証:

```bash
./tools/verify-all.sh
```

実際のTychoビルドと配布物作成:

```bash
./mvnw -B -ntp clean verify
```

HTTPS で公開する場合は、update-site ZIP を展開した内容（またはビルド後の dist/repository/）を、そのまま更新サイトのディレクトリに置きます。Eclipse の「新規ソフトウェアのインストール」には、p2.index・content・artifacts が置かれたディレクトリの URL を登録します。ZIP ファイルそのものをダウンロードさせる方式とは異なります。
本体の feature だけを選ぶと任意フォントの JAR はダウンロードされません。
ローカル p2 Archive には両方を収録し、dropins とゼロネットワークインストーラーは両方をまとめて導入します。

配布ZIPの構造・ライセンス・第三者通知の検証（ビルド後、公開前に実行）:

```bash
python3 tools/validate_p2_archive.py \
  dist/editroom-mc-chappy-update-site-1.0.0-dev001.zip \
  dist/editroom-mc-chappy-dropins-1.0.0-dev001.zip \
  dist/editroom-mc-chappy-zero-network-installer-1.0.0-dev001.zip
```

引数は「p2、dropins、ゼロネットワークインストーラー」の順で、バージョンは明示する（`*` で複数の過去版に展開されると引数がずれる）。

## Codex App Server 実接続テスト（v0.13.6）

外部アカウント認証や推論トークンを必要としない制御 API の疎通試験です。
既存の `CODEX_HOME` を参照せず、一時ディレクトリに新規スレッドを作成します。

```bash
python3 tools/smoke-real-app-server.py --mock
python3 tools/smoke-real-app-server.py --codex codex --expect-version 0.163.0
# Java クライアントの接続確認（verify-all.sh 実行後）
java -cp .standalone-build/classes jp.updateit.editroom.mcchappy.core.CodexRealClientControlPlaneTestMain --codex codex
```

手元でインストール済みの Codex CLI のバージョンが異なる場合は、
`--expect-version` を省略して疎通のみを確認できます。
認証済みモデルの実際の推論、Eclipse SWT 実機操作とサンドボックス強制の検証とは別のテストです。
