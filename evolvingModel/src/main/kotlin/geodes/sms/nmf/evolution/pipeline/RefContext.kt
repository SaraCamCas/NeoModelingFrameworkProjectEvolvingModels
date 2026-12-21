package geodes.sms.nmf.evolution.pipeline

/** Une référence obligatoire (lowerBound >= 1) du métamodèle : ses arêtes partent des nœuds dont le label est dans [ownerLabels]. */
data class MandatoryRef(val name: String, val ownerLabels: List<String>, val lowerBound: Int)

/**
 * Ce qu'une étape sur une référence (ou sur la suppression d'une classe) doit savoir du métamodèle, pour que la liste
 * d'étapes (et le fichier de modification) se suffise à elle-même. Tous les noms de classe sont les noms APRÈS migration
 * des classes (les classes sont migrées en premier).
 *
 * targetLabels  : la classe cible de la référence (en premier) et ses sous-classes : labels que peuvent porter les nœuds d'arrivée
 * targetAbstract : la classe cible est abstraite : on ne peut pas en créer d'instance
 * containment   : containment de la référence au moment de l'étape
 * lowerBound, upperBound : bornes de la référence (valeurs du nouveau métamodèle)
 * opposite*     : la référence opposée (nom, classe propriétaire et sous-classes, bornes, containment), s'il y en a une
 * targetAttributes : attributs obligatoires (nom, type) de la classe cible, pour créer des cibles avec des valeurs par défaut
 * mandatoryRefs : les autres références obligatoires (suppression : ce qui pourrait tomber sous son minimum)
 */
data class RefContext(
    val targetLabels: List<String> = emptyList(),
    val containment: Boolean = false,
    val lowerBound: Int = 0,
    val upperBound: Int = 1,
    val oppositeName: String? = null,
    val oppositeLabels: List<String> = emptyList(),
    val oppositeLowerBound: Int = 0,
    val oppositeUpperBound: Int = 1,
    val oppositeContainment: Boolean = false,
    val targetAttributes: List<Pair<String, String?>> = emptyList(),
    val mandatoryRefs: List<MandatoryRef> = emptyList(),
    val targetAbstract: Boolean = false
) {
    /** Texte sur une seule colonne : clé=valeur;clé=valeur (listes séparées par des virgules, attribut = nom:type, référence = nom:borne:labels+labels). */
    fun encode(): String = listOf(
        "targetLabels" to targetLabels.joinToString(","),
        "targetAbstract" to targetAbstract.toString(),
        "containment" to containment.toString(),
        "lowerBound" to lowerBound.toString(),
        "upperBound" to upperBound.toString(),
        "oppositeName" to (oppositeName ?: ""),
        "oppositeLabels" to oppositeLabels.joinToString(","),
        "oppositeLowerBound" to oppositeLowerBound.toString(),
        "oppositeUpperBound" to oppositeUpperBound.toString(),
        "oppositeContainment" to oppositeContainment.toString(),
        "targetAttributes" to targetAttributes.joinToString(",") { "${it.first}:${it.second ?: ""}" },
        "mandatoryRefs" to mandatoryRefs.joinToString(",") { "${it.name}:${it.lowerBound}:${it.ownerLabels.joinToString("+")}" }
    ).joinToString(";") { "${it.first}=${it.second}" }

    companion object {
        fun decode(text: String): RefContext {
            val f = text.split(";").associate { it.substringBefore("=") to it.substringAfter("=") }
            fun list(key: String) = f[key].orEmpty().split(",").filter { it.isNotEmpty() }
            return RefContext(
                targetLabels = list("targetLabels"),
                targetAbstract = f["targetAbstract"].toBoolean(),
                containment = f["containment"].toBoolean(),
                lowerBound = f["lowerBound"]?.toInt() ?: 0,
                upperBound = f["upperBound"]?.toInt() ?: 1,
                oppositeName = f["oppositeName"]?.ifEmpty { null },
                oppositeLabels = list("oppositeLabels"),
                oppositeLowerBound = f["oppositeLowerBound"]?.toInt() ?: 0,
                oppositeUpperBound = f["oppositeUpperBound"]?.toInt() ?: 1,
                oppositeContainment = f["oppositeContainment"].toBoolean(),
                targetAttributes = list("targetAttributes").map { it.substringBefore(":") to it.substringAfter(":").ifEmpty { null } },
                mandatoryRefs = list("mandatoryRefs").map {
                    val (name, lower, labels) = it.split(":")
                    MandatoryRef(name, labels.split("+").filter { l -> l.isNotEmpty() }, lower.toInt())
                }
            )
        }
    }
}
