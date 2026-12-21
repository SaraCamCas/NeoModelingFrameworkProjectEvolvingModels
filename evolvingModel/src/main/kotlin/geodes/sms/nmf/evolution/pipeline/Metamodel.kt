package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.type.AsBoolean
import geodes.sms.neo4j.io.type.AsInt
import geodes.sms.neo4j.io.type.AsString

/** Un nœud du métamodèle tel qu'il est stocké : label, propriétés, et ses relations sortantes (type, identifiant d'arrivée). */
data class MetaNode(val id: Long, val label: String, val properties: Map<String, Any>, val links: Set<Pair<String, Long>>)

// propriétés d'une référence lues avant tout rechargement de nœud
private class RefProps(val id: Long, val name: String, val containment: Boolean, val lowerBound: Int, val upperBound: Int)

/**
 * Lit le métamodèle stocké dans la base.
 * Ex : val before = metamodel.snapshot() ; ... modifications de l'utilisateur ; val after = metamodel.snapshot()
 * [packageId] : limite la lecture à un paquetage.
 */
class Metamodel(private val newManager: () -> IGraphManager, private val packageId: Long? = null) {
    fun snapshot(): MetamodelSnapshot = newManager().use { read(it, packageId) }

    companion object {
        /** Le métamodèle tel que la migration le comprend, lu par la connexion [db]. */
        fun read(db: IGraphManager, packageId: Long?): MetamodelSnapshot {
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
                    val isAbstract = cls.getProperty("abstract", AsBoolean) ?: false

                    for (attr in cls.loadOutConnectedNodes("eAttributes", "EAttribute", Int.MAX_VALUE)) {
                        val name = attr.getProperty("name", AsString) ?: continue
                        attributes[attr._id] = AttributeSnap(attr._id, name, classId,
                            attr.getProperty("eType", AsString), attr.getProperty("lowerBound", AsInt) ?: 0)
                    }
                    val classReferences = cls.loadOutConnectedNodes("eReferences", "EReference", Int.MAX_VALUE)
                    val supers = cls.loadOutConnectedNodes("eSuperTypes", "EClass", Int.MAX_VALUE).map { it._id }.toSet()
                    classes[classId] = ClassSnap(classId, clsName, supers, isAbstract)

                    // 1er temps : seulement les propriétés, sans aucun rechargement. Deux références opposées d'une même classe
                    // se détacheraient l'une l'autre si on chargeait l'opposée pendant qu'on parcourt cette liste.
                    val refProps = classReferences.mapNotNull { ref ->
                        val name = ref.getProperty("name", AsString) ?: return@mapNotNull null
                        RefProps(ref._id, name, ref.getProperty("containment", AsBoolean) ?: false,
                            ref.getProperty("lowerBound", AsInt) ?: 0, ref.getProperty("upperBound", AsInt) ?: 1)
                    }
                    // 2e temps : les relations (cible, opposée). Chaque référence est rechargée juste avant d'être lue.
                    // Après cette boucle, cls peut avoir été détaché : ne plus l'utiliser.
                    for (p in refProps) {
                        val ref = db.loadNode(p.id, "EReference")
                        val target = ref.loadOutConnectedNodes("eReferenceType", "EClass", 1).firstOrNull()?._id
                        val opposite = ref.loadOutConnectedNodes("eOpposite", "EReference", 1).firstOrNull()?._id
                        references[p.id] = ReferenceSnap(p.id, p.name, classId, target, p.containment, p.lowerBound, p.upperBound, opposite)
                    }
                }
            }
            return MetamodelSnapshot(classes, attributes, references)
        }

        /** Tous les nœuds des paquetages (ce qu'ils contiennent), y compris ce que le snapshot ne lit pas. */
        fun dump(db: IGraphManager, packageId: Long?): Map<Long, MetaNode> =
            db.query(
                "MATCH (p:EPackage) WHERE \$id IS NULL OR id(p) = \$id MATCH (p)-[*0..{containment:true}]->(n) WITH DISTINCT n" +
                    " OPTIONAL MATCH (n)-[r]->(m)" +
                    " RETURN id(n) AS id, labels(n)[0] AS label, properties(n) AS properties, collect([type(r), id(m)]) AS links",
                mapOf("id" to packageId)
            ).associate { row ->
                val id = row["id"] as Long
                @Suppress("UNCHECKED_CAST")
                val properties = row["properties"] as Map<String, Any>
                val links = (row["links"] as List<*>).mapNotNull { pair ->
                    val (type, end) = pair as List<*>
                    if (type == null) null else (type as String) to (end as Long)
                }.toSet()
                id to MetaNode(id, row["label"] as String, properties, links)
            }

        /** Les propriétés et relations que le snapshot lit : la co-évolution sait les écrire. */
        internal val handledProperties = mapOf(
            "EClass" to setOf("name", "abstract"),
            "EAttribute" to setOf("name", "eType", "lowerBound"),
            "EReference" to setOf("name", "containment", "lowerBound", "upperBound")
        )
        private val handledLinks = setOf("eClassifiers", "eAttributes", "eReferences", "eSuperTypes", "eReferenceType", "eOpposite")

        /**
         * Les modifications que la co-évolution ne sait pas rejouer (nom du paquetage, propriété "interface", nouveau paquetage...) :
         * elles sont signalées comme refusées au lieu d'être perdues en silence.
         */
        fun unhandledChanges(before: Map<Long, MetaNode>, after: Map<Long, MetaNode>): List<String> {
            val found = mutableListOf<String>()
            fun name(n: MetaNode) = "${n.label} ${n.properties["name"] ?: "#${n.id}"}"
            for (node in after.values) {
                val old = before[node.id]
                if (old == null) {
                    if (node.label !in handledProperties) found += "new ${name(node)}"
                    continue
                }
                for (key in old.properties.keys + node.properties.keys)
                    if (key !in handledProperties[node.label].orEmpty() && old.properties[key] != node.properties[key])
                        found += "property '$key' of ${name(node)}: ${old.properties[key]} -> ${node.properties[key]}"
                val changed = (old.links - node.links) + (node.links - old.links)
                for (type in changed.map { it.first }.filter { it !in handledLinks }.distinct()) found += "relation '$type' of ${name(node)}"
            }
            for (old in before.values) if (old.id !in after && old.label !in handledProperties) found += "deletion of ${name(old)}"
            return found
        }
    }
}
