import cats.effect.unsafe.implicits.global

/** The page hands this example to Scastie, whose working directory holds no file to format. */
class CatsExampleSpec extends munit.FunSuite {
  test("the page's cats-effect example needs no file of the visitor's") {
    CatsExample.run.unsafeRunSync()
  }
}
