package geodes.sms.nmf.evolution.pipeline

/** Ce qui a changé sur un élément du métamodèle. */
enum class ChangeKind { CREATE, DELETE, NAME, TYPE, LOWER, UPPER, CONTAINMENT, TARGET, OPPOSITE, SUPERTYPES, OWNER, ABSTRACT }

/**
 * Un changement atomique entre deux snapshots : un [kind] sur l'élément (classe, attribut ou référence) d'identifiant [id].
 * C'est l'unité que l'on accepte ou que l'on refuse.
 */
data class Change(val kind: ChangeKind, val id: Long) {
    override fun toString() = "$kind:$id"

    companion object {
        fun parse(text: String) = text.split(":").let { Change(ChangeKind.valueOf(it[0]), it[1].toLong()) }
    }
}
