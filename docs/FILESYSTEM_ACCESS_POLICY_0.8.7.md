# Filesystem Access Policy — MC-Chappy

## 目的

調査に必要な読み取り範囲を過度に狭めず、編集による影響範囲だけをWorking projectsへ厳格に限定する。

## 権限モデル

| 対象 | 外部読み取りON（既定） | 外部読み取りOFF | 書き込み |
| --- | --- | --- | --- |
| 選択したWorking project | 読み取り可 | 読み取り可 | 可 |
| 選択外のworkspace project | 読み取り可 | 読み取り可 | 不可 |
| `.metadata`等workspace内 | 読み取り可 | 読み取り可 | 不可 |
| workspace外の通常ファイル | 読み取り可 | 不可 | 不可 |
| workspace外linked resource | 読み取り可 | 不可 | 不可 |
| Codex/tool用一時scratch | 読み取り可 | 必要最小限 | sandbox互換の一時書き込みのみ |

「読み取り可」はCodexが必ず読むという意味ではない。ユーザーの依頼に必要かをCodexが判断する。外部読み取りを許可していても、無関係または機微なファイルを探索しないようprompt scopeへ明示する。

## 実装境界

### ProjectScope

- `allowsRead(Path)`と`allowsWrite(Path)`を分離。
- 従来の`allows(Path)`は互換用にstrict write判定のaliasとして残す。
- `allowsAllWrites(List<Path>)`をfile-change承認で使用。
- read preferenceをscope signatureへ含め、変更時に接続を作り直す。

### Codex App Server

permission profileは次の優先関係を持つ。

1. filesystem全体またはworkspace rootへ`read`
2. 選択したproject rootへ`write`
3. networkは無効

workspace rootを`write`にはしない。custom profileを受け付けない場合は広いprofileへfallbackせず接続を失敗させる。これにより、UI側検査の不具合だけで書き込み境界が広がらない。

### UIとapproval

- attachment、editor context、transcript file link、Problem contextは`allowsRead`を使用。
- file change、grant root、format、organize imports、clean buildは`allowsWrite`を使用。
- command cwdはread policyで判定する。
- additional permissionの`read`と`write`を別々に検査する。
- workspace外write permission requestは常に拒否する。

### Eclipse IDE tools

Eclipse resourceは論理project所属と物理pathの両方を検査する。

- read-only tool: open projectに属することを確認し、read preferenceに従う。
- modifying tool: selected projectであること、かつresourceの実体がproject root配下であることを確認する。
- marker返却時も各marker resourceを再検査する。

## fail-closed条件

- workspace rootを解決できない。
- standalone App Serverへfilesystem configを渡せない。
- custom permission profileが拒否された。
- pathの実体を検証できない。
- modifying toolにselected-project write tokenがない。
- symlink／linked resourceが書き込み対象project外へ解決される。

## 残存事項

OS、Codex CLI version、sandbox backendによってfilesystem enforcementの実装は異なる。実Eclipse環境では以下を確認する。

- Windows/macOS/Linuxでworkspace外read ON/OFFが期待どおり切り替わること。
- selected project以外へのshell redirection、patch、rename、deleteが拒否されること。
- external linked projectを選択した場合、そのprojectだけは編集できること。
- temporary scratch以外のworkspace外ファイルが変更されないこと。

選択プロジェクトは書き込み可能projectの意味で使用する。
