# 第三者ライセンスに関する通知と実行時の依存関係

この文書は [英語版](THIRD_PARTY_NOTICES.md) の参考訳です。各コンポーネントに適用される条件は、それぞれのライセンス原文と通知を参照してください。

本プラグインは独立したプロジェクトであり、OpenAI または Eclipse Foundation の製品ではありません。連携先の製品名は、それぞれの提供元を示すために記載しています。本プロジェクトのライセンスは、商標を使用する権利や、ホスティングされたサービスを利用する権利を付与するものではありません。

## 本プラグインに含まれるもの

- 本プロジェクト独自のプラグインコード、ビルド用コードおよび補助コード：[MIT](LICENSE)。Copyright (c) 2026 update it, Inc. 第三者の著作物には、それぞれの利用条件が引き続き適用されます。
- [プロトコルの抜粋スキーマ](protocol/schema/codex-eclipse-selected.schema.json)と、そこから[生成した Java DTO](plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/dto/generated/ProtocolDtos.java)：Apache-2.0。本プラグインは Java 側で使用するプロトコルの一部を定義し、Codex CLI 0.163.0 が出力するスキーマと照合したうえで、Java バインディングを生成しています。上流の完全なスキーマや App Server を複製したものではありません。[NOTICE](NOTICE)、[Apache-2.0 のライセンス原文](LICENSES/Apache-2.0.txt)、[上流の Codex ソースと通知](https://github.com/openai/codex/tree/rust-v0.163.0)を参照してください。
- [`standalone/schema-fixture/`](standalone/schema-fixture)：本プロジェクトの互換性テスト用に作成した最小限の JSON Schema テストデータです（MIT）。Codex が出力するスキーマを複製したものではありません。[NOTICE](NOTICE) を参照してください。
- **Codex Transcript Mono**（Regular、Bold）：Yuko Otawara 氏の [UDEV Gothic NF v2.2.0](https://github.com/yuru7/udev-gothic/releases/tag/v2.2.0) を改名して WOFF2 形式に変換したフォントです（**SIL OFL 1.1**）。文字は削減していません。JetBrains Mono、BIZ UDGothic、Nerd Fonts の記号を組み合わせたもので、フォントバンドルの [`fonts/NOTICES.txt`](plugins/jp.updateit.editroom.mcchappy.fonts/fonts/NOTICES.txt) にフォントのライセンス原文と、記号を含む各素材の出典・著作権表示・適用条件（MIT、Apache-2.0、CC BY 4.0、The Unlicense など）を収録しています。商標は各権利者に帰属します。

## リリースアーカイブに含まれないもの

以下に記載するバージョンは、2026-12-11 に実行環境のダウンロードを確認した時点のものです。

| コンポーネント | 使用方法 | 上流の利用条件・通知 |
| --- | --- | --- |
| Codex CLI / App Server | プラグインはインストール済みのものを起動するか、OpenAI の GitHub Releases から管理対象パッケージをダウンロードします。macOS arm64、Linux x64、Windows x64 で [0.177.1](https://github.com/openai/codex/releases/tag/rust-v0.177.1) を確認済みです。 | [CLI の Apache-2.0 ライセンス](https://github.com/openai/codex/blob/rust-v0.177.1/LICENSE)。パッケージには LGPL-2.1 の GStreamer と GLib のライブラリが同梱されており、各ライブラリの通知は `codex-resources/voice/` にあります。Windows x64 向けパッケージには、[Microsoft のランタイム利用条件](https://visualstudio.microsoft.com/license-terms/vs2026-ga-visualcpp-v14-redist-runtime/)が適用される `vcruntime140.dll` も含まれます。OpenAI のオンラインサービスを利用する場合は、[該当するサービス利用規約](https://openai.com/policies/terms-of-use/)が適用されます。 |
| context-mode | 任意で使えるローカル連携です。ランナーは設定されたバージョンを npm レジストリから取得します。公開レジストリの `latest` は確認時点で [2.2.12](https://registry.npmjs.org/context-mode/2.2.12) を指していました。 | npm パッケージに [Elastic License 2.0](https://github.com/mksglu/context-mode/blob/v2.2.12/LICENSE) が含まれます。このライセンスはローカルでの使用を認め、ホスティングサービスとしての提供、ライセンスキー機能への干渉、および通知の削除に制限を設けています。 |
| Bun | 任意で使えるランナーです。プラグインはインストール済みのものを使用するか、管理対象リリースをダウンロードできます。macOS arm64、Linux x64、Windows x64 で [1.4.5](https://github.com/oven-sh/bun/releases/tag/bun-v1.4.5) を確認済みです。 | [Bun 1.4.5 のライセンスと依存コンポーネントの通知](https://github.com/oven-sh/bun/blob/bun-v1.4.5/LICENSE.md)。Bun は MIT ライセンスで、LGPL-2 の JavaScriptCore と WebKit にリンクしています。 |
| Apache Subversion CLI | Windows の管理版を選ぶと、バージョンを固定した VisualSVN Subversion 1.15.0 の x64 または ARM64 向けアーカイブを取得します。チェックサムを検証し、ライセンスファイルは保持します。macOS と Linux では、別途インストールしたクライアントを使います。 | [VisualSVN コマンドラインツールのダウンロード](https://www.visualsvn.com/downloads/)、[Apache Subversion](https://subversion.apache.org/)。実際に同梱されるコンポーネントと利用条件は、ダウンロードしたパッケージ内の `Licenses/` を参照してください。 |
| Eclipse Platform / JDT | インストール済みの Eclipse がプラットフォームを提供します。JDT がインストールされている場合は、その機能も任意で利用できます。 | [Eclipse Public License 2.0](https://www.eclipse.org/legal/epl-2.0/)。ほかのコンポーネントについては、インストール済みの Eclipse に付属する通知を参照してください。 |
| editroom-subclipse / Subclipse / JavaHL | インストール済みの editroom-subclipse または Subclipse を利用する任意のバックエンドです。本プラグインには、これらのバンドルやネイティブライブラリを同梱していません。 | [editroom-subclipse](https://github.com/updateit-co-jp/editroom-subclipse)、[Subclipse プロジェクト](https://github.com/subclipse/subclipse)。インストール済みのバージョンに付属する通知を参照してください。 |
| Apache Maven / Eclipse Tycho | ビルド時に使うツールです。リポジトリに含まれるセットアップ処理が Maven を別途ダウンロードします。どちらのビルドツールもインストール用アーカイブには含まれません。 | [Apache Maven](https://maven.apache.org/)、[Eclipse Tycho](https://github.com/eclipse-tycho/tycho)。 |

ライセンス条件を確認した Codex CLI のリリースを使い続けるには、**Window > Preferences > MC-Chappy** で **Version** に対象のバージョン（例：`0.177.1`）を指定し、**Download / Update** を選択してください。`latest` を指定すると、プラグインは起動時に新しいリリースがあるか確認します。

提供元がダウンロードを許可していても、別のパッケージの再配布、通知の削除、提供元の商標の使用まで許可されているとは限りません。
