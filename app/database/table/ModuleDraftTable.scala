package database.table

import java.time.LocalDateTime
import java.util.UUID

import database.table.core.IdentityTable
import database.Schema
import git.Branch
import git.CommitId
import git.MergeRequestId
import git.MergeRequestStatus
import models.*
import play.api.libs.json.JsValue
import service.pipeline.Print
import slick.jdbc.PostgresProfile.api.*

object ModuleDraftTable {
  given BaseColumnType[Set[String]] =
    MappedColumnType.base[Set[String], String](
      _.mkString(","),
      s => if s.isEmpty then Set.empty else s.split(",").toSet
    )
}

private[database] final class ModuleDraftTable(tag: Tag)
    extends Table[ModuleDraft](tag, Some(Schema.Modules.name), "module_draft") {

  import database.MyPostgresProfile.MyAPI.playJsonTypeMapper
  import ModuleDraftTable.given_BaseColumnType_Set

  def module = column[UUID]("module", O.PrimaryKey)

  def moduleTitle = column[String]("module_title")

  def moduleAbbrev = column[String]("module_abbrev")

  def author = column[String]("author")

  def branch = column[Branch]("branch")

  def source = column[ModuleDraftSource]("source")

  def moduleJson = column[JsValue]("module_json")

  def modulePrint = column[Print]("module_print")

  def keysToBeReviewed = column[Set[String]]("keys_to_be_reviewed")

  def modifiedKeys = column[Set[String]]("modified_keys")

  def lastCommit = column[Option[CommitId]]("last_commit_id")

  def mergeRequestId = column[Option[MergeRequestId]]("merge_request_id")

  def mergeRequestStatus = column[Option[MergeRequestStatus]]("merge_request_status")

  def lastModified = column[LocalDateTime]("last_modified")

  def authorFk =
    foreignKey("author", author, TableQuery[IdentityTable])(
      _.id
    )

  private def mergeRequest =
    (mergeRequestId, mergeRequestStatus) <> (
      (id, status) => id.zip(status),
      (request: Option[(MergeRequestId, MergeRequestStatus)]) => Some(request.unzip)
    )

  override def * =
    (
      module,
      moduleTitle,
      moduleAbbrev,
      author,
      branch,
      source,
      moduleJson,
      modulePrint,
      keysToBeReviewed,
      modifiedKeys,
      lastCommit,
      mergeRequest,
      lastModified
    ) <> (ModuleDraft.apply, ModuleDraft.unapply)
}
