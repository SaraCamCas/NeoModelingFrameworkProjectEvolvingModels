package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.neo4j.io.type.AsObject
import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp
import java.io.File

/** Lance un fichier de modification (voir [PlanFile]) sur le modèle contenu dans [db]. */
fun execute(planFile: File, db: IGraphManager, decider: Decider = ConsoleDecider): List<String> = execute(PlanFile.read(planFile), db, decider)

/** Exécute les étapes dans l'ordre. Renvoie un compte rendu, une ligne par étape. */
fun execute(steps: List<Step>, db: IGraphManager, decider: Decider = ConsoleDecider): List<String> {
    val report = mutableListOf<String>()
    for (step in steps) {
        val assessment = assess(step, db)
        val decision = when (assessment.verdict) {
            Verdict.SAFE -> Decision(Choice.APPLY)
            Verdict.REJECTED -> Decision(Choice.REJECT)
            Verdict.NEEDS_DECISION -> decider.decide(step, assessment).also {
                require(it.choice in assessment.options) { "Choice ${it.choice} is not allowed for ${step.element}" }
            }
        }
        if (decision.choice == Choice.REJECT) {
            report += "REJECTED  ${step.element ?: "?"}: ${assessment.reason}"
            continue
        }
        apply(step, decision.value, db)
        db.saveChanges()
        report += "DONE      ${step.element}"
    }
    return report
}

private fun apply(step: Step, defaultValue: String?, db: IGraphManager) {
    when (val e = step.element!!) {
        is ClassElem -> when (val op = e.op) {
            is RenameOp -> db.renameLabel(e.name, op.to)
            is CreateOp -> {} // aucune instance
            is DeleteOp ->  for (node in instances(db, listOf(e.name))){
                node.remove() // nodes from their class name
            }
            else -> error("Step cannot be executed: $e")
        }
        is AttributeElem -> for (node in instances(db, step.labels)) {
            when (val op = e.op) {
                is RenameOp -> {
                    val value = node.getProperty(e.name, AsObject) ?: continue
                    putAny(node, op.to, value)
                    node.removeProperty(e.name)
                }
                is DeleteOp -> node.removeProperty(e.name)
                is CreateOp -> defaultValue?.let { convert(it, op.type) }?.let { putAny(node, e.name, it) }
                is UpdateOp -> {
                    val value = node.getProperty(e.name, AsObject) ?: continue
                    val converted = convert(value.toString(), op.to) ?: defaultValue?.let { convert(it, op.to) }
                    if (converted == null) node.removeProperty(e.name) else putAny(node, e.name, converted)
                }
            }
        }
        else -> error("Step cannot be executed: $e")
    }
}

/** Tous les nœuds dont le label est dans [labels]. */
internal fun instances(db: IGraphManager, labels: List<String>): List<INodeController> =
    labels.flatMap { label -> db.loadNodes(label, Int.MAX_VALUE) { it } }

/** Convertit un texte vers un type Ecore ; null si impossible. */
internal fun convert(text: String, type: String?): Any? = when (type) {
    "EInt", "EShort", "EByte" -> text.toIntOrNull()
    "ELong" -> text.toLongOrNull()
    "EDouble", "EFloat" -> text.toDoubleOrNull()
    "EBoolean" -> when (text.lowercase()) { "true" -> true; "false" -> false; else -> null }
    else -> text
}

private fun putAny(node: INodeController, name: String, value: Any) {
    when (value) {
        is String -> node.putProperty(name, value)
        is Int -> node.putProperty(name, value)
        is Long -> node.putProperty(name, value)
        is Double -> node.putProperty(name, value)
        is Boolean -> node.putProperty(name, value)
        else -> error("Unsupported type for $name: ${value::class.simpleName}")
    }
}