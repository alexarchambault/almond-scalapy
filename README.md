# almond-scalapy

[ScalaPy](https://scalapy.dev) integration for the [almond](https://github.com/almond-sh/almond)
Scala Jupyter kernel: lets Python objects handled via ScalaPy be displayed in notebooks with
their rich representations (HTML, images, …), and adds `%%python` cells to notebooks.

Used to live in the almond repository, up to almond 0.15.0.

This repository publishes two modules:
- `almond-scalapy`, for the almond kernels
- `ammonite-scalapy`, for the [Ammonite](https://github.com/almond-sh/Ammonite) REPL of Almond:
  `%%python` commands (see [below](#python-commands-in-ammonite)). `almond-scalapy` depends on it.

## Usage

The almond kernel loads `almond-scalapy` automatically when ScalaPy is added as a library. It can
also be added manually:
```scala
//> using dep sh.almond::almond-scalapy:0.15.0
```

Then call
```scala
almond.scalapy.initDisplay
```
to have the kernel display ScalaPy values with their Python rich representations.

## Python cells

Call
```scala
almond.scalapy.initPython()
```
to run cells starting with a `%%python` line with the Python interpreter of ScalaPy:
```python
%%python
import numpy as np
xs = np.arange(10)
print("Hello from Python")
xs.sum()
```
This works whether `--toree-magics` is enabled or not. `%%python` cells need an almond version
after 0.15.0.

Unless ScalaPy was told which Python library to load (via `SCALAPY_PYTHON_LIBRARY` or the
`scalapy.python.library` Java property), `initPython` and `initDisplay` use the Python of the active
virtual environment (`VIRTUAL_ENV`), or the `python3` of the `PATH`, along with its packages. They
need to be called before anything else loads Python via ScalaPy for that.

What these cells print is sent to the cell output. Their last expression is their result,
unless it's followed by `;`. Results, and the values passed to the `display` function these
cells can call, are shown using their `_repr_*_` methods (`_repr_html_`, `_repr_png_`, …).
Exceptions are reported with their Python traceback, and interrupting a cell raises
`KeyboardInterrupt` in it.

Unless `MPLBACKEND` is set, matplotlib uses a backend that shows the figures of a cell when it
ends, or when `plt.show()` is called.

Python cells run in the globals of ScalaPy, so that what they define can be accessed from Scala:
```scala
py.Dynamic.global.xs.sum().as[Int]
```

`-i` sets Scala values as Python globals before running a cell, and `-o` binds Python globals as
Scala values after it:
```python
%%python -i values -o total:Double,stats
total = sum(values)
stats = {"min": min(values), "max": max(values)}
```
```scala
total * 2                               // Double
stats.bracketAccess("max").as[Double]   // stats is a py.Dynamic
```
`-i` accepts the values ScalaPy can write (numbers, strings, maps, tuples, `py.Any`, …) and Scala
sequences, which are copied to Python lists. `-o` values are `py.Dynamic` references to the Python
objects, or are converted to the type given after `:`. They are bound to what the Python names
refer to when the cell ends, and don't follow later re-assignments in Python.

`--bind` (or `-b`) binds all the names a cell defines at its top level as Scala values, like
`-o` would, without listing them:
```python
%%python --bind
radius = 2.0
def area(r):
    return 3.14 * r ** 2
```
```scala
area(radius).as[Double]
```
Names starting with `_` aren't bound, nor the names of imported modules, unless
`--bind-imports` is passed. The names are found by looking at the code of the cell before it
runs. If a name is only assigned in a branch that doesn't run, accessing it fails with a
`NameError` when the cell ends. Bound names can shadow Scala values of the same name.

Pass `autoBind = true` to `initPython` to bind names by default, and disable it in specific
cells with `--no-bind`:
```scala
almond.scalapy.initPython(autoBind = true)
```

Cells with `-i`, `-o`, or names to bind are run via generated Scala code, so they take a Scala
compilation. The others don't.

Limitations:
- completion and inspections in `%%python` cells are those of Scala
- output that native code writes directly to the standard output or error isn't captured
- interrupting a cell only works when the kernel can interrupt hooks: almond 0.15.0 kernels on
  JDK 20 or later can only do that when interrupted with an `interrupt_request` message
  (`"interrupt_mode": "message"` in their kernel spec), not with `SIGINT`

## Python commands in Ammonite

`%%python` cells can also be used from the [Ammonite](https://github.com/almond-sh/Ammonite) REPL
of Almond, from the version of it that supports execute hooks on, via `ammonite-scalapy`:
```scala
@ //> using dep sh.almond::ammonite-scalapy:<version> me.shadaj::scalapy-core:0.5.2
```
`ammonite-scalapy` is available in the versions of this repository after 0.15.0. Then call
```scala
almond.scalapy.Ammonite.initPython()
```
to run the commands starting with a `%%python` line with the Python interpreter of ScalaPy. Like
the other cell magic commands of Ammonite, they end with a blank line, like in IPython:
```text
@ %%python
  import numpy as np
  xs = np.arange(10)
  print("Hello from Python")
  xs.sum()

Hello from Python
np.int64(45)
```
They accept the same options as the `%%python` cells of Almond (`-i`, `-o`, `--bind`, …), and
`Ammonite.initPython` accepts `autoBind` like `initPython`. The values `-o` and `--bind` bind are
printed by Ammonite like the ones Scala code defines:
```text
@ %%python -o total:Double
  total = sum([1.0, 2.5, 3.5])

total: Double = 7.0
```

What Python commands print, and the text representation of their results (their `repr`, like in
the Python REPL), are printed on the console. Python exceptions are reported with their
traceback, and Ctrl-C raises `KeyboardInterrupt` in the Python code. matplotlib uses its default
backend.

## Building

```text
$ ./mill __.compile
$ ./mill __.mimaReportBinaryIssues
$ ./mill __.publishLocal
```

`almond-scalapy` and `ammonite-scalapy` are built once per binary Scala version (2.12, 2.13, 3),
with the oldest Scala version the almond kernels support for it, so that they can be used from all
of them.

## Examples

The notebooks under `examples/notebooks/scala-<binary Scala version>` are run by
```text
$ ./mill examples.test
```
with released almond kernels (see `almondVersion` in `examples/package.mill`), which load the
almond-scalapy of this repository. Their outputs are compared with the ones they were committed
with. Run
```text
$ ALMOND_SCALAPY_UPDATE_EXAMPLES=1 ./mill examples.test
```
to write the new outputs to the notebooks instead.

Jupyter runs from the environment described by `examples/pyproject.toml`, with exact versions
pinned in `examples/uv.lock`. It is managed with [uv](https://docs.astral.sh/uv/), that the build
downloads, so that nothing needs to be installed beforehand. To update the pinned Python
versions, run `uv lock --upgrade` from `examples`.

## Releasing

Pushing a `v*` tag uploads a release to Maven Central, to be published from the Central Portal. Every push to `main` publishes a
snapshot, whose version is derived from the latest `v*` tag (or from 0.15.0, the last version
published from the almond repository, if there's none).
