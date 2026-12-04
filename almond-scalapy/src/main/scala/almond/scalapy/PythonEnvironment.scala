package almond.scalapy

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

import scala.io.Source
import scala.util.Properties

/** Points ScalaPy at the Python of the environment the kernel runs in
  *
  * Unless users already told ScalaPy which Python library to load (via `SCALAPY_PYTHON_LIBRARY` or
  * the `scalapy.python.library` Java property), this runs the Python of the active virtual
  * environment (`VIRTUAL_ENV`), or the `python3` of the `PATH`, and sets the Java properties
  * ScalaPy reads, so that it loads its library, and uses its packages. This needs to run before
  * ScalaPy loads Python.
  */
private[scalapy] object PythonEnvironment {

  private def isWindows: Boolean =
    Properties.isWin

  private def pythonExecutable: String =
    sys.env.get("VIRTUAL_ENV").filter(_.nonEmpty) match {
      case Some(venv) =>
        if (isWindows) new File(venv, "Scripts\\python.exe").getPath
        else new File(venv, "bin/python").getPath
      case None =>
        if (isWindows) "python" else "python3"
    }

  /** Prints the executable, the name of the library, and the directory of the library of Python */
  private val script =
    """import os, sys, sysconfig
      |if os.name == "nt":
      |    name = "python" + str(sys.version_info[0]) + str(sys.version_info[1])
      |    libdir = sys.base_prefix
      |else:
      |    version = sysconfig.get_config_var("LDVERSION") or sysconfig.get_config_var("VERSION")
      |    name = "python" + version
      |    libdir = sysconfig.get_config_var("LIBDIR") or ""
      |print(sys.executable)
      |print(name)
      |print(libdir)
      |""".stripMargin

  private def describe(python: String): Either[String, (String, String, String)] =
    try {
      val proc = new ProcessBuilder(python, "-c", script)
        .redirectErrorStream(true)
        .start()
      proc.getOutputStream.close()
      val output =
        Source.fromInputStream(proc.getInputStream, StandardCharsets.UTF_8.name()).mkString
      if (!proc.waitFor(1L, TimeUnit.MINUTES)) {
        proc.destroy()
        Left(s"$python took too long to run")
      }
      else if (proc.exitValue() != 0)
        Left(s"$python exited with code ${proc.exitValue()}: $output")
      else
        output.linesIterator.map(_.trim).toList match {
          case executable :: library :: libDir :: _ => Right((executable, library, libDir))
          case _ => Left(s"Unexpected output from $python: $output")
        }
    }
    catch {
      case e: java.io.IOException =>
        Left(s"Error running $python: $e")
    }

  private lazy val configured: Unit = {
    val alreadyConfigured =
      sys.env.get("SCALAPY_PYTHON_LIBRARY").exists(_.nonEmpty) ||
      sys.props.get("scalapy.python.library").exists(_.nonEmpty)
    if (!alreadyConfigured)
      describe(pythonExecutable) match {
        case Right((executable, library, libDir)) =>
          if (libDir.nonEmpty) {
            val current = sys.props.get("jna.library.path").filter(_.nonEmpty)
            val paths   = current.fold(libDir)(p => s"$libDir${File.pathSeparator}$p")
            sys.props("jna.library.path") = paths
          }
          sys.props("scalapy.python.library") = library
          if (
            !sys.env.contains("SCALAPY_PYTHON_PROGRAMNAME") &&
            !sys.props.contains("scalapy.python.programname")
          )
            sys.props("scalapy.python.programname") = executable
        case Left(err) =>
          // ScalaPy then tries its default library names, and reports an error if it can't load
          // any of them
          System.err.println(
            s"Warning: could not find which Python library to use ($err)"
          )
      }
  }

  /** Configures ScalaPy, once */
  def configure(): Unit =
    configured
}
