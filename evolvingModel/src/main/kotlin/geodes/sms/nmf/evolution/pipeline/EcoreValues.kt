package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.INodeController

/** Les valeurs d'attributs selon leur type Ecore : valeur par défaut, conversion d'un texte, écriture sur un nœud. */
object EcoreValues {

    fun defaultFor(type: String?): String = when (type) {
        "EInt", "ELong", "EShort", "EByte" -> "0"
        "EDouble", "EFloat" -> "0.0"
        "EBoolean" -> "false"
        else -> ""
    }

    /** Convertit un texte vers un type Ecore ; null si impossible. */
    fun convert(text: String, type: String?): Any? = when (type) {
        "EInt", "EShort", "EByte" -> text.toIntOrNull()
        "ELong" -> text.toLongOrNull()
        "EDouble", "EFloat" -> text.toDoubleOrNull()
        "EBoolean" -> when (text.lowercase()) { "true" -> true; "false" -> false; else -> null }
        else -> text
    }

    fun putAny(node: INodeController, name: String, value: Any) {
        when (value) {
            is String -> node.putProperty(name, value)
            is Int -> node.putProperty(name, value)
            is Long -> node.putProperty(name, value)
            is Double -> node.putProperty(name, value)
            is Boolean -> node.putProperty(name, value)
            else -> error("Unsupported type for $name: ${value::class.simpleName}")
        }
    }
}
