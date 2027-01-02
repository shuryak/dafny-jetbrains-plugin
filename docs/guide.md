# User guide

This guide covers SDKs, run configurations, the editor and commands. For installation, start with the [README](../README.md#installation).

## SDK management

Open **Settings → Languages & Frameworks → Dafny** or **Tools → Dafny → Manage Dafny SDKs…**. The same SDK chooser is available under **File → New → Project… → Dafny**.

| Choice | Behavior |
| --- | --- |
| Detect | Find local installations and read package metadata without starting candidate executables. |
| Add… | Register a local executable or SDK directory, or import the official platform ZIP for 4.11.0. |
| Download… | Download the [official release](https://github.com/dafny-lang/dafny/releases/tag/v4.11.0), check its [published SHA-256 digest](https://github.com/dafny-lang/dafny/releases/expanded_assets/v4.11.0) and install the SDK with its solver under `~/.dafny/sdks/`. |
| Automatic | Use the configured fallback executable or DLL, then `DAFNY_HOME`, PATH, managed installations and common local directories. For a DLL, set the path to `dotnet` if necessary. |

Managed downloads and ZIP imports are pinned to **4.11.0** on macOS arm64/x64, Linux x64 and Windows x64. Use **Add…** with an unpacked SDK for other versions. The language server integration is tested with 4.11.0.

In IntelliJ IDEA, **File → Project Structure → SDKs** manages the IDE's SDK list, and **Project Structure → Project → SDK** is the same choice as on the settings page. A selected Dafny SDK takes precedence over the fallback path. It is shared by the server, menu commands and run configurations. Changing it restarts active language services. Choosing a Dafny SDK replaces the project's SDK, so keep **Automatic** and set a fallback executable when another language needs the project SDK.

## Run configurations and project files

Choose **Run → Edit Configurations… → + → Dafny**. Select a source file or `dfyconfig.toml`, choose a main method or enter its qualified name, and configure the target, Dafny options, program arguments, working directory and environment. The editor suggests method names from a selected `.dfy` file. Dafny checks whether a signature is runnable. Leave the method blank to let Dafny choose. A gutter launch creates or reuses a temporary run configuration for that file and method.

Set **Command** to **Run tests** to run `dafny test` instead. Choose one test or leave the method blank to run all of them. The quickest way to run one test is the gutter icon next to a method marked `{:test}` or `@Test`. With the caret inside a test, **Run** in the editor's context menu also starts just that test. If the nearest `dfyconfig.toml` doesn't include the file, Dafny won't find its tests.

- Targets are C#, Go, JavaScript, Java, Python and experimental C++. **Project default** uses the configured CLI options and project file. The target selected in the wizard is saved in the project file.
- Paths can be relative to the IDE project root. Run configuration arguments use quoting for spaces. The plugin inserts `--` before program arguments. The working directory defaults to the project root.
- Build, Run, Test and Verify Dafny Project search upward from the selected file for the nearest `dfyconfig.toml` within the project. A nested configuration takes precedence. Build, Run and Test fall back to the source file. **Verify Dafny File** always passes the selected file directly.
- Dafny handles [project includes, excludes and options](https://dafny.org/v4.11.0/DafnyRef/DafnyRef#sec-dafny-project-files). The generated project includes `**/*.dfy` and excludes the root-level `bin`, `build` and `out` directories. Review these globs before applying a configuration to an existing workspace.

## Working in the editor

- Open a local `.dfy` or `.dfyi` file. TextMate supplies highlighting and comment delimiters. The language server also receives open `dfyconfig.toml` files.
- [Contracts.dfy](../examples/Contracts.dfy) demonstrates expression highlighting. Implications use the keyword color, numbers use Number and dotted members use Instance field from the editor scheme unless you set another color. Types and modules use the same color in every position. Bare capitalized values use the constant style. This is a lexical convention and can also match capitalized variables.
- Use **Quick Documentation** and **Go to Declaration** on a call. In [Accounts.dfy](../examples/Accounts.dfy), hold ⌘ on macOS or Ctrl on Windows/Linux and hover over `Active` in `assert Active(after)`. IDEA can underline the reference using the definition returned by Dafny. Click to navigate.
- Put the caret on a name to highlight its uses in the file.
- ⌘P on macOS or Ctrl+P on Windows/Linux shows the parameters of the call around the caret and highlights the current one.
- Quick Documentation works even in a file with errors: the plugin then shows the signature and the comment above the declaration.
- **Navigate → Class** and **Navigate → Symbol** find declarations in the whole project, even without a `dfyconfig.toml`.
- **Go to Implementation** leads from a trait or its member to the types that extend it, also from a call. **Go to Super Method** leads back. The gutter icons beside these declarations do the same with a click. Modules with `refines` and their members work the same way. The plugin finds all of this by names in the whole project, because Dafny's server doesn't offer it.
- Dafny gives no definitions for a file that doesn't resolve, for names after `case`, or for some signatures in modules with `refines`. There the plugin looks the name up in the project's sources by scope, imports and declared types. If it can't tell the type before a dot, it lists every member with that name. Clicking a declaration that Dafny doesn't track leads to its uses.
- If a file imports a module from another file and there is no `include` or `dfyconfig.toml`, Dafny can't see that module. A banner above the editor names it and offers to create the project file. Verification needs this file even though navigation works without it. **Don't show again** hides the banner for the project.
- If the Dafny language server crashes or can't start, a red banner above the editor says so. **Restart** starts it again, and **Dafny settings…** lets you correct the path to Dafny. Until then the editor shows no new errors or proofs.
- Cmd/Ctrl-click the declaration name or press the **Go to Declaration** shortcut on it to show usages in the whole project, even without a `dfyconfig.toml`. **Find Usages** lists them in a tool window. In [Usages.dfy](../examples/Usages.dfy), click `Increment` on line 2 to find the calls on lines 10 and 17. Clicking either call returns to the declaration. The example intentionally fails verification on line 18 and raises an unchecked-assumption warning on line 23.
- Click the icon beside `CheckAccount` to open **Dafny → Verification Results**. The tree shows the current file's declarations and status. Select an item to inspect its source line, or double-click it or press Enter to jump to the declaration. Up to ten earlier snapshots are kept in project memory. Historical line numbers refer to the earlier file revision.
- The status bar shows what Dafny is doing with the current file, such as `Dafny: verifying 3 of 8…` or `Dafny: 1 of 8 failed`. Click it for the Dafny commands.
- The left gutter stripe is green for verified lines, blue while checking, amber around a failed proof and red at the error. Hover over a segment to widen it. Click to go to its source line and inspect the declaration in Verification Results. An amber segment next to a failed assertion takes you to the assertion. If a syntax error prevents verification, surviving markers turn gray until Dafny can resolve the file again. Disable **Show a verification stripe in the gutter** to keep just the icons.
- Click a declaration marker to request verification. Click a pending marker to cancel. With **Verify automatically → Never**, use this to check a single declaration. If multiple declarations share a line, one marker represents the highest-priority result.
- **Verify Declaration at Caret** does the same from the keyboard for the declaration around the caret. Between two declarations it takes the next one. Assign a shortcut under **Settings → Keymap → Plugins → Dafny Language**.
- Choose **Tools → Dafny → Show Counterexamples** to see the values that break a proof at the end of each line. In [Usages.dfy](../examples/Usages.dfy), line 17 shows `value == 3`. An edit removes the values, and they return when the changed file fails again. With **Verify automatically → Never**, showing or copying a counterexample verifies the whole file.
- **Copy Counterexample as Assumptions** puts the values for the declaration at the caret on the clipboard as `assume` statements. If that declaration has none, it copies all of them from the file. The source stays unchanged.
- Blocks and comments fold. **Extend Selection** grows from a word to its argument, brackets, statement and declaration.
- **Reformat Code** fixes the indentation of the whole file. Dafny leaves spacing inside a line as it is.
- The tooltip of an error links to the places it refers to, such as the postcondition that couldn't be proved.
- Press ⌥Enter on macOS or Alt+Enter on Windows/Linux for quick fixes, such as inserting the assertion behind a failed bounds check. Dafny offers them only for some errors.
- **Rename** changes a declaration and all its uses, including those in closed files. Dafny does it only with a `dfyconfig.toml` in the file's directory or above it. Without one, the plugin renames by its own analysis. It changes nothing and says why if the new name is taken or if it can't tell what one of the uses means. When a rename touches several files, Dafny may recheck only one of them. Click a stale icon to verify a declaration in another.
- The **Structure** tool window and **Navigate → File Structure** list the declarations of a file. Breadcrumbs below the editor show the module, the type and the declaration around the caret.
- Completion offers names in scope, imported declarations, members after a dot, parameter names and keywords. In a pattern, constructors come first. A call gets its brackets, with the caret inside if there are parameters. After a dot, the plugin works out simple types itself. When it can't, it leaves the answer to Dafny, which also completes attributes after `@`.
- In `dfyconfig.toml`, completion offers the sections, the options of Dafny 4.11 with a short explanation, and their values. It leaves out options that the file already sets.
- Live templates insert common constructs. Type an abbreviation, press Tab, then use Tab to move between the fields: `method`, `lemma`, `function`, `predicate`, `datatype`, `while`, `forall`, `exists`, `calc`, `assertby` for an assertion with its own proof and `forallp` for a `forall` statement with a proof. Change them or add your own under **Settings → Editor → Live Templates → Dafny**.
- Change colors under **Settings → Editor → Color Scheme → Dafny**: the verification stripe, fields, ghost statements and counterexamples. Keywords, types and other code follow **Language Defaults** in the same settings.
- Ghost statements appear in italics. This and the declaration markers can be switched off per project.

## Commands

Use **Tools → Dafny** or the editor context menu. CLI commands save documents first and show output in the Run tool window.

| Command | Behavior |
| --- | --- |
| Verify Declaration at Caret | Check one declaration with the language server and show it in Verification Results. |
| Verify Dafny File | Run `dafny verify` separately from live server checks and show every proof in the test tree. |
| Verify Dafny Project | Verify the nearest `dfyconfig.toml` and its included sources, with the same tree. |
| Analyze Proofs | Verify the current file and list the parts of its proofs that are unused or contradict each other. |
| Measure Proof Stability | Repeat the proofs of the current file ten times with `dafny measure-complexity`. |
| Measure Assertions at Caret | Prove each assertion of one declaration on its own and list the most expensive ones first. |
| Show Proof Coverage | Verify the nearest project, or the file without one, and color the code that the proofs used. |
| Build Dafny | Run `dafny build`. The default output base is `bin/<file-stem>` or `bin/<project-directory-name>`. |
| Build Dafny with Custom Arguments… | Replace the configured build arguments for one invocation. An explicit `-o` or `--output` wins over the output directory setting. |
| Run Dafny Program | Run the entry point with `dafny run`. |
| Run Dafny Tests | Execute methods marked `{:test}` with `dafny test` and show each one in the test tree. |
| Run Dafny Tests with Coverage | Run the tests and color the code that they ran. Needs the .NET SDK. |
| Hide Coverage | Remove the colors of both coverage commands. Available while they are shown. |
| Audit Dafny Assumptions | Run `dafny audit` on the nearest project, or on the file without one, and list everything that Dafny trusts without a proof. |
| Restart Dafny Language Server | Restart the project LSP client for supported open files. |

Both Verify commands use the IDE's test tree. Each declaration is a test with its status and solver time. Double-click a failed one to go to the error, or a verified one to go to its declaration. A file that does not parse or resolve appears as one failed **Syntax and types** entry. The tree needs Dafny 4.10 or later. An older or unrecognized version keeps the plain console. File locations in the output of all commands are links.

Tests use the same tree. Each one keeps the text that it printed. Double-click a failed test to go to the `expect` that failed. Dafny runs all tests in one program, so a crash ends the run: the tree marks the test that was running as failed and later tests don't run.

**Analyze Proofs** finds weak spots in proofs that pass. After the verdict, Dafny lists `requires` clauses, assertions and assumptions that a proof didn't need, and proofs that hold only because their assumptions contradict each other. A method with such assumptions can never be called. Click a finding to go to the code. If you meant a contradiction, write `assert {:contradiction}` and Dafny stops reporting it. Dafny marks this analysis as experimental: it can slow verification down, and a finding is a reason to look, not proof of a mistake. Like the next command, it uses the options of the nearest `dfyconfig.toml` and needs Dafny 4.10 or later.

**Measure Proof Stability** finds proofs that pass by luck. Each run gives the solver the same proofs with other names, another order and another random seed. A proof that passes only in some runs is marked as failed with **Unstable** and can break after an unrelated edit. The tree fills after the last run, with the most expensive proofs first. Select a proof to see each run. The cost is in solver resources, which, unlike time, don't depend on how busy the computer is. A cost that varies a lot between runs is an early sign of an unstable proof. The command uses the options of the nearest `dfyconfig.toml` and needs Dafny 4.10 or later.

**Measure Assertions at Caret** shows which part of a slow or failing proof costs the most. Dafny proves each assertion of the declaration separately, including the checks that it adds itself, such as an index in range or a postcondition. The tree fills at the end, with the most expensive assertions first. Select one to see its solver resources, its share of the total and its time. Double-click it to go to the code. An assertion proved alone can pass even if the whole declaration times out, and then splitting the proof helps. This command also uses the options of the nearest `dfyconfig.toml` and needs Dafny 4.10 or later.

**Show Proof Coverage** colors the code after the proofs: green is what they needed, yellow is what they needed in part, and red is what they never used. A red `requires` or assertion can often go. Red code in a body wasn't needed for the contract, although Dafny also marks a plain assignment such as `y := x` this way. Code without color has nothing to prove.

**Run Dafny Tests with Coverage** uses the same colors for the code that the tests ran. Yellow marks a line where only some of the branches ran. Dafny measures coverage only with its C# backend, so the command uses it instead of the configured one and needs the .NET SDK on `PATH`. Dafny reports coverage only when every test passes.

The colors last until you edit the file, run one of these commands again or choose **Hide Coverage**. Change them under **Settings → Editor → Color Scheme → Dafny**.

**Audit Dafny Assumptions** groups its results by the reason, such as an `assume` statement, a lemma without a body or `{:verify false}`. Assumptions marked with `{:axiom}` come last under **Trusted on purpose**. Double-click a result to go to the code. The audit does not check proofs. If the sources have errors, they appear in the Run window instead.

**Run and Test skip verification by default**, matching the VS Code extension. Run **Verify Dafny File** to check proofs. To enable verification during execution, add `--no-verify:false` to the build, run and test arguments.

The plugin launches processes directly. In the project settings and one-off build dialog, enter one argument per line, without shell quoting. Paths with spaces stay in one argument. For a quick example, install Python 3, set the build, run and test arguments to `--target:py`, then run [Hello.dfy](../examples/Hello.dfy). Expect `Hello, Dafny!` from Run and `CheckAnswer: PASSED` from Test. The default C# backend requires its own .NET toolchain.

On macOS, verification, build and language server processes use `LC_ALL=en_US.UTF-8` to avoid a Dafny 4.11 model parsing issue with decimal values. Run and Test inherit their usual environment.

The build output directory, the time limit, and the build and server arguments are stored in `.idea/dafny.xml`. Add this file to version control to share them with your team: the plugin picks up changes after a pull. Paths to Dafny and .NET, virtual cores, caching, automatic verification and what the editor shows stay on your computer. Server settings apply after an automatic server restart. Build-only changes leave the server running. See the [VS Code feature comparison](vscode-parity.md) for defaults and remaining work.
