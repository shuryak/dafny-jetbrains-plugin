# Testing Dafny support

The test suite follows the structure of [Changelist Behavior](https://github.com/shuryak/changelist-behavior-plugin). JUnit covers the plugin logic, registrations and external tools. A second plugin drives a disposable project in a real IDE.

## Running the checks

Use JDK 25 and Python 3. The live checks use Dafny 4.11.0, its solver and the official distribution ZIP for the host OS and CPU.

```sh
# Fast JVM tests and offline checks of the Marketplace scripts
./gradlew test
python3 -B -m unittest discover -s .github/tests -v

# Full suite, including the server, CLI and installation from a local ZIP
export DAFNY_TEST_CLI="$(command -v dafny)"
export DAFNY_TEST_ARCHIVE="/path/to/the/official/dafny.zip"
./gradlew test buildPlugin verifyPluginStructure verifyPlugin

# Requires an active graphical desktop and dafny on PATH
./gradlew ideTest
```

Without the environment variables, JUnit skips tests that need the corresponding tool or archive. CI sets both. The external tests run again on every invocation with either variable set. To isolate a case, use `./gradlew test --tests '*DafnyServerTest.rapidIncrementalEditsResolveOnlyTheLatestText'`.

For an installed SDK on macOS, append `-PplatformLocalPath="/Applications/IntelliJ IDEA.app"` to the Gradle command. This selects the local IDE for verification. With a downloaded platform, Plugin Verifier also requests the latest stable IntelliJ IDEA and GoLand builds from branch 263 onward. The graphical suite runs in IDEA.

## Regression coverage

Unit tests mirror the packages of the plugin. Each [IDE scenario](../src/test/kotlin/com/github/shuryak/dafny/ide/Scenario.kt) is named after what it shows.

| Area | What a regression looks like |
| --- | --- |
| Registrations | Wrong IDE range, mandatory LSP, code outside the LSP part that needs it, wrong project listener, missing template or class |
| Highlighting | Comparisons parsed as types, member chains losing the field color, calls and constructors confused, strings or comments treated as code, a type colored differently in a result, field or parameter |
| Navigation | Broken hover ranges, a declaration that leads to itself instead of its uses, wrong file or caret after Back, Show Usages failing on Increment or missing files that Dafny doesn't see |
| Implementations | A type in another file missed, a method of an unrelated class with the same name, icons that lead to an old place after an edit, a name without implementations that leads nowhere |
| Names without Dafny | A name that leads elsewhere than Dafny's own answer, no link in a project without dfyconfig.toml or right after a word, a missing or stale banner, broken code or cyclic imports stopping the search, a long search that ignores cancellation |
| Help on a name | Uses that stay without a highlight, a namesake highlighted with them, the wrong current parameter, no documentation in a file with errors or two in a file without them |
| Go to Symbol | A declaration missing without a `dfyconfig.toml`, the same one listed twice |
| Completion | A name that the sources use is missing, a suggestion that leads elsewhere, members of the wrong type, a popup in comments or new names, duplicates from Dafny, an unfinished line hiding the next declaration |
| Completion in dfyconfig.toml | An option or value that Dafny rejects, options offered in the wrong section, comments or lists, a dash closing the popup |
| Related places | An error that hides which condition failed, a link in its tooltip that leads elsewhere |
| Typing | A new line without an indent, a closing bracket left beside the caret, a comment that turns into code, four spaces instead of two |
| Folding and selection | A block or a comment that doesn't fold, Extend Selection jumping from a word to the whole file |
| Live templates | A template that Dafny rejects, broken indentation, Tab choosing the completion item instead, expansion in comments or strings |
| Proof status | Incorrect symbol priority or stripe colors, stale clicks, unstable gutter width, icons shifted by others in the line, invalidating both editors after a syntax error, late notifications erasing new proofs, stripe lost after reopening an unchanged file, no proofs in the second open file of a project, ghost ranges dropped because of the server's own numbering |
| Verification at the caret | The previous declaration checked instead of the next one, other declarations checked in manual mode |
| Counterexamples | Missing failing branch, internal loop variables in the text, stale values after an edit, missing values in a split editor, verification started in manual mode |
| Proof analysis | Dafny crashing on a lemma without a body, findings that fail a verified program or get lost in its output, proofs of other files in the results |
| Assumption audit | Usual warnings listed as assumptions, unsaved edits ignored, wrong source location, an empty list shown for sources with errors |
| Proof stability | An unstable proof shown as verified, runs mixed up, a file measured without its project, a similar file name measured too |
| Cost of assertions | Other declarations proved too, an error shown at the wrong assertion, two checks of one place merged, errors lost when the run is stopped, a click that leads elsewhere |
| Coverage | A file with spaces or other alphabets in its name ignored, comments colored, a nested block with the color of the outer one, old colors after an edit, colors lost after the file is opened again, compiled tests left in the project |
| Results | Clicking amber context misses the red assertion, wrong tree selection or source location, loss of failed snapshots after repair |
| Proof tree | Diagnostics attached to the wrong declaration, a stopped proof shown as verified, an empty tree for a syntax error, broken links to errors or declarations, the progress option sent to an older Dafny |
| Language edits | Quick fixes failing because Dafny drops their title, Rename missing a closed file, broken formatting or attribute completion |
| Rename without a project | Rename unavailable without dfyconfig.toml, a taken name accepted, a use changed in only one of two files, a half-typed name left after Escape, Undo that takes back only one file, the parameter in `new C(x := 1)` taken for a field |
| Structure | The Structure window losing declarations or their nesting, which the IDE builds from the server's answers |
| Server | Stale diagnostics after Save, close and reopen, unresolved names, rapid incremental changes, cross-file references, manual verification and cancellation, an answer lost because it arrived before the editor opened, active icons for text that does not parse |
| Failed server | A crash, a wrong path or a server that exits at once leaves the editor silently without proofs or links, a banner that stays after a restart, no server after **Trust Project**, a status bar that still shows proofs |
| Colors | The scheme ignored by the stripe or ghost statements, italics missing in one theme, a color page without highlighting |
| Preferences | Settings lost after a restart of the IDE, personal paths in the shared file, a changed shared file ignored until a restart, flags that leak across tools or projects, Reset changes settings, Apply and Restart leave duplicate listeners, ghost and stripe settings interfere |
| Toolchain | Wrong platform SDK selected, aliases duplicated, partial installation left behind, concurrent installation overwritten, solver unavailable on empty PATH |
| Tests | A name that also selects other tests, printed text taken for a verdict, a crash shown as success, a missing link to the failed `expect`, an icon next to a method that is not a test |
| Run and project setup | False Main markers in ghost code, wrong argument boundaries, stale run settings, failed template expansion, wrong project root, old disk contents used after an edit |

The IDE scenarios use IntelliJ actions, Swing events, real editors and a second editor over the same document. The suite checks the action bound to the current keymap and invokes the stripe renderer at a painted coordinate. OS-level pointer appearance, perceived flicker, native file dialogs, downloading an SDK over the network, the interactive New Project wizard and an IDE without the LSP module still need a desktop check. The short cancellation test checks acknowledgement and successful verification of the next version. A proof can finish before cancellation reaches the solver.

`NamesAgainstDafnyTest` asks both Dafny and the plugin about every name in [these sources](../src/test/resources/names). Add new syntax there. To compare on your own project, set `NAMES_CORPUS` to a directory that resolves with every `.dfy` file included.

## Diagnosing failures

- Gradle writes the JUnit report to `build/reports/tests/test/index.html`.
- The IDE suite logs `IDE START` and `IDE PASS` for each scenario. The suite also fails if the IDE blames the plugin for an error, such as a slow operation on the UI thread. A failed scenario reports the active file, caret, proof icons, server state and keyboard focus. Look in `build/ideTest/failed.txt` and the sandbox's `idea.log`, which also lists every message from Dafny. To see them in a regular IDE, add `com.github.shuryak.dafny` under **Help → Diagnostic Tools → Debug Log Settings…**. A startup failure can occur before the test plugin loads.
- To repeat one scenario, pass a part of its name: `./gradlew ideTest -PideScenario="Show Usages" -PideRepeat=20`. Add `-PideShots=<absolute directory>` to save pictures of counterexamples and the proof tree. Leave the computer alone during a run on a regular desktop, because popups close when their window loses focus.
- The disposable IDE skips the project trust prompt. The suite refreshes the file system before the first edit so that a reused sandbox cannot open a File Cache Conflict dialog. It also turns off saving and reloading on focus changes.
- Each run refreshes `build/ideTest/fixture` from the examples and [fixture files](../src/ideTest/fixture), removes stale result markers and requires a fresh `build/ideTest/passed` containing `OK`. The test plugin exits only when the open project matches the explicit test path.
- [CI](../.github/actions/check/action.yml) runs the IDE inside Xvfb with Openbox, because focus and popups need a window manager. Nobody can answer a dialog there, so `ideTest` turns off the user agreement, data sharing, onboarding and project trust prompts. On failure the workflow saves test reports and logs as `dafny-test-diagnostics`. To reproduce a run, see [Running the workflows locally](releasing.md#running-the-workflows-locally).
