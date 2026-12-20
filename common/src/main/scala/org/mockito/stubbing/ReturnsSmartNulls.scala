package org.mockito
package stubbing
import java.lang.reflect.Modifier.isFinal
import org.mockito.Mockito.{ mock, withSettings }
import org.mockito.internal.debugging.LocationFactory
import org.mockito.internal.exceptions.Reporter.smartNullPointerException
import org.mockito.internal.stubbing.defaultanswers.ReturnsMoreEmptyValues
import org.mockito.internal.util.ObjectMethodsGuru.isToStringMethod
import org.mockito.invocation.{ InvocationOnMock, Location }
import org.mockito.quality.Strictness

object ReturnsSmartNulls extends DefaultAnswer {
  val delegate = new ReturnsMoreEmptyValues

  // Class.isSealed is Java 17+. Looked up per call so the answer stays serializable.
  private def jvmSealed(cls: Class[?]): Boolean =
    try classOf[Class[?]].getMethod("isSealed").invoke(cls).asInstanceOf[Boolean]
    catch { case _: NoSuchMethodException => false }

  override def apply(invocation: InvocationOnMock): Option[Any] =
    Option(delegate.answer(invocation)).orElse {
      val returnType = invocation.returnType

      if (!returnType.isPrimitive && !isFinal(returnType.getModifiers) && !jvmSealed(returnType) && classOf[Object] != returnType)
        Some(mock(returnType, withSettings.defaultAnswer(ThrowsSmartNullPointer(invocation)).strictness(Strictness.LENIENT)))
      else
        None
    }

  case class ThrowsSmartNullPointer(unstubbedInvocation: InvocationOnMock, location: Location = LocationFactory.create()) extends Answer[AnyRef] {
    override def answer(invocation: InvocationOnMock): AnyRef =
      if (isToStringMethod(invocation.getMethod))
        s"""SmartNull returned by this unstubbed method call on a mock:
           |$unstubbedInvocation""".stripMargin
      else
        throw smartNullPointerException(unstubbedInvocation.toString, location)
  }
}
