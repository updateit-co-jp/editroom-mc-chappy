# SVN runtime setup

## Reading tool results

### Repository URLs and revisions

The read tools `log`, `diff`, `cat`, `info`, `list`, `blame`, `propget` and `proplist` accept an optional `url`. Keep `path` as a local working-copy path inside the thread's Working Projects; it identifies the repository and supplies the backend/authentication context. `url` accepts an absolute URL in that repository or `^/path` relative to its repository root. A branch checkout can therefore inspect TRUNK without switching or updating the checkout.

For example, with `path: "feature-x"` pointing to the checkout:

```json
{"path":"feature-x","url":"^/","revisionStart":"1234","revisionEnd":"1234","verbose":true}
```

Use that request with `eclipse_svn/log` to read r1234 across the entire repository, including changes outside the branch. For its complete patch, use `eclipse_svn/diff`:

```json
{"path":"feature-x","url":"^/","change":1234}
```

For file contents, use `eclipse_svn/cat` with `url: "^/trunk/path/to/file.java"` and `revision: "1234"`. Optional `pegRevision` identifies a path before deletion or after a rename; the operative `revision` selects the contents. By default the peg follows the requested revision (the end revision for blame/diff), or HEAD. URL diff requires a change number or a revision pair; working-copy revision keywords such as BASE cannot be used with URLs.

Both backends support these repository reads. Status and commit remain local-only. URLs outside the anchor's repository, credentials in URLs and traversal paths are rejected. Output identifies the repository target, local anchor and peg revision. After updating, start a new thread to obtain the updated tool schema.

SVN tool output includes the backend, resolved target path and requested comparison/revision range. Diff against the working copy reads saved files on disk. A successful empty result is described explicitly: `No differences found ...` or `No log entries returned ... (0 entries)`, rather than an empty text field. Compare the displayed target and revisions with the intended status/diff/log target before interpreting a zero result.

An XML response for a different operation, or empty working-copy metadata, is rejected. Native SVN warnings are reported as failures with their warning codes because the result may be incomplete; raw stderr containing URLs or credentials is not returned.

Open **Preferences > MC-Chappy > SVN**. Selecting a backend starts an availability check in the background. **Check availability** repeats it. The status includes the version and runtime identity, or a reason the backend cannot be used. Changing to an unavailable backend is rejected on Apply/OK. An existing unavailable setting does not block unrelated preference changes.

## editroom-subclipse / Subclipse (JavaHL)

Install [editroom-subclipse](https://updateit-co-jp.github.io/editroom-subclipse/) or [Subclipse](https://subclipse.github.io/) with its JavaHL connector, configure **Preferences > Team > SVN**, then restart Eclipse. Use one of them per Eclipse: editroom-subclipse does not support being installed next to Subclipse. If both are found, editroom-subclipse is used; when it cannot start, the error is reported and Subclipse is not used instead. **Check availability**, tool results and errors name the product in use. Codex borrows and returns the configured Subclipse client and uses its authentication settings. The bridge is delivered in the Codex SVN bundle; a separate Codex Subclipse adapter installation is unnecessary. SVNKit and command-line connectors are excluded. Codex does not change Subclipse's connector selection.

The bridge supports log, cat, info, status, list, blame, propget, proplist and diff. It generates patches in Java to avoid external diff helpers. URL reads support historical directory patches and recursive historical info/properties; the older local-path historical variants retain their restrictions, so specify `url` for those reads. Binary changes are identified without a binary patch. File patches exceeding 4,000 combined lines require the native backend. There is no automatic backend fallback.

## Managed SVN CLI (previously Bundled SVN CLI)

On **Windows x64 / ARM64**, click **Download / Install SVN CLI**. The progress dialog supports cancellation. It installs Apache Subversion 1.15.0 into Eclipse's per-user plugin state area, including required DLLs and licenses; administrator privileges and PATH changes are unnecessary. A failed or cancelled installation preserves the previously active runtime. Repeating the action repairs a corrupt installation.

The download comes directly from VisualSVN's HTTPS site. [Apache's binary packages page](https://subversion.apache.org/packages.html) lists VisualSVN as a Windows provider; Apache itself does not maintain binary packages. The plugin pins these original vendor archives:

| Architecture | Archive | SHA-256 |
|---|---|---|
| x64 | `Apache-Subversion-1.15.0-x64.zip` | `98bb798dd6c70cc875b9bdacd600594351cf88f0a39a831a5055df061c871bb5` |
| ARM64 | `Apache-Subversion-1.15.0-ARM64.zip` | `65bf60ed3d01e55912cab14a1f60a373a7689edf73023c071b3fb587871033d4` |

The plugin checks archive and installed-file hashes, then runs the selected executable's `--version --quiet` to verify availability. Tool execution uses the absolute managed executable, literal arguments and no shell. Extra administrative executables in the vendor ZIP are omitted. The operation allowlist remains authoritative; commit remains disabled by default and requires the existing explicit opt-in.

### macOS / Linux: user-installed Subversion

Apache publishes no macOS/Linux binaries, and the packagers listed on the Apache binary packages page for those platforms are package managers (Homebrew, MacPorts, Fink, distribution packages) rather than standalone archives. Codex therefore uses a Subversion client that the user installed, for example:

```bash
brew install subversion          # macOS (Homebrew)
sudo port install subversion     # macOS (MacPorts)
sudo apt install subversion      # Debian / Ubuntu
sudo dnf install subversion      # Fedora / RHEL
```

Then click **Check availability**. The status shows `User-installed: <absolute path>` and the version. The download button is hidden on these platforms.

Only these fixed absolute locations are checked, in order. The host `PATH` is never searched, so an unexpected `svn` earlier in `PATH` cannot be selected:

| OS | Locations |
|---|---|
| macOS | `/opt/homebrew/bin/svn`, `/usr/local/bin/svn`, `/opt/local/bin/svn`, `/sw/bin/svn`, `/usr/bin/svn` |
| Linux | `/usr/bin/svn`, `/usr/local/bin/svn`, `/bin/svn`, `/home/linuxbrew/.linuxbrew/bin/svn`, `/snap/bin/svn` |

A candidate is used only if it is an executable regular file and `svn --version --quiet` succeeds; a stub such as a missing-Xcode `/usr/bin/svn` is skipped. The client keeps the user's own `~/.subversion` configuration and system trust store (the managed CA bundle override is not applied). Execution remains shell-free with literal arguments and the same operation allowlist. Updating the client is left to the package manager.

Packaged, hash-verified runtime fragments remain supported if provided by a distribution and take precedence over detection; this feature currently ships none.

## Verification limits

The build, offline service/bridge regression and extraction of both original vendor ZIPs are verified on macOS. This does not establish that native JavaHL or the Windows executables work in an installed Eclipse. Check both in the target Eclipse and operating system before relying on them.
