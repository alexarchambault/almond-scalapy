package almond.scalapy

import almond.api.JupyterApi
import almond.interpreter.api.DisplayData
import me.shadaj.scalapy.interpreter.CPythonInterpreter
import me.shadaj.scalapy.py
import me.shadaj.scalapy.readwrite.Writer

import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

import scala.io.Source

/** `%%python` cells, run with the Python interpreter of ScalaPy
  *
  * Enable them with `almond.scalapy.initPython(kernel)`. Cells starting with a `%%python` line then
  * get run by Python. Their code is run in the globals of ScalaPy, so that what they define is
  * accessible from Scala via `py.Dynamic.global`.
  */
object PythonCells {

  private val initialized = new AtomicBoolean(false)

  private val moduleName = "almond_scalapy_cells"

  private lazy val module: py.Dynamic = py.module(moduleName).as[py.Dynamic]

  private def loadModule(): Unit = {
    val source =
      Source.fromResource(s"$moduleName.py", getClass.getClassLoader).mkString
    CPythonInterpreter.set(
      "__almond_scalapy_cells_src",
      implicitly[Writer[String]].write(source)
    )
    CPythonInterpreter.execManyLines(
      s"""def __almond_scalapy_cells_load():
         |    import sys, types
         |    mod = types.ModuleType("$moduleName")
         |    mod.__file__ = "$moduleName.py"
         |    sys.modules["$moduleName"] = mod
         |    exec(compile(__almond_scalapy_cells_src, "$moduleName.py", "exec"), mod.__dict__)
         |__almond_scalapy_cells_load()
         |del __almond_scalapy_cells_load, __almond_scalapy_cells_src
         |""".stripMargin
    )
  }

  /** Sends some output to the current cell, or to the console if no cell is running */
  private def output(f: JupyterApi => Unit, fallback: => Unit, kernel: JupyterApi): Unit =
    try f(kernel)
    catch {
      case _: Exception =>
        fallback
    }

  /** Builds a DisplayData out of what `format_display` returns in almond_scalapy_cells.py */
  private def toDisplayData(formatted: py.Dynamic): DisplayData =
    toDisplayData(
      formatted.bracketAccess(0),
      formatted.bracketAccess(1),
      formatted.bracketAccess(2)
    )

  private def toDisplayData(
    data0: py.Any,
    jsonMimes0: py.Any,
    metadata0: py.Any
  ): DisplayData = {
    val data      = data0.as[List[(String, String)]]
    val jsonMimes = jsonMimes0.as[List[String]].toSet
    val metadata  = metadata0.as[List[(String, String)]]
    DisplayData()
      .withDetailedData(
        data.map {
          case (mime, content) =>
            val value =
              if (jsonMimes(mime)) DisplayData.Value.Json(content)
              else DisplayData.Value.String(content)
            mime -> value
        }
      )
      .withDetailedMetadata(
        metadata.map {
          case (mime, content) =>
            mime -> DisplayData.Value.Json(content)
        }
      )
  }

  def init(kernel: JupyterApi): Unit =
    if (initialized.compareAndSet(false, true)) {
      loadModule()

      val stdout: String => Unit =
        s => output(_.publish.stdout(s), System.out.print(s), kernel)
      val stderr: String => Unit =
        s => output(_.publish.stderr(s), System.err.print(s), kernel)
      val display: (py.Any, py.Any, py.Any) => Unit = (data, jsonMimes, metadata) => {
        val displayData = toDisplayData(data, jsonMimes, metadata)
        output(_.publish.display(displayData), (), kernel)
      }

      CPythonInterpreter.set(
        "__almond_scalapy_cells_stdout",
        implicitly[Writer[String => Unit]].write(stdout)
      )
      CPythonInterpreter.set(
        "__almond_scalapy_cells_stderr",
        implicitly[Writer[String => Unit]].write(stderr)
      )
      CPythonInterpreter.set(
        "__almond_scalapy_cells_display",
        implicitly[Writer[(py.Any, py.Any, py.Any) => Unit]].write(display)
      )
      // run from the globals of ScalaPy, so that globals() gives them to the module
      CPythonInterpreter.execManyLines(
        s"""__import__("$moduleName").init(
           |    globals(),
           |    __almond_scalapy_cells_stdout,
           |    __almond_scalapy_cells_stderr,
           |    __almond_scalapy_cells_display
           |)
           |del __almond_scalapy_cells_stdout, __almond_scalapy_cells_stderr, __almond_scalapy_cells_display
           |""".stripMargin
      )

      kernel.addExecuteHook(new Hook)
      kernel.addPostInterruptHook(
        "almond-scalapy-python-cells",
        _ => module.interrupt()
      )
    }

  /** The result of running a `%%python` cell */
  private[scalapy] sealed abstract class RunResult extends Product with Serializable
  private[scalapy] object RunResult {
    final case class Success(result: Option[DisplayData]) extends RunResult
    final case class Error(name: String, message: String, traceback: List[String])
        extends RunResult
  }

  private[scalapy] def run(code: String): RunResult = {
    val threadId = module.current_thread_id().as[Long]
    try {
      val res = module.run_cell(code)
      res.bracketAccess(0).as[String] match {
        case "ok" =>
          RunResult.Success(None)
        case "result" =>
          RunResult.Success(Some(toDisplayData(res.bracketAccess(1))))
        case _ =>
          val err = res.bracketAccess(1)
          RunResult.Error(
            err.bracketAccess(0).as[String],
            err.bracketAccess(1).as[String],
            err.bracketAccess(2).as[List[String]]
          )
      }
    }
    finally
      // an interruption that came in right when the cell ended is still pending, drop it
      module.clear_interrupt(threadId)
  }

  private val magicName = "%%python"

  /** Splits a `%%python` cell into the arguments of its first line, and the code that follows it
    */
  private[scalapy] def split(code: String): Option[(String, String)] = {
    val firstLine    = code.linesIterator.take(1).toList.headOption.getOrElse("").trim
    val isPythonCell =
      firstLine.toLowerCase(Locale.ROOT).startsWith(magicName) &&
      (firstLine.length == magicName.length || firstLine.charAt(magicName.length).isWhitespace)
    if (isPythonCell) {
      val args = firstLine.drop(magicName.length).trim
      val body = code.linesWithSeparators.drop(1).mkString
      Some((args, body))
    }
    else
      None
  }

  private final class Hook extends JupyterApi.ExecuteHook {
    def hook(code: String): Either[JupyterApi.ExecuteHookResult, String] =
      split(code) match {
        case None                             => Right(code)
        case Some((args, _)) if args.nonEmpty =>
          Left(JupyterApi.ExecuteHookResult.Error(
            "IllegalArgumentException",
            s"Unrecognized %%python arguments: $args",
            Nil
          ))
        case Some((_, body)) =>
          run(body) match {
            case RunResult.Success(resOpt) =>
              Left(JupyterApi.ExecuteHookResult.Success(resOpt.getOrElse(DisplayData.empty)))
            case RunResult.Error(name, message, traceback) =>
              Left(JupyterApi.ExecuteHookResult.Error(name, message, traceback))
          }
      }
  }
}
