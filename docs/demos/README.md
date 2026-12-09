# README demos

The animations embedded in the [README](../../README.md) are recorded from a real JupyterLab
session by [`record.mjs`](record.mjs), adapted from Almond's front-page demo recorder. It types
and runs the cells of the `*.sc` demo scripts in this directory with
[Playwright](https://playwright.dev) and encodes the captured frames with ffmpeg.

## Demo scripts

Each `*.sc` file defines one demo whose output name is the file stem (e.g. `python-cells.sc`
produces `docs/media/python-cells.webp` and `docs/media/python-cells-dark.webp`).

Before the first cell, a `// %demo` line can set demo-level options:

- `width=640` / `height=520`: browser viewport size in CSS pixels,
- `kernel=scala-3`: kernel name to use (overrides `--kernel`),
- `warmup=true`: run the demo once before recording it.

Each `// %%` line starts a cell and accepts options:

- `setup`: run the cell silently before recording starts, then remove it from the notebook (used to
  load `scalapy-core` and initialize `almond-scalapy` in focused feature demos),
- `wait=<selector>`: wait for a CSS selector to appear in the cell's output,
- `pause=<ms>`: wait `<ms>` milliseconds after the cell finishes (1200 ms by default).

## Recording

[`record.sh`](record.sh) builds the local `almond-scalapy` and `ammonite-scalapy` modules via
`./mill show examples.jupyterPath` and records all demos in both light and dark JupyterLab themes:

```sh
docs/demos/record.sh
```

Record a single demo or a single theme:

```sh
THEMES=light docs/demos/record.sh docs/demos/python-cells.sc
```

### Requirements

- Java / Mill (to build the local kernels via `examples.jupyterPath`),
- [uv](https://docs.astral.sh/uv/) and Node.js,
- Chrome or Chromium (Playwright's headless shell via
  `cd docs/demos && npx playwright-core install chromium-headless-shell`, or `--chrome /path/to/chrome`),
- ffmpeg with `libwebp_anim` (and `libx264` / `libvpx-vp9` if exporting `--formats mp4,webm`).

Run `node docs/demos/record.mjs --help` for all options (`--formats`, `--theme`, `--width`,
`--height`, `--scale`, `--fps`, `--max-idle`, `--keep-frames`, etc.).
