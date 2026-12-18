package geodes.sms.neo4j.io

import org.neo4j.driver.Session
import org.neo4j.driver.Transaction
import org.neo4j.driver.TransactionWork

/**
 * Une session qui exécute tout dans la transaction [transaction] déjà ouverte : les lecteurs et les tampons d'écriture
 * gardent leur code (writeTransaction / readTransaction / close), mais rien n'est validé avant le commit de la transaction.
 */
internal class TransactionSession(session: Session, private val transaction: Transaction) : Session by session {
    override fun <T : Any?> readTransaction(work: TransactionWork<T>): T = work.execute(transaction)
    override fun <T : Any?> writeTransaction(work: TransactionWork<T>): T = work.execute(transaction)
    override fun close() {} // la session appartient à la transaction : GraphManager la ferme avec elle
}
