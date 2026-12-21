package geodes.sms.nmf.evolution.dsl2

/**
 * Création. Attribut : type + lowerBound. Référence : type = nom de la classe cible, avec ses bornes,
 * son containment et le nom de la référence opposée (s'il y en a une). Les valeurs par défaut sont celles d'Ecore.
 */
data class CreateOp(
    val type: String? = null,
    val lowerBound: Int = 0,
    val upperBound: Int = 1,
    val containment: Boolean = false,
    val opposite: String? = null
) : Operation()
