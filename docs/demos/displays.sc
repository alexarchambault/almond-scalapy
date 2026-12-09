// README demo: Rich displays for ScalaPy values (`initDisplay`)
// %demo height=700

// %% setup
//> using dep me.shadaj::scalapy-core:0.5.2
import me.shadaj.scalapy.py

// %%
almond.scalapy.initDisplay
val display = py.module("IPython.display")

// %%
display.HTML("<b>Hello from Python!</b>")

// %% pause=1500
display.Math("""\int_0^\infty e^{-x^2}\,dx = \frac{\sqrt{\pi}}{2}""")

// %% pause=2500
display.Markdown("### Heading\nRendered via `_repr_markdown_`")
