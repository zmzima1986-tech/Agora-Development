#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
restore() {
  local path="$1" url="$2" commit="$3" marker="$4"
  if [[ -e "$path/.git" ]]; then
    [[ "$(git -C "$path" rev-parse HEAD)" == "$commit" ]] || { echo "Wrong dependency revision: $path"; exit 1; }
    test -f "$path/$marker"
    return
  fi
  if [[ -f "$path/$marker" ]]; then
    # A portable archive includes the tracked submodule contents, without .git.
    # Require the manifest emitted during export before using the vendored copy.
    grep -Fxq "$commit $path" PORTABLE_SUBMODULES.txt
    return
  fi
  mkdir -p "$path"
  if [[ -n "$(ls -A "$path")" ]]; then
    echo "Incomplete dependency directory: $path" >&2
    exit 1
  fi
  git init -q "$path"
  git -C "$path" remote add origin "$url"
  git -C "$path" fetch --depth 1 origin "$commit"
  git -C "$path" checkout --detach FETCH_HEAD
  [[ "$(git -C "$path" rev-parse HEAD)" == "$commit" ]]
  git -C "$path" submodule update --init --recursive
  test -f "$path/$marker"
}
restore thirdparty/llama.cpp https://github.com/ggml-org/llama.cpp.git 00d56b11c3477b99bc18562dc1d1834f0d961778 CMakeLists.txt
restore thirdparty/proot https://github.com/termux/proot.git a7147b50d708567dbf884d21e0f0c8698bba0d10 src/GNUmakefile
