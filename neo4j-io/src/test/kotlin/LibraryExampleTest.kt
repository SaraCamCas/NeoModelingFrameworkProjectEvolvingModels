import geodes.sms.neo4j.io.type.AsString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

/**
 * EXEMPLE 1 du rapport : évolution du métamodèle Library.
 *
 *   lot 1 : construction du métamodèle avec l'API (voir LibraryMetamodel.kt)
 *   lot 2 : petite modification -> l'attribut LibraryContent.year passe de String à int
 *
 * Le journal est copié dans build/library-example/change-log.txt (à citer dans le rapport).
 * Nécessite Neo4j + APOC.
 */
internal class LibraryExampleTest : Neo4jLogTestBase() {

    // Construit la bibliothèque avec l'API, change le type de "year" de EString à EInt, et vérifie ce qui est écrit dans le journal.
    @Test
    fun libraryAttributeTypeEvolution() {
        // ===== lot 1 : construction (17 nœuds, 16 contenances, 8 références, fin de lot = 42 lignes)
        val lib = buildReportLibrary()
        assertEquals(42, batch(1).size)

        // ===== lot 2 : l'attribut year passe de String à int (c'est tout le code de la modification)
        lib.year.putProperty("eType", "EInt")
        graphManager.saveChanges()

        assertBatch(
            2,
            "UPDATE NODE EAttribute @year {eType: EString -> EInt}",
            "COMMIT BATCH"
        )

        val typeInDb = readFromDb { gm -> gm.loadNode(lib.year._id, "EAttribute").getProperty("eType", AsString) }
        assertEquals("EInt", typeInDb)

        val out = File("build/library-example/change-log.txt")
        out.parentFile?.mkdirs()
        logFile.copyTo(out, overwrite = true)
        println("Journal de l'exemple 1 copié dans: ${out.absolutePath}")
        println(logFile.readText())
    }
}
