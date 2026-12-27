package service

import java.time.LocalDateTime
import java.util.UUID

import scala.concurrent.duration.*
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Try

import cats.data.NonEmptyList
import database.repo.core.StudyProgramDirectorsRepository
import database.repo.core.StudyProgramDirectorsRepository.StudyProgramDirector
import database.repo.ModuleDraftRepository
import database.repo.ModuleReviewRepository
import git.*
import git.api.*
import models.*
import models.core.Identity
import models.ModuleDraftSource.Added
import models.ModuleDraftSource.Modified
import monocle.syntax.all.*
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito
import org.mockito.Mockito.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.mockito.MockitoSugar
import parsing.metadata.VersionScheme
import parsing.types.Module
import parsing.types.ModuleContent
import play.api.libs.json.Json
import printing.yaml.MetadataYamlPrinter
import service.pipeline.MetadataPipeline
import service.pipeline.PipelineError
import service.pipeline.Print

final class ModuleDraftServiceSpec extends AnyFunSuite with Matchers with MockitoSugar {

  private given ExecutionContext = ExecutionContext.parasitic

  private val moduleId     = UUID.fromString("00000000-0000-0000-0000-000000000001")
  private val branch       = Branch(moduleId.toString)
  private val commitId     = CommitId("c" * 40)
  private val keysToReview = ModuleKeysToReview(
    Set("metadata.assessmentMethods.mandatory", "metadata.title", "metadata.ects", "metadata.moduleManagement")
  )
  private val person =
    Identity.Person("ald", "Dobrynin", "Alexander", "M.Sc.", Nil, "ad", None, true, EmploymentType.WMA, None)
  private val pipelineError = PipelineError.validator(List("invalid"), Some(moduleId))
  private val noContent     = ModuleContent("", "", "", "", "")

  /** The module on the preview branch. */
  private val published = ModuleProtocol(
    Some(moduleId),
    MetadataProtocol(
      "Title",
      "T",
      "module",
      5.0,
      "de",
      1,
      "ws",
      ModuleWorkload(0, 0, 0, 0, 0, 0),
      "active",
      "gm",
      None,
      None,
      NonEmptyList.one("ald"),
      NonEmptyList.one("ald"),
      ModuleAssessmentMethodsProtocol(Nil),
      Examiner("ald", "abe"),
      NonEmptyList.one("none"),
      ModulePrerequisitesProtocol(None, None),
      ModulePOProtocol(Nil, Nil),
      None,
      None
    ),
    noContent,
    noContent
  )
  private val ectsEdited = published.focus(_.metadata.ects).replace(6.0)
  private val ects       = Set("metadata.ects")

  private def titled(p: ModuleProtocol, title: String) = p.focus(_.metadata.title).replace(title)

  private val contentPrint = List(
    "Angestrebte Lernergebnisse"            -> "Learning Outcome",
    "Modulinhalte"                          -> "Module Content",
    "Lehr- und Lernmethoden (Medienformen)" -> "Teaching and Learning Methods",
    "Empfohlene Literatur"                  -> "Recommended Reading",
    "Besonderheiten"                        -> "Particularities"
  ).map((de, en) => s"## (de) $de:\n\n## (en) $en:\n\n").mkString

  /** Prints `p` like a module file in Git. */
  private def printOf(p: ModuleProtocol): Print = {
    val metadata = new MetadataYamlPrinter()
      .printer(VersionScheme.default)
      .print((moduleId, p.metadata), new StringBuilder())
      .fold(e => fail(e.toString), _.toString)
    Print(s"$metadata\n$contentPrint")
  }

  private def draft(
      p: ModuleProtocol,
      modifiedKeys: Set[String],
      source: ModuleDraftSource = Modified,
      mergeRequest: Option[MergeRequestStatus] = None,
      reviewKeys: Option[Set[String]] = None,
      json: Option[ModuleProtocol] = None,
      print: Option[Print] = None
  ) =
    ModuleDraft(
      moduleId,
      p.metadata.title,
      p.metadata.abbrev,
      person.id,
      branch,
      source,
      Json.toJson(json.getOrElse(p)),
      print.getOrElse(printOf(p)),
      reviewKeys.getOrElse(modifiedKeys.filter(keysToReview.contains)),
      modifiedKeys,
      Some(CommitId("b" * 40)),
      mergeRequest.map(MergeRequestId(1) -> _),
      LocalDateTime.now()
    )

  private def request(p: ModuleProtocol, canApprove: Boolean = false) =
    ModuleUpdateRequest(moduleId, p.copy(id = None), person, canApprove)

  private def committedKeys(message: String) = message.stripPrefix("updated keys: ").split(", ").toSet

  private def await[A](future: Future[A]): A = Await.result(future, 5.seconds)

  private def failure(future: Future[?]): Throwable = Try(await(future)).failed.get

  private class Fixture {
    val repo          = mock[ModuleDraftRepository]
    val branches      = mock[GitBranchService]
    val commits       = mock[GitCommitService]
    val files         = mock[GitFileService]
    val pipeline      = mock[MetadataPipeline]
    val reviews       = mock[ModuleReviewRepository]
    val mrs           = mock[GitMergeRequestService]
    val directors     = mock[StudyProgramDirectorsRepository]
    val reviewService = ModuleReviewService(
      repo,
      reviews,
      directors,
      mrs,
      GitRepositoryConfig(Branch("main"), Branch("preview"), "modules", "companions"),
      GitReviewConfig("auto-approved", "review-required", "review-bypass"),
      keysToReview,
      summon
    )
    val service =
      ModuleDraftService(
        repo,
        branches,
        commits,
        keysToReview,
        files,
        pipeline,
        reviewService,
        GitWebConfig(""),
        summon
      )

    when(branches.createModuleBranch(any())).thenReturn(Future.successful(branch))
    when(branches.deleteModuleBranch(any())).thenReturn(Future.unit)
    when(commits.commit(any(), any(), any(), any(), any())).thenReturn(Future.successful(commitId))
    when(repo.create(any())).thenAnswer(i => Future.successful(i.getArgument[ModuleDraft](0)))
    when(repo.updateDraft(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Future.unit)
    when(repo.updateKeys(any(), any(), any())).thenReturn(Future.unit)
    when(repo.delete(any())).thenReturn(Future.successful(1))
    when(reviews.delete(any())).thenReturn(Future.successful(1))
    val mr = MergeRequestId(1) -> MergeRequestStatus.Open
    when(mrs.create(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any()))
      .thenReturn(Future.successful(mr))
    when(repo.updateMergeRequest(any(), any())).thenReturn(Future.unit)
    noDraft()
    preview(Some(published))

    def noDraft() = when(repo.hasModuleDraft(moduleId)).thenReturn(Future.successful(false))

    def existing(d: ModuleDraft) = {
      when(repo.hasModuleDraft(moduleId)).thenReturn(Future.successful(true))
      when(repo.getByModule(moduleId)).thenReturn(Future.successful(d))
      when(repo.getByModuleOpt(moduleId)).thenReturn(Future.successful(Some(d)))
    }

    def preview(p: Option[ModuleProtocol]) =
      when(files.downloadModuleFromPreviewBranch(moduleId)).thenReturn(Future.successful(p))

    /** Lets the pipeline return `canonical` and its `print` for any protocol. */
    def validates(canonical: ModuleProtocol, print: Option[Print] = None) = {
      val module = mock[Module]
      when(module.toProtocol).thenReturn(canonical)
      when(pipeline.printParseValidate(any(), any()))
        .thenReturn(Future.successful(Right((module, print.getOrElse(printOf(canonical))))))
    }

    def rejects() =
      when(pipeline.printParseValidate(any(), any())).thenReturn(Future.successful(Left(pipelineError)))

    def created(): ModuleDraft = {
      val captor = ArgumentCaptor.forClass(classOf[ModuleDraft])
      verify(repo).create(captor.capture())
      captor.getValue
    }

    def commitMessage(): String = {
      val captor = ArgumentCaptor.forClass(classOf[String])
      verify(commits).commit(any(), any(), captor.capture(), any(), any())
      captor.getValue
    }

    def assertNoDraftWrites() = {
      verify(repo, never()).create(any())
      verify(repo, never()).updateDraft(any(), any(), any(), any(), any(), any(), any(), any())
      verify(repo, never()).updateKeys(any(), any(), any())
      verify(repo, never()).delete(any())
    }

    def assertNoWrites() = {
      verifyNoInteractions(branches, commits, reviews, mrs)
      verify(repo, never()).updateMergeRequest(any(), any())
      assertNoDraftWrites()
    }
  }

  test("review creation prefers mandatory POs and lists all directors for a single program review") {
    val f  = Fixture()
    val po = ModulePOProtocol(
      List(ModulePOMandatoryProtocol("mandatory", None, Nil, None)),
      List(ModulePOOptionalProtocol("optional", None, moduleId, false, Nil))
    )
    f.existing(draft(published.focus(_.metadata.po).replace(po), ects))
    val director = StudyProgramDirector("Anna", "Zorn", "B.Sc.", "Informatik", "inf", UniversityRole.PAV)
    when(f.directors.all(Set("mandatory"), Set(UniversityRole.PAV)))
      .thenReturn(Future.successful(Seq(director, director.copy(directorLastname = "Bach"))))
    when(f.reviews.createMany(any())).thenAnswer(i => Future.successful(i.getArgument[Seq[ModuleReview.DB]](0)))

    await(f.reviewService.create(moduleId, person))

    val reviews = ArgumentCaptor.forClass(classOf[Seq[ModuleReview.DB]])
    verify(f.reviews).createMany(reviews.capture())
    reviews.getValue.map(r => (r.role, r.studyProgram)) shouldBe Seq(UniversityRole.PAV -> "inf")
    val description =
      "modified keys:\n\n- metadata.ects\n\nkeys to be reviewed:\n\n- metadata.ects\n\nreviewer:\n\n- PAV Informatik B.Sc. (Bach A., Zorn A.)"
    verify(f.mrs).create(
      branch,
      Branch("preview"),
      s"${person.fullName}: Title (T)",
      description,
      true,
      List("review-required")
    )
    verify(f.repo).updateMergeRequest(moduleId, Some(f.mr))
  }

  for (label, bypass, labels) <- Seq(
      ("auto-approval", false, List("auto-approved")),
      ("fast-forward", true, List("auto-approved", "review-bypass"))
    )
  do
    test(s"$label sends the corresponding labels without creating reviews") {
      val f = Fixture()
      f.existing(draft(published, ects, reviewKeys = if bypass then Some(ects) else Some(Set.empty)))

      if bypass then await(f.reviewService.fastForward(moduleId, person))
      else await(f.reviewService.create(moduleId, person))

      verifyNoInteractions(f.directors)
      verify(f.reviews).delete(moduleId)
      verifyNoMoreInteractions(f.reviews)
      verify(f.mrs).create(
        branch,
        Branch("preview"),
        s"${person.fullName}: Title (T)",
        "modified keys:\n\n- metadata.ects",
        false,
        labels
      )
      verify(f.repo).updateMergeRequest(moduleId, Some(f.mr))
    }

  test("createNew stores the canonical protocol and print with all non-empty keys") {
    val f = Fixture()
    f.validates(published)
    val input = titled(published, "  Title ").copy(id = None)

    val draft = await(f.service.createNew(input, person)).toOption.get

    draft shouldBe f.created()
    draft.source shouldBe Added
    draft.moduleJson shouldBe Json.toJson(published.copy(id = None))
    draft.print shouldBe printOf(published)
    draft.modifiedKeys shouldBe Set(
      "metadata.title",
      "metadata.abbrev",
      "metadata.moduleType",
      "metadata.ects",
      "metadata.language",
      "metadata.duration",
      "metadata.season",
      "metadata.status",
      "metadata.location",
      "metadata.moduleManagement",
      "metadata.lecturers",
      "metadata.examiner.first",
      "metadata.examiner.second",
      "metadata.examPhases"
    )
    draft.keysToBeReviewed shouldBe Set("metadata.title", "metadata.ects", "metadata.moduleManagement")
    draft.lastCommit shouldBe Some(commitId)
    verify(f.commits).commit(branch, person, "new module", draft.module, printOf(published))
  }

  test("createOrUpdate without draft changes nothing if the canonical module equals the preview") {
    val f = Fixture()
    f.validates(published)

    await(f.service.createOrUpdate(request(titled(published, " Title ")))) shouldBe Right(())
    f.assertNoWrites()
  }

  test("createOrUpdate without draft creates a modified draft with the keys changed against the preview") {
    val f      = Fixture()
    val edited = titled(published, "New").focus(_.metadata.workload.lecture).replace(30)
    f.validates(edited)

    await(f.service.createOrUpdate(request(edited))) shouldBe Right(())

    val draft = f.created()
    draft.source shouldBe Modified
    draft.branch shouldBe branch
    draft.print shouldBe printOf(edited)
    draft.modifiedKeys shouldBe Set("metadata.title", "metadata.workload.lecture")
    draft.keysToBeReviewed shouldBe Set("metadata.title")
    draft.lastCommit shouldBe Some(commitId)
    draft.mergeRequest shouldBe None
    committedKeys(f.commitMessage()) shouldBe draft.modifiedKeys
  }

  Seq("without draft" -> None, "of a modified draft" -> Some(draft(ectsEdited, ects))).foreach { (name, existing) =>
    test(s"createOrUpdate $name fails before the pipeline if the module is missing on preview") {
      val f = Fixture()
      existing.foreach(f.existing)
      f.preview(None)

      failure(f.service.createOrUpdate(request(ectsEdited))).getMessage should include("does not exist on preview")
      verifyNoInteractions(f.pipeline)
      f.assertNoWrites()
    }
  }

  test("createOrUpdate of an added draft does not need the module on preview") {
    val f      = Fixture()
    val edited = titled(ectsEdited, "New")
    f.existing(draft(ectsEdited, Set("metadata.ects"), source = Added))
    f.validates(edited)

    await(f.service.createOrUpdate(request(edited))) shouldBe Right(())
    verifyNoInteractions(f.files)
    committedKeys(f.commitMessage()) shouldBe Set("metadata.title")
  }

  Seq(
    "createNew"                           -> ((f: Fixture) => f.service.createNew(published, person)),
    "createOrUpdate without draft"        -> ((f: Fixture) => f.service.createOrUpdate(request(published))),
    "createOrUpdate of an existing draft" -> { (f: Fixture) =>
      f.existing(draft(ectsEdited, ects))
      f.service.createOrUpdate(request(published))
    }
  ).foreach { (name, run) =>
    test(s"$name returns the pipeline error") {
      val f = Fixture()
      f.rejects()

      await(run(f)) shouldBe Left(pipelineError)
      f.assertNoWrites()
    }
  }

  test("update commits only the keys changed against the committed print and keeps cumulative keys") {
    val f      = Fixture()
    val stale  = titled(ectsEdited, "Stale").focus(_.metadata.lecturers).replace(NonEmptyList.one("abe"))
    val edited = titled(ectsEdited, "New")
    f.existing(draft(ectsEdited, ects, json = Some(stale)))
    f.validates(edited)

    await(f.service.createOrUpdate(request(edited))) shouldBe Right(())

    val sent = ArgumentCaptor.forClass(classOf[ModuleProtocol])
    verify(f.pipeline).printParseValidate(sent.capture(), any())
    sent.getValue.id shouldBe Some(moduleId)
    committedKeys(f.commitMessage()) shouldBe Set("metadata.title")
    val keys = Set("metadata.title", "metadata.ects")
    verify(f.repo).updateDraft(moduleId, "New", "T", Json.toJson(edited), printOf(edited), keys, keys, commitId)
  }

  Seq(
    "an identical print"         -> printOf(ectsEdited),
    "a semantically equal print" -> Print(printOf(ectsEdited).value + "\n\n")
  ).foreach { (name, print) =>
    test(s"update with $name changes nothing if the keys are current") {
      val f = Fixture()
      f.existing(draft(ectsEdited, ects))
      f.validates(ectsEdited, Some(print))

      await(f.service.createOrUpdate(request(ectsEdited))) shouldBe Right(())
      f.assertNoWrites()
    }
  }

  for {
    (stale, staleDraft) <- Seq(
      "modified keys" -> draft(ectsEdited, ects + "metadata.abbrev", reviewKeys = Some(ects)),
      "review keys"   -> draft(ectsEdited, ects, reviewKeys = Some(Set.empty))
    )
    mergeRequest <- Seq(None, Some(MergeRequestStatus.Closed))
  } test(s"update without change repairs stale $stale only without merge request (merge request: $mergeRequest)") {
    val f = Fixture()
    f.existing(staleDraft.copy(mergeRequest = mergeRequest.map(MergeRequestId(1) -> _)))
    f.validates(ectsEdited)

    await(f.service.createOrUpdate(request(ectsEdited))) shouldBe Right(())
    verifyNoInteractions(f.commits)
    if mergeRequest.isEmpty then verify(f.repo).updateKeys(moduleId, ects, ects)
    else verify(f.repo, never()).updateKeys(any(), any(), any())
  }

  test("update reverting all changes without merge request deletes reviews, branch and draft in order") {
    val f = Fixture()
    f.existing(draft(ectsEdited, ects))
    f.validates(published)

    await(f.service.createOrUpdate(request(published))) shouldBe Right(())

    val order = Mockito.inOrder(f.reviews, f.branches, f.repo)
    order.verify(f.reviews).delete(moduleId)
    order.verify(f.repo).updateMergeRequest(moduleId, None)
    order.verify(f.branches).deleteModuleBranch(moduleId)
    order.verify(f.repo).delete(moduleId)
    verifyNoInteractions(f.commits)
  }

  Seq[(MergeRequestStatus, Boolean)](MergeRequestStatus.Open -> true, MergeRequestStatus.Closed -> false).foreach {
    (status, canApprove) =>
      test(
        s"update reverting all changes of a draft with a merge request that is $status (approver: $canApprove) is rejected"
      ) {
        val f = Fixture()
        f.existing(draft(ectsEdited, ects, mergeRequest = Some(status)))
        f.validates(published)

        await(f.service.createOrUpdate(request(published, canApprove))) should matchPattern {
          case Left(PipelineError.Validator(_, Some(`moduleId`))) =>
        }
        f.assertNoWrites()
      }
  }

  Seq(
    (ModuleDraftState.WaitingForReview, false, ects, false),
    (ModuleDraftState.WaitingForReview, true, ects, true),
    (ModuleDraftState.WaitingForPublication, true, Set("metadata.abbrev"), false)
  ).foreach { (state, canApprove, keys, allowed) =>
    test(s"update of a draft $state ${if allowed then "is" else "is not"} allowed with approval $canApprove") {
      val f      = Fixture()
      val edited = titled(ectsEdited, "New")
      val d      = draft(ectsEdited, keys, mergeRequest = Some(MergeRequestStatus.Open))
      d.state() shouldBe state
      f.existing(d)
      f.validates(edited)

      if allowed then
        await(f.service.createOrUpdate(request(edited, canApprove))) shouldBe Right(())
        committedKeys(f.commitMessage()) shouldBe Set("metadata.title")
      else
        failure(f.service.createOrUpdate(request(edited, canApprove))).getMessage shouldBe "can't edit module"
        verifyNoInteractions(f.pipeline)
        f.assertNoWrites()
    }
  }

  test("update fails before committing if the previous print cannot be parsed") {
    val f          = Fixture()
    val unreadable = "private content of the previous draft"
    f.existing(draft(ectsEdited, ects, print = Some(Print(unreadable))))
    f.validates(titled(ectsEdited, "New"))

    val error = failure(f.service.createOrUpdate(request(titled(ectsEdited, "New"))))
    error shouldBe a[PipelineError.Parser]
    (error.getMessage should not).include(unreadable)
    f.assertNoWrites()
  }

  Seq(
    "a failed commit prevents creating the draft"          -> ((f: Fixture) => f.noDraft()),
    "a failed commit prevents updating the draft"          -> ((f: Fixture) => f.existing(draft(ectsEdited, ects))),
    "a failed branch deletion prevents deleting the draft" -> { (f: Fixture) =>
      f.existing(draft(ectsEdited, ects))
      f.validates(published)
      when(f.branches.deleteModuleBranch(moduleId)).thenReturn(Future.failed(new Exception("git")))
    }
  ).foreach { (name, setup) =>
    test(name) {
      val f = Fixture()
      f.validates(titled(ectsEdited, "New"))
      when(f.commits.commit(any(), any(), any(), any(), any())).thenReturn(Future.failed(new Exception("git")))
      setup(f)

      failure(f.service.createOrUpdate(request(titled(ectsEdited, "New")))).getMessage shouldBe "git"
      f.assertNoDraftWrites()
    }
  }
}
