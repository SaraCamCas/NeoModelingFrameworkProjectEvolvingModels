package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp

/**
 * Écrit dans le métamodèle, par l'API NeoMF, les changements acceptés. [target] : le métamodèle à obtenir ;
 * [written] : les nœuds tels que l'utilisateur les avait créés (pour recopier toutes leurs propriétés).
 *
 * [write] crée, supprime ou modifie l'élément d'une étape. Les relations entre éléments (cible, super-classe, opposée) sont
 * écrites à la fin par [link], quand tous les éléments existent. Les éléments créés reçoivent un nouvel identifiant Neo4j.
 */
class MetamodelWriter(private val db: IGraphManager, private val target: MetamodelSnapshot, private val written: Map<Long, MetaNode>) {
    private val created = linkedMapOf<Long, Long>() // identifiant d'après les modifications -> identifiant réel

    /** L'identifiant réel de l'élément que l'utilisateur avait [id]. */
    fun resolve(id: Long) = created[id] ?: id

    fun write(step: Step) {
        val change = step.change ?: return
        val id = change.id
        when (step.element?.op) {
            null -> return
            is CreateOp -> create(id)
            is DeleteOp -> node(resolve(id)).remove() // supprime aussi ce que le nœud contient (attributs et références d'une classe)
            is RenameOp -> set(id, "name")
            is UpdateOp -> when (change.kind) {
                ChangeKind.TYPE -> set(id, "eType")
                ChangeKind.LOWER -> set(id, "lowerBound")
                ChangeKind.UPPER -> set(id, "upperBound")
                ChangeKind.CONTAINMENT -> set(id, "containment")
                ChangeKind.ABSTRACT -> set(id, "abstract")
                else -> {} // cible et opposée sont des relations : voir link()
            }
        }
        db.saveChanges()
    }

    /** La valeur que [property] doit avoir d'après [target]. */
    private fun value(id: Long, property: String): Any? {
        target.classes[id]?.let { return mapOf("name" to it.name, "abstract" to it.abstract)[property] }
        target.attributes[id]?.let { return mapOf("name" to it.name, "eType" to it.type, "lowerBound" to it.lowerBound)[property] }
        val r = target.references.getValue(id)
        return mapOf("name" to r.name, "lowerBound" to r.lowerBound, "upperBound" to r.upperBound, "containment" to r.containment)[property]
    }

    private fun set(id: Long, property: String) {
        value(id, property)?.let { putValue(node(resolve(id)), property, it) }
    }

    private fun create(id: Long) {
        val source = written.getValue(id)
        // le propriétaire du nouveau nœud : celui qui le contenait dans le métamodèle modifié par l'utilisateur
        val (relation, parent) = written.values.flatMap { p -> p.links.filter { it.second == id && it.first in containments }.map { it.first to p.id } }.first()
        val node = node(resolve(parent)).createChild(relation, source.label)
        for ((key, v) in source.properties) putValue(node, key, v)
        for (key in Metamodel.handledProperties.getValue(source.label)) value(id, key)?.let { putValue(node, key, it) }
        db.saveChanges()
        created[id] = node._id
    }

    /** Met les relations eSuperTypes, eReferenceType et eOpposite en accord avec [target]. À appeler après toutes les étapes. */
    fun link() {
        for (c in target.classes.values) setLinks(c.id, "EClass", "eSuperTypes", "EClass", c.superTypes)
        for (r in target.references.values) {
            setLinks(r.id, "EReference", "eReferenceType", "EClass", listOfNotNull(r.target))
            setLinks(r.id, "EReference", "eOpposite", "EReference", listOfNotNull(r.opposite))
        }
    }

    private fun setLinks(id: Long, label: String, type: String, endLabel: String, ends: Collection<Long>) {
        val start = resolve(id)
        val wanted = ends.map(::resolve).toSet()
        val current = db.query("MATCH (s)-[:`$type`]->(e) WHERE id(s) = \$id RETURN id(e) AS id", mapOf("id" to start))
            .map { it["id"] as Long }.toSet()
        if (current == wanted) return
        val node = db.loadNode(start, label)
        for (end in current - wanted) node.removeOutRef(type, db.loadNode(end, endLabel))
        for (end in wanted - current) node.createOutRef(type, if (end == start) node else db.loadNode(end, endLabel))
        db.saveChanges()
    }

    private fun node(id: Long): INodeController {
        val label = db.query("MATCH (n) WHERE id(n) = \$id RETURN labels(n)[0] AS label", mapOf("id" to id)).single()["label"] as String
        return db.loadNode(id, label)
    }

    private fun putValue(node: INodeController, name: String, value: Any) {
        when (value) {
            is List<*> -> error("List property $name is not supported")
            else -> EcoreValues.putAny(node, name, value)
        }
    }

    private companion object {
        val containments = setOf("eClassifiers", "eAttributes", "eReferences")
    }
}
