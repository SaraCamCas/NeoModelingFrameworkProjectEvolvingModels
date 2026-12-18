import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.Property
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp
import geodes.sms.nmf.evolution.pipeline.AttributeSnap
import geodes.sms.nmf.evolution.pipeline.ClassSnap
import geodes.sms.nmf.evolution.pipeline.MetamodelSnapshot
import geodes.sms.nmf.evolution.pipeline.PlanFile
import geodes.sms.nmf.evolution.pipeline.ReferenceSnap
import geodes.sms.nmf.evolution.pipeline.Diff
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Phases 3 à 8 : ce que Diff.between() produit pour la création, les bornes, la cible, le containment, l'opposée et la suppression
 * de classe. Sans base de données (les verdicts, eux, sont vérifiés dans RefLabTest).
 * Topic (1) a deux sous-classes SubTopic (2) et MainTopic (3) ; Person (4) est une classe à part.
 */
internal class ReferenceDiffTest {
    private val topic = ClassSnap(1, "Topic", emptySet())
    private val sub = ClassSnap(2, "SubTopic", setOf(1))
    private val main = ClassSnap(3, "MainTopic", setOf(1))
    private val person = ClassSnap(4, "Person", emptySet())
    private val classes = listOf(topic, sub, main, person)

    private fun snapshot(vararg refs: ReferenceSnap, cls: List<ClassSnap> = classes, attrs: List<AttributeSnap> = emptyList()) =
        MetamodelSnapshot(cls.associateBy { it.id }, attrs.associateBy { it.id }, refs.associateBy { it.id })

    private val link = ReferenceSnap(10, "link", 2, 2, false, 0, 1)
    private fun updates(before: ReferenceSnap, after: ReferenceSnap) =
        Diff.between(snapshot(before), snapshot(after)).map { (it.element as ReferenceElem).op }

    @Test
    fun createdReferenceCarriesTargetBoundsAndTargetAttributes() {
        val nameAttr = AttributeSnap(20, "name", 4, "EString", 1)
        val owner = ReferenceSnap(11, "owner", 3, 4, false, 1, 1)
        val step = Diff.between(snapshot(cls = classes, attrs = listOf(nameAttr)), snapshot(owner, attrs = listOf(nameAttr))).single()
        assertEquals(ReferenceElem(CreateOp("Person", 1, 1, false, null), "owner", "MainTopic"), step.element)
        assertEquals(listOf("MainTopic"), step.labels)
        assertEquals(listOf("Person"), step.ref!!.targetLabels)
        assertEquals(listOf("name" to "EString"), step.ref!!.targetAttributes)
        assertEquals(listOf("owner"), step.ref!!.mandatoryRefs.map { it.name })
    }

    @Test
    fun createdReferenceWithoutTargetGivesOnlyTheValidationNote() {
        val step = Diff.between(snapshot(), snapshot(ReferenceSnap(11, "owner", 3, null, false, 1, 1))).single()
        assertNull(step.element)
    }

    @Test
    fun createdReferenceWithAnOppositeNamesIt() {
        val a = ReferenceSnap(11, "owner", 3, 4, false, 0, 1, opposite = 12)
        val b = ReferenceSnap(12, "maps", 4, 3, false, 0, -1, opposite = 11)
        val steps = Diff.between(snapshot(), snapshot(a, b))
        val create = steps.map { it.element as ReferenceElem }.first { it.name == "owner" }
        assertEquals("maps", (create.op as CreateOp).opposite)
        assertEquals("maps", steps.first { (it.element as ReferenceElem).name == "owner" }.ref!!.oppositeName)
    }

    @Test
    fun oneStepPerChangedPropertyInAFixedOrder() {
        val changed = link.copy(target = 1, upperBound = 3, lowerBound = 1, containment = true)
        assertEquals(
            listOf(
                UpdateOp(Property.TARGET, "SubTopic", "Topic"), UpdateOp(Property.UPPER_BOUND, "1", "3"),
                UpdateOp(Property.LOWER_BOUND, "0", "1"), UpdateOp(Property.CONTAINMENT, "false", "true")
            ),
            updates(link, changed)
        )
    }

    // Chaque étape porte l'état de la référence APRÈS elle : la borne haute est déjà relâchée quand la borne basse est examinée.
    @Test
    fun eachStepCarriesTheStateAfterItself() {
        val steps = Diff.between(snapshot(link), snapshot(link.copy(upperBound = 3, lowerBound = 2)))
        assertEquals(listOf(3, 3), steps.map { it.ref!!.upperBound })
        assertEquals(listOf(0, 2), steps.map { it.ref!!.lowerBound })
    }

    @Test
    fun renameThenUpdateUseTheNewName() {
        val steps = Diff.between(snapshot(link), snapshot(link.copy(name = "related", lowerBound = 1)))
        assertEquals(listOf("link", "related"), steps.map { (it.element as ReferenceElem).name })
    }

    @Test
    fun oppositeChangeNamesBothReferences() {
        val b = ReferenceSnap(12, "back", 2, 2, false, 0, -1)
        val steps = Diff.between(snapshot(link, b), snapshot(link.copy(opposite = 12), b.copy(opposite = 10)))
        assertEquals(2, steps.size)
        val first = steps.first { (it.element as ReferenceElem).name == "link" }
        assertEquals(UpdateOp(Property.OPPOSITE, null, "back"), (first.element as ReferenceElem).op)
        assertEquals("back", first.ref!!.oppositeName)
    }

    @Test
    fun removedOppositeGivesAStepWithoutOppositeName() {
        val b = ReferenceSnap(12, "back", 2, 2, false, 0, -1, opposite = 10)
        val step = Diff.between(snapshot(link.copy(opposite = 12), b), snapshot(link, b.copy(opposite = null))).first { (it.element as ReferenceElem).name == "link" }
        assertEquals(UpdateOp(Property.OPPOSITE, "back", null), (step.element as ReferenceElem).op)
        assertNull(step.ref!!.oppositeName)
    }

    // La suppression d'une classe vient EN DERNIER : les références et les attributs sont déjà migrés.
    @Test
    fun classDeletionIsTheLastStep() {
        val mandatory = ReferenceSnap(11, "owner", 3, 1, false, 1, 1)
        val onTopic = link.copy(owner = 1) // déclarée sur Topic, pointe vers SubTopic : supprimée AVANT la classe
        val steps = Diff.between(snapshot(onTopic, mandatory), snapshot(mandatory.copy(target = 1), cls = listOf(topic, main, person)))
        val elements = steps.map { it.element }
        assertEquals(ReferenceElem(DeleteOp, "link", "Topic"), elements.first())
        assertEquals(ClassElem(DeleteOp, "SubTopic"), elements.last())
        assertEquals(listOf("SubTopic"), steps.last().labels)
        assertEquals(listOf("owner"), steps.last().ref!!.mandatoryRefs.map { it.name })
    }

    @Test
    fun referenceStillPointingToADeletedClassIsReported() {
        val toSub = ReferenceSnap(11, "owner", 3, null, false, 0, 1) // NeoMF a détaché eReferenceType avec la classe
        val steps = Diff.between(snapshot(ReferenceSnap(11, "owner", 3, 2, false, 0, 1)), snapshot(toSub, cls = listOf(topic, main, person)))
        assertTrue(steps.any { it.element == null && it.note.contains("owner") }, steps.toString())
        assertTrue(steps.any { it.element == ClassElem(DeleteOp, "SubTopic") })
    }

    @Test
    fun everyKindOfStepSurvivesThePlanFile() {
        val before = snapshot(link, ReferenceSnap(12, "back", 2, 2, false, 0, -1), ReferenceSnap(13, "gone", 3, 1, true, 0, -1))
        val after = snapshot(
            link.copy(name = "related", target = 1, upperBound = 3, lowerBound = 1, containment = true, opposite = 12),
            ReferenceSnap(12, "back", 2, 2, false, 0, -1, opposite = 10), ReferenceSnap(14, "owner", 3, 4, false, 1, 1)
        )
        val steps = Diff.between(before, after)
        val file = File.createTempFile("plan", ".txt")
        try {
            PlanFile.write(steps, file)
            assertEquals(steps, PlanFile.read(file))
        } finally { file.delete() }
    }

    @Test
    fun attributeStepsStillComeBeforeReferenceCreations() {
        val attr = AttributeSnap(20, "name", 4, "EString", 1)
        val steps = Diff.between(snapshot(), snapshot(ReferenceSnap(11, "owner", 3, 4, false, 1, 1), attrs = listOf(attr)))
        assertEquals(listOf(AttributeElem::class, ReferenceElem::class), steps.map { it.element!!::class })
    }

    @Test
    fun renameStepIsStillFirstForARenamedClassAndReference() {
        val steps = Diff.between(snapshot(link), snapshot(link.copy(name = "related"), cls = listOf(topic, sub.copy(name = "Leaf"), main, person)))
        assertEquals(ClassElem(RenameOp("Leaf"), "SubTopic"), steps.first().element)
        assertEquals(ReferenceElem(RenameOp("related"), "link", "Leaf"), steps.last().element)
    }
}
