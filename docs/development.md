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


### 作業ファイルの文字コード（read_file / edit_file）

ファイル個別の設定、ファイル内の明示的な文字コード（UTF-8 BOM、XML宣言）、親フォルダー・プロジェクトの明示設定の順で判定します。個別設定と宣言が矛盾する場合や、指定した文字コードで正しく復号できない場合は、別の文字コードに変換して保存しません。ワークスペース全体の既定値は手動で変更した場合もヒント扱いです。個別の明示指定がなければ、非ASCIIの正しいUTF-8を先に確認し、Eclipseの既定値、MS932、EUC-JPの順に試します。ASCIIだけのファイルに文字を追加するときはEclipseの既定値を使います。複数の文字コードで読み取れるファイルは、対象のプロジェクトまたはファイルに文字コードを明示してください。
XML宣言が Shift_JIS のときは、標準の Shift_JIS で読み取れる限りそのまま扱います。ファイル個別の指定がなく、Windows 拡張のバイトを含む場合だけ Windows-31J (MS932) として試し、結果に文字コードを表示します。ファイル個別に Shift_JIS を指定した場合にはこの読み替えを行いません。

`edit_file` が扱えるのは、編集前・編集後とも4 MiB以下のファイルです。複数の編集では途中の結果も対象です。編集ごとに、文字数は置換後の文字列を作る前に、ファイルの文字コードでのバイト数（BOMを含む）は作った後に確認します。保存前にも確認し、上限を超える編集はエラーとして元のファイルを変更しません。
