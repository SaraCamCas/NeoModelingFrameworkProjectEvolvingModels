import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.Decider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.migrate
import org.junit.jupiter.api.Assertions.assertEquals
import geodes.sms.nmf.evolution.pipeline.ConsoleDecider
import org.junit.jupiter.api.Test

fun main()  {
        val newDb = { IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password) }
        val db = newDb()
        val packageId = db.loadNodes("EPackage", Int.MAX_VALUE) { it._id to it.getProperty("name", AsString) }
            .first { it.second == "mindmap" }.first

        // 1. two temporary classes: TestDraft is empty, TestNote has an attribute and an instance
        val pkg = db.loadNode(packageId, "EPackage")
        val draft = pkg.createChild("eClassifiers", "EClass")
        draft.putProperty("name", "TestDraft")

        val subDraft = pkg.createChild("eClassifiers", "EClass")
        subDraft.putProperty("name", "TestSubDraft")
        subDraft.createOutRef("eSuperTypes", draft)

        val note = pkg.createChild("eClassifiers", "EClass")
        note.putProperty("name", "TestNote")
        val text = note.createChild("eAttributes", "EAttribute")
        text.putProperty("name", "text")
        text.putProperty("eType", "EString")
        db.createNode("TestNote").putProperty("text", "hello")
        db.saveChanges()

        // 2. snapshot before
        val before = Metamodel(newDb, packageId).snapshot()

        // 3. delete the two classes from the metamodel
        draft.remove()
        note.remove()
        subDraft.remove()
        db.saveChanges()


        // 4. snapshot after
        val after = Metamodel(newDb, packageId).snapshot()

        // 5. migrate: prints the question and answers APPLY
        val report = migrate(db, before, after, ConsoleDecider)
        report.forEach(::println)

        println("TestNote instances left: ${db.loadNodes("TestNote", Int.MAX_VALUE) { it }.size}")
        db.close()
}



