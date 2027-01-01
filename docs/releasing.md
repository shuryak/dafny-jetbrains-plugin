# Continuous integration and releases

The workflows are based on those of [Changelist Behavior](https://github.com/shuryak/changelist-behavior-plugin).

| Workflow | Runs | What it does |
| --- | --- | --- |
| [Build](../.github/workflows/build.yml) | On pushes to `main` and on pull requests. A newer push cancels the running check. | Tests the workflow scripts, installs Dafny, then runs JUnit, Plugin Verifier and the IDE scenarios on Linux. JUnit also runs on Windows. |
| [Release](../.github/workflows/release.yml) | Manually on `main` | Sets the version, repeats the Linux checks, pushes the release commit and tag together and publishes a GitHub release with the ZIP. |
| [Marketplace](../.github/workflows/marketplace.yml) | Manually on `main` | Checks a published ZIP, or submits it to JetBrains Marketplace with **Submit** on. |

## Publishing a GitHub release

Open **Actions → Release → Run workflow**, select `main` and enter a version such as `0.0.1`. It must have three numeric components and be at least as high as the one in `gradle.properties`. GitHub Actions needs permission to push to `main` and create release tags.

Nothing is pushed until all checks pass. The release notes list the commit subjects since the previous `release-X.Y.Z` tag, and the plugin shows the same list as **What's New** in the IDE and on Marketplace. Existing tags are never overwritten. If publication fails after the push, finish the release from the existing tag using the ZIP built from that commit.

## Submitting to JetBrains Marketplace

The first version of a plugin has to be uploaded through the Marketplace web form. The scripts expect it to be 0.0.1. If it is another version, change `MANUAL_SUBMISSIONS` in [marketplace.py](../.github/scripts/marketplace.py).

For later versions, open **Actions → Marketplace → Run workflow** on `main`.

| Version | Submit | Result |
| --- | --- | --- |
| Refresh list | Off | Rebuild the dropdown without uploading. Reopen **Run workflow** after the run finishes. |
| `X.Y.Z` | Off | Check the release ZIP, SHA-256 digest, plugin ID and version without uploading. |
| `X.Y.Z` | On | Repeat the checks and submit that exact ZIP for review. |

If an upload fails or the response is unclear, check the update in Marketplace before starting a new manual run. Rerunning an upload is disabled to avoid sending it twice.

Add two repository secrets under **Settings → Secrets and variables → Actions**.

| Secret | Purpose |
| --- | --- |
| `JETBRAINS_MARKETPLACE_TOKEN` | Read Marketplace versions and upload the selected update. |
| `GH_MARKETPLACE_WORKFLOW_PAT` | Update the version dropdown. Use a fine-grained GitHub token scoped to this repository with **Contents** and **Workflows** set to **Read and write**. The owner must be allowed to commit directly to `main`. |

## Running the workflows locally

With Docker and [act](https://nektosact.com) installed, run the same workflow files in an x64 Ubuntu 26.04 container, which is what `ubuntu-latest` uses. The Windows job is skipped there.

```sh
.github/local/run.sh build
.github/local/run.sh release 0.0.1
.github/local/run.sh clean
```

The scripts work on a snapshot of the current files in `build/ci`. The release run pushes to a local bare repository and uses a [stand-in for the GitHub CLI](../.github/local/gh), so it changes nothing on GitHub. The ZIP and the release notes end up in `build/ci/release/ci/release`. `clean` removes the image and the Docker volumes with the downloaded IDEs and plugins.
