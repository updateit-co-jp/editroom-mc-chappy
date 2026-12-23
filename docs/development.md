# 開発用Eclipseへのデプロイ

```text
File > Import... > General > Existing Projects into Workspace
```

通常は次をimportします。

```text
plugins/jp.updateit.editroom.mcchappy.core
plugins/jp.updateit.editroom.mcchappy.ui
plugins/jp.updateit.editroom.mcchappy.fonts
features/jp.updateit.editroom.mcchappy.fonts.feature
plugins/jp.updateit.editroom.mcchappy.tools.eclipse
plugins/jp.updateit.editroom.mcchappy.svn.cli
features/jp.updateit.editroom.mcchappy.feature
releng/jp.updateit.editroom.mcchappy.target
releng/jp.updateit.editroom.mcchappy.repository
```

既存のEclipse Application起動構成で対象Bundleをworkspace plug-inとして有効化します。詳細は[RCP_WORKSPACE_SETUP.md](RCP_WORKSPACE_SETUP.md)を参照してください。
