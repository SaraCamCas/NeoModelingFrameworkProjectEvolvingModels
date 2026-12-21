import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.Decider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.ModelGraph
import geodes.sms.nmf.evolution.pipeline.ModelMigration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/** Migration du modèle SEUL (migrate) : elle ne doit rien détruire ni annoncer ce qu'elle n'a pas fait. Nécessite Neo4j + APOC. */
internal class ModelOnlyMigrationTest {
    private fun newManager() = IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)

    private val packageNames = listOf("modelOnlyA", "modelOnlyB")
    private val labels = listOf("SharedThing", "OtherThing", "Card")
    private val apply = Decider { _, _ -> Decision(Choice.APPLY) }
    private val reject = Decider { _, _ -> Decision(Choice.REJECT) }

    /** Crée ce que [setup] demande, joue [test], puis nettoie par nom : même si la migration a supprimé ou renommé des nœuds. */
    private fun withDatabase(setup: (IGraphManager) -> List<INodeController>, test: (List<Long>) -> Unit) {
        newManager().use { db ->
            assumeTrue(labels.all { db.loadNodes(it, 1) { n -> n }.isEmpty() }, "La base contient déjà des nœuds $labels : test ignoré")
        }
        try {
            // les identifiants ne sont définitifs qu'après l'enregistrement
            test(newManager().use { db -> val created = setup(db); db.saveChanges(); created.map { it._id } })
        } finally {
            newManager().use { db ->
                labels.forEach { label -> db.loadNodes(label, Int.MAX_VALUE) { it }.forEach { it.remove() } }
                db.loadNodes("EPackage", Int.MAX_VALUE) { it }.filter { it.getProperty("name", AsString) in packageNames }
                    .forEach { it.remove() }
                db.saveChanges()
            }
        }
    }

    private fun eClass(db: IGraphManager, packageName: String, name: String): Pair<INodeController, INodeController> {
        val pkg = db.createNode("EPackage").also { it.putProperty("name", packageName) }
        return pkg to pkg.createChild("eClassifiers", "EClass").also { it.putProperty("name", name) }
    }

    private fun eAttribute(cls: INodeController, name: String) = cls.createChild("eAttributes", "EAttribute").also {
        it.putProperty("name", name); it.putProperty("eType", "EString")
    }

    // ------------------------------------------------------------------ deux métamodèles, une classe de même nom
    /** Deux paquetages avec chacun une classe SharedThing (celle de A a une référence friend), et deux objets reliés. */
    private fun twoMetamodels(db: IGraphManager): List<INodeController> {
        val (a, thing) = eClass(db, "modelOnlyA", "SharedThing")
        eClass(db, "modelOnlyB", "SharedThing")
        val friend = thing.createChild("eReferences", "EReference")
        friend.putProperty("name", "friend"); friend.putProperty("containment", false)
        friend.putProperty("lowerBound", 0); friend.putProperty("upperBound", -1)
        friend.createOutRef("eReferenceType", thing)
        val first = db.createNode("SharedThing")
        first.createOutRef("friend", db.createNode("SharedThing"))
        return listOf(a, thing, friend)
    }

    private fun sharedThings() = newManager().use { it.loadNodes("SharedThing", 10) { n -> n }.size }

    /** Modifie le métamodèle, puis migre le modèle. [wholeDatabase] : snapshots sans paquetage (le défaut). */
    private fun change(ids: List<Long>, wholeDatabase: Boolean, decider: Decider, modify: (IGraphManager) -> Unit): List<String> {
        val metamodel = Metamodel({ newManager() }, if (wholeDatabase) null else ids[0])
        val before = metamodel.snapshot()
        newManager().use { db -> modify(db); db.saveChanges() }
        val after = metamodel.snapshot()
        return newManager().use { model -> ModelMigration(model, decider).migrate(before, after) }
    }

    private fun deleteClass(ids: List<Long>): (IGraphManager) -> Unit =
        { it.loadNode(ids[0], "EPackage").removeChild("eClassifiers", it.loadNode(ids[1], "EClass")) }

    private fun renameClass(ids: List<Long>): (IGraphManager) -> Unit =
        { it.loadNode(ids[1], "EClass").putProperty("name", "OtherThing") }

    @Test
    fun deletingASharedClassWithAPackageKeepsTheInstances() = withDatabase(::twoMetamodels) { ids ->
        change(ids, false, apply, deleteClass(ids))
        assertEquals(2, sharedThings())
    }

    @Test
    fun deletingASharedClassWithoutPackageKeepsTheInstances() = withDatabase(::twoMetamodels) { ids ->
        change(ids, true, apply, deleteClass(ids))
        assertEquals(2, sharedThings())
    }

    @Test
    fun renamingASharedClassWithoutPackageKeepsTheLabels() = withDatabase(::twoMetamodels) { ids ->
        change(ids, true, apply, renameClass(ids))
        assertEquals(2, sharedThings())
    }

    @Test
    fun aStepThatFollowsARefusedRenameIsNotReportedAsDone() = withDatabase(::twoMetamodels) { ids ->
        val report = change(ids, false, apply) { db ->
            // la classe n'est chargée qu'une fois : un second chargement détacherait le contrôleur et perdrait le renommage
            val thing = db.loadNode(ids[1], "EClass")
            thing.putProperty("name", "OtherThing")
            thing.removeChild("eReferences", db.loadNode(ids[2], "EReference"))
        }
        assertEquals(2, report.size, report.joinToString("\n"))
        assertTrue(report.none { it.startsWith("DONE") }, report.joinToString("\n"))
        newManager().use { assertEquals(1L, ModelGraph(it).scalar("MATCH (:SharedThing)-[r:friend]->() RETURN count(r)")) }
    }

    // ------------------------------------------------------------------ renommer vers un attribut dont la suppression est refusée
    private fun card(db: IGraphManager): List<INodeController> {
        val (pkg, cls) = eClass(db, "modelOnlyA", "Card")
        val x = eAttribute(cls, "x")
        val y = eAttribute(cls, "y")
        db.createNode("Card").also { it.putProperty("x", "from x"); it.putProperty("y", "from y") }
        return listOf(pkg, cls, x, y)
    }

    private fun replaceYByX(ids: List<Long>): (IGraphManager) -> Unit = { db ->
        db.loadNode(ids[1], "EClass").removeChild("eAttributes", db.loadNode(ids[3], "EAttribute"))
        db.loadNode(ids[2], "EAttribute").putProperty("name", "y")
    }

    private fun cardValues() = newManager().use { db ->
        val card = db.loadNodes("Card", 1) { it }.single()
        card.getProperty("x", AsString) to card.getProperty("y", AsString)
    }

    @Test
    fun aRefusedDeletionKeepsItsValuesWhenAnotherAttributeTakesTheName() = withDatabase(::card) { ids ->
        change(ids, false, reject, replaceYByX(ids))
        assertEquals("from x" to "from y", cardValues())
    }

    @Test
    fun anAcceptedDeletionLetsAnotherAttributeTakeTheName() = withDatabase(::card) { ids ->
        change(ids, false, apply, replaceYByX(ids))
        assertEquals(null to "from x", cardValues())
    }
}
