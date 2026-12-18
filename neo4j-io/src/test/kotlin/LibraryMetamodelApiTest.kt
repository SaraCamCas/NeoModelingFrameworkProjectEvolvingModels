import geodes.sms.neo4j.io.type.AsBoolean
import geodes.sms.neo4j.io.type.AsInt
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.neo4j.io.type.ChangeType
import geodes.sms.neo4j.io.type.Target
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Vérifie que le métamodèle Library du diagramme, construit avec l'API NMF (voir LibraryMetamodel.kt),
 * est bien stocké dans Neo4j : on le RELIT depuis la base (connexion neuve, sans cache) et on le compare au diagramme.
 * Nécessite Neo4j + APOC.
 */
internal class LibraryMetamodelApiTest : Neo4jLogTestBase() {

    private class Named(val id: Long, val name: String)

    /** Relit tout le métamodèle depuis la base et le décrit en lignes simples (triées). */
    private fun readStructure(pkgId: Long): List<String> {
        val lines = mutableListOf<String>()

        val classes = readFromDb { gm ->
            gm.loadNode(pkgId, "EPackage").loadOutConnectedNodes("eClassifiers", "EClass", 100)
                .map { Named(it._id, it.getProperty("name", AsString)!!) }
        }

        for (cls in classes) {
            lines.add("class ${cls.name}")

            readFromDb { gm ->
                val node = gm.loadNode(cls.id, "EClass")
                for (attribute in node.loadOutConnectedNodes("eAttributes", "EAttribute", 100)) {
                    val name = attribute.getProperty("name", AsString)
                    val type = attribute.getProperty("eType", AsString)
                    lines.add("attribute ${cls.name}.$name : $type")
                }
                for (superType in node.loadOutConnectedNodes("eSuperTypes", "EClass", 10)) {
                    lines.add("supertype ${cls.name} -> ${superType.getProperty("name", AsString)}")
                }
            }

            val references = readFromDb { gm ->
                gm.loadNode(cls.id, "EClass").loadOutConnectedNodes("eReferences", "EReference", 100)
                    .map { Named(it._id, it.getProperty("name", AsString)!!) }
            }
            for (reference in references) {
                readFromDb { gm ->
                    val node = gm.loadNode(reference.id, "EReference")
                    val lower = node.getProperty("lowerBound", AsInt)
                    val upper = node.getProperty("upperBound", AsInt)
                    val containment = node.getProperty("containment", AsBoolean)
                    val target = node.loadOutConnectedNodes("eReferenceType", "EClass", 10)
                        .map { it.getProperty("name", AsString) }.single()
                    lines.add("reference ${cls.name}.${reference.name} [$lower..$upper] containment=$containment -> $target")
                    for (opposite in node.loadOutConnectedNodes("eOpposite", "EReference", 10)) {
                        lines.add("opposite ${cls.name}.${reference.name} <-> ${opposite.getProperty("name", AsString)}")
                    }
                }
            }
        }
        return lines.sorted()
    }

    // Le métamodèle relu depuis la base contient exactement ce que montre le diagramme : 6 classes, leurs attributs, les 4 références
    // (avec bornes, contenance et cible), l'association bidirectionnelle (eOpposite) et l'héritage de Book et Magazine.
    @Test
    fun libraryMetamodelBuiltWithTheApiMatchesTheDiagram() {
        val lib = buildReportLibrary()

        val expected = listOf(
            "class Library", "class Bookshelf", "class LibraryContent", "class Book", "class Magazine", "class Author",

            "attribute Library.name : EString", "attribute Library.address : EString",
            "attribute Bookshelf.category : EString",
            "attribute LibraryContent.title : EString", "attribute LibraryContent.year : EString",
            "attribute Author.name : EString",

            "supertype Book -> LibraryContent", "supertype Magazine -> LibraryContent",

            "reference Library.shelves [0..-1] containment=false -> Bookshelf",
            "reference Bookshelf.contents [0..-1] containment=true -> LibraryContent",
            "reference LibraryContent.authors [1..-1] containment=false -> Author",
            "reference Author.works [0..-1] containment=false -> LibraryContent",

            "opposite LibraryContent.authors <-> works", "opposite Author.works <-> authors"
        ).sorted()

        assertEquals(expected, readStructure(lib.pkg._id))
    }

    // Le commit de construction produit un journal complet : 17 nœuds, 16 contenances, 8 références, puis la fin de lot.
    @Test
    fun constructionCommitIsFullyLogged() {
        buildReportLibrary()

        val creation = batch(1)
        assertEquals(17, creation.of(ChangeType.CREATE, Target.NODE).size) // 1 paquetage + 6 classes + 6 attributs + 4 références
        assertEquals(16, creation.of(ChangeType.CREATE, Target.CONTAINMENT).size) // chaque élément dans son parent
        assertEquals(8, creation.of(ChangeType.CREATE, Target.REFERENCE).size) // 2 eSuperTypes + 4 eReferenceType + 2 eOpposite
        assertEquals(42, creation.size) // + COMMIT
    }
}
