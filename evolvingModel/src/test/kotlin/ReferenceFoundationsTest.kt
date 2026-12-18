import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.Property
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.UpdateOp
import geodes.sms.nmf.evolution.pipeline.ClassSnap
import geodes.sms.nmf.evolution.pipeline.MandatoryRef
import geodes.sms.nmf.evolution.pipeline.MetamodelSnapshot
import geodes.sms.nmf.evolution.pipeline.PlanFile
import geodes.sms.nmf.evolution.pipeline.RefContext
import geodes.sms.nmf.evolution.pipeline.ReferenceSnap
import geodes.sms.nmf.evolution.pipeline.Step
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

/** Phase 0 du plan des références : snapshot avec opposée et aller-retour du fichier de modification. Sans base de données. */
internal class ReferenceFoundationsTest {

    // LibraryContent (1) <-> Author (2), deux références opposées ; Book (3) hérite de LibraryContent.
    private val content = ClassSnap(1, "LibraryContent", emptySet())
    private val author = ClassSnap(2, "Author", emptySet())
    private val book = ClassSnap(3, "Book", setOf(1))
    private val authors = ReferenceSnap(10, "authors", 1, 2, false, 1, -1, opposite = 11)
    private val works = ReferenceSnap(11, "works", 2, 1, false, 0, -1, opposite = 10)

    private fun snapshot(vararg refs: ReferenceSnap) = MetamodelSnapshot(
        listOf(content, author, book).associateBy { it.id }, emptyMap(), refs.associateBy { it.id })

    @Test
    fun snapshotFileKeepsTheOpposite() {
        val s = snapshot(authors, works)
        val file = File.createTempFile("snapshot", ".txt").also { it.deleteOnExit() }
        s.save(file)
        assertEquals(s, MetamodelSnapshot.load(file))
        assertEquals(11L, MetamodelSnapshot.load(file).references.getValue(10).opposite)
    }

    @Test
    fun oldSnapshotLineWithoutOppositeIsStillReadable() {
        val file = File.createTempFile("snapshot", ".txt").also { it.deleteOnExit() }
        file.writeText("C|1|A|\nC|2|B|\nR|10|r|1|2|false|0|-1\n")
        assertNull(MetamodelSnapshot.load(file).references.getValue(10).opposite)
    }

    @Test
    fun superClassesAreFound() {
        assertEquals(listOf(3L, 1L), snapshot().withSuperClasses(3))
    }

    @Test
    fun planFileKeepsReferenceStepsAndContext() {
        val ctx = RefContext(
            targetLabels = listOf("Author", "Editor"), containment = true, oppositeName = "works",
            oppositeLabels = listOf("Author"), oppositeLowerBound = 0, oppositeUpperBound = -1,
            targetAttributes = listOf("name" to "EString", "age" to null),
            mandatoryRefs = listOf(MandatoryRef("owner", listOf("Topic", "SubTopic"), 1), MandatoryRef("centralTopic", listOf("MindMap"), 2))
        )
        val steps = listOf(
            Step(ReferenceElem(CreateOp("Author", 1, -1, true, "works"), "authors", "LibraryContent"),
                listOf("LibraryContent", "Book"), ref = ctx),
            Step(ReferenceElem(UpdateOp(Property.UPPER_BOUND, "-1", "1"), "authors", "LibraryContent"),
                listOf("LibraryContent", "Book"), ref = RefContext()),
            Step(null, note = "invalid metamodel: something")
        )
        val file = File.createTempFile("plan", ".txt").also { it.deleteOnExit() }
        PlanFile.write(steps, file)
        assertEquals(steps, PlanFile.read(file))
    }
}
