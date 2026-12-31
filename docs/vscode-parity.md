# Dafny feature comparison

Reference version [dafny-lang/ide-vscode 3.5.4](https://github.com/dafny-lang/ide-vscode). The comparison covers the 16 settings and eight commands declared in its [manifest](https://github.com/dafny-lang/ide-vscode/blob/master/package.json). The behavior was checked against the packaged extension code and Dafny 4.11.0. The tables describe version 0.0.1. The [IDE scenarios](testing.md) check most of this in a running IDE. The checklists below are for a manual pass.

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

| VS Code command | IntelliJ | Acceptance check |
| --- | --- | --- |
| `dafny.build` | Build Dafny | Build Hello.dfy with `--target:py` and check for `bin/Hello-py/__main__.py`. |
| `dafny.buildCustomArgs` | Build Dafny with Custom Arguments… | Override the output for one build. A subsequent regular build uses the saved configuration. |
| `dafny.run` | Run Dafny Program | Hello.dfy prints its greeting. |
| `dafny.test` | Run Dafny Tests | Hello.dfy executes CheckAnswer. This command runs executable tests, independently of proof markers. A gutter icon runs a single test, which VS Code does not offer. |
| `dafny.restartServer` | Restart Dafny Language Server | Restart with a source file open and check that live diagnostics return. |
| `dafny.showVerificationTrace` | Show Counterexamples | Usages.dfy shows `value == 3` after line 17. Every failing branch has its own values. |
| `dafny.hideVerificationTrace` | Show Counterexamples, switched off | Values disappear at once and stay hidden after the next failure. While it is on, an edit clears old values. |
| `dafny.copyVerificationTrace` | Copy Counterexample as Assumptions | With the caret in SecondCaller, the clipboard receives `assume 3 == value;` and the source stays unchanged. |

## Editor regression checklist

1. In Accounts.dfy, hold Cmd or Ctrl over `Active` on line 19. Check that only the name is underlined and clicking it opens the declaration on line 4. Click the icon next to `CheckAccount` and check that the results window selects it. Double-click `Enable` in the tree to jump to line 8. Open Absolute.dfy for the next checks.
2. Change `== 3` to `== 2`. Wait for an error on the assertion and a failure marker on `Check`. Undo and verify that both clear or update. The IDE smoke test checks the file type, the declaration icon, and the green → red → green stripe next to the assertion.
3. Set verification to Never. Click a stale marker to check one declaration. During a long check, click the pending marker to cancel. The underlying requests are `dafny/textDocument/verifySymbol` and `dafny/textDocument/cancelVerifySymbol`.
4. Split the editor after verification, edit one side and close the other. Both views should agree. A late reply for an older document version must be ignored.
5. Toggle the stripe and declaration icons independently. Disable ghost markup and both gutter options, apply settings and restart the server. Confirm that the old markup stays cleared.
6. In Usages.dfy, Cmd/Ctrl-click the method name on line 2. Expect two references, one for each call, and no reference to the definition itself. Check the reverse jump from either call. FirstCaller has a single usage, SecondCaller has none. The assertion on line 18 should be red with amber context. Correct the expected value to 3. The warning on line 23 should remain until you remove the assumption or turn it into a precondition.
7. Hover over two adjacent verified methods in Usages.dfy. Only the hovered segment should widen. Check the hand cursor and click the amber segment next to line 18 to reveal the assertion. Replace line 17 with `var value = 4;`. The parser should report the error and the previous icons should turn gray without moving the text. Restore `var value := 4;` to resume verification. Editing a comment should retain results even if Dafny omits unchanged snapshots.
8. Test a project in safe mode and an IDE without LSP. Untrusted projects must not start Dafny. With no LSP module, TextMate and the local CLI remain separate from server integration.

## IntelliJ project workflows

1. Create a project with a Python target and a sample. Check that Main.dfy opens and the play icon runs Main. Create another project with a different target and verify that the two configurations are independent.
2. Select a local SDK, switch it in Project Structure and confirm the server restarts with the chosen executable. Test detection and import using a platform-specific Dafny ZIP. Verify that an invalid archive cannot overwrite an existing SDK.
3. Create a file of each kind through New → Dafny File. Confirm the declarations use the supplied name and exactly one .dfy suffix.
4. Save a run configuration with a named entry point, arguments containing spaces, environment variables and a working directory. Reopen the project and run it again. Check that a nested dfyconfig.toml takes precedence over its parent.
