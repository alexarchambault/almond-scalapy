package almond.scalapy

import me.shadaj.scalapy.interpreter.CPythonInterpreter
import me.shadaj.scalapy.py
import me.shadaj.scalapy.readwrite.{Reader, Writer}

import java.util.Locale

import scala.io.Source

/** `%%python` cells, run with the Python interpreter of ScalaPy
  *
  * Enable them with `almond.scalapy.initPython()` in Almond, or
  * `almond.scalapy.Ammonite.initPython()` in the Ammonite REPL. Cells starting with a `%%python`
  * line then get run by Python. Their code is run in the globals of ScalaPy, so that what they
  * define is accessible from Scala via `py.Dynamic.global`.
  *
  * This object handles what doesn't depend on where cells come from. [[AmmonitePythonCells]] plugs
  * it into Ammonite, and `AlmondPythonCells`, in almond-scalapy, into Almond.
  */
object PythonCells {

  /** Where cells come from, and where their outputs go */
  private[scalapy] trait Host {

    /** Sends some standard output of Python to the current cell output */
    def stdout(s: String): Unit

    /** Sends some standard error of Python to the current cell output */
    def stderr(s: String): Unit

    /** Shows the result of a cell, or a value passed to `display` */
    def display(data: DisplayData): Unit

    /** Reports an exception that Python raised when running a cell, and returns the exception that
      * the cell should fail with
      */
    def error(err: RunResult.Error): Throwable

    /** Whether matplotlib figures should be shown with `display` when cells end, rather than via
      * the default backend of matplotlib
      */
    def inlineFigures: Boolean
  }

  /** What `format_display` in almond_scalapy_cells.py returns
    *
    * @param data
    *   (MIME type, content) pairs
    * @param jsonMimes
    *   the MIME types whose content is JSON
    * @param metadata
    *   (MIME type, JSON metadata) pairs
    */
  private[scalapy] final case class DisplayData(
    data: List[(String, String)],
    jsonMimes: Set[String],
    metadata: List[(String, String)]
  ) {
    def text: Option[String] =
      data.collectFirst { case ("text/plain", content) => content }
  }

  @volatile private var hostOpt = Option.empty[Host]

  /** Whether `%%python` cells bind the names they define as Scala values by default */
  @volatile private var autoBind = false

  private def host: Host =
    hostOpt.getOrElse {
      throw new IllegalStateException(
        "%%python cells not initialized, call almond.scalapy.initPython() (Almond) or " +
          "almond.scalapy.Ammonite.initPython() (Ammonite) first"
      )
    }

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

  /** Builds a DisplayData out of what `format_display` returns in almond_scalapy_cells.py */
  private def toDisplayData(formatted: py.Dynamic): DisplayData =
    toDisplayData(
      formatted.bracketAccess(0),
      formatted.bracketAccess(1),
      formatted.bracketAccess(2)
    )

  private def toDisplayData(
    data: py.Any,
    jsonMimes: py.Any,
    metadata: py.Any
  ): DisplayData =
    DisplayData(
      data.as[List[(String, String)]],
      jsonMimes.as[List[String]].toSet,
      metadata.as[List[(String, String)]]
    )

  /** Loads the Python module running cells, and has it send outputs to `host`
    *
    * @return
    *   whether this initialized things, false if they were already initialized
    */
  private[scalapy] def init(host: Host, autoBind: Boolean): Boolean = synchronized {
    this.autoBind = autoBind
    hostOpt.isEmpty && {
      PythonEnvironment.configure()
      loadModule()

      val stdout: String => Unit                    = s => host.stdout(s)
      val stderr: String => Unit                    = s => host.stderr(s)
      val display: (py.Any, py.Any, py.Any) => Unit = (data, jsonMimes, metadata) =>
        host.display(toDisplayData(data, jsonMimes, metadata))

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
      val inlineFigures = if (host.inlineFigures) "True" else "False"
      // run from the globals of ScalaPy, so that globals() gives them to the module
      CPythonInterpreter.execManyLines(
        s"""__import__("$moduleName").init(
           |    globals(),
           |    __almond_scalapy_cells_stdout,
           |    __almond_scalapy_cells_stderr,
           |    __almond_scalapy_cells_display,
           |    $inlineFigures
           |)
           |del __almond_scalapy_cells_stdout, __almond_scalapy_cells_stderr, __almond_scalapy_cells_display
           |""".stripMargin
      )

      hostOpt = Some(host)
      true
    }
  }

  /** Raises `KeyboardInterrupt` in the cell being run, if any */
  private[scalapy] def interrupt(): Unit =
    module.interrupt()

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
  class PythonCellException(val name: String, val message: String)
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
        resOpt.foreach(host.display)
      case err: RunResult.Error =>
        throw host.error(err)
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

  /** What to do with a `%%python` cell */
  private[scalapy] sealed abstract class Action extends Product with Serializable
  private[scalapy] object Action {

    /** The cell was run, with this result */
    final case class Ran(result: RunResult) extends Action

    /** The cell has to be run via this Scala code, as it passes values to or from Scala */
    final case class RunScala(code: String) extends Action

    /** The arguments of the `%%python` line are invalid */
    final case class InvalidArguments(message: String) extends Action
  }

  /** Processes a cell, if it's a `%%python` one
    *
    * Cells that don't pass values to or from Scala are run right away. The others are left to the
    * returned Scala code.
    *
    * @return
    *   `None` if `code` isn't a `%%python` cell
    */
  private[scalapy] def process(code: String): Option[Action] =
    split(code).map {
      case (args, body) =>
        PythonCellOptions.parse(args) match {
          case Left(err)      => Action.InvalidArguments(err)
          case Right(options) =>
            val autoBound = autoBoundNames(options, body)
            if (options.inputs.nonEmpty || options.outputs.nonEmpty || autoBound.nonEmpty)
              Action.RunScala(scalaCode(options, autoBound, body))
            else
              Action.Ran(run(body))
        }
    }
}
