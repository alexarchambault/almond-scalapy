// README demo: Automatic binding (`--bind` and `autoBind = true`)
// %demo height=700

// %% setup
//> using dep me.shadaj::scalapy-core:0.5.2
import me.shadaj.scalapy.py
almond.scalapy.initPython()

// %%
%%python --bind
import math
radius = 2.0
def area(r):
    return math.pi * r ** 2

// %%
area(radius).as[Double]

// %%
almond.scalapy.initPython(autoBind = true)

// %%
%%python
diameter = 2 * radius

// %% pause=2500
diameter.as[Double]
