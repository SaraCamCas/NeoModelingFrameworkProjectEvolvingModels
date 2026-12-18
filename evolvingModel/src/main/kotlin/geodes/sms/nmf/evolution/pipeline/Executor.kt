package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.neo4j.io.type.AsObject
import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp

/**
 * Écrit dans le MODÈLE ce qu'une étape acceptée demande, selon la décision prise.
 * Les références et les suppressions de classes sont écrites par [ReferenceMigrator] et [ClassMigrator].
 */
class Executor(private val db: IGraphManager, private val graph: ModelGraph) {

    fun apply(step: Step, decision: Decision) {
        when (val e = step.element!!) {
            is ClassElem -> when (val op = e.op) {
                is RenameOp -> db.renameLabel(e.name, op.to)
                is CreateOp -> {} // aucune instance
                is DeleteOp -> ClassMigrator(graph).apply(step, db)
                is UpdateOp -> {} // abstract : aucune instance à modifier
                else -> error("Step cannot be executed: $e")
            }
            is AttributeElem -> applyAttribute(step, e, decision)
            is ReferenceElem -> ReferenceMigrator(graph).apply(step, e, db, decision)
        }
    }

    private fun applyAttribute(step: Step, e: AttributeElem, decision: Decision) {
        val defaultValue = decision.value
        // une valeur par défaut qui n'est pas du bon type effacerait les valeurs : refusée avant toute écriture
        if (decision.choice == Choice.APPLY_WITH_DEFAULT) {
            val type = when (val op = e.op) { is CreateOp -> op.type; is UpdateOp -> op.to; else -> null }
            require(defaultValue != null && EcoreValues.convert(defaultValue, type) != null) { "'$defaultValue' is not a valid $type value" }
        }
        for (node in instances(db, step.labels)) {
            when (val op = e.op) {
                is RenameOp -> {
                    val value = node.getProperty(e.name, AsObject) ?: continue
                    EcoreValues.putAny(node, op.to, value)
                    node.removeProperty(e.name)
                }
                is DeleteOp -> node.removeProperty(e.name)
                is CreateOp -> defaultValue?.let { EcoreValues.convert(it, op.type) }?.let { EcoreValues.putAny(node, e.name, it) }
                is UpdateOp -> {
                    val value = node.getProperty(e.name, AsObject) ?: continue
                    val converted = EcoreValues.convert(value.toString(), op.to) ?: defaultValue?.let { EcoreValues.convert(it, op.to) }
                    if (converted == null) node.removeProperty(e.name) else EcoreValues.putAny(node, e.name, converted)
                }
            }
        }
    }

    companion object {
        /** Tous les nœuds dont le label est dans [labels]. */
        fun instances(db: IGraphManager, labels: List<String>): List<INodeController> =
            labels.flatMap { label -> db.loadNodes(label, Int.MAX_VALUE) { it } }
    }
}
