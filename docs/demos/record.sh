#!/usr/bin/env bash
# Records the README demo animations (see README.md) using the local almond-scalapy build and
# the Jupyter kernels built by `./mill show examples.jupyterPath`, in both light and dark themes
# (set THEMES=light or THEMES=dark to record only one).
#
# Requires Mill/Java, uv, Node.js, ffmpeg (with libwebp_anim), and Chrome or Chromium.
set -euo pipefail

demos_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "$demos_dir/../.." && pwd)"

themes="${THEMES:-light dark}"
kernel="${KERNEL:-scala-3}"

mill_out="${MILL_OUTPUT_DIR:-out}"
case "$mill_out" in
  /*) ;;
  *) mill_out="$repo_root/$mill_out" ;;
esac
jupyter_path="$(cd "$repo_root" && ./mill --silent show examples.jupyterPath | python3 -c 'import json, sys; print(json.load(sys.stdin).split(":")[-1].replace("$MILL_OUT", sys.argv[1]))' "$mill_out")"

[ -d "$demos_dir/node_modules" ] || (cd "$demos_dir" && npm install --no-audit --no-fund)

for theme in $themes; do
  JUPYTER_PATH="$jupyter_path" node "$demos_dir/record.mjs" \
    --jupyter-cmd "uv run --project $repo_root/examples --frozen --with jupyterlab jupyter lab" \
    --kernel "$kernel" \
    --theme "$theme" \
    "$@"
done
