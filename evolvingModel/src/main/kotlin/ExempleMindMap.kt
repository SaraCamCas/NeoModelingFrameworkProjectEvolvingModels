import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.ModelMigration

/*
 * Exemple minimal pour une capture d'écran : renommer la classe MainTopic en Branch.
 * Lancer le main, puis regarder Neo4j Browser :
 *   MATCH (n) RETURN n
 * Pour tout effacer ensuite :
 *   MATCH (n) DETACH DELETE n
 */

private class ExempleIds(val pkg: Long, val mainTopic: Long)

fun main() {
    val dbUri = DBCredentials.dbUri
    val username = DBCredentials.username
    val password = DBCredentials.password

    // ---------- 0. Métamodèle initial et modèle initial (API NMF)
    val db = IGraphManager.getDefaultManager(dbUri, username, password)

    val pkg = db.createNode("EPackage")                                  // paquetage = racine du métamodèle
    pkg.putProperty("name", "mindMaps")

    val mindMapClass = pkg.createChild("eClassifiers", "EClass")
    mindMapClass.putProperty("name", "MindMap")
    val topicClass = pkg.createChild("eClassifiers", "EClass")
    topicClass.putProperty("name", "Topic")
    val mainTopicClass = pkg.createChild("eClassifiers", "EClass")
    mainTopicClass.putProperty("name", "MainTopic")
    mainTopicClass.createOutRef("eSuperTypes", topicClass)               // MainTopic hérite de Topic

    val topicName = topicClass.createChild("eAttributes", "EAttribute")
    topicName.putProperty("name", "name")
    topicName.putProperty("eType", "EString")

    val mindMap = db.createNode("MindMap")                               // modèle : une carte, deux sujets principaux
    val destinations = mindMap.createChild("mainTopics", "MainTopic")
    destinations.putProperty("name", "Destinations")
    val budget = mindMap.createChild("mainTopics", "MainTopic")
    budget.putProperty("name", "Budget")

    db.saveChanges()                                                     // les identifiants Neo4j existent maintenant
    val ids = ExempleIds(pkg._id, mainTopicClass._id)
    db.close()

    val metamodel = Metamodel({ IGraphManager.getDefaultManager(dbUri, username, password) },ids.pkg)
    val before = metamodel.snapshot()
    // Modification du métamodèle par l'utilisateur
    val after = metamodel.snapshot()

    val model = IGraphManager.getDefaultManager(dbUri, username, password)
    ModelMigration(model).migrate(before, after)
    model.close()
}
