package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.type.AsObject
import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.Property
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp

/**
 * Juge une étape de la migration : SAFE, NEEDS_DECISION ou REJECTED, selon les instances du modèle. N'écrit rien.
 * Les références et les suppressions de classes sont jugées par [ReferenceMigrator] et [ClassMigrator].
 */
class Analyzer(private val db: IGraphManager, private val graph: ModelGraph) {

    fun assess(step: Step): Assessment {
        val e = step.element ?: return Assessment(Verdict.REJECTED, step.note)
        return when (e) {
            is ClassElem -> assessClass(step, e)
            is AttributeElem -> assessAttribute(step, e)
            is ReferenceElem -> ReferenceMigrator(graph).assess(step, e)
        }
    }

    private fun assessClass(step: Step, e: ClassElem): Assessment {
        return when (val op = e.op) {
            is CreateOp -> Assessment(Verdict.SAFE, "new class: nothing to migrate")
            is RenameOp -> Assessment(Verdict.SAFE, "label ${e.name} becomes ${op.to}")
            is DeleteOp -> ClassMigrator(graph).assess(step, e)
            is UpdateOp -> if (op.property == Property.ABSTRACT) assessAbstract(step, e, op)
                else Assessment(Verdict.REJECTED, "change of ${op.property} on class ${e.name}: not supported")
            else -> Assessment(Verdict.REJECTED, "change of class ${e.name} (${e.op}): not supported")
        }
    }

    private fun assessAttribute(step: Step, e: AttributeElem): Assessment {
        val nodes = Executor.instances(db, step.labels)
        return when (val op = e.op) {
            is RenameOp -> {
                // un objet qui a déjà une valeur sous le nouveau nom (suppression refusée, valeur orpheline) la perdrait
                val collisions = nodes.count {
                    it.getProperty(e.name, AsObject) != null && it.getProperty(op.to, AsObject) != null
                }
                if (collisions == 0) Assessment(Verdict.SAFE, "${nodes.size} instances: ${e.name} becomes ${op.to}")
                else Assessment(Verdict.REJECTED,
                    "$collisions instance(s) already hold a value of ${op.to}: renaming ${e.name} would overwrite it")
            }
            is CreateOp -> when {
                op.lowerBound == 0 -> Assessment(Verdict.SAFE, "optional attribute: nothing to do")
                nodes.isEmpty() -> Assessment(Verdict.SAFE, "mandatory attribute, but no instance")
                else -> Assessment(Verdict.NEEDS_DECISION,
                    "mandatory attribute: ${nodes.size} instances have no value",
                    listOf(Choice.APPLY_WITH_DEFAULT, Choice.REJECT), EcoreValues.defaultFor(op.type))
            }
            is UpdateOp -> {
                val bad = nodes.count { n ->
                    val v = n.getProperty(e.name, AsObject)
                    v != null && EcoreValues.convert(v.toString(), op.to) == null
                }
                when {
                    op.property != Property.E_TYPE -> Assessment(Verdict.REJECTED, "change of ${op.property}: not supported yet")
                    bad == 0 -> Assessment(Verdict.SAFE, "all values can be converted to ${op.to}")
                    else -> Assessment(Verdict.NEEDS_DECISION,
                        "$bad value(s) cannot be converted to ${op.to}",
                        listOf(Choice.APPLY_WITH_DEFAULT, Choice.REJECT), EcoreValues.defaultFor(op.to))
                }
            }
            is DeleteOp -> {
                val withValue = nodes.count { it.getProperty(e.name, AsObject) != null }
                if (withValue == 0) Assessment(Verdict.SAFE, "no value of ${e.name} to lose")
                else Assessment(Verdict.NEEDS_DECISION, "$withValue value(s) of ${e.name} will be lost",
                    listOf(Choice.APPLY, Choice.REJECT))
            }
        }
    }

    // Devenir abstraite avec des instances directes : on ne sait pas quelle sous-classe leur donner, donc refusé. Cesser de l'être : sûr.
    private fun assessAbstract(step: Step, e: ClassElem, op: UpdateOp): Assessment {
        if (!op.to.toBoolean()) return Assessment(Verdict.SAFE, "${e.name} can now have instances")
        val instances = graph.countNodes(step.labels)
        return if (instances == 0L) Assessment(Verdict.SAFE, "no instance of ${e.name}")
        else Assessment(Verdict.REJECTED, "$instances instance(s) of ${e.name} exist: an abstract class cannot have instances")
    }
}
