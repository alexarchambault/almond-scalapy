// README demo: Passing values between Scala and Python (`-i` / `-o`)
// %demo width=680 height=500

// %% setup
//> using dep me.shadaj::scalapy-core:0.5.2
import me.shadaj.scalapy.py
almond.scalapy.initPython()

// %%
val values = Seq(1.0, 2.5, 4.0)

// %%
%%python -i values -o total:Double,bounds:Map[String, Double]
total = sum(values)
bounds = {"min": min(values), "max": max(values)}

// %% pause=2500
(total * 2, bounds("max"))
