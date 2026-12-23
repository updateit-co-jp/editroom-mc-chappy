# Third-party notices and runtime dependencies

This is an independent plug-in, not an OpenAI or Eclipse Foundation product.
The names of interoperating products identify their respective providers.
The project license does not grant trademark rights or rights to use hosted
services.

## Included material

- Original plug-in and build/support code: [MIT](LICENSE), copyright (c) 2026
  update it, Inc. Third-party material retains its own terms.
- [Protocol projection](protocol/schema/codex-eclipse-selected.schema.json)
  and its [generated Java DTOs](plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/dto/generated/ProtocolDtos.java):
  Apache-2.0. The plug-in defines a selected Java-facing projection, checks it
  against the schema emitted by Codex CLI 0.163.0, and generates local Java
  bindings. This is not a copy of the complete upstream schema or App Server.
  See [NOTICE](NOTICE), the [Apache-2.0 text](LICENSES/Apache-2.0.txt), and the
  [upstream Codex source and notice](https://github.com/openai/codex/tree/rust-v0.163.0).
- [`standalone/schema-fixture/`](standalone/schema-fixture): minimal JSON
  Schema fixtures written for the project's own compatibility tests (MIT). They
  are not copies of Codex's emitted schema; see [NOTICE](NOTICE).
- **Codex Transcript Mono** (Regular and Bold): a renamed WOFF2 conversion of
  [UDEV Gothic NF v2.2.0](https://github.com/yuru7/udev-gothic/releases/tag/v2.2.0)
  by Yuko Otawara, **SIL OFL 1.1**. The glyphs are not subset. This combines
  JetBrains Mono, BIZ UDGothic and Nerd Fonts symbols. The optional font bundle contains
  [the complete font license, source notices and icon credits](plugins/jp.updateit.editroom.mcchappy.fonts/fonts/NOTICES.txt)
  in `fonts/NOTICES.txt`, including MIT, Apache-2.0, CC BY 4.0 and The Unlicense
  notices for incorporated materials. Brand names and marks belong to their owners.

## Not included in the release archives

The versions below record the runtime downloads checked on 2026-12-11.

| Component | How it is used | Upstream terms / notices |
| --- | --- | --- |
| Codex CLI / App Server | The plug-in runs an existing installation or downloads the managed package from OpenAI's GitHub Releases. Verified [0.177.1](https://github.com/openai/codex/releases/tag/rust-v0.177.1) on macOS arm64, Linux x64, and Windows x64. | [Apache-2.0 for the CLI](https://github.com/openai/codex/blob/rust-v0.177.1/LICENSE). The packages include LGPL-2.1 GStreamer and GLib libraries and their notices in `codex-resources/voice/`. The Windows x64 package also contains `vcruntime140.dll` under the [Microsoft runtime terms](https://visualstudio.microsoft.com/license-terms/vs2026-ga-visualcpp-v14-redist-runtime/). Use of OpenAI's online services is subject to the [applicable service terms](https://openai.com/policies/terms-of-use/). |
| context-mode | Optional local integration. The runner resolves the configured version from the npm registry. The public registry's `latest` resolved to [2.2.12](https://registry.npmjs.org/context-mode/2.2.12). | [Elastic License 2.0](https://github.com/mksglu/context-mode/blob/v2.2.12/LICENSE), included in the npm package. The license permits local use and sets limits on hosted services, interference with license-key functionality, and removal of notices. |
| Bun | Optional runner. The plug-in can use an existing installation or download a managed release. Verified [1.4.5](https://github.com/oven-sh/bun/releases/tag/bun-v1.4.5) on macOS arm64, Linux x64, and Windows x64. | [Bun 1.4.5 license and dependency notices](https://github.com/oven-sh/bun/blob/bun-v1.4.5/LICENSE.md). Bun is MIT and links LGPL-2 JavaScriptCore and WebKit. |
| Apache Subversion CLI | The managed Windows option fetches pinned, checksum-verified VisualSVN Subversion 1.15.0 archives for x64 or ARM64 and retains their license files. macOS/Linux use a separately installed client. | [VisualSVN command-line tools download](https://www.visualsvn.com/downloads/), [Apache Subversion](https://subversion.apache.org/). Use the downloaded package's `Licenses/` for the exact bundled components and terms. |
| Eclipse Platform / JDT | An installed Eclipse host supplies the platform and, when present, optional JDT functionality. | [Eclipse Public License 2.0](https://www.eclipse.org/legal/epl-2.0/). Refer to the Eclipse installation's notices for its other components. |
| editroom-subclipse / Subclipse / JavaHL | Optional backend using the existing editroom-subclipse or Subclipse installation; the plug-in does not ship these bundles or native libraries. | [editroom-subclipse](https://github.com/updateit-co-jp/editroom-subclipse), [Subclipse project](https://github.com/subclipse/subclipse). Refer to the installed versions' notices. |
| Apache Maven / Eclipse Tycho | Build-time tools; the checked-in bootstrap downloads Maven separately. Neither build runtime is included in the install archives. | [Apache Maven](https://maven.apache.org/), [Eclipse Tycho](https://github.com/eclipse-tycho/tycho). |

To keep using a Codex CLI release whose license terms you have reviewed, set
**Version** to that release (for example, `0.177.1`) in
**Window > Preferences > MC-Chappy** and select **Download / Update**. With
`latest`, the plug-in checks for newer releases at startup.

Do not treat a provider's download permission as permission to redistribute
a different package, strip its notices, or use the provider's trademarks.
