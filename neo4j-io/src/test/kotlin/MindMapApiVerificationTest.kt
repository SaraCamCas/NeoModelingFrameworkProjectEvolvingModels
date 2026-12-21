import geodes.sms.neo4j.io.neo4j_demo.mindmap.mindMaps.neo4jImpl.ModelManagerImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Vérifie, sans toucher aux autres données de la base, que le code de l'exemple MindMap fonctionne (mêmes appels d'API
 * que MindMapApiExampleTest). Le test crée SA carte, la retrouve par identifiant, supprime le sous-sujet, puis nettoie.
 * Nécessite Neo4j + APOC.
 */
class MindMapApiVerificationTest {

    private fun newManager() = ModelManagerImpl(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)

    // Construit la petite carte avec l'API, charge un graphe partiel, supprime le sous-sujet et relit la base.
    @Test
    fun smallMindMapLosesItsSubTopic() {
        val creator = newManager()
        val mindMap = creator.createMindMap()
        mindMap.setTitle("Test vérification")
        val central = mindMap.addCentralTopic()
        central.setName("Voyage")
        val destinations = central.addMainTopics()
        destinations.setName("Destinations")
        val budget = central.addMainTopics()
        budget.setName("Budget")
        val quebec = destinations.addSubTopics()
        quebec.setName("Québec")
        creator.saveChanges()

        try {
            // chargement partiel avec une autre connexion : on part de l'identifiant de la carte
            val reader = newManager()
            val loadedCentral = reader.loadMindMapById(mindMap._id).getCentralTopic()!!
            assertEquals("Voyage", loadedCentral.getName())
            val loadedDestinations = loadedCentral.getMainTopics().first { it.getName() == "Destinations" }
            val loadedQuebec = loadedDestinations.getSubTopics().single()
            assertEquals("Québec", loadedQuebec.getName())

            loadedDestinations.unsetSubTopics(loadedQuebec)
            reader.saveChanges()
            reader.close()

            // relecture avec une connexion neuve : plus de sous-sujet, les deux sujets principaux sont intacts
            val check = newManager()
            assertTrue(check.loadMainTopicById(destinations._id).getSubTopics().isEmpty())
            assertThrows(Exception::class.java) { check.loadSubTopicById(quebec._id) }
            assertEquals(2, check.loadCentralTopicById(central._id).getMainTopics().size)
            check.close()
        } finally {
            val cleaner = newManager()
            cleaner.remove(cleaner.loadMindMapById(mindMap._id)) // supprime toute la carte (cascade)
            cleaner.saveChanges()
            cleaner.close()
            creator.close()
        }
    }
}
