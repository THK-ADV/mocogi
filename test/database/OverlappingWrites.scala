package database

import scala.concurrent.duration.DurationInt
import scala.concurrent.Await
import scala.concurrent.Future
import scala.util.Using

/**
 * Starts `writes` while another transaction holds the locks of `lock`, and releases them once every write waits for a
 * lock. This makes the writes overlap in every run.
 */
def overlapping(lock: String)(writes: => Seq[Future[Any]]): Unit = {
  val started = Using.resource(TestDb.dataSource.getConnection) { connection =>
    connection.setAutoCommit(false)
    Using.resource(connection.createStatement()) { statement =>
      statement.execute(lock)
      val started  = writes
      val deadline = 30.seconds.fromNow
      def waiting  = {
        val result = statement.executeQuery("select count(distinct pid) from pg_locks where not granted")
        result.next()
        result.getInt(1)
      }
      while waiting < started.size do {
        require(deadline.hasTimeLeft(), s"expected ${started.size} writes to wait for a lock")
        Thread.sleep(10)
      }
      connection.rollback()
      started
    }
  }
  started.foreach(Await.result(_, 30.seconds))
}
