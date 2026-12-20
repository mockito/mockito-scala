import scala.language.postfixOps

val currentScalaVersion  = "2.13.18"
val scala3Version        = "3.3.9"
val compatibilityVersion = s"compatibility-${System.currentTimeMillis()}-SNAPSHOT"

addCommandAlias(
  "testScala3Compatibility",
  Seq(
    s"++$scala3Version",
    s"""set ThisBuild / version := "$compatibilityVersion"""",
    """set core / publishTo := Some(Resolver.file("compatibility-repo", file("target/compatibility-repo"))(Resolver.mavenStylePatterns))""",
    "core/publish",
    "+scala3Compatibility/testOnly *IdiomaticApi*",
    """+scala3Compatibility/testOnly *PrefixExpectationsTest -- -z "check a method was called""""
  ).mkString(";", ";", "")
)

inThisBuild(
  Seq(
    scalaVersion := currentScalaVersion,
    // Load version from the file so that Gradle/Shipkit and SBT use the same version
    version := sys.env.getOrElse("PROJECT_VERSION", "0.1.0")
  )
)

def scala213PlusSourceDirectory(baseDir: File, sourceScope: String, scalaV: String): Seq[File] =
  CrossVersion.partialVersion(scalaV) match {
    case Some((2, 13)) | Some((3, _)) => Seq(baseDir / "src" / sourceScope / "scala-2.13+")
    case _                            => Seq.empty
  }

// Java 17+ test sources. Java 11 CI must not compile them.
def jvm17PlusTestSources(baseDir: File): Seq[File] =
  if (java.lang.Runtime.version().feature() >= 17)
    Seq(baseDir / "src" / "test" / "java17", baseDir / "src" / "test" / "scala17")
  else Seq.empty

lazy val commonSettings =
  Seq(
    organization := "org.mockito",
    // Load version from the file so that Gradle/Shipkit and SBT use the same version
    crossScalaVersions := Seq(currentScalaVersion, "2.12.21", scala3Version),
    scalafmtOnCompile  := true,
    scalacOptions ++= {
      val common = Seq(
        "-unchecked",
        "-feature",
        "-deprecation",
        "-encoding",
        "UTF-8"
      )
      CrossVersion.partialVersion(scalaVersion.value) match {
        case Some((2, _)) =>
          common ++ Seq(
            "-Xfatal-warnings",
            "-Xsource:3",
            "-Wconf:msg=access modifiers for .copy. method are copied:s",
//            "-Xmacro-settings:mockito-print-when,mockito-print-do-something,mockito-print-verify,mockito-print-expect,mockito-print-captor,mockito-print-matcher,mockito-print-extractor,mockito-print-wrapper,mockito-print-lenient",
            "-language:reflectiveCalls,implicitConversions,experimental.macros,higherKinds"
          )
        case Some((3, _)) =>
          common ++ Seq(
            "-Werror",
            "-language:reflectiveCalls,implicitConversions,higherKinds"
          )
        case _ =>
          common
      }
    },
    scalacOptions ++= {
      CrossVersion.partialVersion(scalaVersion.value) match {
        case Some((2, 12)) =>
          Seq("-Ypartial-unification", "-Ywarn-unused:locals")
        case Some((2, 13)) =>
          Seq("-Ywarn-unused:locals")
        case _ =>
          Seq()
      }
    },
    Test / scalacOptions ++= {
      CrossVersion.partialVersion(scalaVersion.value) match {
        case Some((2, _)) => Seq("-Ywarn-value-discard")
        case _            => Seq()
      }
    },
    libraryDependencies ++= {
      CrossVersion.partialVersion(scalaVersion.value) match {
        case Some((2, major)) if major <= 12 =>
          Seq()
        case _ =>
          Seq(Dependencies.scalaParallelCollections)
      }
    },
    libraryDependencies += Dependencies.scalaCollectionCompat,
    Compile / unmanagedSourceDirectories ++= scala213PlusSourceDirectory(baseDirectory.value, "main", scalaVersion.value),
    Test / unmanagedSourceDirectories ++= scala213PlusSourceDirectory(baseDirectory.value, "test", scalaVersion.value)
  )

lazy val publishSettings = Seq(
  licenses := Seq("MIT" -> url("https://opensource.org/licenses/MIT")),
  homepage := Some(url("https://github.com/mockito/mockito-scala")),
  scmInfo  := Some(
    ScmInfo(
      url("https://github.com/mockito/mockito-scala"),
      "git@github.com:mockito/mockito-scala.git"
    )
  ),
  developers := List(
    Developer(
      "bbonanno",
      "Bruno Bonanno",
      "bbonanno@gmail.com",
      url("https://github.com/bbonanno")
    )
  )
)

lazy val noPublishingSettings = Seq(
  publish         := {},
  publishLocal    := {},
  publishArtifact := false
)

lazy val noCrossBuildSettings = Seq(
  crossScalaVersions := Nil,
  publish / skip     := true
)

lazy val scalatest = (project in file("scalatest"))
  .dependsOn(core)
  .dependsOn(common % "compile-internal, test-internal")
  .dependsOn(macroSub % "compile-internal, test-internal")
  .settings(
    name := "mockito-scala-scalatest",
    commonSettings,
    publishSettings,
    libraryDependencies += Dependencies.scalatest % "provided",
    // Mixed compilation feeds .java files to scalac. Scala 2.12 cannot parse Java 17 sealed types.
    Test / compileOrder := CompileOrder.JavaThenScala,
    Test / unmanagedSourceDirectories ++= jvm17PlusTestSources(baseDirectory.value)
  )

lazy val specs2 = (project in file("specs2"))
  .dependsOn(core)
  .dependsOn(common % "compile-internal, test-internal")
  .dependsOn(macroSub % "compile-internal, test-internal")
  .settings(
    name := "mockito-scala-specs2",
    commonSettings,
    publishSettings,
    libraryDependencies ++= Dependencies.specs2
  )

lazy val cats = (project in file("cats"))
  .dependsOn(core)
  .dependsOn(common % "compile-internal, test-internal, test->test")
  .dependsOn(macroSub % "compile-internal, test-internal")
  .settings(
    name := "mockito-scala-cats",
    commonSettings,
    publishSettings,
    libraryDependencies ++= Seq(
      Dependencies.cats,
      Dependencies.catsLaws            % "test",
      Dependencies.disciplineScalatest % "test",
      Dependencies.scalatest           % "test"
    )
  )

lazy val scalaz = (project in file("scalaz"))
  .dependsOn(core)
  .dependsOn(common % "compile-internal, test-internal")
  .dependsOn(macroSub % "compile-internal, test-internal")
  .settings(
    name := "mockito-scala-scalaz",
    commonSettings,
    publishSettings,
    libraryDependencies ++= Seq(
      Dependencies.scalaz,
      Dependencies.scalatest % "test"
    )
  )

lazy val common = (project in file("common"))
  .dependsOn(macroCommon)
  .settings(
    commonSettings,
    noPublishingSettings,
    libraryDependencies ++= Dependencies.commonLibraries ++
      Dependencies.scalaReflection.value ++ Seq(
        Dependencies.catsLaws   % "test",
        Dependencies.scalacheck % "test",
        Dependencies.scalatest  % "test"
      )
  )

lazy val core = (project in file("core"))
  .dependsOn(macroSub % "compile-internal, test-internal")
  .dependsOn(common % "compile-internal, test-internal")
  .settings(
    commonSettings,
    publishSettings,
    name := "mockito-scala",
    libraryDependencies ++= Dependencies.commonLibraries,
    libraryDependencies ++= Dependencies.scalaReflection.value,
    libraryDependencies += Dependencies.scalatest % Test,
    // include the macro classes and resources in the main jar
    Compile / packageBin / mappings ++= (macroSub / Compile / packageBin / mappings).value,
    // include the macro sources in the main source jar
    Compile / packageSrc / mappings ++= (macroSub / Compile / packageSrc / mappings).value,
    // include the common classes and resources in the main jar
    Compile / packageBin / mappings ++= (common / Compile / packageBin / mappings).value,
    // include the common sources in the main source jar
    Compile / packageSrc / mappings ++= (common / Compile / packageSrc / mappings).value,
    // include the common classes and resources in the main jar
    Compile / packageBin / mappings ++= (macroCommon / Compile / packageBin / mappings).value,
    // include the common sources in the main source jar
    Compile / packageSrc / mappings ++= (macroCommon / Compile / packageSrc / mappings).value
  )

lazy val macroSub = (project in file("macro"))
  .dependsOn(common)
  .settings(
    commonSettings,
    noPublishingSettings,
    libraryDependencies ++= Dependencies.commonLibraries,
    libraryDependencies ++= Dependencies.scalaReflection.value,
    libraryDependencies += Dependencies.scalatest % Test,
    publish                                      := {},
    publishLocal                                 := {},
    publishArtifact                              := false
  )

lazy val macroCommon = (project in file("macro-common"))
  .settings(
    commonSettings,
    noPublishingSettings,
    libraryDependencies ++= Dependencies.scalaReflection.value,
    libraryDependencies += Dependencies.scalatest % Test,
    publish                                      := {},
    publishLocal                                 := {},
    publishArtifact                              := false
  )

lazy val scala3Compatibility = (project in file("scala3-compatibility"))
  .settings(
    noPublishingSettings,
    scalaVersion       := "3.3.9",
    crossScalaVersions := Seq("3.3.9", "3.8.4", "3.9.0", "3.10.1"),
    resolvers += "compatibility-repo" at (baseDirectory.value.getParentFile / "target" / "compatibility-repo").toURI.toString,
    libraryDependencies ++= Seq(
      (core / organization).value %% "mockito-scala" % version.value,
      Dependencies.scalatest       % Test
    ),
    Test / unmanagedSources ++= {
      val root          = baseDirectory.value.getParentFile
      val scalaTestRoot = root / "scalatest" / "src" / "test"
      Seq(
        root / "core" / "src" / "test" / "scala" / "org" / "mockito" / "IdiomaticApiTest.scala",
        scalaTestRoot / "scala" / "user" / "org" / "mockito" / "PrefixExpectationsTest.scala",
        scalaTestRoot / "scala" / "user" / "org" / "mockito" / "PostfixVerificationsTest.scala",
        scalaTestRoot / "scala" / "user" / "org" / "mockito" / "TestModel.scala",
        scalaTestRoot / "scala" / "user" / "org" / "mockito" / "matchers" / "package.scala",
        scalaTestRoot / "java" / "user" / "org" / "mockito" / "model" / "JavaFoo.java"
      )
    }
  )

lazy val root = (project in file("."))
  .settings(noPublishingSettings, noCrossBuildSettings)
  .aggregate(macroCommon, macroSub, common, core, scalatest, specs2, cats, scalaz)
