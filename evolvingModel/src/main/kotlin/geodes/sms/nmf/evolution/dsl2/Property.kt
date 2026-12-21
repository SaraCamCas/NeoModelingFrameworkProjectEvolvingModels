package geodes.sms.nmf.evolution.dsl2

/**
 * La propriété modifiée par un [UpdateOp]. [text] = son nom dans le métamodèle.
 * Pour [E_TYPE] from/to sont des types Ecore ; pour [TARGET] des noms de classe ; pour [OPPOSITE] des noms de référence.
 */
enum class Property(val text: String) {
    E_TYPE("eType"),
    LOWER_BOUND("lowerBound"),
    UPPER_BOUND("upperBound"),
    CONTAINMENT("containment"),
    TARGET("eReferenceType"),
    OPPOSITE("eOpposite"),
    ABSTRACT("abstract");

    override fun toString() = text

    companion object {
        fun from(text: String) = values().first { it.text == text }
    }
}
