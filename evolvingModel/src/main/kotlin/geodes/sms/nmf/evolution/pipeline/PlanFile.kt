package geodes.sms.nmf.evolution.pipeline

import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.Element
import geodes.sms.nmf.evolution.dsl2.Operation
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
        val op: List<Any?> = when (val o = e?.op) {
            is CreateOp -> listOf("CREATE", o.type, o.lowerBound, null)
            is RenameOp -> listOf("RENAME", o.to, null, null)
            is UpdateOp -> listOf("UPDATE", o.property, o.from, o.to)
            is DeleteOp -> listOf("DELETE", null, null, null)
            null -> listOf(null, null, null, null)
        }
        val fields = listOf(kind, e?.name, cls) + op + listOf(step.labels.joinToString(","), step.note)
        return fields.joinToString(SEP) { (it?.toString() ?: "").replace(SEP, "/").replace("\n", " ") }
    }

    private fun decode(line: String): Step {
        val f = line.split(SEP).map { it.ifEmpty { null } }
        require(f.size == 9) { "Ligne invalide : $line" }
        val op: Operation? = when (f[3]) {
            "CREATE" -> CreateOp(f[4], f[5]?.toInt() ?: 0)
            "RENAME" -> RenameOp(f[4]!!)
            "UPDATE" -> UpdateOp(f[4]!!, f[5], f[6])
            "DELETE" -> DeleteOp
            else -> null
        }
        val element: Element? = when (f[0]) {
            "CLASS" -> ClassElem(op!!, f[1]!!)
            "ATTR" -> AttributeElem(op!!, f[1]!!, f[2]!!)
            "REF" -> ReferenceElem(op!!, f[1]!!, f[2]!!)
            else -> null
        }
        return Step(element, f[7]?.split(",") ?: emptyList(), f[8] ?: "")
    }
}