package logging

import java.util.UUID

import play.api.Logger

opaque type CorrelationId = UUID

object CorrelationId {
  def random(): CorrelationId = UUID.randomUUID()

  def fromUUID(value: UUID): CorrelationId = value

  extension (id: CorrelationId) {
    def value: UUID = id
  }
}

/**
 * Marks a failure whose stack trace was logged under `id`. It is attached as suppressed exception instead of wrapping
 * the failure, so that error handling by exception type keeps working. The mark lives on the exception instance, so a
 * failure must not be shared across operations, e.g. by caching a failed `Future`.
 */
final class LoggedFailure(val id: CorrelationId) extends Exception(s"logged under $id", null, false, false)

extension (t: Throwable) {

  /** The correlation ID `t` or its cause was logged under by [[failureC]], checked on both as Play may wrap `t`. */
  def loggedUnder: Option[CorrelationId] =
    Iterator(t, t.getCause).takeWhile(_ != null).flatMap(_.getSuppressed).collectFirst { case f: LoggedFailure => f.id }
}

extension (logger: Logger) {
  def infoC(msg: String)(using CorrelationId): Unit = logger.info(s"[${summon[CorrelationId]}] $msg")

  def warnC(msg: String)(using CorrelationId): Unit = logger.warn(s"[${summon[CorrelationId]}] $msg")

  def errorC(msg: String)(using CorrelationId): Unit = logger.error(s"[${summon[CorrelationId]}] $msg")

  def errorC(msg: String, t: Throwable)(using CorrelationId): Unit = logger.error(s"[${summon[CorrelationId]}] $msg", t)

  /**
   * Logs the failure `t` of an operation. Prefer it over `errorC(msg, t)` for failures that propagate to callers or the
   * error response, so that each failure is logged with its stack trace once and found by the ID the user receives.
   *
   * The first call logs the stack trace and marks `t` with the correlation ID. Later calls for the same `t`, e.g. by
   * enclosing operations, only log `msg` with the class of `t`. [[security.ClientErrorResponse]] answers with the marked
   * ID instead of a new one. Pass one correlation ID through all services of an operation, so that their lines share
   * this ID as well.
   */
  def failureC(msg: String, t: Throwable)(using id: CorrelationId): Unit =
    if t.loggedUnder.isDefined then errorC(s"$msg cause=${t.getClass.getName}")
    else {
      errorC(msg, t)
      t.addSuppressed(LoggedFailure(id))
    }
}
