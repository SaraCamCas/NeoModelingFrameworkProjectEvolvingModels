import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp
import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.ClassSnap
import geodes.sms.nmf.evolution.pipeline.Decider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.MandatoryRef
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.MetamodelSnapshot
import geodes.sms.nmf.evolution.pipeline.ModelGraph
import geodes.sms.nmf.evolution.pipeline.ReferenceSnap
import geodes.sms.nmf.evolution.pipeline.Diff
import geodes.sms.nmf.evolution.pipeline.ModelMigration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Migration des références. Les tests "diff" n'ont pas besoin de base ; les tests "migrate" nécessitent Neo4j + APOC
 * (ils sont ignorés si la base est injoignable ou contient déjà des nœuds des labels de test).
 * Phase 1 : renommer une référence. Phase 2 : supprimer une référence.
 */
internal class ReferenceMigrationTest {

    // =========================================================== diff (sans base)
    // Topic (1) a deux sous-classes : SubTopic (2) et MainTopic (3).
    private val topic = ClassSnap(1, "Topic", emptySet())
    private val sub = ClassSnap(2, "SubTopic", setOf(1))
    private val main = ClassSnap(3, "MainTopic", setOf(1))
    private val crossRef = ReferenceSnap(10, "crossRef", 2, 2, false, 0, 1)

    private fun snapshot(classes: List<ClassSnap>, vararg refs: ReferenceSnap) =
        MetamodelSnapshot(classes.associateBy { it.id }, emptyMap(), refs.associateBy { it.id })

    private val classes = listOf(topic, sub, main)

    @Test
    fun renamedReferenceGivesOneRenameStep() {
        val steps = Diff.between(snapshot(classes, crossRef), snapshot(classes, crossRef.copy(name = "related")))
        val step = steps.single()
        assertEquals(ReferenceElem(RenameOp("related"), "crossRef", "SubTopic"), step.element)
        assertEquals(listOf("SubTopic"), step.labels)
        assertFalse(step.ref!!.containment)
    }

    // Le contexte porte le containment d'avant : il décide de la façon de renommer (API ou Cypher).
    @Test
    fun renameStepCarriesTheContainment() {
        val containment = crossRef.copy(containment = true)
        val step = Diff.between(snapshot(classes, containment), snapshot(classes, containment.copy(name = "related"))).single()
        assertTrue(step.ref!!.containment)
    }

    // Une référence déclarée sur une super-classe est utilisée par les instances des sous-classes.
    @Test
    fun renamedInheritedReferenceTouchesTheSubclassInstances() {
        val onTopic = crossRef.copy(owner = 1, target = 1)
        val steps = Diff.between(snapshot(classes, onTopic), snapshot(classes, onTopic.copy(name = "related")))
        assertEquals(listOf("Topic", "SubTopic", "MainTopic"), steps.single().labels)
    }

    // Les classes sont migrées en premier : l'étape de la référence parle du NOUVEAU nom de la classe.
    @Test
    fun renamedReferenceOfARenamedClassUsesTheNewClassName() {
        val onMain = crossRef.copy(owner = 3)
        val steps = Diff.between(
            snapshot(classes, onMain),
            snapshot(listOf(topic, sub, main.copy(name = "Branch")), onMain.copy(name = "related"))
        )
        val element = steps.last().element as ReferenceElem
        assertEquals(ReferenceElem(RenameOp("related"), "crossRef", "Branch"), element)
        assertEquals(listOf("Branch"), steps.last().labels)
    }

    // Un renommage accompagné d'un autre changement : deux étapes, le renommage d'abord, puis la modification sous le nouveau nom.
    @Test
    fun renameWithAnotherChangeGivesTheRenameThenTheUpdate() {
        val steps = Diff.between(snapshot(classes, crossRef), snapshot(classes, crossRef.copy(name = "related", containment = true)))
        assertEquals(2, steps.size)
        assertEquals(ReferenceElem(RenameOp("related"), "crossRef", "SubTopic"), steps[0].element)
        assertEquals(ReferenceElem(UpdateOp(geodes.sms.nmf.evolution.dsl2.Property.CONTAINMENT, "false", "true"), "related", "SubTopic"), steps[1].element)
        assertTrue(steps[1].ref!!.containment)
    }

    // Échange de noms entre deux références : refusé, les arêtes des deux références se mélangeraient.
    @Test
    fun swappedReferenceNamesAreRejected() {
        val other = ReferenceSnap(11, "other", 2, 2, false, 0, 1)
        val steps = Diff.between(snapshot(classes, crossRef, other), snapshot(classes, crossRef.copy(name = "other"), other.copy(name = "crossRef")))
        assertTrue(steps.all { it.element == null }, steps.toString())
        assertEquals(2, steps.size)
    }

    @Test
    fun referenceMovedToAnotherClassIsRejected() {
        val step = Diff.between(snapshot(classes, crossRef), snapshot(classes, crossRef.copy(owner = 3))).single()
        assertNull(step.element)
        assertTrue(step.note.contains("moved"), step.note)
    }

    @Test
    fun deletedReferenceGivesOneDeleteStep() {
        val step = Diff.between(snapshot(classes, crossRef.copy(containment = true)), snapshot(classes)).single()
        assertEquals(ReferenceElem(DeleteOp, "crossRef", "SubTopic"), step.element)
        assertEquals(listOf("SubTopic"), step.labels)
        assertTrue(step.ref!!.containment)
    }

    // L'étape de suppression emporte les références obligatoires qui restent (pas celle qu'on supprime).
    @Test
    fun deleteStepCarriesTheRemainingMandatoryReferences() {
        val mandatory = ReferenceSnap(11, "owner", 1, 3, false, 1, 1)
        val step = Diff.between(snapshot(classes, crossRef, mandatory), snapshot(classes, mandatory)).single()
        assertEquals(listOf(MandatoryRef("owner", listOf("Topic", "SubTopic", "MainTopic"), 1)), step.ref!!.mandatoryRefs)
    }

    // Les références supprimées avec leur classe sont couvertes par la suppression de la classe.
    @Test
    fun referenceOfADeletedClassGivesNoSeparateStep() {
        val steps = Diff.between(snapshot(classes, crossRef), snapshot(listOf(topic, main)))
        assertEquals(listOf(ClassElem(DeleteOp, "SubTopic")), steps.mapNotNull { it.element })
    }

    // =========================================================== migrate (avec Neo4j)
    private val topicLabel = "RefMigTopic"
    private val subLabel = "RefMigSub"
    private val noteLabel = "RefMigNote"
    private val labels = listOf(topicLabel, subLabel, noteLabel)

    private fun newManager() = IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)

    private fun assumeDatabaseIsFree() {
        val busy = try {
            newManager().use { db -> labels.any { db.loadNodes(it, 1) { n -> n }.isNotEmpty() } }
        } catch (e: Exception) {
            null
        }
        assumeTrue(busy != null, "Neo4j injoignable : test ignoré")
        assumeTrue(busy == false, "La base contient déjà des nœuds $labels : test ignoré")
    }

    private fun reference(owner: INodeController, name: String, containment: Boolean, lower: Int, target: INodeController) =
        owner.createChild("eReferences", "EReference").also {
            it.putProperty("name", name)
            it.putProperty("containment", containment)
            it.putProperty("lowerBound", lower)
            it.putProperty("upperBound", -1)
            it.createOutRef("eReferenceType", target)
        }

    /** Les identifiants dont les tests ont besoin. */
    private class Ids(val pkg: Long, val topicClass: Long, val links: Long, val children: Long, val a: Long, val b: Long)

    private val approve = Decider { _, _ -> Decision(Choice.APPLY) }

    /**
     * Métamodèle : Topic (références links non containment, children containment vers Sub), Sub hérite de Topic,
     * et si [withNote] Note avec la référence obligatoire about (1..*) vers Sub.
     * Modèle : a (Topic) -children-> b (Sub) ; a -links-> b ; b -links-> a ; et si [withNote] n (Note) -about-> b.
     * [clash] ajoute une arête "related" depuis a. [change] modifie le métamodèle avec l'API ; ensuite on migre, puis
     * [check] reçoit le compte rendu, l'accès Cypher et une connexion neuve.
     */
    private fun scenario(
        withNote: Boolean = false, clash: Boolean = false, decider: Decider = approve,
        change: (IGraphManager, Ids) -> Unit, check: (List<String>, ModelGraph, IGraphManager) -> Unit
    ) {
        assumeDatabaseIsFree()
        val setup = newManager()
        val pkg = setup.createNode("EPackage")
        pkg.putProperty("name", "refMigTest")
        val topicClass = pkg.createChild("eClassifiers", "EClass").also { it.putProperty("name", topicLabel) }
        val subClass = pkg.createChild("eClassifiers", "EClass").also { it.putProperty("name", subLabel) }
        subClass.createOutRef("eSuperTypes", topicClass)
        val links = reference(topicClass, "links", false, 0, topicClass)
        val children = reference(topicClass, "children", true, 0, subClass)

        val a = setup.createNode(topicLabel)
        val b = a.createChild("children", subLabel)
        a.createOutRef("links", b)
        b.createOutRef("links", a)
        if (clash) a.createOutRef("related", b)
        var noteId: Long? = null
        if (withNote) {
            val noteClass = pkg.createChild("eClassifiers", "EClass").also { it.putProperty("name", noteLabel) }
            reference(noteClass, "about", false, 1, subClass)
            val n = setup.createNode(noteLabel)
            n.createOutRef("about", b)
            setup.saveChanges()
            noteId = n._id
        }
        setup.saveChanges()
        val ids = Ids(pkg._id, topicClass._id, links._id, children._id, a._id, b._id)
        setup.close()

        try {
            val metamodel = Metamodel({ newManager() }, ids.pkg)
            val before = metamodel.snapshot()
            newManager().use { mm ->
                change(mm, ids)
                mm.saveChanges()
            }
            val after = metamodel.snapshot()

            val report = newManager().use { model -> ModelMigration(model, decider).migrate(before, after) }
            ModelGraph.fromCredentials().use { graph -> newManager().use { fresh -> check(report, graph, fresh) } }
        } finally {
            newManager().use { cleaner ->
                // les nœuds du modèle (un nœud déjà supprimé par la migration fait échouer le chargement : on ignore)
                for ((id, label) in listOfNotNull(ids.a to topicLabel, noteId?.let { it to noteLabel })) {
                    try { cleaner.loadNode(id, label).remove() } catch (e: Exception) { /* déjà supprimé */ }
                }
                cleaner.loadNode(ids.pkg, "EPackage").remove()      // cascade : tout le métamodèle
                cleaner.saveChanges()
            }
        }
    }

    private fun renameReference(refId: Long, to: String): (IGraphManager, Ids) -> Unit = { mm, _ ->
        mm.loadNode(refId, "EReference").putProperty("name", to)
    }

    private fun deleteReference(pick: (Ids) -> Long): (IGraphManager, Ids) -> Unit = { mm, ids ->
        mm.loadNode(ids.topicClass, "EClass").removeChild("eReferences", mm.loadNode(pick(ids), "EReference"))
    }

    // ------------------------------------------------ phase 1 : renommer
    // Référence non containment : renommée avec l'API (removeOutRef + createOutRef).
    @Test
    fun renamedReferenceKeepsItsLinks() = scenario(
        change = { mm, ids -> renameReference(ids.links, "related")(mm, ids) }
    ) { report, graph, _ ->
        assertTrue(report.any { it.startsWith("DONE") }, report.toString())
        assertEquals(0, graph.countEdges("links", labels))
        assertEquals(2, graph.countEdges("related", labels))   // a -> b depuis Topic, b -> a depuis Sub (hérité)
        assertEquals(1, graph.countEdges("children", labels))  // les autres références ne sont pas touchées
    }

    // Référence containment : renommée en Cypher. Le containment doit être conservé : supprimer a supprime encore b.
    @Test
    fun renamedContainmentReferenceStillDeletesItsChildren() = scenario(
        change = { mm, ids -> renameReference(ids.children, "kids")(mm, ids) }
    ) { report, graph, fresh ->
        assertTrue(report.any { it.startsWith("DONE") }, report.toString())
        assertEquals(0, graph.countEdges("children", labels))
        assertEquals(1, graph.countEdges("kids", labels))
        fresh.loadNode(topicNodeId(fresh), topicLabel).remove()
        fresh.saveChanges()
        assertEquals(0, fresh.loadNodes(subLabel, 10) { it }.size)
    }

    private fun topicNodeId(db: IGraphManager) = db.loadNodes(topicLabel, 1) { it._id }.single()

    @Test
    fun renameIsRejectedWhenTheNewNameIsAlreadyUsed() = scenario(
        clash = true, change = { mm, ids -> renameReference(ids.links, "related")(mm, ids) }
    ) { report, graph, _ ->
        assertTrue(report.any { it.startsWith("REJECTED") }, report.toString())
        assertEquals(2, graph.countEdges("links", labels))     // rien n'a bougé
        assertEquals(1, graph.countEdges("related", labels))
    }

    // ------------------------------------------------ phase 2 : supprimer
    // Référence non containment : on demande, puis on supprime les liens ; les objets restent.
    @Test
    fun deletedReferenceRemovesItsLinksButNotTheObjects() {
        var question = ""
        scenario(
            change = deleteReference { it.links },
            decider = { _, assessment -> question = assessment.reason; Decision(Choice.APPLY) }
        ) { report, graph, fresh ->
            assertTrue(question.contains("2 link(s)"), question)
            assertTrue(report.any { it.startsWith("DONE") }, report.toString())
            assertEquals(0, graph.countEdges("links", labels))
            assertEquals(1, graph.countEdges("children", labels))
            assertEquals(1, fresh.loadNodes(subLabel, 10) { it }.size)
        }
    }

    // Si l'utilisateur refuse, rien ne change.
    @Test
    fun refusedDeletionChangesNothing() = scenario(
        change = deleteReference { it.links }, decider = { _, _ -> Decision(Choice.REJECT) }
    ) { report, graph, _ ->
        assertTrue(report.any { it.startsWith("REJECTED") }, report.toString())
        assertEquals(2, graph.countEdges("links", labels))
    }

    // Référence containment : la question annonce les nœuds supprimés ; ils le sont avec leur contenu.
    @Test
    fun deletedContainmentReferenceDeletesTheContainedNodes() {
        var question = ""
        scenario(
            change = deleteReference { it.children },
            decider = { _, assessment -> question = assessment.reason; Decision(Choice.APPLY) }
        ) { report, graph, fresh ->
            assertTrue(question.contains("1 node(s)") && question.contains("1 $subLabel"), question)
            assertTrue(report.any { it.startsWith("DONE") }, report.toString())
            assertEquals(0, fresh.loadNodes(subLabel, 10) { it }.size)
            assertEquals(1, fresh.loadNodes(topicLabel, 10) { it }.size)
            assertEquals(0, graph.countEdges("links", labels))  // les liens de/vers le nœud supprimé ont disparu avec lui
        }
    }

    // Une référence obligatoire ailleurs (Note.about, 1..*) pointe vers le nœud qui serait supprimé : refus sans question.
    @Test
    fun deletionIsRejectedWhenItBreaksAMandatoryReference() = scenario(
        withNote = true, change = deleteReference { it.children },
        decider = { _, _ -> error("the user must not be asked: the deletion is refused") }
    ) { report, _, fresh ->
        assertTrue(report.any { it.startsWith("REJECTED") && it.contains("about") }, report.toString())
        assertEquals(1, fresh.loadNodes(subLabel, 10) { it }.size)  // rien n'a été supprimé
    }
}
