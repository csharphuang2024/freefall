#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
dest="$root/android/app/src/main/cpp/llama.cpp"
tag="${LLAMA_CPP_TAG:-v1.2.0}"

if [[ -f "$dest/CMakeLists.txt" ]]; then
  echo "llama.cpp already present in $dest"
  exit 0
fi

rm -rf "$dest"
mkdir -p "$dest"
url="https://github.com/ggml-org/llama.cpp/archive/refs/tags/${tag}.tar.gz"
tmp="$(mktemp)"
echo "Fetching llama.cpp $tag ..."
curl -fsSL "$url" -o "$tmp"
tar -xzf "$tmp" -C "$dest" --strip-components=1
rm -f "$tmp"
echo "Fetched llama.cpp $tag into $dest"
