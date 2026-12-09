package almond.scalapy

import java.{util => ju}
import jupyter.{Displayer, Displayers}
import me.shadaj.scalapy.py
import scala.jdk.CollectionConverters._

/** Registers the jvm-repr displayer of ScalaPy values
  *
  * The jvm-repr classes are put on the class path by the almond kernels, and aren't a dependency of
  * ours. Only this object refers to them, so that the rest of almond-scalapy, like the package
  * object, can be loaded without them, like in the Ammonite REPL.
  */
private[scalapy] object JvmReprDisplays {

  /** @param format
    *   formats a value, returning its representations, by MIME type
    */
  def register(format: py.Any => Map[String, String]): Unit =
    Displayers.register(
      classOf[py.Any],
      new Displayer[py.Any] {
        def display(obj: py.Any): ju.Map[String, String] = {
          val data = format(obj)
          if (data.isEmpty) null else data.asJava
        }
      }
    )
}
