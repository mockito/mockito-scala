package user.org.mockito.stubbing

import org.mockito.IdiomaticMockito
import org.scalatest.matchers.should
import org.scalatest.wordspec.AnyWordSpec

class JvmSealedReturnDefaultAnswerTest extends AnyWordSpec with should.Matchers with IdiomaticMockito {
  "DefaultAnswer.defaultAnswer" should {
    "return null for a JVM-sealed return type" in {
      val system = mock[SolarSystem]

      system.star() shouldBe null
    }

    "stub a JVM-sealed return type" in {
      val system = mock[SolarSystem]

      system.star() returns Sun.INSTANCE

      system.star() shouldBe Sun.INSTANCE
    }
  }
}
