package geodes.sms.neo4j.io.controllers

import geodes.sms.neo4j.io.GraphManager
import geodes.sms.neo4j.io.entity.INodeEntity

interface IGraphManager : AutoCloseable {
    companion object {
        fun getDefaultManager(dbUri: String, username: String, password: String): IGraphManager =
            GraphManager(dbUri, username, password)
    }
    fun saveChanges()
    fun clearCache()
    fun clearDB()
    fun createNode(label: String): INodeController
    fun renameLabel(from: String, to: String)
    fun loadNode(id: Long, label: String): INodeController
    fun <R> loadNodes(label: String, limit: Int, mapFunction: (INodeController) -> R): List<R>
    fun <R> loadNodes(limit: Int, mapFunction: (INodeController) -> R): List<R>
    fun unload(node: INodeEntity)
    fun remove(node: INodeEntity)

    // -------------------- transaction (facultative) --------------------
    // Sans transaction, chaque écriture est validée tout de suite, comme avant. Après beginTransaction(), toutes les lectures
    // et écritures de ce gestionnaire passent par une seule transaction : rien n'est définitif avant commit().

    val inTransaction: Boolean

    /** Ouvre la transaction. Les changements encore en attente sont d'abord enregistrés (hors transaction). */
    fun beginTransaction()

    /** Enregistre les changements en attente puis valide la transaction. */
    fun commit()

    /** Annule tout ce qui a été fait depuis beginTransaction(). Les nœuds chargés ou créés depuis ne sont plus utilisables. */
    fun rollback()

    /** Une requête Cypher libre (dans la transaction s'il y en a une). Ne voit pas les changements pas encore enregistrés. */
    fun query(cypher: String, params: Map<String, Any?> = emptyMap()): List<Map<String, Any?>>
}