package almond.scalapy

import ammonite.interp.api.InterpAPI

/** ScalaPy integration for the Ammonite REPL */
object Ammonite {

  /** Enables `%%python` commands in the Ammonite REPL
    *
    * Commands whose first line is `%%python` are then run by the Python interpreter of ScalaPy, in
    * its globals: what they define can be accessed from Scala via `py.Dynamic.global`. Like other
    * cell magic commands of Ammonite, they end with a blank line. What they print, and their
    * results, are printed on the console.
    *
    * @param autoBind
    *   whether `%%python` commands bind the names they define as Scala values by default, like with
    *   `%%python --bind`
    * @param interp
    *   the `interp` value of Ammonite sessions, implicitly available in the REPL
    */
  def initPython(autoBind: Boolean = false)(implicit interp: InterpAPI): Unit =
    AmmonitePythonCells.init(interp, autoBind)
}
