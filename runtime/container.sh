#!/bin/bash
# Runs build.sh in a fresh ubuntu:22.04 container. The release workflow uses it, and it works on any PC with Docker:
#   docker run --rm -v "$PWD:/repo" -v "$PWD/.local/work:/work" -e WORK=/work ubuntu:22.04 bash /repo/runtime/container.sh
set -e
export DEBIAN_FRONTEND=noninteractive
sed -n 's/^deb /deb-src /p' /etc/apt/sources.list > /etc/apt/sources.list.d/source.list
apt-get update -q
apt-get install -qy --no-install-recommends build-essential bison ca-certificates cmake curl dpkg-dev file flex gawk git libfreetype-dev ninja-build pkg-config python3 xz-utils zstd > /dev/null
git config --global --add safe.directory '*'
bash "$(dirname "$0")/build.sh" "$@"
[ $# -gt 0 ] || bash "$(dirname "$0")/build.sh" offer
# The container works as root, whoever goes on with the result does not.
chown -R --reference="$(dirname "$0")" "$(dirname "$0")/../.local"
