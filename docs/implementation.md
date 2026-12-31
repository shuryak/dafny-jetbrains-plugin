# Implementation notes

The plugin uses public JetBrains APIs and leaves standard behavior to the IDE where it can. This page records the choices behind that and the checks that protect them.

## How it works

| Area | Approach |
| --- | --- |
| Language features | The LSP descriptor uses the [public integration API](https://plugins.jetbrains.com/docs/intellij/language-server-protocol.html#basic-implementation) and adds Dafny's own requests and notifications. The LSP module is optional, so SDKs, the project wizard, templates and run configurations are registered without it. |
| Navigation | Go to Declaration and Show Usages come from the platform's LSP client. Cmd/Ctrl-hover uses the active keymap, the editor's hyperlink colors and a cancellable definition request. Only resolved declarations receive a temporary mouse binding in that editor. |
| Names without Dafny | A [Go to Declaration handler](../src/main/kotlin/com/github/shuryak/dafny/DafnyDeclarationHandler.kt) asks the server first and answers only when Dafny doesn't. The [names package](../src/main/kotlin/com/github/shuryak/dafny/names) splits sources into tokens, collects declarations and scopes, and never fails on broken code. It guesses types only as far as needed to choose a member. The search runs under a read lock, so it checks for cancellation at every name. Parsed files are kept in memory behind soft references rather than in an index, because parsing 1,400 files takes about 0.2 s. |
| Completion | Dafny suggests only attributes and members of classes and arrays. A [contributor](../src/main/kotlin/com/github/shuryak/dafny/DafnyCompletion.kt) for TextMate files runs before the platform's LSP one and uses the same scopes, imports and types as the name search. If it has suggestions, it stops the rest, which would repeat them or offer every word in the file. |
| Completion in dfyconfig.toml | The options are a fixed list, checked against Dafny in a test. The contributor is registered for any language and reads the file itself, because GoLand has no TOML plugin. |
| Live templates | Standard IDE templates, so they can be edited in the settings. Their context uses the plugin's own tokens to stay out of comments and strings. |
| Proof analysis | The server and `dafny verify` get `--warn-contradictory-assumptions` and `--warn-redundant-assumptions`, and the IDE shows the results like any other warning. The public `--analyze-proofs` adds suggestions to hide functions, and Dafny 4.11.0 crashes while preparing them for a lemma without a body. Quick fixes check the source again, because a warning can be older than the text. |
| Stalled proofs | With the proof analysis on, Dafny 4.11.0 keeps the file it reports on in static fields of `ProofDependencyWarnings`. When several files verify at the same time, the proofs of one often stay pending forever, and cancelling them doesn't help. If the server stays silent for longer than the time limit while proofs are pending, `DafnyDecorations` opens the file on the server again under the same version, which starts a new compilation. Each version of a file gets one attempt, so a proof that a project file or an attribute allows more time can still finish. Remove this when the oldest supported Dafny no longer has the static fields. |
| Proof stability | `StabilityOutput` splits the output of `dafny measure-complexity` into runs and reads each one with the parser of `dafny verify`. The project stays the input and `--filter-position` selects the file, because a file of a project often doesn't resolve alone. |
| Assumption audit | `dafny audit` prints its findings as warnings. The plugin reads those lines and shows them in the IDE's usage view. Report files are not used: they have no source positions. |
| Verification at the caret | Dafny gives only the position of a name, so the plugin finds the declaration around the caret with its own parser and matches the two. |
| Failed server | The IDE keeps a crashed LSP client and doesn't restart it. The LSP descriptor remembers the failure and refreshes a banner that offers to do it. The listener for all client states is internal API. |
| Colors | The color page lists only what the plugin draws itself. TextMate maps the grammar to the language defaults, so a second set of keyword and type colors would have no effect. |
| Editor markers | A project service tracks open editors, and each editor view owns its markers and navigation. An edit or a closed editor clears the highlight, cursor, mouse binding and pending request. |
| Processes | Menu commands and saved configurations share one command-line state and the [standard Run workflow](https://plugins.jetbrains.com/docs/intellij/execution.html). The IDE handles saving, output, stopping and rerunning. Commands are prepared off the UI thread. |
| Project setup | The [New Project Wizard API](https://plugins.jetbrains.com/docs/intellij/new-project-wizard.html), a project SDK and [file templates](https://plugins.jetbrains.com/docs/intellij/using-file-templates.html). A new `dfyconfig.toml` never replaces a file created by another process. |
| Run icon | The gutter finds `Main` and test declarations lexically, so the icon works without a language server. |
| Tests | A single test runs through `--methods-to-test`, which takes a regular expression. `TestOutput` reads the console, because `dafny test` has no structured report. A test can print PASSED itself, so a verdict counts only when the next line confirms it. |
| SDK import | A downloaded or selected archive is always checked against its SHA-256 digest, even if that version is already installed. |

## API policy

`verifyPlugin` runs in every build. It fails on compatibility problems, missing dependencies, internal or experimental API and violations of extend-only or override-only rules.

An API scheduled for removal also fails the build, with one exception. `SdkType.suggestHomePath()` is abstract in 2026.2, so the plugin has to override it, while 2026.3 schedules it for removal. The override returns `null` and SDK detection uses `suggestHomePaths(project)`.

IDEs 2026.3 also deprecate the blocking `FileEditorManager.openFile` and `openTextEditor`, and their replacements are missing or experimental in 2026.2. The plugin opens files with `OpenFileDescriptor.navigate`, which is supported in both.

This policy covers JetBrains APIs. Options that Dafny itself marks as experimental remain available.

## What the checks do not cover

Plugin Verifier checks binary compatibility, not behavior. The [IDE scenarios](testing.md) cover behavior in IntelliJ IDEA 2026.2.3. The plugin requires an IDE restart after installation or an update, because TextMate reads bundles only at startup.
