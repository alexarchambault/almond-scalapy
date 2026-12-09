package almond.scalapy

import almond.scalapy.PythonCells.{Action, RunResult}
import ammonite.interp.api.InterpAPI

/** `%%python` commands in the Ammonite REPL (see [[PythonCells]])
  *
  * Like other cell magic commands, they end with a blank line. They're handled by an execute hook
  * of Ammonite. Their outputs, and the text representation of their results, are printed on the
  * console, like the Python REPL does. Python exceptions are reported like the Scala ones, with
  * their Python traceback.
  */
private[scalapy] object AmmonitePythonCells {

  /** What Ammonite shows for a Python exception, along with the Python traceback
    *
    * Ammonite prints the `toString` of the exceptions that commands throw, followed by their stack
    * trace. Ours has no stack trace, and shows the Python traceback in place of it.
    */
  private final class PythonError(name: String, message: String, traceback: List[String])
      extends PythonCells.PythonCellException(name, message) {
    override def toString: String =
      traceback.mkString("\n")
  }

  /** Like IPython, which reports the invalid arguments of magics as `UsageError`s */
  private final class UsageError(message: String)
      extends PythonCells.PythonCellException("UsageError", message) {
    override def toString: String =
      s"UsageError: $message"
  }

  private object Host extends PythonCells.Host {
    def stdout(s: String): Unit = {
      System.out.print(s)
      System.out.flush()
    }
    def stderr(s: String): Unit = {
      System.err.print(s)
      System.err.flush()
    }
    def display(data: PythonCells.DisplayData): Unit =
      for (text <- data.text)
        stdout(text + "\n")
    def error(err: RunResult.Error): Throwable =
      new PythonError(err.name, err.message, err.traceback)
    def inlineFigures: Boolean = false
  }

  private val hookName = "almond-scalapy-python-cells"

  private def hook(code: String): Option[String] =
    PythonCells.process(code) match {
      case None                                        => Some(code)
      case Some(Action.InvalidArguments(message))      => throw new UsageError(message)
      case Some(Action.RunScala(scalaCode))            => Some(scalaCode)
      case Some(Action.Ran(RunResult.Success(resOpt))) =>
        resOpt.foreach(Host.display)
        None
      case Some(Action.Ran(err: RunResult.Error)) =>
        throw Host.error(err)
    }

  def init(interp: InterpAPI, autoBind: Boolean): Unit =
    if (PythonCells.init(Host, autoBind)) {
      interp.addExecuteHook(hookName, hook(_))
      interp.addPostInterruptHook(hookName, () => PythonCells.interrupt())
    }
}
