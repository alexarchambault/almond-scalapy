package almond.scalapy

import me.shadaj.scalapy.interpreter.PyValue
import me.shadaj.scalapy.py.ConvertableToSeqElem
import me.shadaj.scalapy.readwrite.Writer

/** Converts the Scala values passed to `%%python` cells with `-i` to Python values
  *
  * Values with a ScalaPy `Writer` are converted with it. Scala sequences, that ScalaPy has no
  * `Writer` for, are copied to Python lists.
  */
trait PythonInput[T] {
  def toPython(value: T): PyValue
}

object PythonInput extends LowPriorityPythonInput {
  implicit def fromWriter[T](implicit writer: Writer[T]): PythonInput[T] =
    new PythonInput[T] {
      def toPython(value: T): PyValue = writer.write(value)
    }
}

abstract class LowPriorityPythonInput {
  implicit def fromSeq[T, C](implicit
    ev: C => scala.collection.Seq[T],
    elem: ConvertableToSeqElem[T]
  ): PythonInput[C] =
    new PythonInput[C] {
      def toPython(value: C): PyValue =
        PyValue.fromNew(implicitly[ConvertableToSeqElem[C]].convertCopy(value))
    }
}
