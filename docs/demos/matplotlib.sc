// README demo: Rich displays (`display(...)`) and inline Matplotlib plots
// %demo height=720

// %% setup
//> using dep me.shadaj::scalapy-core:0.5.2
almond.scalapy.initPython()

// %%
%%python
from IPython.display import HTML
display(HTML("<b>Sine waves</b>"))

// %% pause=3000
%%python
import numpy as np
import matplotlib.pyplot as plt

x = np.linspace(0, 2 * np.pi, 200)
plt.figure(figsize=(5.5, 2.3))
for f in [1, 2, 3]:
    plt.plot(x, np.sin(f * x), label=f"sin({f}x)")
plt.legend(loc="upper right");
