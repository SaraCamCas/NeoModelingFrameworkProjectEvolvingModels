package geodes.sms.neo4j.io

import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.neo4j.io.entity.INodeEntity
import org.neo4j.driver.*

/** Graph proxy */
internal class GraphManager(dbUri: String, username: String, password: String) : IGraphManager {
    private val driver = GraphDatabase.driver(dbUri, AuthTokens.basic(username, password))

    private var transaction: Transaction? = null
    private var transactionSession: Session? = null

    private val reader = DBReader(driver)
    private var remover = BufferedRemover()
    private var mapper = Mapper(BufferedCreator(), BufferedUpdater(), remover, reader)

    init {
        reader.sessionFactory = ::openSession
    }

    /** La session à utiliser : celle de la transaction en cours, sinon une nouvelle. */
    private fun openSession(): Session =
        transaction?.let { TransactionSession(transactionSession!!, it) } ?: driver.session()

    override val inTransaction get() = transaction != null

    override fun beginTransaction() {
        check(transaction == null) { "a transaction is already open" }
        saveChanges()
        val session = driver.session()
        transactionSession = session
        transaction = session.beginTransaction()
    }

    override fun commit() {
        val current = checkNotNull(transaction) { "no transaction to commit" }
        saveChanges()
        current.commit()
        endTransaction()
    }

    override fun rollback() {
        val current = checkNotNull(transaction) { "no transaction to roll back" }
        try {
            current.rollback()
        } finally {
            endTransaction()
            // ce qui attendait d'être enregistré appartenait à la transaction annulée
            mapper.clearCache()
            remover = BufferedRemover()
            mapper = Mapper(BufferedCreator(), BufferedUpdater(), remover, reader)
        }
    }

    private fun endTransaction() {
        transaction = null
        transactionSession?.close()
        transactionSession = null
    }

    override fun query(cypher: String, params: Map<String, Any?>): List<Map<String, Any?>> {
        val session = openSession()
        try {
            return session.writeTransaction { tx -> tx.run(cypher, params).list { it.asMap() } }
        } finally {
            session.close()
        }
    }

    override fun saveChanges() {
        val session = openSession()
        mapper.saveChanges(session)
        session.close()
    }

    //fun clearChanges() {}
    override fun renameLabel(from: String, to: String) {
        saveChanges()
        val session = openSession()
        session.writeTransaction { tx ->
            tx.run(Query("MATCH (n:`$from`)" +
                    " REMOVE n:`$from`" +
                    " SET n:`$to`"
            ))
        }
        session.close()
        clearCache()
    }

    override fun clearCache() = mapper.clearCache()

    override fun clearDB() {
        check(transaction == null) { "clearDB cannot run inside a transaction" } // apoc.periodic ouvre ses propres transactions
        val session = driver.session()
        remover.removeAll(session)
        session.close()
    }

    override fun createNode(label: String): INodeController {
        return mapper.createNode(label)
    }

    override fun loadNode(id: Long, label: String): INodeController {
        return mapper.loadNode(id, label)
    }

    @Suppress("OVERRIDE_BY_INLINE")
    override inline fun <R> loadNodes(label: String, limit: Int, crossinline mapFunction: (INodeController) -> R): List<R> {
        return mapper.loadNodesByLabel(label, limit, mapFunction)
    }

    @Suppress("OVERRIDE_BY_INLINE")
    override inline fun <R> loadNodes(limit: Int, crossinline mapFunction: (INodeController) -> R): List<R> {
        return mapper.loadNodes(limit, mapFunction)
    }

    //also unloads all out/in refs
    override fun unload(node: INodeEntity) {
        if (node is INodeController) node.unload()
        else throw Exception("object $node must be instance of INodeController")
    }

    override fun remove(node: INodeEntity) {
        if (node is INodeController) node.remove()
        else throw Exception("object $node must be instance of INodeController")
    }

    override fun close() {
        if (transaction != null) rollback() // une transaction non validée est annulée
        mapper.clearCache()
        driver.close()
    }
}