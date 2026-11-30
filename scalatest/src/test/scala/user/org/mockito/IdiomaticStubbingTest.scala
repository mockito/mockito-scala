package user.org.mockito

import java.util.concurrent.atomic.AtomicInteger

import org.mockito.invocation.InvocationOnMock
import org.mockito.*
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import user.org.mockito.matchers.{ ValueCaseClassInt, ValueCaseClassString, ValueClass }
import scala.collection.parallel.immutable

trait PolymorphicCodec[A]
case class PolymorphicResponse[A](body: A)
trait PolymorphicClient {
  def request[A](path: String)(implicit codec: PolymorphicCodec[A]): Either[String, PolymorphicResponse[A]]
}

trait NumericReturns {
  def getByte: Byte
  def getShort: Short
  def getChar: Char
  def getInt: Int
  def getLong: Long
  def getDouble: Double
}

trait BoxedNumericReturns {
  def getBoxedInteger: java.lang.Integer
  def getBoxedLong: java.lang.Long
  def getBoxedDouble: java.lang.Double
  def getBoxedByte: java.lang.Byte
}

case class WrappedValue(raw: String)

case class Box[A](value: Option[A])

case class Items[A](values: List[A])

trait ImplicitConversionReturns {
  def getBox: Box[String]
  def getItems: Items[String]
  def getWrapped: WrappedValue
}

trait PolymorphicFactoryReturns {
  def items(): Seq[String]
  def tags(): Set[String]
  def entries(): Map[String, Int]
  def find(): java.util.Optional[String]
  def run(): java.util.concurrent.CompletableFuture[Void]
  def swapped(): Map[String, Int]
  def either(): Either[String, Int]
  def box(): Box[String]
  def javaList(): java.util.List[String]
}

object PolymorphicFactories {
  def emptySwappedMap[V, K]: Map[K, V]        = Map.empty[K, V]
  def rightEither[B](b: B): Either[String, B] = Right(b)
  def emptyBox[A]: Box[A]                     = Box(None)
}

class IdiomaticStubbingTest extends AnyWordSpec with Matchers with ArgumentMatchersSugar with IdiomaticMockitoTestSetup with IdiomaticStubbing {

  forAll(scenarios) { (testDouble, orgDouble, foo) =>
    testDouble should {
      "stub a return value" in {
        val org = orgDouble()

        org.bar returns "mocked!"

        org.bar shouldBe "mocked!"
      }

      "stub a value class return value" in {
        val org = orgDouble()

        org.returnsValueCaseClassInt returns ValueCaseClassInt(100) andThen ValueCaseClassInt(200)

        org.returnsValueCaseClassInt shouldBe ValueCaseClassInt(100)
        org.returnsValueCaseClassInt shouldBe ValueCaseClassInt(200)
      }

      "stub multiple return values" in {
        val org = orgDouble()

        org.bar returns "mocked!" andThen "mocked again!"

        org.bar shouldBe "mocked!"
        org.bar shouldBe "mocked again!"
        org.bar shouldBe "mocked again!"
      }

      "stub an exception instance to be thrown" in {
        val org = orgDouble()

        org.bar throws new IllegalArgumentException

        an[IllegalArgumentException] shouldBe thrownBy(org.bar)
      }

      "chain exception and value" in {
        val org = orgDouble()

        org.bar throws new IllegalArgumentException andThen "mocked!"

        an[IllegalArgumentException] shouldBe thrownBy(org.bar)
        org.bar shouldBe "mocked!"
      }

      "chain value and exception" in {
        val org = orgDouble()

        org.bar returns "mocked!" andThenThrow new IllegalArgumentException

        org.bar shouldBe "mocked!"
        an[IllegalArgumentException] shouldBe thrownBy(org.bar)
      }

      // useful if we want to delay the evaluation of whatever we are returning until the method is called
      "simplify stubbing an answer where we don't care about any param" in {
        val org = orgDouble()

        val counter = new AtomicInteger(1)
        org.bar answers counter.getAndIncrement().toString

        counter.get shouldBe 1
        org.bar shouldBe "1"
        counter.get shouldBe 2
        org.bar shouldBe "2"
      }

      "simplify answer API" in {
        val org = orgDouble()

        org.doSomethingWithThisInt(*) answers ((i: Int) => i * 10 + 2)
        org.doSomethingWithThisIntAndString(*, *) answers ((i: Int, s: String) => (i * 10 + s.toInt).toString)
        org.doSomethingWithThisIntAndStringAndBoolean(*, *, *) answers ((i: Int, s: String, boolean: Boolean) => (i * 10 + s.toInt).toString + boolean)

        org.doSomethingWithThisInt(4) shouldBe 42
        org.doSomethingWithThisIntAndString(4, "2") shouldBe "42"
        org.doSomethingWithThisIntAndStringAndBoolean(4, "2", v3 = true) shouldBe "42true"
      }

      "create a mock where I can mix matchers and normal parameters (answer)" in {
        val org = orgDouble()

        org.doSomethingWithThisIntAndString(*, "test") answers "mocked!"

        org.doSomethingWithThisIntAndString(3, "test") shouldBe "mocked!"
        org.doSomethingWithThisIntAndString(5, "test") shouldBe "mocked!"
        org.doSomethingWithThisIntAndString(5, "est") should not be "mocked!"
      }

      "simplify answer API (invocation usage)" in {
        val org = orgDouble()

        org.doSomethingWithThisInt(*) answers ((i: InvocationOnMock) => i.arg[Int](0) * 10 + 2)

        org.doSomethingWithThisInt(4) shouldBe 42
      }

      "chain answers" in {
        val org = orgDouble()

        org.doSomethingWithThisInt(*) answers ((i: Int) => i * 10 + 2) andThenAnswer ((i: Int) => i * 15 + 9)

        org.doSomethingWithThisInt(4) shouldBe 42
        org.doSomethingWithThisInt(4) shouldBe 69
      }

      "chain answers (invocation usage)" in {
        val org = orgDouble()

        org.doSomethingWithThisInt(*) answers ((i: InvocationOnMock) => i.arg[Int](0) * 10 + 2) andThenAnswer ((i: InvocationOnMock) => i.arg[Int](0) * 15 + 9)

        org.doSomethingWithThisInt(4) shouldBe 42
        org.doSomethingWithThisInt(4) shouldBe 69
      }

      "allow using less params than method on answer stubbing" in {
        val org = orgDouble()

        org.doSomethingWithThisIntAndStringAndBoolean(*, *, *) answers ((i: Int, s: String) => (i * 10 + s.toInt).toString)

        org.doSomethingWithThisIntAndStringAndBoolean(4, "2", v3 = true) shouldBe "42"
      }

      "stub a mock inline that has default args" in {
        val aMock = orgDouble()

        aMock.returnBar returns mock[Bar] andThen mock[Bar]

        aMock.returnBar shouldBe a[Bar]
        aMock.returnBar shouldBe a[Bar]
      }

      "stub a null reference return value (infix)" in {
        val aMock = orgDouble()

        aMock.returnBar returns null

        aMock.returnBar shouldBe null
      }

      "stub a null String return value" in {
        val aMock = orgDouble()

        aMock.bar returns null

        aMock.bar shouldBe null
      }

      "stub a null String return value via answers" in {
        val aMock = orgDouble()

        aMock.bar answers (null: String)

        aMock.bar shouldBe null
      }

      "stub a high order function" in {
        val org = orgDouble()

        org.highOrderFunction(*) returns "mocked!"

        org.highOrderFunction(_.toString) shouldBe "mocked!"
      }

      "stub a method that returns a function" in {
        val org = orgDouble()

        org.iReturnAFunction(*).shouldReturn(_.toString).andThen(i => (i * 2).toString).andThenCallRealMethod()

        org.iReturnAFunction(0)(42) shouldBe "42"
        org.iReturnAFunction(0)(42) shouldBe "84"
        org.iReturnAFunction(3)(3) shouldBe "9"
      }

      "stub a method that returns a partial function with a case-block literal" in {
        val org = orgDouble()

        org.iReturnAPartialFunction(*) shouldReturn { case i => i.toString }

        org.iReturnAPartialFunction(0)(42) shouldBe "42"
      }

      "set consecutive return values when passed more than one value" in {
        val org = orgDouble()

        org.doSomethingWithThisInt(*) shouldReturn (1, 2, 3)

        org.doSomethingWithThisInt(0) shouldBe 1
        org.doSomethingWithThisInt(0) shouldBe 2
        org.doSomethingWithThisInt(0) shouldBe 3
        org.doSomethingWithThisInt(0) shouldBe 3
      }

      "stub a tuple return value (via extra parens or the -> arrow, since the DSL takes consecutive values as varargs)" in {
        val org = orgDouble()

        org.returnsATuple shouldReturn ((1, "mocked"))

        org.returnsATuple shouldBe (1, "mocked")

        org.returnsATuple shouldReturn 2 -> "mocked again"

        org.returnsATuple shouldBe (2, "mocked again")
      }

      "doStub a value class return value" in {
        val org = orgDouble()

        ValueCaseClassString("100") willBe returned by org.returnsValueCaseClassString
        ValueCaseClassInt(100) willBe returned by org.returnsValueCaseClassInt

        org.returnsValueCaseClassString shouldBe ValueCaseClassString("100")
        org.returnsValueCaseClassInt shouldBe ValueCaseClassInt(100)
      }

      "doStub a takes value classes" in {
        val org = orgDouble()

        { (v: ValueClass, v1: ValueCaseClassInt, v2: ValueCaseClassString) =>
          s"$v-$v1-$v2"
        } willBe answered by org.takesManyValueClasses(any[ValueClass], any[ValueCaseClassInt], any[ValueCaseClassString])

        org.takesManyValueClasses(new ValueClass("1"), ValueCaseClassInt(2), ValueCaseClassString("3")) shouldBe "ValueClass(1)-ValueCaseClassInt(2)-ValueCaseClassString(3)"
      }

      "doStub return value should be type safe" in {
        val org = orgDouble()

        ValueCaseClassInt(100) willBe returned by org.returnsValueCaseClassInt

        """"mocked" willBe returned by org.returnsValueCaseClass""" shouldNot compile
      }

      "doStub return value should be type safe and allow subtypes" in {
        val org = orgDouble()

        Some("Hola") willBe returned by org.option
        None willBe returned by org.option

        """Some(42) willBe returned by org.option""" shouldNot compile
      }

      "doStub answer value should be type safe" in {
        val org = orgDouble()

        { (v1: Int, _: String) =>
          v1.toString
        } willBe answered by org.doSomethingWithThisIntAndStringAndBoolean(*, *, v3 = true)

        { (_: Int, v2: String) =>
          v2
        } willBe answered by org.doSomethingWithThisIntAndStringAndBoolean(*, *, v3 = true)

        """{ (_: Int, _: String, v3: Boolean) => v3 } willBe answered by org.doSomethingWithThisIntAndStringAndBoolean(*, *, v3 = true)""" shouldNot compile
      }

      "doStub answer function should be type safe and allow subtypes" in {
        val org = orgDouble()

        { (a: String, _: Int) =>
          Some(a)
        } willBe answered by org.option(*, *)

        { (_: String, _: Int) =>
          None: Option[String]
        } willBe answered by org.option(*, *)

        """{ (a: String, b: Int) => Some(b) } willBe answered by org.option2(*, *)""" shouldNot compile
      }

      "doStub a failure" in {
        val org = orgDouble()

        new IllegalArgumentException willBe thrown by org.doSomethingWithThisIntAndStringAndBoolean(*, *, v3 = true)

        org.doSomethingWithThisIntAndStringAndBoolean(1, "2", v3 = false)

        an[IllegalArgumentException] should be thrownBy
        org.doSomethingWithThisIntAndStringAndBoolean(1, "2", v3 = true)

        """"some value" willBe thrown by org.bar""" shouldNot compile
      }
    }
  }

  "spy" should {
    "stub a function that would fail if the real impl is called" in {
      val aSpy = spy(new Org)

      an[IllegalArgumentException] should be thrownBy {
        aSpy.iBlowUp(*, *) returns "mocked!"
      }

      "mocked!" willBe returned by aSpy.iBlowUp(*, "ok")

      aSpy.iBlowUp(1, "ok") shouldBe "mocked!"
      aSpy.iBlowUp(2, "ok") shouldBe "mocked!"

      an[IllegalArgumentException] should be thrownBy
      aSpy.iBlowUp(2, "not ok")
    }

    "stub a function with an answer" in {
      val aSpy = spy(new Org)

      ((i: Int) => i * 10 + 2) willBe answered by aSpy.doSomethingWithThisInt(*)
      ((i: Int, s: String) => (i * 10 + s.toInt).toString) willBe answered by aSpy.doSomethingWithThisIntAndString(*, *)
      ((i: Int, s: String, boolean: Boolean) => (i * 10 + s.toInt).toString + boolean) willBe answered by aSpy
        .doSomethingWithThisIntAndStringAndBoolean(*, *, v3 = true)
      val counter = new AtomicInteger(1)
      (() => counter.getAndIncrement().toString) willBe answered by aSpy.bar
      counter.getAndIncrement().toString willBe answered by aSpy.baz

      counter.get shouldBe 1
      aSpy.bar shouldBe "1"
      counter.get shouldBe 2
      aSpy.baz shouldBe "2"
      counter.get shouldBe 3

      aSpy.doSomethingWithThisInt(4) shouldBe 42
      aSpy.doSomethingWithThisIntAndString(4, "2") shouldBe "42"
      aSpy.doSomethingWithThisIntAndStringAndBoolean(4, "2", v3 = true) shouldBe "42true"
      aSpy.doSomethingWithThisIntAndStringAndBoolean(4, "2", v3 = false) shouldBe "not mocked"
    }

    "stub a real call" in {
      val org = mock[Org]

      theRealMethod willBe called by org.doSomethingWithThisIntAndStringAndBoolean(*, *, v3 = true)

      org.doSomethingWithThisIntAndStringAndBoolean(1, "2", v3 = true) shouldBe "not mocked"
      org.doSomethingWithThisIntAndStringAndBoolean(1, "2", v3 = false) shouldBe ""
    }

    "stub an object method" in {
      FooObject.simpleMethod shouldBe "not mocked!"

      withObjectSpied[FooObject.type] {
        FooObject.simpleMethod returns "spied!"
        FooObject.simpleMethod shouldBe "spied!"
      }

      FooObject.simpleMethod shouldBe "not mocked!"
    }

    "call real object method when not stubbed" in {
      val now = FooObject.stateDependantMethod
      withObjectSpied[FooObject.type] {
        FooObject.simpleMethod returns s"spied!"
        FooObject.simpleMethod shouldBe s"spied!"
        FooObject.stateDependantMethod shouldBe now
      }
    }

    "be thread safe" when {
      "always stubbing object methods" in
      immutable.ParSeq.range(1, 100).foreach { i =>
        withObjectSpied[FooObject.type] {
          FooObject.simpleMethod returns s"spied!-$i"
          FooObject.simpleMethod shouldBe s"spied!-$i"
        }
      }

      "intermittently stubbing object methods" in {
        val now = FooObject.stateDependantMethod
        immutable.ParSeq.range(1, 100).foreach { i =>
          if (i % 2 == 0)
            withObjectSpied[FooObject.type] {
              FooObject.stateDependantMethod returns i
              FooObject.stateDependantMethod shouldBe i
            }
          else FooObject.stateDependantMethod shouldBe now
        }
      }
    }
  }

  "mock" should {
    "infer the type parameter for `shouldReturn` on a polymorphic method from the returned value" in {
      implicit object StringCodec extends PolymorphicCodec[String]

      def stubResponse[A](
          client: PolymorphicClient,
          response: Either[String, PolymorphicResponse[A]]
      )(implicit codec: PolymorphicCodec[A]): org.mockito.stubbing.ScalaOngoingStubbing[Either[String, PolymorphicResponse[A]]] =
        client.request("path")(*) shouldReturn response

      val client   = mock[PolymorphicClient]
      val expected = Right(PolymorphicResponse("ok")): Either[String, PolymorphicResponse[String]]

      stubResponse(client, expected)

      client.request[String]("path") shouldBe expected
    }

    "infer the type parameter for `mustReturn` on a polymorphic method from the returned value" in {
      implicit object StringCodec extends PolymorphicCodec[String]

      def stubResponse[A](
          client: PolymorphicClient,
          response: Either[String, PolymorphicResponse[A]]
      )(implicit codec: PolymorphicCodec[A]): org.mockito.stubbing.ScalaOngoingStubbing[Either[String, PolymorphicResponse[A]]] =
        client.request("path")(*) mustReturn response

      val client   = mock[PolymorphicClient]
      val expected = Right(PolymorphicResponse("ok")): Either[String, PolymorphicResponse[String]]

      stubResponse(client, expected)

      client.request[String]("path") shouldBe expected
    }

    "infer the type parameter for `returns` on a polymorphic method from the returned value" in {
      implicit object StringCodec extends PolymorphicCodec[String]

      def stubResponse[A](
          client: PolymorphicClient,
          response: Either[String, PolymorphicResponse[A]]
      )(implicit codec: PolymorphicCodec[A]): org.mockito.stubbing.ScalaOngoingStubbing[Either[String, PolymorphicResponse[A]]] =
        client.request("path")(*) returns response

      val client   = mock[PolymorphicClient]
      val expected = Right(PolymorphicResponse("ok")): Either[String, PolymorphicResponse[String]]

      stubResponse(client, expected)

      client.request[String]("path") shouldBe expected
    }

    "widen a narrower numeric value to the method's return type" in {
      val m = mock[NumericReturns]

      m.getLong shouldReturn 1
      m.getDouble mustReturn 2
      m.getInt returns 3

      m.getLong shouldBe 1L
      m.getDouble shouldBe 2.0
      m.getInt shouldBe 3
    }

    "narrow an Int constant literal in range to a Byte/Short/Char return type" in {
      val m = mock[NumericReturns]

      m.getByte shouldReturn 5
      m.getShort mustReturn 6
      m.getChar returns 65

      m.getByte shouldBe 5.toByte
      m.getShort shouldBe 6.toShort
      m.getChar shouldBe 'A'
    }

    "reject narrowing an out-of-range or non-constant value (as plain Scala does)" in {
      "val m = mock[NumericReturns]; m.getByte shouldReturn 5000" shouldNot typeCheck
      "val m = mock[NumericReturns]; val i = 5; m.getByte shouldReturn i" shouldNot typeCheck
      "val m = mock[NumericReturns]; m.getInt shouldReturn 5L" shouldNot typeCheck
    }

    "widen a non-constant numeric value following Scala's weak conformance" in {
      val m = mock[NumericReturns]

      val b: Byte  = 1
      val ch: Char = 'A'
      m.getShort shouldReturn b // Byte widens to Short
      m.getInt mustReturn ch    // Char widens to Int

      m.getShort shouldBe 1.toShort
      m.getInt shouldBe 65
    }

    "reject widening that Scala's weak conformance does not allow (e.g. Byte to Char)" in {
      "val m = mock[NumericReturns]; val b: Byte = 1; m.getChar shouldReturn b" shouldNot typeCheck
      "val m = mock[NumericReturns]; val s: Short = 1; m.getChar shouldReturn s" shouldNot typeCheck
    }

    "widen and box a numeric value to a Java boxed return type" in {
      val m = mock[BoxedNumericReturns]

      m.getBoxedInteger shouldReturn 5 // Int -> java.lang.Integer
      m.getBoxedLong mustReturn 6      // Int widened to Long, boxed
      m.getBoxedDouble returns 7       // Int widened to Double, boxed

      m.getBoxedInteger shouldBe (5: java.lang.Integer)
      m.getBoxedLong shouldBe (6L: java.lang.Long)
      m.getBoxedDouble shouldBe (7.0: java.lang.Double)
    }

    "widen and box a non-constant numeric value to a Java boxed return type" in {
      val m = mock[BoxedNumericReturns]

      val i = 8
      m.getBoxedLong returns i // non-constant Int widened to Long, boxed

      m.getBoxedLong shouldBe (8L: java.lang.Long)
    }

    "reject boxed numeric stubbing that Scala does not allow (literal narrowing or narrowing)" in {
      "val m = mock[BoxedNumericReturns]; m.getBoxedByte shouldReturn 5" shouldNot typeCheck
      "val m = mock[BoxedNumericReturns]; m.getBoxedInteger shouldReturn 5L" shouldNot typeCheck
    }

    "apply polymorphic implicit conversions to stubbed return values" in {
      implicit def optionToBox[A](opt: Option[A]): Box[A] = {
        require(opt ne null, "null must not be passed into conversion")
        Box(opt)
      }
      implicit def seqToItems[A](seq: Seq[A]): Items[A] = Items(seq.toList)

      val m1 = mock[ImplicitConversionReturns]
      m1.getBox shouldReturn Some("hello")
      m1.getItems returns Seq("a", "b")

      m1.getBox shouldBe Box(Some("hello"))
      m1.getItems shouldBe Items(List("a", "b"))

      val m2 = mock[ImplicitConversionReturns]
      m2.getBox mustReturn None
      m2.getBox shouldBe Box(None)

      val m3 = mock[ImplicitConversionReturns]
      m3.getBox.shouldReturn(Some("first"), None) andThen Some("third")
      m3.getBox shouldBe Box(Some("first"))
      m3.getBox shouldBe Box(None)
      m3.getBox shouldBe Box(Some("third"))
    }

    "select conversions per argument for heterogeneous, direct, and null return values" in {
      implicit def optionToBox[A](opt: Option[A]): Box[A] = {
        require(opt ne null, "null must not be passed into conversion")
        Box(opt)
      }
      implicit def stringToWrapped(s: String): WrappedValue = WrappedValue(s"s:$s")
      implicit def intToWrapped(i: Int): WrappedValue       = WrappedValue(s"i:$i")

      val m1 = mock[ImplicitConversionReturns]
      m1.getBox.shouldReturn(null, Some("converted"), Box(Some("direct")))
      m1.getBox shouldBe null
      m1.getBox shouldBe Box(Some("converted"))
      m1.getBox shouldBe Box(Some("direct"))

      val m2 = mock[ImplicitConversionReturns]
      m2.getWrapped.shouldReturn("first", 42, WrappedValue("direct"))
      m2.getWrapped shouldBe WrappedValue("s:first")
      m2.getWrapped shouldBe WrappedValue("i:42")
      m2.getWrapped shouldBe WrappedValue("direct")
    }

    "apply an implicit Function1 conversion to stubbed return values" in {
      implicit val intToWrapped: Int => WrappedValue = i => WrappedValue(i.toString)

      val m = mock[ImplicitConversionReturns]
      m.getWrapped mustReturn 42

      m.getWrapped shouldBe WrappedValue("42")
    }

    "prefer an implicit conversion from Any over the fallback runtime cast" in {
      implicit def anyToWrapped(value: Any): WrappedValue = WrappedValue(s"any:$value")

      val raw: Any = 42
      val m        = mock[ImplicitConversionReturns]
      m.getWrapped shouldReturn raw

      m.getWrapped shouldBe WrappedValue("any:42")
    }

    "interleave argument evaluation and implicit conversion in left-to-right order" in {
      val events                                            = scala.collection.mutable.ArrayBuffer.empty[String]
      implicit def stringToWrapped(s: String): WrappedValue = {
        events += s"conv:$s"
        WrappedValue(s)
      }

      val m = mock[ImplicitConversionReturns]
      m.getWrapped.shouldReturn(
        { events += "eval:1"; "one" },
        { events += "eval:2"; "two" },
        { events += "eval:3"; "three" }
      )

      events.toList shouldBe List("eval:1", "conv:one", "eval:2", "conv:two", "eval:3", "conv:three")
    }

    "reject incompatible return types when no implicit conversion is in scope" in {
      "val m = mock[ImplicitConversionReturns]; m.getWrapped shouldReturn \"unconverted\"" shouldNot typeCheck
      "val m = mock[ImplicitConversionReturns]; m.getBox shouldReturn Some(\"unconverted\")" shouldNot typeCheck
      "val m = mock[ImplicitConversionReturns]; m.getWrapped.shouldReturn(\"unconverted\", 42)" shouldNot typeCheck
    }

    "infer type arguments for polymorphic return values from the stubbed return type" in {
      import java.util.{ Arrays, Collections, Optional }
      import java.util.concurrent.CompletableFuture

      val m  = mock[PolymorphicFactoryReturns]
      val ex = new RuntimeException("boom")

      m.items() shouldReturn Seq.empty
      m.tags() mustReturn Set.empty
      m.entries() returns Map.empty
      m.find() shouldReturn Optional.empty()
      m.run() shouldReturn CompletableFuture.failedFuture(ex)
      m.swapped() shouldReturn PolymorphicFactories.emptySwappedMap
      m.either() shouldReturn PolymorphicFactories.rightEither(42)
      m.box() shouldReturn PolymorphicFactories.emptyBox
      m.javaList() shouldReturn Collections.emptyList()

      m.items() shouldBe Seq.empty[String]
      m.tags() shouldBe Set.empty[String]
      m.entries() shouldBe Map.empty[String, Int]
      m.find() shouldBe Optional.empty[String]()
      m.run().isCompletedExceptionally shouldBe true
      m.swapped() shouldBe Map.empty[String, Int]
      m.either() shouldBe Right(42)
      m.box() shouldBe Box(None)
      m.javaList() shouldBe Collections.emptyList[String]()

      m.items() shouldReturn List.empty
      m.items() shouldBe List.empty[String]

      m.javaList() shouldReturn Arrays.asList()
      m.javaList() shouldBe Arrays.asList[String]()

      m.run() shouldReturn CompletableFuture.completedFuture(null)
      m.run().get() shouldBe null
    }

    "infer type arguments for polymorphic return values in varargs and chained stubbing" in {
      import java.util.Optional

      val m = mock[PolymorphicFactoryReturns]
      m.tags().shouldReturn(Set("a"), Set.empty) andThen Set("b")
      m.entries().returns(Map.empty) andThen Map("k" -> 1)
      m.find().shouldReturn(Optional.empty(), Optional.of("x")) andThen Optional.of("y")

      m.tags() shouldBe Set("a")
      m.tags() shouldBe Set.empty[String]
      m.tags() shouldBe Set("b")

      m.entries() shouldBe Map.empty[String, Int]
      m.entries() shouldBe Map("k" -> 1)

      m.find() shouldBe Optional.empty[String]()
      m.find() shouldBe Optional.of("x")
      m.find() shouldBe Optional.of("y")
    }

    "reject polymorphic return values whose inferred or explicit type arguments are incompatible" in {
      "val m = mock[PolymorphicFactoryReturns]; m.tags() shouldReturn Set(1)" shouldNot typeCheck
      "val m = mock[PolymorphicFactoryReturns]; m.tags() shouldReturn Set.empty[Int]" shouldNot typeCheck
      "val m = mock[PolymorphicFactoryReturns]; m.tags() shouldReturn Set.empty[Nothing]" shouldNot typeCheck
      "val m = mock[PolymorphicFactoryReturns]; m.tags() shouldReturn ((_: String) => true)" shouldNot typeCheck
      "val m = mock[PolymorphicFactoryReturns]; m.items() shouldReturn Seq(1)" shouldNot typeCheck
      "val m = mock[PolymorphicFactoryReturns]; m.items() shouldReturn { case 0 => \"a\" }" shouldNot typeCheck
      "val m = mock[PolymorphicFactoryReturns]; m.tags() shouldReturn Option.empty" shouldNot typeCheck
    }

    "stub a map" in {
      val mocked = mock[Map[String, String]]
      mocked(*) returns "123"
      mocked("key") shouldBe "123"
    }

    "stub an object method" in {
      FooObject.simpleMethod shouldBe "not mocked!"

      withObjectMocked[FooObject.type] {
        FooObject.simpleMethod returns "mocked!"
        FooObject.simpleMethod shouldBe "mocked!"
      }

      FooObject.simpleMethod shouldBe "not mocked!"
    }

    "object stubbing should be thread safe" in
    immutable.ParSeq.range(1, 100).foreach { i =>
      withObjectMocked[FooObject.type] {
        FooObject.simpleMethod returns s"mocked!-$i"
        FooObject.simpleMethod shouldBe s"mocked!-$i"
      }
    }

    "object stubbing should be thread safe 2" in {
      val now = FooObject.stateDependantMethod
      immutable.ParSeq.range(1, 100).foreach { i =>
        if (i % 2 == 0)
          withObjectMocked[FooObject.type] {
            FooObject.stateDependantMethod returns i
            FooObject.stateDependantMethod shouldBe i
          }
        else FooObject.stateDependantMethod shouldBe now
      }
    }

    "stub methods from traits in object" in {
      ObjectWithTraits.methodFromTraitA shouldBe "TraitA implementation"
      ObjectWithTraits.methodFromTraitB shouldBe 42

      withObjectMocked[ObjectWithTraits.type] {
        // Verify the mock implements the trait interfaces
        ObjectWithTraits shouldBe a[TraitA]
        ObjectWithTraits shouldBe a[TraitB]

        ObjectWithTraits.methodFromTraitA returns "mocked A"
        ObjectWithTraits.methodFromTraitB returns 99
        ObjectWithTraits.ownMethod returns "mocked own"

        ObjectWithTraits.methodFromTraitA shouldBe "mocked A"
        ObjectWithTraits.methodFromTraitB shouldBe 99
        ObjectWithTraits.ownMethod shouldBe "mocked own"
      }

      ObjectWithTraits.methodFromTraitA shouldBe "TraitA implementation"
      ObjectWithTraits.methodFromTraitB shouldBe 42
    }
  }
}
