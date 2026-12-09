# almond-scalapy

[![CI](https://github.com/almond-sh/almond-scalapy/actions/workflows/ci.yml/badge.svg)](https://github.com/almond-sh/almond-scalapy/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/sh.almond/almond-scalapy_2.13)](https://central.sonatype.com/artifact/sh.almond/almond-scalapy_2.13)
[![View demo on nbviewer](https://img.shields.io/badge/view%20demo%20on-nbviewer-brightgreen.svg)](https://nbviewer.org/github/almond-sh/almond-scalapy/blob/main/examples/notebooks/scala-3/python-cells.ipynb)
[![License](https://img.shields.io/badge/License-BSD%203--Clause-blue.svg)](LICENSE)

[ScalaPy](https://scalapy.dev) integration for the [Almond](https://github.com/almond-sh/almond)
Scala Jupyter kernel and the [Ammonite](https://github.com/almond-sh/Ammonite) REPL of Almond.

See the [Scala 3 demo notebook on nbviewer](https://nbviewer.org/github/almond-sh/almond-scalapy/blob/main/examples/notebooks/scala-3/python-cells.ipynb)
(and the [rich displays demo](https://nbviewer.org/github/almond-sh/almond-scalapy/blob/main/examples/notebooks/scala-3/scalapy-displays.ipynb))
for full rendered examples.

- **Rich Jupyter displays** — render ScalaPy values using Python's `_repr_*_` / `_repr_mimebundle_` protocols (HTML, SVG, PNG, JPEG, Markdown, LaTeX, JSON, JavaScript)
- **`%%python` cells and commands** — write Python directly inside Almond notebooks and the Ammonite REPL, sharing state with ScalaPy
- **Inline Matplotlib plots** — display figures automatically at the end of a cell or on `plt.show()`
- **Bidirectional Scala ↔ Python values** — pass Scala values into Python (`-i`), bind Python values back into Scala with optional type conversion (`-o`), or auto-bind top-level Python definitions (`--bind` / `autoBind`)
- **Zero-config Python environment detection** — automatically picks up the active virtual environment (`VIRTUAL_ENV`) or `python3` from `PATH`

> `almond-scalapy` used to live in the [Almond](https://github.com/almond-sh/almond) repository up
> to Almond `0.15.0`. `ammonite-scalapy` and `%%python` support are available in versions after
> `0.15.0`.

## Modules

Published under `sh.almond` for Scala **2.12**, **2.13**, and **3** (JVM 8+):

| Artifact | Target | Provides |
| --- | --- | --- |
| `sh.almond::almond-scalapy` | [Almond](https://github.com/almond-sh/almond) Jupyter kernel | Rich displays for ScalaPy values (`initDisplay`) and `%%python` notebook cells (`initPython`). Depends on `ammonite-scalapy`. |
| `sh.almond::ammonite-scalapy` | [Ammonite](https://github.com/almond-sh/Ammonite) REPL of Almond | `%%python` commands in the REPL (`Ammonite.initPython`) and shared `%%python` cell runtime. |

## Contents

- [Rich displays for ScalaPy values](#rich-displays-for-scalapy-values)
- [Python cells in Almond](#python-cells-in-almond)
  - [Running Python code](#running-python-code)
  - [Rich displays and Matplotlib](#rich-displays-and-matplotlib)
  - [Passing values between Scala and Python](#passing-values-between-scala-and-python)
  - [Automatic binding](#automatic-binding)
  - [Options reference](#options-reference)
  - [Limitations](#limitations)
- [Python commands in Ammonite](#python-commands-in-ammonite)
- [Python environment detection](#python-environment-detection)
- [Example notebooks](#example-notebooks)
- [Development](#development)

## Rich displays for ScalaPy values

The Almond kernel loads `almond-scalapy` automatically when `scalapy-core` is added as a library.
It can also be added manually:

```scala
//> using dep sh.almond::almond-scalapy:0.15.0
```

Call `initDisplay` to register a displayer for `py.Any` values so the kernel renders them with
their Python rich representations:

```scala
//> using dep me.shadaj::scalapy-core:0.5.2
import me.shadaj.scalapy.py

almond.scalapy.initDisplay

val display = py.module("IPython.display")
display.HTML("<b>Hello from Python</b>")
display.Markdown("# Title\nSome *Markdown*")
display.Math("a = b + c")
```

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/media/displays-dark.webp">
  <img src="docs/media/displays.webp" alt="Rich HTML, LaTeX math, and Markdown displays from ScalaPy in Almond" width="640">
</picture>

`initDisplay` checks for the following Python methods on `py.Any` values (falling back to regular
Scala printing when none are present):

| Python method | MIME type |
| --- | --- |
| `_repr_html_` | `text/html` |
| `_repr_markdown_` | `text/markdown` |
| `_repr_svg_` | `image/svg+xml` |
| `_repr_png_` | `image/png` |
| `_repr_jpeg_` | `image/jpeg` |
| `_repr_latex_` | `text/latex` |
| `_repr_javascript_` | `application/javascript` |

## Python cells in Almond

> `%%python` cells require an Almond version after `0.15.0`. They work whether `--toree-magics` is
> enabled or not.

Enable `%%python` cells by calling `initPython()`:

```scala
//> using dep me.shadaj::scalapy-core:0.5.2
import me.shadaj.scalapy.py

almond.scalapy.initPython()
```

### Running Python code

Any cell whose first line starts with `%%python` (case-insensitive) runs in ScalaPy's Python
interpreter:

```python
%%python
import numpy as np
xs = np.arange(10)
print("Hello from Python")
xs.sum()
```

- **Streams**: Python `sys.stdout` and `sys.stderr` are streamed line-by-line to the cell outputs
  and flushed on `flush()`, `display(...)`, and cell completion.
- **Cell result**: If the last statement is an expression (and not followed by a trailing `;`), its
  value is displayed as the cell result and stored in `_` in Python globals. End the cell with `;`
  to suppress the result.
- **Shared state**: Python cells run in ScalaPy's globals, so anything defined in a Python cell is
  persisted across cells and accessible from Scala (and vice versa):
  ```scala
  py.Dynamic.global.xs.sum().as[Int]
  ```
- **Errors & interruption**: Python exceptions (including `SyntaxError`) are reported with their
  Python traceback starting at the cell source. Interrupting a cell raises `KeyboardInterrupt` in
  the running Python code.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/media/python-cells-dark.webp">
  <img src="docs/media/python-cells.webp" alt="Running %%python cells and accessing Python globals from Scala" width="640">
</picture>

### Rich displays and Matplotlib

- **Built-in `display(*objs)`**: Available without imports inside Python cells (like IPython's
  `display`). Streams are flushed before displaying so `print(...)` and `display(...)` outputs
  appear in order.
- **Supported representations**: Cell results and values passed to `display(...)` support
  `_repr_mimebundle_`, `_repr_html_`, `_repr_markdown_`, `_repr_svg_`, `_repr_png_`,
  `_repr_jpeg_`, `_repr_latex_`, `_repr_json_`, and `_repr_javascript_` (including
  `(data, metadata)` tuples and automatic base64 encoding for `bytes`/`bytearray`), always paired
  with a `text/plain` (`repr`) fallback.
- **Inline Matplotlib figures**: Unless `MPLBACKEND` is set in the environment, Matplotlib is
  configured with an inline backend that renders figures as PNG images at the end of each cell or
  when `plt.show()` is called. `matplotlib.figure.Figure` instances returned as a cell result or
  passed to `display(...)` are also rendered directly as PNGs:
  ```python
  %%python
  import matplotlib.pyplot as plt

  plt.figure(figsize=(4, 2.5))
  plt.plot([1, 2, 3], [1, 4, 9])
  plt.title("squares");
  ```

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/media/matplotlib-dark.webp">
  <img src="docs/media/matplotlib.webp" alt="Built-in display() and inline Matplotlib plots in %%python cells" width="640">
</picture>

### Passing values between Scala and Python

Use `-i` (`--input`) to copy Scala values into Python globals before a cell runs, and `-o`
(`--output`) to bind Python globals as Scala `val`s after it finishes:

```scala
val values = Seq(1.0, 2.5, 4.0)
```

```python
%%python -i values -o total:Double,stats,bounds:Map[String, Double]
total = sum(values)
stats = {"min": min(values), "max": max(values)}
bounds = stats
```

```scala
total * 2                               // Double = 15.0
stats.bracketAccess("max").as[Double]   // stats is a py.Dynamic
bounds("min")                           // Double = 1.0
```

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/media/inputs-outputs-dark.webp">
  <img src="docs/media/inputs-outputs.webp" alt="Passing Scala values into Python with -i and binding typed Scala outputs with -o" width="680">
</picture>

- **`-i` / `--input`**: Accepts comma-separated Scala identifiers (and can be repeated). Converts
  values using the [`almond.scalapy.PythonInput`](ammonite-scalapy/src/main/scala/almond/scalapy/PythonInput.scala)
  typeclass, which handles everything with a ScalaPy `Writer` (numbers, strings, maps, tuples,
  `py.Any`, …) as well as Scala `Seq`s (copied to Python lists). You can define custom
  `implicit` `PythonInput[T]` instances for your own types.
- **`-o` / `--output`**: Accepts comma-separated `name` or `name:ScalaType` entries (and can be
  repeated; commas inside brackets or parentheses such as `Map[String, Int]` are handled properly).
  - Without `:Type`, the bound Scala `val` has type `py.Dynamic`.
  - With `:Type`, the value is converted using ScalaPy's `Reader[Type]`, reporting a `TypeError`
    with the Python type name if conversion fails.
  - Accessing a name that wasn't defined in Python raises a `NameError`.
  - Bound `val`s refer to what the Python names held when the cell ended and don't track later
    reassignments in Python.

### Automatic binding

Pass `--bind` (or `-b`) to automatically bind all top-level names defined by a cell as Scala
`py.Dynamic` values without listing them in `-o`:

```python
%%python --bind
import math

radius = 2.0

def area(r):
    return math.pi * r ** 2

class Point:
    def __init__(self, x, y):
        self.x = x
        self.y = y
```

```scala
area(radius).as[Double]   // Double = 12.566370614359172
Point(1, 2)               // py.Dynamic
```

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/media/auto-bind-dark.webp">
  <img src="docs/media/auto-bind.webp" alt="Automatic binding of Python definitions with --bind and autoBind = true" width="640">
</picture>

- **What is bound**: Top-level assignments (including unpacking, annotated, and augmented
  assignments), `def` / `async def`, `class`, `for` / `with` targets, module-level walrus (`:=`)
  targets, and bindings inside top-level control-flow blocks (`if`/`else`, `try`/`except`/`finally`,
  `match`/`case`, loops).
- **What is excluded**: Names starting with `_`, `except ... as e` variables (which Python unbinds
  after the handler), and imported names unless `--bind-imports` is passed (wildcard `from m import *`
  is always skipped).
- **Combining with `-o`**: You can combine `--bind` with `-o name:Type` to convert specific bound
  names to concrete Scala types while keeping the rest as `py.Dynamic`.
- **Session-wide default**: Pass `autoBind = true` to `initPython` to enable `--bind` for all
  subsequent cells, and disable it per cell with `--no-bind` (calling `initPython(autoBind = false)`
  later turns it back off):
  ```scala
  almond.scalapy.initPython(autoBind = true)
  ```
- **Caveats**: Bound names are discovered statically from the Python AST before the cell runs. If a
  name is only assigned inside a branch that doesn't execute, the cell fails with a `NameError` at
  the end. Bound names can shadow existing Scala values of the same name.

### Options reference

| Option | Description |
| --- | --- |
| `-i a,b`, `--input a,b` | Set Scala values `a`, `b` as Python globals before running the cell. Repeatable. |
| `-o x,y:Type`, `--output x,y:Type` | Bind Python globals as Scala `val`s after the cell (`py.Dynamic`, or converted to `Type`). Repeatable. |
| `-b`, `--bind` | Automatically bind all top-level names defined in the cell as Scala `py.Dynamic` values. |
| `--no-bind` | Disable automatic binding for this cell (overrides `autoBind = true`). |
| `--bind-imports` | Include imported names when automatically binding (implies `--bind` unless `--no-bind` is set). |

> **Compilation note**: Plain `%%python` cells (without `-i`, `-o`, or bound names) run directly in
> Python without triggering a Scala compilation. Cells that exchange values with Scala run via
> generated Scala code and therefore incur a Scala compilation step.

### Limitations

- Code completion and inspections inside `%%python` cells are those of Scala, not Python.
- Output written directly to native stdout/stderr file descriptors (bypassing Python's
  `sys.stdout`/`sys.stderr`) isn't captured.
- Interrupting a cell only works when the kernel can interrupt execute hooks: Almond `0.15.0`
  kernels on JDK 20+ can only do that via an `interrupt_request` message
  (`"interrupt_mode": "message"` in their kernel spec), not with `SIGINT`.

## Python commands in Ammonite

`%%python` commands also work in the [Ammonite](https://github.com/almond-sh/Ammonite) REPL of
Almond (from the version that supports execute hooks) via `ammonite-scalapy` (available in versions
after `0.15.0`):

```scala
@ //> using dep sh.almond::ammonite-scalapy:<version> me.shadaj::scalapy-core:0.5.2
@ almond.scalapy.Ammonite.initPython()
```

Like other cell magic commands in Ammonite (and IPython), `%%python` commands end with a blank
line:

```text
@ %%python
  import numpy as np
  xs = np.arange(10)
  print("Hello from Python")
  xs.sum()

Hello from Python
np.int64(45)
```

All options (`-i`, `-o`, `--bind`, `--no-bind`, `--bind-imports`) and `autoBind = true` work the
same way as in Almond. Values bound by `-o` and `--bind` are printed by Ammonite just like Scala
definitions:

```text
@ %%python -o total:Double
  total = sum([1.0, 2.5, 3.5])

total: Double = 7.0
```

- `print(...)`, `display(...)` text output, and the `repr` of the last expression are printed to
  the console.
- Python exceptions are reported with their Python traceback, invalid `%%python` arguments report
  a `UsageError`, and `Ctrl-C` raises `KeyboardInterrupt` in the running Python code.
- Matplotlib uses its default backend rather than the notebook inline backend.

## Python environment detection

Unless ScalaPy was already told which Python shared library to load (via the
`SCALAPY_PYTHON_LIBRARY` environment variable or the `scalapy.python.library` Java system
property), `initDisplay`, `almond.scalapy.initPython()`, and `almond.scalapy.Ammonite.initPython()`
automatically detect and configure Python before ScalaPy initializes it:

1. If `VIRTUAL_ENV` is set, uses `<VIRTUAL_ENV>/bin/python` (Unix) or
   `<VIRTUAL_ENV>\Scripts\python.exe` (Windows).
2. Otherwise, falls back to `python3` (Unix) or `python` (Windows) from `PATH`.
3. Queries that Python interpreter and sets `scalapy.python.library`, `jna.library.path`, and
   `scalapy.python.programname` (unless `SCALAPY_PYTHON_PROGRAMNAME` or
   `scalapy.python.programname` is already set) so ScalaPy loads the matching library and sees the
   environment's installed packages.

Call `initDisplay` or `initPython()` **before** anything else loads Python through ScalaPy for
this detection to take effect.

## Example notebooks

Complete, CI-verified notebooks are committed under `examples/notebooks/`:

| Topic | Scala 2.12 | Scala 2.13 | Scala 3 |
| --- | --- | --- | --- |
| Rich displays (`initDisplay`) | [GitHub](examples/notebooks/scala-2.12/scalapy-displays.ipynb) · [nbviewer](https://nbviewer.org/github/almond-sh/almond-scalapy/blob/main/examples/notebooks/scala-2.12/scalapy-displays.ipynb) | [GitHub](examples/notebooks/scala-2.13/scalapy-displays.ipynb) · [nbviewer](https://nbviewer.org/github/almond-sh/almond-scalapy/blob/main/examples/notebooks/scala-2.13/scalapy-displays.ipynb) | [GitHub](examples/notebooks/scala-3/scalapy-displays.ipynb) · [nbviewer](https://nbviewer.org/github/almond-sh/almond-scalapy/blob/main/examples/notebooks/scala-3/scalapy-displays.ipynb) |
| `%%python` cells | [GitHub](examples/notebooks/scala-2.12/python-cells.ipynb) · [nbviewer](https://nbviewer.org/github/almond-sh/almond-scalapy/blob/main/examples/notebooks/scala-2.12/python-cells.ipynb) | [GitHub](examples/notebooks/scala-2.13/python-cells.ipynb) · [nbviewer](https://nbviewer.org/github/almond-sh/almond-scalapy/blob/main/examples/notebooks/scala-2.13/python-cells.ipynb) | [GitHub](examples/notebooks/scala-3/python-cells.ipynb) · [nbviewer](https://nbviewer.org/github/almond-sh/almond-scalapy/blob/main/examples/notebooks/scala-3/python-cells.ipynb) |

## Development

### Building

```sh
./mill __.compile
./mill __.mimaReportBinaryIssues
./mill __.publishLocal
```

Code formatting is checked in CI with `scalafmt --check`.

`almond-scalapy` and `ammonite-scalapy` are cross-built once per binary Scala version (`2.12`,
`2.13`, `3`), using the oldest Scala version the Almond kernels support for each (`2.12.8`,
`2.13.3`, and Scala 3 LTS `3.3.8`) and targeting JVM 8, so the published artifacts work across all
supported Scala versions.

### Running the example notebooks

The notebooks under `examples/notebooks/scala-<binary Scala version>` are executed and checked
against their committed outputs with:

```sh
./mill examples.test
```

They run with Almond kernels (see `almondVersion` in [build.mill](build.mill)) configured to load
the `almond-scalapy` built from this repository. To update the committed outputs in place:

```sh
ALMOND_SCALAPY_UPDATE_EXAMPLES=1 ./mill examples.test
```

Jupyter runs from the Python environment defined in [examples/pyproject.toml](examples/pyproject.toml)
with exact versions pinned in [examples/uv.lock](examples/uv.lock). The build downloads
[uv](https://docs.astral.sh/uv/) automatically, so no pre-installed Python/Jupyter setup is
required. To refresh the pinned Python versions, run `uv lock --upgrade` inside `examples/`.

### Recording the README demos

The animated WebP demos under `docs/media/` are recorded from a real JupyterLab session using the
local `almond-scalapy` build (see [docs/demos/README.md](docs/demos/README.md)):

```sh
./docs/demos/record.sh
```

### Releasing

- Pushing a `v*` tag uploads a release to Maven Central (to be published from the Central Portal)
  and to GitHub Packages.
- Every push to `main` publishes a snapshot to
  [Sonatype Central Snapshots](https://central.sonatype.com/repository/maven-snapshots) and GitHub
  Packages, with its version derived from the latest `v*` tag (or from `0.15.0`, the last version
  published from the Almond repository, if there is none yet).
