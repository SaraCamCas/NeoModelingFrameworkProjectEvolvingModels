import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.type.AsString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** La transaction facultative de [IGraphManager] : tout ou rien, et aucun effet quand on ne s'en sert pas. */
internal class TransactionTest {
    private val label = "TxProbe"
    private fun manager() = IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)
    private val db = manager()

    private fun count(m: IGraphManager) = m.query("MATCH (n:$label) RETURN count(n) AS c").single()["c"] as Long

    @AfterEach
    fun cleanUp() {
        if (db.inTransaction) db.rollback()
        db.query("MATCH (n) WHERE labels(n)[0] IN ['$label', '${label}2'] DETACH DELETE n")
        db.close()
    }

    @Test
    fun withoutTransactionEveryWriteIsImmediate() {
        db.createNode(label)
        db.saveChanges()
        manager().use { assertEquals(1, count(it)) }
    }

    @Test
    fun nothingIsVisibleOutsideBeforeCommit() {
        db.beginTransaction()
        db.createNode(label).putProperty("name", "a")
        db.saveChanges()
        assertEquals(1, count(db))
        manager().use { assertEquals(0, count(it)) }
        db.commit()
        manager().use { assertEquals(1, count(it)) }
    }

    @Test
    fun rollbackUndoesCreationUpdateRemovalAndRelabel() {
        val kept = db.createNode(label)
        kept.putProperty("name", "before")
        db.saveChanges()
        val id = kept._id

        db.beginTransaction()
        db.loadNode(id, label).putProperty("name", "after")
        db.createNode(label)
        db.saveChanges()
        db.renameLabel(label, "${label}2")
        db.loadNode(id, "${label}2").remove()
        db.saveChanges()
        db.createNode(label) // encore en attente au moment de l'annulation
        db.rollback()
        db.saveChanges()     // ne doit rien écrire

        assertEquals(1, count(db))
        assertEquals("before", db.loadNode(id, label).getProperty("name", AsString))
    }

    @Test
    fun closingAnOpenTransactionRollsItBack() {
        manager().use {
            it.beginTransaction()
            it.createNode(label)
            it.saveChanges()
        }
        assertEquals(0, count(db))
    }
}
