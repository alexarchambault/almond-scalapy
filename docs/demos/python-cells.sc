// README demo: Running %%python cells and sharing globals with ScalaPy
// %demo height=560

// %% setup
//> using dep me.shadaj::scalapy-core:0.5.2
import me.shadaj.scalapy.py

// %%
almond.scalapy.initPython()

// %%
%%python
import numpy as np
xs = np.arange(1, 11)
print("mean:", xs.mean())
xs.sum()

// %% pause=2500
py.Dynamic.global.xs.sum().as[Int]
