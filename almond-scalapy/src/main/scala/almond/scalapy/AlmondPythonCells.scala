package almond.scalapy

import almond.api.JupyterApi
import almond.interpreter.api.{DisplayData, ExecuteResult}
import almond.scalapy.PythonCells.{Action, RunResult}

/** `%%python` cells in Almond (see [[PythonCells]])
  *
  * Their outputs and results are sent to the cell outputs, via the `kernel` API of Almond.
  */
private[scalapy] object AlmondPythonCells {

  /** The value of `kernel.silent` before a cell running generated code set it, to be restored after
    * it
    */
  @volatile private var silentToRestore = Option.empty[Boolean]

  /** Sends some output to the current cell, or to the console if no cell is running */
  private def output(f: JupyterApi => Unit, fallback: => Unit, kernel: JupyterApi): Unit =
    try f(kernel)
    catch {
      case _: Exception =>
        fallback
    }

  private def toDisplayData(data: PythonCells.DisplayData): DisplayData =
    DisplayData()
      .withDetailedData(
        data.data.map {
          case (mime, content) =>
            val value =
              if (data.jsonMimes(mime)) DisplayData.Value.Json(content)
              else DisplayData.Value.String(content)
            mime -> value
        }
      )
      .withDetailedMetadata(
        data.metadata.map {
          case (mime, content) =>
            mime -> DisplayData.Value.Json(content)
        }
      )

  private final class Host(kernel: JupyterApi) extends PythonCells.Host {
    def stdout(s: String): Unit =
      output(_.publish.stdout(s), System.out.print(s), kernel)
    def stderr(s: String): Unit =
      output(_.publish.stderr(s), System.err.print(s), kernel)
    def display(data: PythonCells.DisplayData): Unit =
      output(_.publish.display(toDisplayData(data)), (), kernel)
    def error(err: RunResult.Error): Throwable = {
      kernel.publish.stderr(err.traceback.mkString("", "\n", "\n"))
      new PythonCells.PythonCellException(err.name, err.message)
    }
    def inlineFigures: Boolean = true
  }

  def init(kernel: JupyterApi, autoBind: Boolean): Unit =
    if (PythonCells.init(new Host(kernel), autoBind)) {
      addExecuteHookFirst(kernel, new Hook(kernel))
      kernel.addPostRunHook(
        new JupyterApi.PostRunHook {
          def process(result: ExecuteResult): ExecuteResult = {
            for (silent <- silentToRestore) {
              silentToRestore = None
              kernel.silent(silent)
            }
            result
          }
        }
      )
      kernel.addPostInterruptHook(
        "almond-scalapy-python-cells",
        () => PythonCells.interrupt()
      )
    }

  /** Adds an execute hook, so that it runs before the ones already added
    *
    * The Toree cell magic hook of almond 0.15.0 discards the cells starting with a magic it doesn't
    * know, like `%%python`, so we need to run before it when `--toree-magics` is enabled. The
    * execute hooks aren't part of the public API, we get them via reflection, and fall back to
    * adding our hook after them if that fails.
    */
  private def addExecuteHookFirst(kernel: JupyterApi, hook: JupyterApi.ExecuteHook): Unit = {
    val existing =
      try
        kernel.getClass.getMethod("executeHooks").invoke(kernel) match {
          case hooks: scala.collection.Seq[_] =>
            hooks.toList.collect { case h: JupyterApi.ExecuteHook => h }
          case _ => Nil
        }
      catch {
        case _: ReflectiveOperationException => Nil
      }
    existing.foreach(kernel.removeExecuteHook)
    kernel.addExecuteHook(hook)
    existing.foreach(kernel.addExecuteHook)
  }

  private final class Hook(kernel: JupyterApi) extends JupyterApi.ExecuteHook {
    def hook(code: String): Either[JupyterApi.ExecuteHookResult, String] =
      PythonCells.process(code) match {
        case None =>
          Right(code)
        case Some(Action.InvalidArguments(err)) =>
          Left(JupyterApi.ExecuteHookResult.Error("IllegalArgumentException", err, Nil))
        case Some(Action.RunScala(scalaCode)) =>
          // The generated code publishes the Python result itself, don't let the kernel
          // print the values it defines
          if (silentToRestore.isEmpty)
            silentToRestore = Some(kernel.silent)
          kernel.silent(true)
          Right(scalaCode)
        case Some(Action.Ran(RunResult.Success(resOpt))) =>
          Left(
            JupyterApi.ExecuteHookResult.Success(
              resOpt.fold(DisplayData.empty)(toDisplayData)
            )
          )
        case Some(Action.Ran(RunResult.Error(name, message, traceback))) =>
          Left(JupyterApi.ExecuteHookResult.Error(name, message, traceback))
      }
  }
}
