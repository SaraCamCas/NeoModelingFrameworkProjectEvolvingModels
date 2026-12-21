package geodes.sms.nmf.loader.emf2neo4j

import geodes.sms.nmf.neo4j.io.GraphBatchWriter
import org.eclipse.emf.common.util.URI
import org.eclipse.emf.ecore.EPackage
import org.eclipse.emf.ecore.resource.Resource
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File

/**
 * EXEMPLE MINDMAP, étapes 1 et 2 de la présentation : le Loader importe dans Neo4j
 *   1. le métamodèle MindMaps.ecore
 *   2. le modèle monExemple.xmi (une petite carte mentale « Voyage »)
 *
 * Ces tests laissent les données dans Neo4j (c'est voulu : tu fais ta capture ensuite).
 * Ils ne tournent que si la variable d'environnement NMF_DEMO=1 est définie.
 */
@EnabledIfEnvironmentVariable(named = "NMF_DEMO", matches = "1")
class MindMapLoaderExampleTest {

    private val metamodelPath = "../EmfModel/metamodel/MindMaps.ecore"
    private val modelPath = "../EmfModel/instance/mindmap/monExemple.xmi"

    // Étape 1 : charge le métamodèle MindMaps.ecore (chaque classe devient un nœud, chaque référence une relation).
    @Test
    fun step1_loadMetamodel() {
        val writer = GraphBatchWriter(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)
        val (nodes, refs) = EmfModelLoader.load(metamodelPath, writer)
        writer.close()
        println("Métamodèle MindMaps chargé : $nodes nœuds, $refs relations.")
    }

    // Étape 2 : charge le modèle monExemple.xmi (5 nœuds : 1 MindMap, 1 CentralTopic, 2 MainTopic, 1 SubTopic).
    @Test
    fun step2_loadModel() {
        registerMindMapsMetamodel() // le modèle XMI doit connaître son métamodèle pour être lu

        val writer = GraphBatchWriter(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)
        val (nodes, refs) = EmfModelLoader.load(modelPath, writer)
        writer.close()
        println("Modèle monExemple.xmi chargé : $nodes nœuds, $refs relations.")
    }

    /** Déclare le package MindMaps à EMF, pour que le fichier .xmi (qui cite l'URI du métamodèle) soit compris. */
    private fun registerMindMapsMetamodel() {
        Resource.Factory.Registry.INSTANCE.extensionToFactoryMap["ecore"] = EcoreResourceFactoryImpl()
        val resource = ResourceSetImpl().getResource(URI.createFileURI(File(metamodelPath).absolutePath), true)
        val ePackage = resource.contents[0] as EPackage
        EPackage.Registry.INSTANCE[ePackage.nsURI] = ePackage
    }
}
