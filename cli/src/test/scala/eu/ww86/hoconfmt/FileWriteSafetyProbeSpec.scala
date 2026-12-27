package eu.ww86.hoconfmt

import _root_.cats.effect.IO
import fs2.io.file.Files

import eu.ww86.hoconfmt.CmdApi.Arguments
import eu.ww86.hoconfmt.interop.cats.FileFormatter

/** Tests from the file-write safety probe (task 480): each names a way the product promise — a
  * file is changed only with its formatted text, and a run reports what it did — was broken on
  * real files.
  */
class FileWriteSafetyProbeSpec extends munit.CatsEffectSuite {

  val tmp = ResourceFunFixture(Files[IO].tempDirectory)

  def write(dir: fs2.io.file.Path, name: String, text: String): IO[fs2.io.file.Path] =
    fs2.Stream.emit(text).through(fs2.io.file.Files[IO].writeUtf8(dir / name)).compile.drain.as(dir / name)

  def textOf(file: fs2.io.file.Path): IO[String] =
    fs2.io.file
      .Files[IO]
      .readAll(file)
      .compile
      .to(Array)
      .map(bytes => String(bytes, java.nio.charset.StandardCharsets.UTF_8))

  def rewrite(files: fs2.io.file.Path*): IO[CmdApi.Run] =
    CmdApi
      .examineAll(Arguments(files.toList, checkOnly = false, config = None, style = StyleOverrides.none))
      .map(_.fold(e => fail(e), identity))

  // A key followed by nothing but blank lines: sconfig queues one token per newline, so
  // formatting this shape takes seconds of CPU and RAM proportional to the blank lines, while
  // the file stays a tiny HOCON document the work budget has no objection to.
  def flood(blankLines: Int): String = "a=1\n" + "\n" * blankLines

  /** Reads and formats the file, runs `meanwhile`, then does what a run does with the verdict. The
    * change lands between the read and the write by construction, not by a sleep.
    */
  def rewriteAround(file: fs2.io.file.Path)(meanwhile: IO[Unit]): IO[CmdApi.Outcome] =
    for {
      (inspection, content) <- FileFormatter[IO].inspectWithContent(file, FormatOptions.default)
      _                     <- meanwhile
      outcome               <- CmdApi.act(file, file.toString, checkOnly = false, FormatOptions.default, inspection, content)
    } yield outcome

  tmp.test("a concurrent edit made between the read and the write is not silently lost") { dir =>
    for {
      file    <- write(dir, "race.conf", "a : 1\n")
      outcome <- rewriteAround(file)(write(dir, "race.conf", "concurrent = edit\n").void)
      after   <- textOf(file)
    } yield {
      assertEquals(after, "concurrent = edit\n")
      assertEquals(outcome.result, CmdApi.Result.Unwritable("file changed during formatting"))
    }
  }

  tmp.test("a run does not die on a file of blank lines") { dir =>
    // 5 MiB: under a bounded heap (the shipped Native binary starts at 512m) sconfig's
    // tokenizer queues one token per newline and the run dies with an unhandled
    // OutOfMemoryError instead of reporting an outcome for this file. Measured OOM at
    // -Xmx512m on 5 MiB: 480-hocon-fmt-file-write-safety-probe/evidence/d10-oome.log.
    for {
      file <- write(dir, "flood.conf", flood(5 * 1024 * 1024))
      run  <- rewrite(file)
    } yield assert(clue(run.outcomes.size == 1))
  }

  // The 480 pre-review saw a run report success here while the formatted text was written nowhere.
  tmp.test("a symlink swapped onto the input path mid-format is refused and its target kept") { dir =>
    for {
      victim  <- write(dir, "victim.conf", "secret = keep\n")
      file    <- write(dir, "race.conf", "a : 1\n")
      swap     = Files[IO].move(file, dir / "race.moved") *> Files[IO].createSymbolicLink(file, victim)
      outcome <- rewriteAround(file)(swap)
      after   <- textOf(victim)
      moved   <- textOf(dir / "race.moved")
    } yield {
      assertEquals(after, "secret = keep\n")
      assertEquals(moved, "a : 1\n")
      assertEquals(outcome.result, CmdApi.Result.Unwritable("file changed during formatting"))
    }
  }
}
