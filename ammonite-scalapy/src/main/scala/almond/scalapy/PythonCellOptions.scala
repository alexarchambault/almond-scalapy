package almond.scalapy

import scala.collection.mutable.ListBuffer

/** Options of `%%python` cells, passed after `%%python` on their first line
  *
  * @param inputs
  *   names of Scala values to set as Python globals before running the cell (`-i a,b`)
  * @param outputs
  *   Python globals to bind as Scala values after running the cell, with the type to convert them
  *   to, if any (`-o x,n:Int`)
  * @param bind
  *   whether to bind all the names the cell defines as Scala values (`--bind` / `--no-bind`), if
  *   specified
  * @param bindImports
  *   whether automatic binding should include the names of imported modules (`--bind-imports`)
  */
private[scalapy] final case class PythonCellOptions(
  inputs: List[String] = Nil,
  outputs: List[(String, Option[String])] = Nil,
  bind: Option[Boolean] = None,
  bindImports: Boolean = false
)

private[scalapy] object PythonCellOptions {

  /** Splits `s` on `sep`, ignoring the separators within brackets or parentheses (like in
    * `Map[String, Int]`)
    */
  private def splitTopLevel(s: String, sep: Char => Boolean): List[String] = {
    val parts   = new ListBuffer[String]
    val current = new StringBuilder
    var depth   = 0
    for (c <- s)
      if (depth == 0 && sep(c)) {
        parts += current.result()
        current.clear()
      }
      else {
        if (c == '[' || c == '(') depth += 1
        else if ((c == ']' || c == ')') && depth > 0) depth -= 1
        current += c
      }
    parts += current.result()
    parts.toList.map(_.trim).filter(_.nonEmpty)
  }

  private def isIdentifier(name: String): Boolean =
    name.nonEmpty &&
    (Character.isLetter(name.head) || name.head == '_') &&
    name.forall(c => Character.isLetterOrDigit(c) || c == '_')

  private def names(option: String, value: String): Either[String, List[String]] = {
    val names = splitTopLevel(value, _ == ',')
    names.find(!isIdentifier(_)) match {
      case Some(invalid) => Left(s"Invalid name for $option: '$invalid'")
      case None          => Right(names)
    }
  }

  private def outputs(value: String): Either[String, List[(String, Option[String])]] = {
    val elems = splitTopLevel(value, _ == ',').map { elem =>
      val idx = elem.indexOf(':')
      if (idx < 0) (elem, None)
      else (elem.take(idx).trim, Some(elem.drop(idx + 1).trim).filter(_.nonEmpty))
    }
    elems.find { case (name, _) => !isIdentifier(name) } match {
      case Some((invalid, _)) => Left(s"Invalid name for -o: '$invalid'")
      case None               => Right(elems)
    }
  }

  def parse(args: String): Either[String, PythonCellOptions] = {

    def helper(
      args: List[String],
      acc: PythonCellOptions
    ): Either[String, PythonCellOptions] =
      args match {
        case Nil                                 => Right(acc)
        case ("-i" | "--input") :: value :: rest =>
          names("-i", value).flatMap(n => helper(rest, acc.copy(inputs = acc.inputs ++ n)))
        case ("-o" | "--output") :: value :: rest =>
          outputs(value).flatMap(o => helper(rest, acc.copy(outputs = acc.outputs ++ o)))
        case ("-b" | "--bind") :: rest =>
          helper(rest, acc.copy(bind = Some(true)))
        case "--no-bind" :: rest =>
          helper(rest, acc.copy(bind = Some(false)))
        case "--bind-imports" :: rest =>
          helper(rest, acc.copy(bind = acc.bind.orElse(Some(true)), bindImports = true))
        case (opt @ ("-i" | "--input" | "-o" | "--output")) :: Nil =>
          Left(s"Missing value for $opt")
        case other :: _ =>
          Left(s"Unrecognized %%python argument: $other")
      }

    helper(splitTopLevel(args, _.isWhitespace), PythonCellOptions())
  }
}
