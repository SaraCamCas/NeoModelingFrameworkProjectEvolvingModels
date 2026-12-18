import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import geodes.sms.neo4j.io.type.ChangeType
import geodes.sms.neo4j.io.type.Target
import java.io.File

/**
 * EXEMPLE 2 du rapport : suppression en cascade dans le MÊME métamodèle Library (voir LibraryMetamodel.kt), avec des pauses
 * pour les captures Neo4j.
 *
 *   étape 1 : construction du métamodèle avec l'API              -> pause : capture "avant" dans Neo4j Browser
 *   étape 2 : suppression de la classe Bookshelf avec l'API       -> pause : capture "après" dans Neo4j Browser
 *   fin     : la base est nettoyée automatiquement
 *
 * Ce test est DÉSACTIVÉ par défaut (il attend des fichiers-signaux). Il ne tourne que si la variable d'environnement
 * NMF_DEMO=1 est définie. Avec NMF_DEMO_NOPAUSE=1 il ne s'arrête jamais (utile pour vérifier qu'il passe).
 * Le journal est copié dans build/cascade-library/change-log.txt.
 */
@EnabledIfEnvironmentVariable(named = "NMF_DEMO", matches = "1")
internal class CascadeLibraryDemoTest : Neo4jLogTestBase() {

    private val demoDir = File("build/cascade-library")

    /** Attend que tu crées le fichier-signal (ou 20 minutes), pour te laisser le temps de faire ta capture. */
    private fun pause(signalName: String, message: String) {
        println()
        println(">>> $message")
        if (System.getenv("NMF_DEMO_NOPAUSE") == "1") return
        val signal = File(demoDir, signalName)
        signal.delete()
        println(">>> Quand tu as fini, crée ce fichier pour continuer : ${signal.absolutePath}")
        val deadline = System.currentTimeMillis() + 20 * 60 * 1000
        while (!signal.exists() && System.currentTimeMillis() < deadline) Thread.sleep(500)
    }

    private val neo4jQuery = "MATCH path = (p:EPackage {name:'library'})-[*0..3]->(n) RETURN path"

    // Construit la bibliothèque avec l'API, supprime la classe Bookshelf (cascade sur 3 nœuds) et vérifie le journal ; deux pauses pour les captures.
    @Test
    fun cascadeDeleteOfBookshelfInTheLibraryMetamodel() {
        demoDir.mkdirs()

        // ------------------------------------------------------------ étape 1 : construction avec l'API
        val lib = buildReportLibrary()
        assertEquals(42, batch(1).size) // 17 nœuds + 16 contenances + 8 références + fin de lot

        pause(
            "continue",
            "ÉTAPE 1 TERMINÉE : le métamodèle est dans Neo4j. Ouvre Neo4j Browser (http://localhost:7474) et lance :\n" +
                ">>>   $neo4jQuery\n" +
                ">>> Fais ta capture 'avant'."
        )

        // ------------------------------------------------------------ étape 2 : suppression en cascade avec l'API
        // Bookshelf contient l'attribut "category" et la référence "contents" : trois nœuds partent avec la classe.
        lib.pkg.removeChild("eClassifiers", lib.bookshelf)
        graphManager.saveChanges() // lot 2

        assertBatch(
            2,
            "REMOVE CONTAINMENT @pkg -eClassifiers-> @bookshelf",
            "REMOVE NODE EClass @bookshelf {name=Bookshelf}",
            "REMOVE NODE EAttribute @category {eType=EString, name=category} cascade=@bookshelf",
            "REMOVE NODE EReference @contents {containment=true, lowerBound=0, name=contents, upperBound=-1} cascade=@bookshelf",
            "COMMIT BATCH"
        )
        assertEquals(3, batch(2).of(ChangeType.REMOVE, Target.NODE).size)

        val out = File(demoDir, "change-log.txt")
        logFile.copyTo(out, overwrite = true)
        println()
        println("Journal complet (copié dans ${out.absolutePath}) :")
        println(logFile.readText())

        pause(
            "done",
            "ÉTAPE 2 TERMINÉE : Bookshelf, category et contents ont été supprimés. Relance la même requête dans Neo4j Browser :\n" +
                ">>>   $neo4jQuery\n" +
                ">>> Fais ta capture 'après'."
        )
    }
}
