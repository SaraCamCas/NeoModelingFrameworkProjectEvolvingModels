import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.type.AsInt
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.Decider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.ModelMigration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class MindMapPipelineExample {

    @Test
    fun addImportance() {
        val newDb = { IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password) }
        val db = newDb()
        val packageId = db.loadNodes("EPackage", Int.MAX_VALUE) { it._id to it.getProperty("name", AsString) }
            .first { it.second == "mindmap" }.first

        // 1. one instance
        db.createNode("MainTopic").putProperty("name", "my idea")
        db.saveChanges()

        // 2. snapshot before
        val before = Metamodel(newDb, packageId).snapshot()

        // 3. change the metamodel: Topic gets a mandatory attribute "importance"
        val metaDb = newDb()
        val topic = metaDb.loadNode(packageId, "EPackage")
            .loadOutConnectedNodes("eClassifiers", "EClass", Int.MAX_VALUE)
            .first { it.getProperty("name", AsString) == "Topic" }
        val importance = topic.createChild("eAttributes", "EAttribute")
        importance.putProperty("name", "importance")
        importance.putProperty("eType", "EInt")
        importance.putProperty("lowerBound", 1)
        metaDb.saveChanges()

        // 4. snapshot after
        val after = Metamodel(newDb, packageId).snapshot()

        // 5. migrate: diff + assess + apply (the decider answers "default value 1")
        val report = ModelMigration(db, Decider { _, _ -> Decision(Choice.APPLY_WITH_DEFAULT, "1") })
            .migrate(before, after)
        report.forEach(::println)

        // check
        assertEquals(listOf(1), db.loadNodes("MainTopic", Int.MAX_VALUE) { it.getProperty("importance", AsInt) })

        // cleanup: remove the instance, and the attribute from the metamodel
        db.loadNodes("MainTopic", Int.MAX_VALUE) { it }.forEach { it.remove() }
        db.saveChanges()
        db.close()
        importance.remove()
        metaDb.saveChanges()
        metaDb.close()
    }
}