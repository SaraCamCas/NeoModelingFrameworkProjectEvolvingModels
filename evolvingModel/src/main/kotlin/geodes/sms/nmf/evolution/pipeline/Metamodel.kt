package geodes.sms.nmf.evolution.pipeline
import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.type.AsBoolean
import geodes.sms.neo4j.io.type.AsInt
import geodes.sms.neo4j.io.type.AsString

/**
 * Entry point Ex :
 * val before = metamodel.snapshot()
 * ... users modifications on metamodel
 * val after = metamodel.snapshot()
 */

// packageId : limite la lecture à un paquetage
class Metamodel(private val newManager: () -> IGraphManager, private val packageId: Long? = null) {
    fun snapshot(): MetamodelSnapshot = newManager().use { readSnapshot(it, packageId) }
}

private fun readSnapshot(db: IGraphManager, packageId: Long?): MetamodelSnapshot {
    val classes = linkedMapOf<Long, ClassSnap>()
    val attributes = linkedMapOf<Long, AttributeSnap>()
    val references = linkedMapOf<Long, ReferenceSnap>()

    val packages = if (packageId != null) listOf(db.loadNode(packageId, "EPackage"))
    else db.loadNodes("EPackage", Int.MAX_VALUE) { it }
    for (pkg in packages) {
        // On ne garde que les identifiants : recharger un nœud (super-classe, cible d'une référence) détache
        // le contrôleur chargé avant. Chaque classe est donc rechargée juste avant d'être lue.
        val classIds = pkg.loadOutConnectedNodes("eClassifiers", "EClass", Int.MAX_VALUE).map { it._id }
        for (classId in classIds) {
            val cls = db.loadNode(classId, "EClass")
            val clsName = cls.getProperty("name", AsString) ?: continue

            for (attr in cls.loadOutConnectedNodes("eAttributes", "EAttribute", Int.MAX_VALUE)) {
                val name = attr.getProperty("name", AsString) ?: continue
                attributes[attr._id] = AttributeSnap(attr._id, name, classId,
                    attr.getProperty("eType", AsString), attr.getProperty("lowerBound", AsInt) ?: 0)
            }
            val classReferences = cls.loadOutConnectedNodes("eReferences", "EReference", Int.MAX_VALUE)
            val supers = cls.loadOutConnectedNodes("eSuperTypes", "EClass", Int.MAX_VALUE).map { it._id }.toSet()
            classes[classId] = ClassSnap(classId, clsName, supers)

            for (ref in classReferences) { // après cette boucle, cls peut avoir été détaché : ne plus l'utiliser
                val name = ref.getProperty("name", AsString) ?: continue
                val target = ref.loadOutConnectedNodes("eReferenceType", "EClass", 1).firstOrNull()?._id
                references[ref._id] = ReferenceSnap(ref._id, name, classId, target,
                    ref.getProperty("containment", AsBoolean) ?: false,
                    ref.getProperty("lowerBound", AsInt) ?: 0, ref.getProperty("upperBound", AsInt) ?: 1)
            }
        }
    }
    return MetamodelSnapshot(classes, attributes, references)
}