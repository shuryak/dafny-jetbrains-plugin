# act publishes a trimmed copy of the ubuntu-latest image. Add the packages of the hosted
# runner that the checks rely on: ICU for Dafny, Xvfb and the libraries of the preinstalled JDKs for the IDE.
# https://github.com/actions/runner-images/blob/main/images/ubuntu/toolsets/toolset-2604.json
FROM ghcr.io/catthehacker/ubuntu:runner-26.04
USER root
# Home connections drop requests, so retry them, and keep the window manager that the checks install.
RUN echo 'Acquire::Retries "10";' > /etc/apt/apt.conf.d/80-retries \
    && apt-get update -qq \
    && apt-get install -y -qq --no-install-recommends libicu-dev xvfb xauth openbox dbus \
        fontconfig fonts-dejavu-core fonts-dejavu-extra libasound2t64 libfreetype6 \
        libx11-6 libxext6 libxi6 libxrender1 libxtst6 \
    && rm -rf /var/lib/apt/lists/*
# tar in 26.04 needs a system call that Rosetta does not emulate on Apple silicon.
COPY --from=ubuntu:24.04 /usr/bin/tar /usr/bin/tar
USER runner
