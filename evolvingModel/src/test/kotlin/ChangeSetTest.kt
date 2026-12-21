import geodes.sms.nmf.evolution.pipeline.AttributeSnap
import geodes.sms.nmf.evolution.pipeline.Change
import geodes.sms.nmf.evolution.pipeline.ChangeKind
import geodes.sms.nmf.evolution.pipeline.ChangeSet
import geodes.sms.nmf.evolution.pipeline.ClassSnap
import geodes.sms.nmf.evolution.pipeline.MetamodelSnapshot
import geodes.sms.nmf.evolution.pipeline.ReferenceSnap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Refuser des changements : le métamodèle obtenu et les changements entraînés. Sans base de données. */
internal class ChangeSetTest {
    private val topic = ClassSnap(1, "Topic", emptySet())
    private val person = ClassSnap(2, "Person", emptySet())
    private val name = AttributeSnap(10, "name", 2, "EString", 0)
    private val author = ReferenceSnap(20, "author", 1, 2, false, 0, 1)

    private fun snapshot(classes: List<ClassSnap>, attributes: List<AttributeSnap> = emptyList(), references: List<ReferenceSnap> = emptyList()) =
        MetamodelSnapshot(classes.associateBy { it.id }, attributes.associateBy { it.id }, references.associateBy { it.id })

    private fun refuse(set: ChangeSet, vararg changes: Change): Pair<MetamodelSnapshot, Set<Change>> {
        val refused = changes.associateWith { "refused" }.toMutableMap()
        return set.closeOver(refused) to refused.keys
    }

    private val before = snapshot(listOf(topic, person), listOf(name), listOf(author))

    @Test
    fun keepingTheReferenceKeepsItsTargetClassWithItsAttributes() {
        val set = ChangeSet(before, snapshot(listOf(topic)))
        val (target, refused) = refuse(set, Change(ChangeKind.DELETE, 20))
        assertEquals(setOf(Change(ChangeKind.DELETE, 20), Change(ChangeKind.DELETE, 2)), refused)
        assertEquals(before.describe(), target.describe())
    }

    @Test
    fun refusingAClassDeletionKeepsTheDeletionOfTheReference() {
        val set = ChangeSet(before, snapshot(listOf(topic)))
        val (target, refused) = refuse(set, Change(ChangeKind.DELETE, 2))
        assertEquals(setOf(Change(ChangeKind.DELETE, 2)), refused)
        assertEquals(snapshot(listOf(topic, person), listOf(name)).describe(), target.describe())
    }

    @Test
    fun deletingOnlyTheClassIsRefusedBecauseTheReferenceWouldLoseItsTarget() {
        val set = ChangeSet(before, snapshot(listOf(topic), references = listOf(author.copy(target = null))))
        val (target, refused) = refuse(set)
        assertEquals(setOf(Change(ChangeKind.DELETE, 2)), refused)
        assertEquals(before.describe(), target.describe())
    }

    @Test
    fun aNewClassRefusedTakesWhatUsesIt() {
        val start = snapshot(listOf(topic))
        val set = ChangeSet(start, snapshot(listOf(topic, person), listOf(name), listOf(author)))
        val (target, refused) = refuse(set, Change(ChangeKind.CREATE, 2))
        assertEquals(set.changes, refused)
        assertEquals(start.describe(), target.describe())
    }

    @Test
    fun aSuperClassCannotBeDeletedWhileASubClassStays() {
        val sub = ClassSnap(3, "SubTopic", setOf(1))
        val start = snapshot(listOf(topic, sub))
        val set = ChangeSet(start, snapshot(listOf(sub.copy(superTypes = emptySet()))))
        val (target, refused) = refuse(set, Change(ChangeKind.SUPERTYPES, 3))
        assertEquals(setOf(Change(ChangeKind.SUPERTYPES, 3), Change(ChangeKind.DELETE, 1)), refused)
        assertEquals(start.describe(), target.describe())
    }

    @Test
    fun independentChangesStayWhenAnotherIsRefused() {
        val after = snapshot(listOf(topic.copy(name = "Subject"), person), listOf(name), listOf(author.copy(name = "writer", upperBound = 3)))
        val (target, refused) = refuse(ChangeSet(before, after), Change(ChangeKind.UPPER, 20))
        assertEquals(setOf(Change(ChangeKind.UPPER, 20)), refused)
        assertEquals(snapshot(listOf(topic.copy(name = "Subject"), person), listOf(name), listOf(author.copy(name = "writer"))).describe(), target.describe())
    }
}
