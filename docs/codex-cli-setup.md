# Codex CLIの初期設定

## プラグイン管理CLIを使う（既定）

既定はプラグイン管理CLIです。新規環境では次の設定になります。

```text
Runtime: Plugin-managed Codex CLI
Version: latest
```

`latest`の場合、Eclipseを起動するたびに公式GitHub Releases APIで最新版を確認します。新しいリリースがあれば自動ダウンロードし、導入済みの最新版と一致する場合は再ダウンロードしません。更新確認に失敗しても導入済みCLIがあればそれを継続利用します。

確認したライセンス条件で同じ版を使い続けたい場合は、`Window > Preferences > MC-Chappy` の **Version** に確認済みのバージョンを入力し、**Download / Update** を選びます。配布物ごとの確認結果は [第三者ライセンス](../THIRD_PARTY_NOTICES.md) を参照してください。

```text
例: 0.177.1
```

- `Download / Update`: 指定値を直ちに確認・取得
- 固定バージョン: 指定バージョンを維持
- `latest`: 起動ごとに最新リリースを確認し、設定値自体は`latest`のまま維持

CLIが未導入の場合は、Eclipse起動時または初回接続時に自動ダウンロードします。ダウンロード元はOpenAI Codexの公式GitHub Releasesに限定され、SHA-256 digest、URL、サイズを検証してから導入します。現在のreleaseでは`codex-package-<target>.tar.gz`を優先し、`codex`、`codex-code-mode-host`、`rg`およびOS固有の補助runtimeをまとめて導入します。canonical packageが存在しない旧releaseに限り、従来の単体実行ファイルassetへフォールバックします。0.144.0以降の単体runtimeで`codex-code-mode-host`が欠落している場合は不完全な導入と判定し、自動再取得の対象にします。

## 既存のCodex CLIを使う

1. `Window > Preferences > MC-Chappy`
2. `Use an existing Codex CLI`を選択
3. `Detect and use`を押す
4. `codex --version`の成功を確認
5. `Apply and Close`

自動検出できない場合は、`Executable path`へ絶対パスを指定します。

```bash
command -v codex
```

実行ファイルの強制上書きは次の順で適用されます。

1. JVM system property `jp.updateit.editroom.mcchappy.executable`
2. 環境変数`CODEX_EXECUTABLE`
3. Preferencesで選択したプラグイン管理CLIまたは既存CLI
