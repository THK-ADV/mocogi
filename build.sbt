addCommandAlias("format", "scalafixAll; scalafmtAll; scalafmtSbt; sqlFormat")
addCommandAlias("check", "scalafmtCheckAll; scalafmtSbtCheck; sqlFormatCheck; scalafixAll --check; test; it/test")

ThisBuild / scalaVersion      := "3.9.0"
ThisBuild / semanticdbEnabled := true
// Unused code is an error, except for imports, which `format` removes
ThisBuild / scalacOptions ++= Seq("-Wunused:all", "-Wconf:id=E198:e,msg=unused import:w,src=routes/.*:s")

val sqlFormat      = taskKey[Unit]("Formats the SQL files with pgFormatter")
val sqlFormatCheck = taskKey[Unit]("Fails if pgFormatter would change an SQL file")

/** SQL files whose format differs, with their formatted content. Needs `pg_format` 5.7 or later on the PATH. */
def unformattedSql(base: File): Seq[(File, String)] =
  Seq("functions.sql", "views.sql").map(base / "conf" / "sql" / _).flatMap { file =>
    val formatted = scala.sys.process.Process(Seq("pg_format", file.getPath), base).!!
    if (formatted == IO.read(file)) None else Some(file -> formatted)
  }

lazy val `mocogi` = (project in file("."))
  .aggregate(LocalProject("it"))
  .enablePlugins(PlayScala)
  .settings(
    name       := "mocogi",
    maintainer := "Alexander Dobrynin <alexander.dobrynin@th-koeln.de>",
    version    := "1.0",
    libraryDependencies ++= play,
    libraryDependencies ++= jackson,
    libraryDependencies ++= guiceDeps,
    libraryDependencies ++= test,
    libraryDependencies ++= database,
    libraryDependencies += parser,
    libraryDependencies ++= authorization,
    libraryDependencies ++= optics,
    libraryDependencies += parallelCollections,
    libraryDependencies += circle,
    libraryDependencies ++= mail,
    libraryDependencies += scalaScraper,
    externalResolvers ++= Seq(
      "GitHub <THK-ADV> Apache Maven Packages".at("https://maven.pkg.github.com/THK-ADV/nebulak")
    ),
    credentials += sys.env
      .get("GITHUB_TOKEN")
      .fold(Credentials(Path.userHome / ".sbt" / ".credentials"))(
        Credentials("GitHub Package Registry", "maven.pkg.github.com", "THK-ADV", _)
      ),
    Test / Keys.test / aggregate := false,
    sqlFormat                    := unformattedSql(baseDirectory.value).foreach { case (file, sql) => IO.write(file, sql) },
    sqlFormatCheck               := {
      val files = unformattedSql(baseDirectory.value).map(_._1.getName)
      if (files.nonEmpty) sys.error(s"Not formatted: ${files.mkString(", ")}. Run `sbt format`.")
    },
    (Universal / javaOptions) ++= Seq(
      "-Dpidfile.path=/dev/null"
    ),
    Test / unmanagedSources / excludeFilter ~= { excl =>
      excl || new sbt.io.SimpleFileFilter(f =>
        f.getCanonicalPath.replace('\\', '/').contains("/test/database/") &&
          f.getName.endsWith(".scala")
      )
    }
  )

/** Suites under test/database, which run on an embedded Postgres or a copy of production (see `TestDb`). */
lazy val it = project
  .dependsOn(mocogi)
  .settings(
    libraryDependencies ++= test ++ embeddedPostgres,
    Test / scalaSource       := (mocogi / baseDirectory).value / "test" / "database",
    Test / resourceDirectory := (mocogi / Test / resourceDirectory).value,
    Test / baseDirectory     := (mocogi / baseDirectory).value,
    Test / fork              := true, // the test JVM owns the Postgres process
    publish / skip           := true
  )

lazy val play = Seq(
  specs2 % Test,
  ws,
  ehcache
)

val jacksonVersion = "2.22.4"

lazy val jackson = Seq(
  "com.fasterxml.jackson.module"    %% "jackson-module-scala"           % jacksonVersion,
  "com.fasterxml.jackson.module"     % "jackson-module-parameter-names" % jacksonVersion,
  "com.fasterxml.jackson.datatype"   % "jackson-datatype-jdk8"          % jacksonVersion,
  "com.fasterxml.jackson.datatype"   % "jackson-datatype-jsr310"        % jacksonVersion,
  "com.fasterxml.jackson.dataformat" % "jackson-dataformat-cbor"        % jacksonVersion
)

lazy val test = Seq(
  "org.scalactic"          %% "scalactic"          % "3.2.20"                                  % Test,
  "org.scalatest"          %% "scalatest"          % "3.2.20"                                  % Test,
  "org.scalatestplus.play" %% "scalatestplus-play" % "7.0.2"                                   % Test,
  "org.apache.pekko"       %% "pekko-testkit"      % _root_.play.core.PlayVersion.pekkoVersion % Test
)

lazy val embeddedPostgres = {
  val os   = if (scala.util.Properties.isMac) "darwin" else if (scala.util.Properties.isWin) "windows" else "linux"
  val arch = if (sys.props("os.arch") == "aarch64") "arm64v8" else "amd64"
  Seq(
    ("io.zonky.test" % "embedded-postgres" % "2.2.3" % Test)
      .excludeAll(ExclusionRule(organization = "io.zonky.test.postgres")),
    "io.zonky.test.postgres" % s"embedded-postgres-binaries-$os-$arch" % "17.12.0" % Test
  )
}

lazy val parser = "de.th-koeln.inf.adv" %% "nebulak" % "0.14"

lazy val database = Seq(
  "org.playframework"   %% "play-slick"            % "6.2.0",
  "org.playframework"   %% "play-slick-evolutions" % "6.2.0",
  "org.postgresql"       % "postgresql"            % "42.7.14",
  "com.github.tminglei" %% "slick-pg"              % "0.23.1",
  "com.github.tminglei" %% "slick-pg_play-json"    % "0.23.1",
)

lazy val circle = "io.circe" %% "circe-yaml" % "0.16.1"

lazy val parallelCollections =
  "org.scala-lang.modules" %% "scala-parallel-collections" % "1.3.0"

lazy val guiceDeps = Seq(
  guice,
  "com.google.inject"            % "guice"                % "6.0.0",
  "com.google.inject.extensions" % "guice-assistedinject" % "6.0.0"
)

val authorization = Seq(
  "com.github.jwt-scala" %% "jwt-play-json" % "12.0.0"
)

val optics = Seq(
  "dev.optics" %% "monocle-core"  % "3.3.0",
  "dev.optics" %% "monocle-macro" % "3.3.0"
)

val mail = Seq(
  "org.playframework" %% "play-mailer"       % "10.1.0",
  "org.playframework" %% "play-mailer-guice" % "10.1.0"
)

val scalaScraper = "net.ruippeixotog" %% "scala-scraper" % "3.3.0"
