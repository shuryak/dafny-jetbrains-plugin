<p align="center">
  <img src="docs/logo.svg" alt="" width="144" height="144">
</p>

<h1 align="center">Dafny Language for JetBrains IDEs</h1>

<p align="center">
  Write a proof, see where it breaks and run the verified program without leaving IntelliJ IDEA, GoLand or another JetBrains IDE.
</p>

<p align="center">
  <a href="#compatibility"><img src="https://img.shields.io/badge/IntelliJ%20IDEA-2026.2.3%2B-6454C0.svg" alt="IntelliJ IDEA 2026.2.3 and later"></a>
  <a href="https://github.com/dafny-lang/dafny/releases/tag/v4.11.0"><img src="https://img.shields.io/badge/Dafny-4.11.0-2F6FEB.svg" alt="Tested with Dafny 4.11.0"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-3DA639.svg" alt="License: MIT"></a>
</p>

<p align="center">
  <a href="#installation">Installation</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#features">Features</a> ·
  <a href="docs/guide.md">User guide</a> ·
  <a href="#compatibility">Compatibility</a> ·
  <a href="#build-from-source">Build from source</a>
</p>

<p align="center">
  <img src="docs/screenshots/counterexample.png" width="655" alt="Usages.dfy in the editor. Three methods have green check marks. SecondCaller has a failure icon, an amber stripe and a red segment beside a failed assertion. The line above it shows the counterexample value == 3.">
</p>

Here, Dafny proves three of the four methods. The assertion in `SecondCaller` fails, and the counterexample on line 17 shows why: `value` is 3, not 4.

[Dafny](https://dafny.org) is a programming language with a built-in verifier. This plugin is an independent preview. It is not affiliated with the Dafny project or JetBrains.

## Installation

1. Download `dafny-plugin-<version>.zip` from [Releases](../../releases), or [build it from source](#build-from-source).
2. In **Settings → Plugins**, open the gear menu and choose **Install Plugin from Disk…**.
3. Select the ZIP without unpacking it.

Keep the bundled **TextMate Bundles** plugin enabled. You do not need to install Dafny first, because the plugin can download it with the Z3 solver.

## Quick start

1. Choose **File → New → Project → Dafny**. Keep **Automatic** to use a local Dafny installation, or click **Download…** to get Dafny 4.11.0.
2. Leave **Add sample code** checked and click **Create**.
3. Click the green triangle beside `method Main()`. The program prints `Hello, Dafny!` in the Run tool window.

The default target is Python and requires Python 3. Other targets need their own toolchains.

To see a failing proof, open [Usages.dfy](examples/Usages.dfy) and turn on **Tools → Dafny → Show Counterexamples**.

## Features

| Feature | What it does |
| --- | --- |
| **Live verification** | Icons and a colored gutter stripe show what is proved, what is being checked and which line fails. Click an icon, or use **Verify Declaration at Caret**, to verify a single declaration. The status bar sums up the file. |
| **Counterexamples** | See the values that break a proof beside the code, or copy them as `assume` statements. |
| **Proof analysis** | Find `requires` clauses and assertions that a proof doesn't need, and proofs that pass only because their assumptions contradict each other. |
| **Proof stability** | Repeat proofs with different random seeds to find the unstable and the most expensive ones. |
| **Cost of assertions** | Prove each assertion of a declaration on its own to find the one that slows the proof down. |
| **Coverage** | See in the editor which code the proofs needed and which code the tests ran. |
| **Assumption audit** | List every `assume`, axiom and skipped proof that the program relies on. |
| **Navigation** | Go to Declaration, Go to Implementation, Go to Symbol, Show Usages, Parameter Info and Quick Documentation. Errors link to the conditions they refer to. Names work in the whole project, even in files that Dafny can't resolve. |
| **Editing** | Completion knows scopes, imports, datatypes and members. Live templates insert methods, lemmas, loops and quantifiers. Blocks fold, and Extend Selection follows the syntax. Completion also covers the options in `dfyconfig.toml`. Reformat Code fixes indentation, quick fixes insert missing assertions, and Rename updates every file of a project with `dfyconfig.toml`. |
| **Projects and SDKs** | Create projects and files from templates. Choose a Dafny version for each project. |
| **Build, run and test** | Start a program or a single `{:test}` from the gutter or save a run configuration with a target, arguments and environment. |

### Proofs as tests

**Verify Dafny File** and **Verify Dafny Project** show each declaration in the IDE's test tree with its status and solver time. Double-click a failed proof to go to the error.

<img src="docs/screenshots/proof-tree.png" width="845" alt="Run tool window for Dafny verify, Hello.dfy. Test Results shows one test failed and one passed.">

### Run from the gutter

The triangle runs the program. The check mark beside it shows that the method is verified.

<img src="docs/screenshots/run-gutter.png" width="496" alt="Hello.dfy with check marks beside CheckAnswer and Main and a green run triangle beside Main.">

> [!NOTE]
> **Run** and **Test** skip verification by default, like the VS Code extension. Use **Verify Dafny File** to check proofs.

The [user guide](docs/guide.md) covers SDKs, run configurations, editor features and all commands. Coming from VS Code? See the [feature comparison](docs/vscode-parity.md).

## Compatibility

The plugin requires build `262.10968.63` (2026.2.3) or later and declares no upper limit. Live verification and navigation need the [JetBrains LSP API](https://plugins.jetbrains.com/docs/intellij/language-server-protocol.html), which is also available in [free mode](https://blog.jetbrains.com/platform/2025/11/intellij-platform-2025-3-what-plugin-developers-should-know/).

| IDE | What was checked |
| --- | --- |
| IntelliJ IDEA 2026.2.3 | Unit tests, Plugin Verifier and the full UI suite on macOS and Linux |
| IntelliJ IDEA 2026.2.3 on Windows | Unit tests only, including those with a real Dafny |
| Latest IntelliJ IDEA and GoLand | Plugin Verifier only |

Other IDEs have not been tested. The language server integration is tested with Dafny **4.11.0**.

## Build from source

Use **JDK 25** and the included Gradle wrapper.

```sh
./gradlew test buildPlugin verifyPluginStructure
```

The installable ZIP is in `build/distributions/`. Gradle downloads IntelliJ IDEA by default. To use an installed IDE, pass `-PplatformLocalPath="/Applications/IntelliJ IDEA.app"`.

| Command | What it does |
| --- | --- |
| `./gradlew runIde` | Starts a sandbox IDE with the plugin. |
| `./gradlew test` | Runs the unit tests. Tests that need Dafny are skipped unless you [set its path](docs/testing.md#running-the-checks). |
| `./gradlew ideTest` | Drives a real IDE through the UI scenarios. Needs a graphical desktop and `dafny` on PATH. |
| `./gradlew verifyPlugin` | Checks compatibility with supported IDE versions. |

- [Testing](docs/testing.md) describes regression coverage and how to diagnose failures.
- [CI and releases](docs/releasing.md) covers GitHub Actions, publishing and running the workflows locally in Docker.
- [Implementation notes](docs/implementation.md) explain the design and API policy.

## AI disclosure

This project’s code, tests and documentation are written using generative AI. The plugin itself runs locally using IntelliJ Platform APIs and the Dafny toolchain. It requires no AI service or API key.

## License

Copyright © 2026 shuryak. This project is distributed under the [MIT license](LICENSE).

It includes third-party work under its own terms:

- The grammar and language configuration come from [dafny-lang/ide-vscode](https://github.com/dafny-lang/ide-vscode) 3.5.4 under the [MIT license](src/main/textmate/LICENSE.txt). The grammar has XML escaping and regex changes for the IDE's regex engine, and colors types, modules and constructors more consistently.
- The plugin logo is original artwork. Its colors and seaside motif refer to the [Dafny logo](https://github.com/dafny-lang/dafny/blob/master/docs/images/dafny-logo.jpg). [generate.py](docs/logo/generate.py) draws the logo and the plugin icons.
- The Dafny file icon is based on the IntelliJ Platform file type icons. Copyright 2000–2022 JetBrains s.r.o. and contributors, [Apache License 2.0](src/main/resources/META-INF/licenses/jetbrains-icons.txt).
