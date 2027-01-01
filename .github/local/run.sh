#!/bin/bash
# Run the real workflow files in the Ubuntu image that ubuntu-latest uses. Requires Docker and act.
#   .github/local/run.sh build
#   .github/local/run.sh release 0.0.1
#   .github/local/run.sh clean      forget the downloaded IDEs, Gradle caches and the image
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
image=dafny-plugin-ci:ubuntu-26.04
volume=dafny-plugin-ci-gradle
verifier=dafny-plugin-ci-verifier
workflow=${1:-build}

case "$workflow" in
  build) event=(push) ;;
  release) event=(workflow_dispatch --input "version=${2:?Pass a version, for example 0.0.1}") ;;
  clean) docker volume rm -f "$volume" "$verifier"; docker image rm -f "$image"; exit ;;
  *) sed -n '2,5p' "$0"; exit 2 ;;
esac

work="$root/build/ci/$workflow"
rm -rf "$root/build/ci/$workflow"
mkdir -p "$work/ci/bin" "$work/ci/release"
cp "$root/.github/local/gh" "$work/ci/bin/gh"
chmod -R a+rwX "$work/ci"
chmod +x "$work/ci/bin/gh"

# Work on a snapshot of the current files, including uncommitted ones. History is copied if there is any.
git() { command git -c user.name=local -c user.email=local@example.invalid -c commit.gpgsign=false "$@"; }
rsync -a --exclude-from="$root/.gitignore" "$root/" "$work/source/"
cd "$work/source"
[ -d .git ] || git init -q -b main
git checkout -q -B main
git add -A
git commit -q --allow-empty -m 'Local snapshot'
git remote remove origin 2>/dev/null || true
git clone -q --bare . "$work/ci/origin.git"
chmod -R a+rwX "$work/ci/origin.git"
# act and checkout need a GitHub URL to name the repository.
# Inside the container GIT_CONFIG sends every fetch and push to the bare copy instead.
origin=https://github.com/example/dafny-plugin
git remote add origin "$origin"

# Released Dafny and hosted runners are x64, so an Apple silicon Mac has to emulate it.
docker build -q --platform linux/amd64 -t "$image" "$root/.github/local"
docker run --rm --platform linux/amd64 --user root -v "$volume:/gradle" -v "$verifier:/verifier" "$image" bash -c '
  # Home connections drop more requests than hosted runners. Finished downloads stay in the volume.
  echo "systemProp.org.gradle.internal.repository.max.retries=10" > /gradle/gradle.properties
  echo "systemProp.org.gradle.internal.repository.initial.backoff=1000" >> /gradle/gradle.properties
  # Rosetta interrupts the native file watcher, and a single build does not need it.
  echo "org.gradle.vfs.watch=false" >> /gradle/gradle.properties
  chown runner /verifier /gradle /gradle/gradle.properties'
# act can't read SHA-256 repositories, so tell it the branch and the name. It warns about the commit, which
# nothing here uses. checkout asks the GitHub API for the hash format, which doesn't know this repository.
act "${event[@]}" --workflows ".github/workflows/$workflow.yml" \
  --platform "ubuntu-latest=$image" --container-architecture linux/amd64 \
  --container-options "-v $volume:/home/runner/.gradle -v $verifier:/home/runner/.pluginVerifier -v $work/ci:/ci -v $work/ci/bin/gh:/usr/local/bin/gh:ro" \
  --env GIT_CONFIG_COUNT=2 --env GIT_CONFIG_KEY_0=safe.directory --env 'GIT_CONFIG_VALUE_0=*' \
  --env GIT_CONFIG_KEY_1=url./ci/origin.git.insteadOf --env "GIT_CONFIG_VALUE_1=$origin" \
  --env GITHUB_REF=refs/heads/main --env GITHUB_REPOSITORY=example/dafny-plugin --env GIT_DEFAULT_HASH=sha256 \
  --artifact-server-path "$work/artifacts" --no-cache-server --pull=false --rm

if [ "$workflow" = release ]; then
  command git --git-dir "$work/ci/origin.git" log --oneline --decorate -3
  ls "$work/ci/release"
fi
