import geodes.sms.neo4j.io.neo4j_demo.mindmap.mindMaps.neo4jImpl.ModelManagerImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * EXEMPLE MINDMAP, étapes 3 et 4 de la présentation : l'API générée à partir de MindMaps.ecore (aucune ligne de Cypher).
 *
 *   étape 3 : créer une petite carte mentale (1 sujet central, 2 sujets principaux, 1 sous-sujet), puis saveChanges()
 *   étape 4 : supprimer le sous-sujet, puis saveChanges()
 *
 * Ces tests laissent les données dans Neo4j (c'est voulu : tu fais ta capture ensuite).
 * Ils ne tournent que si la variable d'environnement NMF_DEMO=1 est définie.
 */
@EnabledIfEnvironmentVariable(named = "NMF_DEMO", matches = "1")
class MindMapApiExampleTest {

    // Étape 3 : créer un MindMap avec l'API générée : 5 nœuds (MindMap, CentralTopic, 2 MainTopic, 1 SubTopic).
    @Test
    fun step3_createMindMapWithApi() {
        val manager = ModelManagerImpl(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)

        val mindMap = manager.createMindMap()
        mindMap.setTitle("Voyage")

        val central = mindMap.addCentralTopic()
        central.setName("Voyage")

        val destinations = central.addMainTopics()
        destinations.setName("Destinations")
        val budget = central.addMainTopics()
        budget.setName("Budget")

        val quebec = destinations.addSubTopics()
        quebec.setName("Québec")

        manager.saveChanges()
        manager.close()
    }

    // Étape 4 : charger seulement ce qui est nécessaire, puis supprimer le sous-sujet « Québec ».
    @Test
    fun step4_deleteSubTopicWithApi() {
        val manager = ModelManagerImpl(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)

        val mindMap = manager.loadMindMapList(1).first()          // charge la carte mentale (1 nœud)
        val central = mindMap.getCentralTopic()!!                 // charge son sujet central
        val destinations = central.getMainTopics()                // charge les sujets principaux
            .first { it.getName() == "Destinations" }
        val quebec = destinations.getSubTopics().first()          // charge UNIQUEMENT les enfants de « Destinations »

        destinations.unsetSubTopics(quebec)                       // suppression du sous-sujet
        manager.saveChanges()                                     // envoyée à Neo4j en un seul commit
        manager.close()

        // Vérification : le sous-sujet n'existe plus en base (lecture avec une connexion neuve).
        val check = ModelManagerImpl(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)
        assertTrue(check.loadMainTopicById(destinations._id).getSubTopics().isEmpty())
        check.close()
    }
}
