package geodes.sms.nmf.evolution.pipeline

import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.Element
import geodes.sms.nmf.evolution.dsl2.Operation
import geodes.sms.nmf.evolution.dsl2.Property
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp
import java.io.File

/**
 * Permet de voir le fichier de modification du model (facultatif dans le pipeline)
 */
object PlanFile {
    private const val SEP = "|"

    fun write(steps: List<Step>, file: File) {
        file.parentFile?.mkdirs()
        file.writeText(steps.joinToString("") { step ->
            "# ${step.element ?: "REJETÉ"} ${step.note}".trimEnd() + "\n" + encode(step) + "\n"
        })
    }

    fun read(file: File): List<Step> =
        file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map(::decode)

    private fun encode(step: Step): String {
        val e = step.element
        val kind = when (e) {
            is ClassElem -> "CLASS"
            is AttributeElem -> "ATTR"
            is ReferenceElem -> "REF"
            null -> "NONE"
        }
        val cls = when (e) {
            is AttributeElem -> e.cls
            is ReferenceElem -> e.cls
            else -> null
        }
        // 6 colonnes pour l'opération : nom, puis jusqu'à 5 paramètres
        val op: List<Any?> = when (val o = e?.op) {
            is CreateOp -> listOf("CREATE", o.type, o.lowerBound, o.upperBound, o.containment, o.opposite)
            is RenameOp -> listOf("RENAME", o.to, null, null, null, null)
            is UpdateOp -> listOf("UPDATE", o.property, o.from, o.to, null, null)
            is DeleteOp -> listOf("DELETE", null, null, null, null, null)
            null -> listOf(null, null, null, null, null, null)
        }
        val fields = listOf(kind, e?.name, cls) + op + listOf(step.labels.joinToString(","), step.note, step.ref?.encode(), step.change)
        return fields.joinToString(SEP) { (it?.toString() ?: "").replace(SEP, "/").replace("\n", " ") }
    }

    private fun decode(line: String): Step {
        val f = line.split(SEP).map { it.ifEmpty { null } }
        require(f.size == 13) { "Ligne invalide : $line" }
        val op: Operation? = when (f[3]) {
            "CREATE" -> CreateOp(f[4], f[5]?.toInt() ?: 0, f[6]?.toInt() ?: 1, f[7].toBoolean(), f[8])
            "RENAME" -> RenameOp(f[4]!!)
            "UPDATE" -> UpdateOp(Property.from(f[4]!!), f[5], f[6])
            "DELETE" -> DeleteOp
            else -> null
        }
        val element: Element? = when (f[0]) {
            "CLASS" -> ClassElem(op!!, f[1]!!)
            "ATTR" -> AttributeElem(op!!, f[1]!!, f[2]!!)
            "REF" -> ReferenceElem(op!!, f[1]!!, f[2]!!)
            else -> null
        }
        return Step(element, f[9]?.split(",") ?: emptyList(), f[10] ?: "", f[11]?.let(RefContext::decode), f[12]?.let(Change::parse))
    }
}