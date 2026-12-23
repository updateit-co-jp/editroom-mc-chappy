# RCPワークスペースへの取り込み

## import対象

```text
plugins/jp.updateit.editroom.mcchappy.core
plugins/jp.updateit.editroom.mcchappy.ui
plugins/jp.updateit.editroom.mcchappy.tools.eclipse
plugins/jp.updateit.editroom.mcchappy.svn.cli
standalone                  # モック実行時のみ
```

```text
File > Import... > General > Existing Projects into Workspace
```

既存RCPのTarget Platformを使用してください。同梱Targetは単体ビルドと標準Platform試験用です。

## Eclipse Applicationへ追加

既存のRCP起動構成を開きます。

```text
Run > Run Configurations... > Eclipse Application
```

`Plug-ins`タブで次をworkspace plug-inとして有効にします。

```text
jp.updateit.editroom.mcchappy.core
jp.updateit.editroom.mcchappy.ui
jp.updateit.editroom.mcchappy.tools.eclipse
jp.updateit.editroom.mcchappy.svn.cli
```

`Add Required Plug-ins`と`Validate Plug-ins`を実行します。

Eclipse/JDT本体を配布物に含めません。`jp.updateit.editroom.mcchappy.tools.eclipse`のJDT依存はoptionalです。

Java依存解析、format、organize importsを使用する場合だけ、既存RCPのTarget Platformに次が必要です。

```text
org.eclipse.jdt.core
org.eclipse.jdt.core.manipulation
```

これらがない場合でも`jp.updateit.editroom.mcchappy.core`と`jp.updateit.editroom.mcchappy.ui`は起動し、Codexチャットを利用できます。Preferences上ではEclipse Java toolsが利用不可と表示されます。

workspaceに設定されたTarget Platformは開発時の解決対象であり、既存Eclipseへp2インストールするときの依存判定には使われません。インストール判定は起動中製品のp2 profileに対して行われます。

## Viewの表示

```text
Window > Show View > Other... > MC-Chappy > MC-Chappy
```

## Runtimeの選択

```text
Window > Preferences > MC-Chappy
```

次のどちらかを選択します。

### 既存CLI

- `Use an existing Codex CLI`
- `Detect and use`
- 必要に応じて絶対パスを入力

macOSでは`/opt/homebrew/bin/codex`、`/usr/local/bin/codex`、`~/.local/bin/codex`なども探索します。

### プラグイン管理CLI

- `Use a plugin-managed Codex CLI`
- Versionを入力
- `Download / Update`

管理CLIはEclipseのstate location配下へ保存され、OS/CPUに対応するOpenAI公式GitHub Release assetを取得します。

## モックApp Server

`jp.updateit.editroom.mcchappy.dev`をimportし、既存RCPのVM argumentsへ追加します。

macOS/Linux:

```text
-Djp.updateit.editroom.mcchappy.executable="${workspace_loc:/jp.updateit.editroom.mcchappy.dev/mock-codex.sh}"
```

Windows:

```text
-Djp.updateit.editroom.mcchappy.executable="${workspace_loc:/jp.updateit.editroom.mcchappy.dev/mock-codex.cmd}"
```

このJVM propertyはPreferenceのruntime modeより優先されます。

## Perspectiveへ初期配置

3.x互換PerspectiveではView IDを指定します。

```java
layout.addView(
    "jp.updateit.editroom.mcchappy.ui.views.mcchappy",
    IPageLayout.RIGHT,
    0.30f,
    layout.getEditorArea());
```

## 確認項目

- [ ] core/UI projectに赤いエラーがない
- [ ] 起動構成でcore/UIが有効
- [ ] `Window > Preferences > MC-Chappy`が表示される
- [ ] `Window > Show View > Other... > MC-Chappy`が表示される
- [ ] `Detect and use`または`Download / Update`が成功する
- [ ] Preferencesの`Connect / Refresh`でaccount/modelを取得できる
- [ ] `Connect`後に同じViewで送受信できる
- [ ] Eclipse IDE toolsは既定OFFで、新規threadだけに登録される
