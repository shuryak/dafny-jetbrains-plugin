# Dafny feature comparison

Reference version [dafny-lang/ide-vscode 3.5.4](https://github.com/dafny-lang/ide-vscode). The comparison covers the 16 settings and eight commands declared in its [manifest](https://github.com/dafny-lang/ide-vscode/blob/master/package.json). The behavior was checked against the packaged extension code and Dafny 4.11.0. The [IDE scenarios](testing.md) check most of this in a running IDE.

## Settings

All keys below have the `dafny.` prefix. Configure the IntelliJ equivalents under **Settings → Languages & Frameworks → Dafny**. The plugin does not import VS Code settings.

| Key | VS Code default | IntelliJ behavior |
| --- | --- | --- |
| `automaticVerification` | `onchange` | On change, On save and Never map to `--verify-on:Change`, `Save` and `Never`. |
| `verificationTimeLimit` | 20 seconds | Time limit in seconds. Zero means unlimited. |
| `verificationVirtualCores` | 0 | Zero selects half of the JVM-visible processors rounded down, plus one. A positive value sets the count directly. |
| `verificationCachingPolicy` | No caching | No, Basic and Advanced pass levels 0, 1 and 3 to `--cache-verification`. |
| `markGhostStatements` | true | `--notify-ghostness` enables `dafny/ghost/diagnostics`. The editor applies italics without changing the theme colors. The style can be changed under **Color Scheme → Dafny**. |
| `displayGutterStatus` | true | The native stripe uses `--notify-line-verification-status` and `dafny/verification/status/gutter`. Clickable icons use `dafny/textDocument/symbolStatus` and have a separate toggle. |
| `displayVerificationAsTests` | true | Click a declaration icon to start or cancel a proof and open the Dafny verification tree. The panel tracks results for the selected file, with up to ten earlier snapshots. The verification icons have a separate toggle. Verify Dafny File and Verify Dafny Project show their proofs in the standard test tree of the Run window. |
| `dafnyPlugins` | empty list | Deprecated upstream. Use one `--plugin:<path>` per line in Server arguments. |
| `dafnyServerArguments` | empty list | Server arguments follow the generated flags. Each nonblank line is one argument. |
| `cliPath` | unset | A selected project SDK wins. Otherwise an explicit executable or DLL path overrides automatic discovery. |
| `compilerOutputDir` | `bin` | Build output directory, absolute or relative to the project root. Only affects Build. |
| `dafnyRunArguments` | empty list | Arguments shared by Build, Run and Test. The custom build dialog overrides them once. |
| `version` | latest stable release | Project SDK selection supports different local versions. Managed installation downloads or imports the 4.11.0 archive with Z3. Nightly and other downloads are pending. |
| `dotnetExecutablePath` | unset | Used when launching a DLL, otherwise ignored. Defaults to `dotnet` on PATH. |
| `colorVerificationTrace` | theme colors | Counterexamples use the inlay hint colors of the editor color scheme. Change them under **Color Scheme → Dafny**. |
| `terminalCommandPrefix` | platform dependent | No shell prefix. The IntelliJ Run console launches a process directly. |

## Commands

| VS Code command | IntelliJ | Example |
| --- | --- | --- |
| `dafny.build` | Build Dafny | Build Hello.dfy with `--target:py` and check for `bin/Hello-py/__main__.py`. |
| `dafny.buildCustomArgs` | Build Dafny with Custom Arguments… | Override the output for one build. A subsequent regular build uses the saved configuration. |
| `dafny.run` | Run Dafny Program | Hello.dfy prints its greeting. |
| `dafny.test` | Run Dafny Tests | Hello.dfy executes CheckAnswer. This command runs executable tests, independently of proof markers. A gutter icon runs a single test, which VS Code does not offer. |
| `dafny.restartServer` | Restart Dafny Language Server | Restart with a source file open and check that live diagnostics return. |
| `dafny.showVerificationTrace` | Show Counterexamples | Usages.dfy shows `value == 3` after line 17. Every failing branch has its own values. |
| `dafny.hideVerificationTrace` | Show Counterexamples, switched off | Values disappear at once and stay hidden after the next failure. While it is on, an edit clears old values. |
| `dafny.copyVerificationTrace` | Copy Counterexample as Assumptions | With the caret in SecondCaller, the clipboard receives `assume 3 == value;` and the source stays unchanged. |
