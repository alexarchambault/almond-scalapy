package almond

import me.shadaj.scalapy.interpreter.CPythonInterpreter
import me.shadaj.scalapy.py
import me.shadaj.scalapy.py.{PyQuote, SeqConverters}
import scala.io.Source

package object scalapy {

  // Loaded lazily, so that PythonEnvironment can configure ScalaPy before it loads Python
  private lazy val formatDisplayDataLoaded: Unit = {
    PythonEnvironment.configure()
    CPythonInterpreter.execManyLines(Source.fromResource("format_display_data.py").mkString)
  }

  def initDisplay: Unit = {
    formatDisplayDataLoaded
    JvmReprDisplays.register(obj => formatDisplayData(obj)._1)
  }

  /** Enables `%%python` cells
    *
    * Cells whose first line is `%%python` are then run by the Python interpreter of ScalaPy, in its
    * globals: what they define can be accessed from Scala via `py.Dynamic.global`.
    *
    * @param autoBind
    *   whether `%%python` cells bind the names they define as Scala values by default, like with
    *   `%%python --bind`
    * @param kernel
    *   the `kernel` value of Almond sessions, implicitly available in notebook cells
    */
  def initPython(autoBind: Boolean = false)(implicit kernel: almond.api.JupyterApi): Unit =
    AlmondPythonCells.init(kernel, autoBind)

  private lazy val pyFormatDisplayData = {
    formatDisplayDataLoaded
    py.Dynamic.global.__almond_scalapy_format_display_data
  }

  private def formatDisplayData(obj: py.Any): (Map[String, String], Map[String, String]) = {
    val displayData = pyFormatDisplayData(obj, allReprMethods.toPythonCopy)
    val data        = displayData.bracketAccess(0).as[List[(String, String)]].toMap
    val metadata    = displayData.bracketAccess(1).as[List[(String, String)]].toMap

    (data, metadata)
  }

  private val mimetypes = Map(
    "svg"        -> "image/svg+xml",
    "png"        -> "image/png",
    "jpeg"       -> "image/jpeg",
    "html"       -> "text/html",
    "javascript" -> "application/javascript",
    "markdown"   -> "text/markdown",
    "latex"      -> "text/latex"
  )

  private lazy val allReprMethods: Seq[(String, String)] =
    mimetypes.map { case (k, v) => s"_repr_${k}_" -> v }.toSeq
}
