# Implementation notes

The plugin uses public JetBrains APIs and leaves standard behavior to the IDE where it can. This page records the choices behind that and the checks that protect them.

## How it works

| Area | Approach |
| --- | --- |
| Language features | The LSP descriptor uses the [public integration API](https://plugins.jetbrains.com/docs/intellij/language-server-protocol.html#basic-implementation) and adds Dafny's own requests and notifications. The LSP module is optional, so SDKs, the project wizard, templates and run configurations are registered without it. |
| Navigation | Go to Declaration comes from the platform's LSP client. Show Usages and Find Usages go through [a handler](../src/main/kotlin/com/github/shuryak/dafny/lsp/DafnyUsages.kt) that joins the server's references with a search by names in the whole project, because without an `include` or a project file the server sees only the open file. Cmd/Ctrl-hover uses the active keymap, the editor's hyperlink colors and the plugin's own search, so links don't wait for the server. Dafny is asked only about names that the search doesn't know. On a declaration, Go to Declaration opens Show Usages. Go to Symbol, highlighted uses and Parameter Info use the plugin's own search too: the server lists only the files it checks and highlights nothing. The plugin describes a name in Quick Documentation only if the server can't, and comes first, because in a file with errors Dafny answers that it has no information. |
| Names without Dafny | A [Go to Declaration handler](../src/main/kotlin/com/github/shuryak/dafny/lsp/DafnyDeclarationHandler.kt) asks the server first. It answers when Dafny doesn't, and turns a declaration into its uses. It works only while the action runs: a TextMate file is a single element, so an answer to Cmd/Ctrl-hover would underline the whole file. The [names package](../src/main/kotlin/com/github/shuryak/dafny/names) splits sources into tokens, collects declarations and scopes, and never fails on broken code. It guesses types only as far as needed to choose a member. The search runs under a read lock, so it checks for cancellation at every name. Parsed files are kept in memory behind soft references rather than in an index, because parsing 1,400 files takes about 0.2 s. |
| Implementations | `Inheritance` in the names package links traits with types that extend them, and modules with their refinements. A TextMate file has no elements for names, so a `PomDeclarationSearcher` [gives one](../src/main/kotlin/com/github/shuryak/dafny/editor/DafnyImplementations.kt) to Go to Implementation, and only while that action runs: otherwise Rename would take it too. Go to Super and the gutter icons are standard extensions. A click on an icon finds the declaration again by name, because the text can change after the icons appear. |
| Rename | Inside a project the language server renames. Without a project file its answer is an error, so `DafnyRename` takes over. `Renaming` collects the declaration, the members it overrides or implements and all uses, and refuses if one of them is unclear. It then applies the change to the text in memory and resolves the names again: the same places must still belong together. Unclear names in files that no `include` joins with this one don't matter. |
| Settings | `DafnySettings` joins two stored parts: `LocalSettings` in the workspace and `TeamSettings` in `.idea/dafny.xml`. The IDE saves only properties that it can also set, so the options are `var`. |
| Completion | Dafny suggests only attributes and members of classes and arrays. A [contributor](../src/main/kotlin/com/github/shuryak/dafny/editor/DafnyCompletion.kt) for TextMate files runs before the platform's LSP one and uses the same scopes, imports and types as the name search. If it has suggestions, it stops the rest, which would repeat them or offer every word in the file. |
| Completion in dfyconfig.toml | The options are a fixed list, checked against Dafny in a test. The contributor is registered for any language and reads the file itself, because GoLand has no TOML plugin. |
| Indents | TextMate only repeats the previous indent, so [an Enter handler](../src/main/kotlin/com/github/shuryak/dafny/editor/DafnyEnter.kt) opens blocks and continues comments. The indent is the one in the first block of the file, or two spaces like in Dafny's formatter. `.editorconfig` wins over both. |
| Folding and selection | TextMate has no syntax tree, so [both](../src/main/kotlin/com/github/shuryak/dafny/editor/DafnyStructure.kt) come from the plugin's own brackets, comments and declarations. |
| Live templates | Standard IDE templates, so they can be edited in the settings. Their context uses the plugin's own tokens to stay out of comments and strings. |
| Proof analysis | A separate `dafny verify` with `--warn-contradictory-assumptions` and `--warn-redundant-assumptions`, never the language server. Dafny 4.11.0 keeps the program it reports on in static fields of `ProofDependencyWarnings`. With several open files, a server loses warnings, shows them in the wrong file or leaves proofs pending forever. The public `--analyze-proofs` adds suggestions to hide functions, and Dafny 4.11.0 crashes while preparing them for a lemma without a body. |
| Proof stability | `StabilityOutput` splits the output of `dafny measure-complexity` into runs and reads each one with the parser of `dafny verify`. The project stays the input and `--filter-position` selects the file, because a file of a project often doesn't resolve alone. |
| Cost of assertions | `AssertionOutput` reads the log of `dafny verify --isolate-assertions --log-format:text`, which comes after the verdict. `--filter-position` with the line of the name selects the declaration. The log counts columns from one and diagnostics from zero, so the error of an assertion is one column to the left. |
| Coverage | Dafny writes its reports only as HTML, so `readCoverage` takes the path, the places and the states from its tags, not from the text, which isn't escaped. Proofs cover exact pieces of code. Tests report only the line where a block starts, and the plugin extends its color to the whole block. Reports and compiled tests go to a temporary directory. The highlighters belong to the document, so they appear in every editor of the file. |
| Assumption audit | `dafny audit` prints its findings as warnings. The plugin reads those lines and shows them in the IDE's usage view. Report files are not used: they have no source positions. |
| Verification at the caret | Dafny gives only the position of a name, so the plugin finds the declaration around the caret with its own parser and matches the two. |
| Failed server | The IDE keeps a crashed LSP client and doesn't restart it. The LSP descriptor remembers the failure and refreshes a banner that offers to do it. The listener for all client states is internal API. |
| Colors | The color page lists only what the plugin draws itself. TextMate maps the grammar to the language defaults, so a second set of keyword and type colors would have no effect. |
| Editor markers | A project service tracks open editors and the last state of every file, which the status bar shows. Each editor view owns its markers. Dafny 4.11.0 compiles the whole project but verifies only the file whose change caused that, so the plugin asks for the missing proofs of the visible files. If a file opens after the compilation, its results come without a document version. The plugin takes them while the text is the same as on disk. |
| Processes | Menu commands and saved configurations share one command-line state and the [standard Run workflow](https://plugins.jetbrains.com/docs/intellij/execution.html). The IDE handles saving, output, stopping and rerunning. Commands are prepared off the UI thread. |
| Project setup | The [New Project Wizard API](https://plugins.jetbrains.com/docs/intellij/new-project-wizard.html) in IntelliJ IDEA, a `directoryProjectGenerator` with the same form in GoLand and other IDEs without that wizard, a project SDK and [file templates](https://plugins.jetbrains.com/docs/intellij/using-file-templates.html). A new `dfyconfig.toml` never replaces a file created by another process. |
| Fields and run icons | Standard annotators on top of the plugin's own parser, so both work without a language server. TextMate gives fields and variables one color, and reading a file through its lexer again took 90 ms for 55 KB instead of 6 ms. |
| Tests | A single test runs through `--methods-to-test`, which takes a regular expression. `TestOutput` reads the console, because `dafny test` has no structured report. A test can print PASSED itself, so a verdict counts only when the next line confirms it. |
| SDK import | A downloaded or selected archive is always checked against its SHA-256 digest, even if that version is already installed. |

## Packages

`names` is the plugin's own parser, `sdk` finds and installs Dafny, `editor` has what works without a server, and `lsp` has everything that needs one. `execution`, `wizard` and `settings` hold the commands, the project wizard and the settings page. Shared options and file kinds are in the root package.

An IDE without the LSP module can't load the classes of `lsp`, so no other package may use them. `PackagesTest` checks this and the other allowed dependencies in the compiled classes.

## API policy

`verifyPlugin` runs in every build. It fails on compatibility problems, missing dependencies, internal or experimental API and violations of extend-only or override-only rules.

An API scheduled for removal also fails the build, with one exception. `SdkType.suggestHomePath()` is abstract in 2026.2, so the plugin has to override it, while 2026.3 schedules it for removal. The override returns `null` and SDK detection uses `suggestHomePaths(project)`.

IDEs 2026.3 also deprecate the blocking `FileEditorManager.openFile` and `openTextEditor`, and their replacements are missing or experimental in 2026.2. The plugin opens files with `OpenFileDescriptor.navigate`, which is supported in both.

This policy covers JetBrains APIs. Options that Dafny itself marks as experimental remain available.

## What the checks do not cover

Plugin Verifier checks binary compatibility, not behavior. The [IDE scenarios](testing.md) cover behavior in IntelliJ IDEA 2026.2.3. The plugin requires an IDE restart after installation or an update, because TextMate reads bundles only at startup.
