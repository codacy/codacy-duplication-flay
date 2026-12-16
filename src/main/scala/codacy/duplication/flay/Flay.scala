package codacy.duplication.flay

import java.io.File

import com.codacy.duplication.scala.seed.utils.CommandRunner
import com.codacy.plugins.api.duplication.{DuplicationClone, DuplicationCloneFile, DuplicationTool}
import com.codacy.plugins.api.languages.Language
import com.codacy.plugins.api.{Options, Source}
import play.api.libs.json.{JsValue, Json}

import scala.util.{Failure, Properties, Success, Try}

object Flay extends DuplicationTool {

  private val defaultMinTokenMatch = 1

  override def apply(path: Source.Directory,
                     language: Option[Language],
                     options: Map[Options.Key, Options.Value]): Try[List[DuplicationClone]] = {

    val flayBinDirectory = new File(sys.env.getOrElse("FLAY_SOURCE_PATH", "src/main/resources/flay"))
    val result = CommandRunner.exec(command(path, options), Some(flayBinDirectory))

    (for {
      output <- result
      reports <- parseOutput(output.stdout, options, s"${path.path}/")
    } yield reports) match {
      case Left(e)        => Failure(e)
      case Right(reports) => Success(reports)
    }
  }

  // --diff is required: the report must include each clone's source lines,
  // which the Scala side uses to compute end lines.
  private def command(srcDir: Source.Directory, options: Map[Options.Key, Options.Value]): List[String] = {
    List("ruby", "-Ilib", "bin/flay", "--diff", "--report", "--mass", massThreshold(options).toString, srcDir.path)
  }

  private val defaultMassThreshold = 16

  private def massThreshold(options: Map[Options.Key, Options.Value]): Int = {
    options
      .get(Options.Key("mass"))
      .map(value => value: JsValue)
      .flatMap(_.asOpt[Int])
      .getOrElse(defaultMassThreshold)
  }

  private def minTokenMatch(options: Map[Options.Key, Options.Value]): Int = {
    options
      .get(Options.Key("minTokenMatch"))
      .map(value => value: JsValue)
      .flatMap(_.asOpt[Int])
      .getOrElse(defaultMinTokenMatch)
  }

  private def parseOutput(output: Seq[String],
                          options: Map[Options.Key, Options.Value],
                          sourcePrefix: String): Either[Throwable, List[DuplicationClone]] = {

    val jsonStringEither = output match {
      case Nil               => Left(new Exception("No output"))
      case singleLine :: Nil => Right(singleLine)
      case _ =>
        Left(new Exception(s"Output should contain a single line, it contains ${output.size}"))
    }

    def flayReportEither(jsonString: String) = {
      Json
        .parse(jsonString)
        .validate[FlayReport]
        .asEither
        .left
        .map(e => new Exception(s"Error parsing Flay output: $e"))
    }

    for {
      jsonStr <- jsonStringEither
      report <- flayReportEither(jsonStr)
    } yield {
      reportToDuplication(report, options, sourcePrefix)
    }
  }

  private def reportToDuplication(report: FlayReport,
                                  options: Map[Options.Key, Options.Value],
                                  sourcePrefix: String): List[DuplicationClone] = {
    report.clones.flatMap { clone =>
      val dupCloneFiles = clone.files.map { fileReport =>
        val startLine = fileReport.line
        val endLine = (startLine + fileReport.contents.size) - 1
        val filePath =
          fileReport.filename.stripPrefix("/src/").stripPrefix(sourcePrefix)
        DuplicationCloneFile(filePath, startLine, endLine)
      }

      dupCloneFiles.headOption match {
        case Some(headClone) =>
          val nrTokens = minTokenMatch(options)
          val nrLines = headClone.endLine - headClone.startLine + 1
          val cloneLines =
            clone.files.map(_.contents.mkString(Properties.lineSeparator)).mkString(Properties.lineSeparator)

          List(DuplicationClone(cloneLines, nrTokens, nrLines, dupCloneFiles))
        case None =>
          List.empty
      }
    }
  }

}
