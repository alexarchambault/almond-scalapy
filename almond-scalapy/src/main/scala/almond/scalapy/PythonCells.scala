package almond.scalapy

import almond.api.JupyterApi
import almond.interpreter.api.{DisplayData, ExecuteResult}
import me.shadaj.scalapy.interpreter.CPythonInterpreter
import me.shadaj.scalapy.py
import me.shadaj.scalapy.readwrite.{Reader, Writer}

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

  @volatile private var kernelOpt = Option.empty[JupyterApi]

  /** Whether `%%python` cells bind the names they define as Scala values by default */
  @volatile private var autoBind = false

  private def kernel: JupyterApi =
    kernelOpt.getOrElse {
      throw new IllegalStateException(
        "%%python cells not initialized, call almond.scalapy.initPython(kernel) first"
      )
    }

  /** The value of `kernel.silent` before a cell running generated code set it, to be restored after
    * it
    */
  @volatile private var silentToRestore = Option.empty[Boolean]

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
    init(kernel, autoBind = false)

  def init(kernel: JupyterApi, autoBind: Boolean): Unit = {
    this.autoBind = autoBind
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

      kernelOpt = Some(kernel)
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
        _ => module.interrupt()
      )
    }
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

  /** Thrown by the code generated for `%%python` cells, when Python raises an exception */
  final class PythonCellException(val name: String, val message: String)
      extends Exception(if (message.isEmpty) name else s"$name: $message") {
    // the Python traceback is printed instead
    override def fillInStackTrace(): Throwable = this
  }

  // Called from the code generated for `%%python` cells with options

  /** Sets a Python global from Scala (`-i`) */
  def set[T](name: String, value: T)(implicit input: PythonInput[T]): Unit =
    CPythonInterpreter.set(name, input.toPython(value))

  /** Runs the code of a cell, publishing its result, and throwing if Python raised an exception */
  def runCell(code: String): Unit =
    run(code) match {
      case RunResult.Success(resOpt) =>
        for (res <- resOpt)
          kernel.publish.display(res)
      case RunResult.Error(name, message, traceback) =>
        kernel.publish.stderr(traceback.mkString("", "\n", "\n"))
        throw new PythonCellException(name, message)
    }

  /** A Python global, bound as a Scala value after a cell ran (`-o`) */
  def bound(name: String): py.Dynamic =
    if (module.has_global(name).as[Boolean])
      py.Dynamic.global.selectDynamic(name)
    else
      throw new PythonCellException("NameError", s"name '$name' is not defined")

  /** A Python global, converted to a Scala type, after a cell ran (`-o name:Type`) */
  def boundAs[T](name: String, typeName: String)(implicit reader: Reader[T]): T = {
    val value = bound(name)
    try value.as[T]
    catch {
      case e: py.PythonException =>
        val pythonType = py.Dynamic.global.`type`(value).__name__.as[String]
        throw new PythonCellException(
          "TypeError",
          s"Cannot convert '$name' ($pythonType) to $typeName (${e.getMessage})"
        )
    }
  }

  /** A Scala string literal for s */
  private def literal(s: String): String = {
    val b = new StringBuilder("\"")
    for (c <- s)
      c match {
        case '"'                     => b ++= "\\\""
        case '\\'                    => b ++= "\\\\"
        case '\n'                    => b ++= "\\n"
        case '\r'                    => b ++= "\\r"
        case '\t'                    => b ++= "\\t"
        case c if c < ' ' || c > '~' => b ++= "\\u%04x".format(c.toInt)
        case c                       => b += c
      }
    b += '"'
    b.result()
  }

  private def ident(name: String): String =
    s"`$name`"

  /** Scala code running a cell with options */
  private[scalapy] def scalaCode(
    options: PythonCellOptions,
    autoBound: Seq[String],
    body: String
  ): String = {
    val obj    = "_root_.almond.scalapy.PythonCells"
    val inputs = options.inputs.map { name =>
      s"$obj.set(${literal(name)}, ${ident(name)})"
    }
    val run     = s"$obj.runCell(${literal(body)})"
    val outputs = options.outputs.map {
      case (name, None) =>
        s"val ${ident(name)} = $obj.bound(${literal(name)})"
      case (name, Some(tpe)) =>
        s"val ${ident(name)}: $tpe = $obj.boundAs[$tpe](${literal(name)}, ${literal(tpe)})"
    }
    val autoOutputs = autoBound.map { name =>
      s"val ${ident(name)} = $obj.bound(${literal(name)})"
    }
    (inputs ++ Seq(run) ++ outputs ++ autoOutputs).mkString("", "\n", "\n")
  }

  /** The names a cell defines, to be bound as Scala values, if automatic binding is enabled */
  private def autoBoundNames(options: PythonCellOptions, body: String): Seq[String] =
    if (options.bind.getOrElse(autoBind)) {
      val explicit = options.outputs.map(_._1).toSet
      module
        .bound_names(body, options.bindImports)
        .as[List[String]]
        .filter(!explicit(_))
    }
    else
      Nil

  private final class Hook(kernel: JupyterApi) extends JupyterApi.ExecuteHook {
    def hook(code: String): Either[JupyterApi.ExecuteHookResult, String] =
      split(code) match {
        case None               => Right(code)
        case Some((args, body)) =>
          PythonCellOptions.parse(args) match {
            case Left(err) =>
              Left(JupyterApi.ExecuteHookResult.Error("IllegalArgumentException", err, Nil))
            case Right(options) =>
              val autoBound = autoBoundNames(options, body)
              if (options.inputs.nonEmpty || options.outputs.nonEmpty || autoBound.nonEmpty) {
                // The generated code publishes the Python result itself, don't let the kernel
                // print the values it defines
                if (silentToRestore.isEmpty)
                  silentToRestore = Some(kernel.silent)
                kernel.silent(true)
                Right(scalaCode(options, autoBound, body))
              }
              else
                run(body) match {
                  case RunResult.Success(resOpt) =>
                    Left(
                      JupyterApi.ExecuteHookResult.Success(resOpt.getOrElse(DisplayData.empty))
                    )
                  case RunResult.Error(name, message, traceback) =>
                    Left(JupyterApi.ExecuteHookResult.Error(name, message, traceback))
                }
          }
      }
  }
}
