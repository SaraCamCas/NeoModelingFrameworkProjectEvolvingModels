import LibraryDatabase.Companion.apply
import LibraryDatabase.Companion.withDefault
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Passage à l'échelle : neuf versions successives sur une grande bibliothèque, chacune chronométrée et contrôlée.
 * Taille : variable d'environnement NMF_SCALE (nombre de livres, 200 par défaut). Résultat : evolvingModel/build/scale-N.md
 */
internal class ProductionScaleTest {

    @Test @DisplayName("S01 versions successives sur une grande bibliothèque")
    fun releasesAtScale() {
        val size = System.getenv("NMF_SCALE")?.toInt() ?: 200
        LibraryDatabase(size).use {
            val objects = scalar("MATCH (n) WHERE NOT (n:EPackage OR n:EClass OR n:EAttribute OR n:EReference) RETURN count(n)")
            val relations = scalar("MATCH (n)-[r]->() WHERE NOT (n:EPackage OR n:EClass OR n:EAttribute OR n:EReference) RETURN count(r)")
            val lines = mutableListOf("$size livres : $objects objets, $relations liens", "", "| Version | Secondes |", "|---|---|")

            fun measure(name: String, release: LibraryDatabase.() -> Run) {
                val start = System.nanoTime()
                val run = release()
                lines += "| $name | %.1f |".format((System.nanoTime() - start) / 1e9)
                assertTrue(run.result.committed && run.refused.isEmpty(), "$name\n${run.text}")
                assertConsistent()
            }

            measure("ajouter un attribut facultatif") { evolve { newAttr("Book", "isbn", "EString") } }
            measure("renommer une classe") { evolve { set("Book", "name", "Publication") } }
            measure("renommer un attribut") { evolve { set("Publication.title", "name", "heading") } }
            measure("attribut obligatoire avec défaut") {
                evolve(mapOf("attr:Publication.year" to withDefault("2000"))) { newAttr("Publication", "year", "EInt", 1) }
            }
            measure("changer un type") {
                evolve(mapOf("attr:Publication.pages" to withDefault("0"))) { set("Publication.pages", "eType", "EInt") }
            }
            measure("renommer un containment") { evolve { set("Publication.copies", "name", "exemplars") } }
            measure("renommer une référence simple") { evolve { set("Publication.writtenBy", "name", "authoredBy") } }
            measure("ajouter une opposée") {
                evolve { newRef("Author", "books", "Publication"); pair("Author.books", "Publication.authoredBy") }
            }
            measure("supprimer des objets contenus") {
                evolve(mapOf("ref:Library.members" to apply)) { deleteRef("Library.members"); deleteClass("Member") }
            }

            val report = lines.joinToString("\n")
            println(report)
            File("build/scale-$size.md").writeText(report)
        }
    }
}
