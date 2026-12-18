import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp
import geodes.sms.nmf.evolution.pipeline.AttributeSnap
import geodes.sms.nmf.evolution.pipeline.Change
import geodes.sms.nmf.evolution.pipeline.ChangeKind
import geodes.sms.nmf.evolution.pipeline.ChangeSet
import geodes.sms.nmf.evolution.pipeline.ClassSnap
import geodes.sms.nmf.evolution.pipeline.MetamodelSnapshot
import geodes.sms.nmf.evolution.pipeline.PlanFile
import geodes.sms.nmf.evolution.pipeline.ReferenceSnap
import geodes.sms.nmf.evolution.pipeline.Step
import geodes.sms.nmf.evolution.pipeline.Diff
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Sans base de données : les snapshots sont écrits à la main (identifiants fixes, comme ceux de Neo4j). */
internal class SnapshotDiffTest {

    private fun snapshot(
        classes: List<ClassSnap>, attributes: List<AttributeSnap> = emptyList(), references: List<ReferenceSnap> = emptyList()
    ) = MetamodelSnapshot(classes.associateBy { it.id }, attributes.associateBy { it.id }, references.associateBy { it.id })

    // MindMap simplifié : Topic (1) a trois sous-classes ; Marker (5) a deux attributs.
    private val topic = ClassSnap(1, "Topic", emptySet())
    private val central = ClassSnap(2, "CentralTopic", setOf(1))
    private val main = ClassSnap(3, "MainTopic", setOf(1))
    private val sub = ClassSnap(4, "SubTopic", setOf(1))
    private val marker = ClassSnap(5, "Marker", emptySet())
    private val topicName = AttributeSnap(10, "name", 1, "EString", 0)
    private val testNumber = AttributeSnap(11, "testNumber", 1, "EString", 0)
    private val markerName = AttributeSnap(12, "name", 5, "EString", 0)
    private val markerCode = AttributeSnap(13, "code", 5, "EString", 0)

    private val before = snapshot(
        listOf(topic, central, main, sub, marker), listOf(topicName, testNumber, markerName, markerCode)
    )

    private fun elements(steps: List<Step>) = steps.mapNotNull { it.element }

    @Test
    fun nothingChangedGivesNoStep() {
        assertTrue(Diff.between(before, before).isEmpty())
    }

    // Même identifiant + nom différent = renommage. Les instances des sous-classes sont aussi touchées,
    // avec le NOUVEAU nom de la classe renommée (les classes sont migrées en premier).
    @Test
    fun renamesAreDetectedWithSubclassLabels() {
        val after = snapshot(
            listOf(topic, central, main.copy(name = "Branch"), sub, marker),
            listOf(topicName.copy(name = "label"), testNumber, markerName, markerCode)
        )
        val steps = Diff.between(before, after)
        assertEquals(ClassElem(RenameOp("Branch"), "MainTopic"), steps.first().element)
        val attributeStep = steps.single { it.element == AttributeElem(RenameOp("label"), "name", "Topic") }
        assertEquals(listOf("Topic", "CentralTopic", "Branch", "SubTopic"), attributeStep.labels)
        assertEquals(2, steps.size)
    }

    // Marker.name supprimé et Marker.code renommé en name : les deux étapes existent, la suppression vient avant.
    @Test
    fun deletedAttributeAndRenameThatTakesItsName() {
        val after = snapshot(
            listOf(topic, central, main, sub, marker),
            listOf(topicName, testNumber, markerCode.copy(name = "name"))
        )
        val steps = elements(Diff.between(before, after))
        assertEquals(listOf(AttributeElem(DeleteOp, "name", "Marker"), AttributeElem(RenameOp("name"), "code", "Marker")), steps)
    }

    @Test
    fun typeChangeAndMandatoryAttributeCreation() {
        val after = snapshot(
            listOf(topic, central, main, sub, marker),
            listOf(topicName, testNumber.copy(type = "EInt"), markerName, markerCode, AttributeSnap(20, "priority", 1, "EInt", 1))
        )
        val steps = elements(Diff.between(before, after))
        assertTrue(AttributeElem(UpdateOp(geodes.sms.nmf.evolution.dsl2.Property.E_TYPE, "EString", "EInt"), "testNumber", "Topic") in steps)
        assertTrue(AttributeElem(CreateOp("EInt", 1), "priority", "Topic") in steps)
    }

    // Supprimer une classe : ses attributs partent avec elle, on ne les migre pas séparément.
    @Test
    fun deletedClassDoesNotDeleteItsAttributesSeparately() {
        val after = snapshot(listOf(topic, central, main, sub), listOf(topicName, testNumber))
        assertEquals(listOf(ClassElem(DeleteOp, "Marker")), elements(Diff.between(before, after)))
    }

    // Une référence ajoutée donne une étape de création qui porte son contexte (cible, bornes, containment).
    @Test
    fun addedReferenceGivesACreateStepWithItsContext() {
        val after = snapshot(
            before.classes.values.toList(), before.attributes.values.toList(),
            listOf(ReferenceSnap(30, "links", 1, 2, true, 1, -1))
        )
        val step = Diff.between(before, after).single()
        val element = step.element as ReferenceElem
        assertEquals("links", element.name)
        assertEquals(CreateOp(before.classes.getValue(2).name, 1, -1, true, null), element.op)
        assertEquals(1, step.ref!!.lowerBound)
        assertTrue(step.ref!!.containment)
    }

    // Une référence dont la cible a disparu (classe supprimée sans la référence) est signalée par la validation, jamais ignorée.
    @Test
    fun referenceWithoutTargetIsReportedAsInvalid() {
        val after = snapshot(
            before.classes.values.toList(), before.attributes.values.toList(),
            listOf(ReferenceSnap(30, "links", 1, null, false, 0, -1))
        )
        val step = Diff.between(before, after).single()
        assertNull(step.element)
        assertTrue(step.note.contains("links"))
    }

    // Les snapshots peuvent être écrits puis relus (migration dans une autre session).
    @Test
    fun snapshotFileRoundTrip() {
        val withRef = snapshot(
            before.classes.values.toList(), before.attributes.values.toList(),
            listOf(ReferenceSnap(30, "links", 1, 2, true, 0, -1))
        )
        val file = File.createTempFile("snapshot", ".txt").also { it.deleteOnExit() }
        withRef.save(file)
        assertEquals(withRef, MetamodelSnapshot.load(file))
    }

    // Les étapes écrites dans un fichier de modification se relisent identiques.
    @Test
    fun planFileRoundTrip() {
        val after = snapshot(
            listOf(topic, central, main.copy(name = "Branch"), sub, marker),
            listOf(topicName.copy(name = "label"), testNumber.copy(type = "EInt"), markerName, markerCode)
        )
        val steps = Diff.between(before, after)
        val file = File.createTempFile("plan", ".txt").also { it.deleteOnExit() }
        PlanFile.write(steps, file)
        assertEquals(steps, PlanFile.read(file))
    }

    @Test
    fun `abstract est une modification que l'on peut refuser`() {
        val before = MetamodelSnapshot(mapOf(1L to ClassSnap(1, "Vehicle", emptySet())), emptyMap(), emptyMap())
        val after = MetamodelSnapshot(mapOf(1L to ClassSnap(1, "Vehicle", emptySet(), abstract = true)), emptyMap(), emptyMap())
        val set = ChangeSet(before, after)
        val change = Change(ChangeKind.ABSTRACT, 1)

        assertEquals(setOf(change), set.changes)
        assertEquals(listOf(change), Diff.between(before, after).map { it.change })
        assertEquals(before, set.without(setOf(change)))
    }
}
