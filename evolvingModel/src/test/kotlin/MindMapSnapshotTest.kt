import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.neo4j.io.type.AsLong
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.neo4j.io.type.MapFunction
import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.Decider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.Diff
import geodes.sms.nmf.evolution.pipeline.ModelMigration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * MindMap de bout en bout avec deux snapshots :
 *     before = metamodel.snapshot()  ->  modifications + saveChanges()  ->  after = metamodel.snapshot()
 *     ModelMigration(model).migrate(before, after)
 * Nécessite Neo4j + APOC. Ignoré si la base contient déjà des instances MindMap (la migration agit par label).
 */
internal class MindMapSnapshotTest {

    private fun newManager() = IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)

    @Test
    fun snapshotsBeforeAndAfterDriveTheMigration() {
        val setup = newManager()
        val busy = listOf("MindMap", "CentralTopic", "MainTopic", "Branch", "SubTopic", "Marker", "Topic")
            .any { setup.loadNodes(it, 1) { n -> n }.isNotEmpty() }
        assumeTrue(!busy, "La base contient déjà des instances MindMap : test ignoré")

        // ---------- métamodèle MindMap (extrait de MindMaps.ecore)
        val pkg = setup.createNode("EPackage")
        pkg.putProperty("name", "mindMaps")
        val topic = eClass(pkg, "Topic")
        val central = eClass(pkg, "CentralTopic")
        val main = eClass(pkg, "MainTopic")
        val sub = eClass(pkg, "SubTopic")
        val marker = eClass(pkg, "Marker")
        for (c in listOf(central, main, sub)) c.createOutRef("eSuperTypes", topic)
        val topicName = eAttribute(topic, "name")
        val testNumber = eAttribute(topic, "testNumber")   // EString au départ
        val markerName = eAttribute(marker, "name")
        val markerCode = eAttribute(marker, "code")

        // ---------- petit modèle
        val mindMap = setup.createNode("MindMap")
        mindMap.putProperty("title", "Voyage")
        val centralTopic = mindMap.createChild("centralTopic", "CentralTopic")
        centralTopic.putProperty("name", "Voyage")
        centralTopic.putProperty("testNumber", "12")
        val destinations = centralTopic.createChild("mainTopics", "MainTopic")
        destinations.putProperty("name", "Destinations")
        destinations.putProperty("testNumber", "abc")       // ne se convertit pas en entier
        centralTopic.createChild("mainTopics", "MainTopic").putProperty("name", "Budget")
        val quebec = destinations.createChild("subTopics", "SubTopic")
        quebec.putProperty("name", "Québec")
        quebec.putProperty("testNumber", "7")
        val important = mindMap.createChild("markers", "Marker")
        important.putProperty("name", "important")
        important.putProperty("code", "IMP")
        setup.saveChanges()
        setup.close()

        try {
            // ---------- ce que l'utilisateur écrit
            val metamodel = Metamodel({ newManager() }, pkg._id)
            val before = metamodel.snapshot()

            val mm = newManager()
            mm.loadNode(main._id, "EClass").putProperty("name", "Branch")
            mm.loadNode(topicName._id, "EAttribute").putProperty("name", "label")
            mm.loadNode(testNumber._id, "EAttribute").putProperty("eType", "EInt")
            mm.loadNode(marker._id, "EClass").removeChild("eAttributes", mm.loadNode(markerName._id, "EAttribute"))
            mm.loadNode(markerCode._id, "EAttribute").putProperty("name", "name")
            mm.loadNode(topic._id, "EClass").createChild("eReferences", "EReference").putProperty("name", "links")
            mm.saveChanges()
            mm.close()

            val after = metamodel.snapshot()
            Diff.between(before, after).forEach { println("ÉTAPE : $it") }

            val decider = Decider { _, assessment ->
                println("QUESTION : ${assessment.reason}")
                if (Choice.APPLY_WITH_DEFAULT in assessment.options) Decision(Choice.APPLY_WITH_DEFAULT, "0")
                else Decision(Choice.APPLY)
            }
            newManager().use { model -> ModelMigration(model, decider).migrate(before, after).forEach(::println) }

            // ---------- vérification avec une connexion neuve
            newManager().use { check ->
                fun <T : Any> read(label: String, prop: String, type: MapFunction<T>) =
                    check.loadNodes(label, Int.MAX_VALUE) { it.getProperty(prop, type) }.toSet()
                assertEquals(0, check.loadNodes("MainTopic", 10) { it }.size)
                assertEquals(setOf<String?>("Destinations", "Budget"), read("Branch", "label", AsString))
                assertEquals(setOf<String?>("Voyage"), read("CentralTopic", "label", AsString))
                assertEquals(setOf<String?>(null), read("SubTopic", "name", AsString))
                assertEquals(setOf<Long?>(12L), read("CentralTopic", "testNumber", AsLong))
                assertEquals(setOf<Long?>(0L, null), read("Branch", "testNumber", AsLong)) // "abc" -> 0 ; Budget n'en avait pas
                assertEquals(setOf<Long?>(7L), read("SubTopic", "testNumber", AsLong))
                assertEquals(setOf<String?>("IMP"), read("Marker", "name", AsString))
                assertEquals(setOf<String?>(null), read("Marker", "code", AsString))
            }
        } finally {
            newManager().use { cleaner ->
                cleaner.loadNode(mindMap._id, "MindMap").remove()   // cascade : tout le modèle
                cleaner.loadNode(pkg._id, "EPackage").remove()      // cascade : tout le métamodèle
                cleaner.saveChanges()
            }
        }
    }

    private fun eClass(pkg: INodeController, name: String) =
        pkg.createChild("eClassifiers", "EClass").also { it.putProperty("name", name) }

    private fun eAttribute(cls: INodeController, name: String) =
        cls.createChild("eAttributes", "EAttribute").also {
            it.putProperty("name", name)
            it.putProperty("eType", "EString")
        }
}
