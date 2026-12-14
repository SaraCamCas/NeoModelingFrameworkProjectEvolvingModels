package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.type.AsObject
import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp

fun assess(step: Step, db: IGraphManager): Assessment {
    val e = step.element ?: return Assessment(Verdict.REJECTED, step.note)
    return when (e) {
        is ClassElem -> when (val op = e.op) {
            is CreateOp -> Assessment(Verdict.SAFE, "new class: nothing to migrate")
            is RenameOp -> Assessment(Verdict.SAFE, "label ${e.name} becomes ${op.to}")
            is DeleteOp -> {
                val subClasses = step.labels - e.name // the subclasses (this takes out the class name)
                val attributes = step.note
                val nodes = instances(db, listOf(e.name)) // also showing instances
                if (subClasses.isEmpty() && attributes.isEmpty() && nodes.isEmpty())
                    Assessment(Verdict.SAFE, "${e.name} has no subclass or attribute")
                else Assessment(Verdict.NEEDS_DECISION, "Deleting ${e.name} erases its instances, subclasses: $subClasses, and attributes: $attributes",
                    listOf(Choice.APPLY, Choice.REJECT))
            }
            else -> Assessment(Verdict.REJECTED, "class update: not supported yet")
        }
        is ReferenceElem -> Assessment(Verdict.REJECTED, "references: not supported yet")
        is AttributeElem -> {
            val nodes = instances(db, step.labels)
            when (val op = e.op) {
                is RenameOp -> Assessment(Verdict.SAFE, "${nodes.size} instances: ${e.name} becomes ${op.to}")
                is CreateOp -> when {
                    op.lowerBound == 0 -> Assessment(Verdict.SAFE, "optional attribute: nothing to do")
                    nodes.isEmpty() -> Assessment(Verdict.SAFE, "mandatory attribute, but no instance")
                    else -> Assessment(Verdict.NEEDS_DECISION,
                        "mandatory attribute: ${nodes.size} instances have no value",
                        listOf(Choice.APPLY_WITH_DEFAULT, Choice.REJECT), defaultFor(op.type))
                }
                is UpdateOp -> {
                    val bad = nodes.count { n ->
                        val v = n.getProperty(e.name, AsObject)
                        v != null && convert(v.toString(), op.to) == null
                    }
                    when {
                        op.property != "eType" -> Assessment(Verdict.REJECTED, "change of ${op.property}: not supported yet")
                        bad == 0 -> Assessment(Verdict.SAFE, "all values can be converted to ${op.to}")
                        else -> Assessment(Verdict.NEEDS_DECISION,
                            "$bad value(s) cannot be converted to ${op.to}",
                            listOf(Choice.APPLY_WITH_DEFAULT, Choice.REJECT), defaultFor(op.to))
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
    }
}

private fun defaultFor(type: String?): String = when (type) {
    "EInt", "ELong", "EShort", "EByte" -> "0"
    "EDouble", "EFloat" -> "0.0"
    "EBoolean" -> "false"
    else -> ""
}