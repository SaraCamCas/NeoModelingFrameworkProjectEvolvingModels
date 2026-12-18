import geodes.sms.nmf.evolution.pipeline.AttributeSnap
import geodes.sms.nmf.evolution.pipeline.ClassSnap
import geodes.sms.nmf.evolution.pipeline.MetamodelSnapshot
import geodes.sms.nmf.evolution.pipeline.MetamodelValidator
import geodes.sms.nmf.evolution.pipeline.ReferenceSnap
import geodes.sms.nmf.evolution.pipeline.Diff
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Sans base de données. Library simplifié : LibraryContent (1) <-> Author (2) sont deux références opposées ; Book (3) hérite de LibraryContent. */
internal class MetamodelValidatorTest {
    private val content = ClassSnap(1, "LibraryContent", emptySet())
    private val author = ClassSnap(2, "Author", emptySet())
    private val book = ClassSnap(3, "Book", setOf(1))
    private val authors = ReferenceSnap(10, "authors", 1, 2, false, 1, -1, opposite = 11)
    private val works = ReferenceSnap(11, "works", 2, 1, false, 0, -1, opposite = 10)

    private fun snapshot(
        refs: List<ReferenceSnap> = emptyList(), attrs: List<AttributeSnap> = emptyList(),
        classes: List<ClassSnap> = listOf(content, author, book)
    ) = MetamodelSnapshot(classes.associateBy { it.id }, attrs.associateBy { it.id }, refs.associateBy { it.id })

    private fun problems(s: MetamodelSnapshot) = MetamodelValidator(s).problems()

    // ---------------------------------------------------------------- classes
    @Test
    fun wellFormedMetamodelHasNoProblem() {
        assertTrue(problems(snapshot(listOf(authors, works), listOf(AttributeSnap(20, "title", 1, "EString", 0)))).isEmpty())
    }

    // Renommer une classe vers un nom déjà pris donnerait le même label à deux classes.
    @Test
    fun twoClassesWithTheSameNameAreReported() {
        val p = problems(snapshot(classes = listOf(content, author, book.copy(name = "Author"))))
        assertEquals(listOf("2 classes are named Author"), p)
    }

    @Test
    fun inheritanceCycleIsReported() {
        val p = problems(snapshot(classes = listOf(content.copy(superTypes = setOf(3)), author, book)))
        assertTrue(p.any { it == "class LibraryContent inherits from itself" }, p.toString())
        val self = problems(snapshot(classes = listOf(content.copy(superTypes = setOf(1)), author, book)))
        assertTrue(self.any { it == "class LibraryContent inherits from itself" }, self.toString())
    }

    // ---------------------------------------------------------------- attributs
    @Test
    fun negativeAttributeBoundIsReported() {
        val p = problems(snapshot(attrs = listOf(AttributeSnap(20, "title", 1, "EString", -1))))
        assertEquals(listOf("attribute LibraryContent.title has invalid lowerBound -1"), p)
    }

    // Book hérite de LibraryContent : le même nom d'attribut dans les deux classes est ambigu.
    @Test
    fun inheritedAttributeNameCollisionIsReported() {
        val p = problems(snapshot(attrs = listOf(AttributeSnap(20, "title", 1, "EString", 0), AttributeSnap(21, "title", 3, "EInt", 0))))
        assertEquals(listOf("class Book has 2 attributes named title (own or inherited)"), p)
    }

    @Test
    fun sameAttributeNameInUnrelatedClassesIsFine() {
        assertTrue(problems(snapshot(attrs = listOf(AttributeSnap(20, "name", 1, "EString", 0), AttributeSnap(21, "name", 2, "EString", 0)))).isEmpty())
    }

    // ---------------------------------------------------------------- références
    @Test
    fun referenceWithoutTargetIsReported() {
        assertEquals(listOf("reference LibraryContent.authors has no target class"),
            problems(snapshot(listOf(authors.copy(target = null, opposite = null)))))
    }

    @Test
    fun oppositeThatDoesNotPointBackIsReported() {
        val p = problems(snapshot(listOf(authors, works.copy(opposite = null))))
        assertTrue(p.any { it.contains("does not point back") }, p.toString())
    }

    @Test
    fun oppositeOfMissingReferenceIsReported() {
        val p = problems(snapshot(listOf(authors)))
        assertTrue(p.any { it.contains("opposite does not exist") }, p.toString())
    }

    @Test
    fun oppositesWithMismatchedClassesAreReported() {
        val p = problems(snapshot(listOf(authors.copy(target = 3), works)))
        assertTrue(p.any { it.contains("classes do not match") }, p.toString())
    }

    @Test
    fun twoContainmentOppositesAreReported() {
        val p = problems(snapshot(listOf(authors.copy(containment = true), works.copy(containment = true))))
        assertTrue(p.any { it.contains("both are containments") }, p.toString())
    }

    @Test
    fun invalidReferenceBoundsAreReported() {
        assertEquals(1, problems(snapshot(listOf(ReferenceSnap(12, "x", 1, 2, false, 2, 1)))).size)
        assertEquals(1, problems(snapshot(listOf(ReferenceSnap(12, "x", 1, 2, false, 0, 0)))).size)
        assertTrue(problems(snapshot(listOf(ReferenceSnap(12, "x", 1, 2, false, 2, -1)))).isEmpty())
    }

    @Test
    fun inheritedReferenceNameCollisionIsReported() {
        val p = problems(snapshot(listOf(ReferenceSnap(12, "x", 1, 2, false, 0, 1), ReferenceSnap(13, "x", 3, 2, false, 0, 1))))
        assertTrue(p.any { it.contains("class Book has 2 references named x") }, p.toString())
    }

    // ---------------------------------------------------------------- avec diff
    // diff ne signale que les problèmes nouveaux : un métamodèle déjà invalide avant ne bloque pas les autres changements.
    @Test
    fun diffReportsOnlyNewProblems() {
        val before = snapshot(listOf(authors, works))
        assertTrue(Diff.between(before, before).isEmpty())
        val broken = snapshot(listOf(authors, works.copy(opposite = null)))
        assertTrue(Diff.between(broken, broken).isEmpty())
        val steps = Diff.between(before, broken)
        assertTrue(steps.any { it.element == null && it.note.startsWith("invalid metamodel") }, steps.toString())
    }
}
