import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.Decider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.migrate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

fun main() {
    val dbUri = DBCredentials.dbUri
    val username = DBCredentials.username
    val password =DBCredentials.password
    val graphManager = IGraphManager.getDefaultManager(dbUri, username, password)

    // package
    val pkg = graphManager.createNode("EPackage")
    pkg.putProperty("name", "mindmap")

    // classes Map and Marker
    val map = pkg.createChild("eClassifiers", "EClass")
    map.putProperty("name", "Map")

    val marker = pkg.createChild("eClassifiers", "EClass")
    marker.putProperty("name", "Marker")

    // Topics
    val topic = pkg.createChild("eClassifiers", "EClass")
    topic.putProperty("name", "Topic")
    topic.putProperty("abstract", true)

    val centralTopic = pkg.createChild("eClassifiers", "EClass")
    centralTopic.putProperty("name", "CentralTopic")

    val mainTopic = pkg.createChild("eClassifiers", "EClass")
    mainTopic.putProperty("name", "MainTopic")

    val subtopic = pkg.createChild("eClassifiers", "EClass")
    subtopic.putProperty("name", "Subtopic")

    // Topics
    centralTopic.createOutRef("eSuperTypes", topic)
    mainTopic.createOutRef("eSuperTypes", topic)
    subtopic.createOutRef("eSuperTypes", topic)

    // attributes
    // Map attributes
    val title = map.createChild("eAttributes", "EAttribute")
    title.putProperty("name", "title")
    title.putProperty("eType", "EString")

    // Marker attributes
    val symbol = marker.createChild("eAttributes", "EAttribute")
    symbol.putProperty("name", "symbol")
    symbol.putProperty("eType", "EString")

    // Topic attributes
    val name = topic.createChild("eAttributes", "EAttribute")
    name.putProperty("name", "name")
    name.putProperty("eType", "EString")

    // references

    val markers = map.createChild("eReferences", "EReference")
    markers.putProperty("name", "markers")
    markers.putProperty("containment", true)
    markers.putProperty("upperBound", -1) // -1 means "many"
    markers.createOutRef("eReferenceType", marker)

    val topicRef = map.createChild("eReferences", "EReference")
    topicRef.putProperty("name", "topic")
    topicRef.putProperty("containment", true)
    topicRef.createOutRef("eReferenceType", centralTopic)

    val maintopics = centralTopic.createChild("eReferences", "EReference")
    maintopics.putProperty("name", "maintopics")
    maintopics.putProperty("containment", true)
    maintopics.putProperty("upperBound", -1)
    maintopics.createOutRef("eReferenceType", mainTopic)

    val subtopics = mainTopic.createChild("eReferences", "EReference")
    subtopics.putProperty("name", "subtopics")
    subtopics.putProperty("containment", true)
    subtopics.putProperty("upperBound", -1)
    subtopics.createOutRef("eReferenceType", subtopic)

    val subsubtopics = subtopic.createChild("eReferences", "EReference")
    subsubtopics.putProperty("name", "subsubtopics")
    subsubtopics.putProperty("containment", true)
    subsubtopics.putProperty("upperBound", -1)
    subsubtopics.createOutRef("eReferenceType", subtopic)

    val markerRef = topic.createChild("eReferences", "EReference")
    markerRef.putProperty("name", "marker")
    markerRef.createOutRef("eReferenceType", marker)

    graphManager.saveChanges()
    graphManager.close()
}

class DeleteClassExample {

    @Test
    fun deleteClasses() {
        val newDb = { IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password) }
        val db = newDb()
        val packageId = db.loadNodes("EPackage", Int.MAX_VALUE) { it._id to it.getProperty("name", AsString) }
            .first { it.second == "mindmap" }.first

        // 1. two temporary classes: TestDraft is empty, TestNote has an attribute and an instance
        val pkg = db.loadNode(packageId, "EPackage")
        val draft = pkg.createChild("eClassifiers", "EClass")
        draft.putProperty("name", "TestDraft")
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
        db.saveChanges()

        // 4. snapshot after
        val after = Metamodel(newDb, packageId).snapshot()

        // 5. migrate: prints the question and answers APPLY
        val report = migrate(db, before, after, Decider { _, assessment ->
            println(assessment.reason)
            Decision(Choice.APPLY)
        })
        report.forEach(::println)

        // check: the TestNote instance is gone
        assertEquals(0, db.loadNodes("TestNote", Int.MAX_VALUE) { it }.size)
        db.close()
    }
}