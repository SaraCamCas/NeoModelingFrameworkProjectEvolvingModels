package geodes.sms.nmf.evolution.pipeline

import geodes.sms.nmf.evolution.pipeline.ChangeKind.CONTAINMENT
import geodes.sms.nmf.evolution.pipeline.ChangeKind.CREATE
import geodes.sms.nmf.evolution.pipeline.ChangeKind.DELETE
import geodes.sms.nmf.evolution.pipeline.ChangeKind.LOWER
import geodes.sms.nmf.evolution.pipeline.ChangeKind.NAME
import geodes.sms.nmf.evolution.pipeline.ChangeKind.OPPOSITE
import geodes.sms.nmf.evolution.pipeline.ChangeKind.OWNER
import geodes.sms.nmf.evolution.pipeline.ChangeKind.SUPERTYPES
import geodes.sms.nmf.evolution.pipeline.ChangeKind.TARGET
import geodes.sms.nmf.evolution.pipeline.ChangeKind.UPPER

/** Une incohérence du métamodèle et les changements qui peuvent l'avoir provoquée ([suspects]). */
data class Issue(val message: String, val suspects: List<Change>)

/**
 * Contrôle la cohérence interne d'un métamodèle (classes, attributs, références) : un message par problème.
 * Une migration ne peut pas être garantie conforme vers un métamodèle qui n'est pas lui-même valide.
 * Diff ne retient que les problèmes qui apparaissent avec la modification : voir [problemsSince].
 * [before] : le métamodèle d'avant, pour retrouver ce qu'une suppression a emporté (cible perdue).
 */
class MetamodelValidator(private val snapshot: MetamodelSnapshot, private val before: MetamodelSnapshot? = null) {

    fun issues(): List<Issue> = (classIssues() + attributeIssues() + referenceIssues()).distinct()

    fun problems(): List<String> = issues().map { it.message }.distinct()

    /** Problèmes du métamodèle qui n'existaient pas déjà dans [earlier] : seuls ceux-là sont imputables à la modification. */
    fun problemsSince(earlier: MetamodelSnapshot): List<String> = issuesSince(earlier).map { it.message }.distinct()

    fun issuesSince(earlier: MetamodelSnapshot): List<Issue> {
        val known = MetamodelValidator(earlier).problems().toSet()
        return issues().filter { it.message !in known }
    }

    private fun className(id: Long?) = snapshot.classes[id]?.name ?: before?.classes?.get(id)?.name ?: "?"

    private fun on(id: Long?, vararg kinds: ChangeKind) = if (id == null) emptyList() else kinds.map { Change(it, id) }

    private fun classIssues(): List<Issue> {
        val issues = mutableListOf<Issue>()
        // deux classes de même nom auraient le même label : leurs instances seraient mélangées
        for ((name, same) in snapshot.classes.values.groupBy { it.name })
            if (same.size > 1) issues += Issue("${same.size} classes are named $name", same.flatMap { on(it.id, CREATE, NAME) })
        for (c in snapshot.classes.values) {
            for (sup in c.superTypes) if (sup !in snapshot.classes)
                issues += Issue("class ${c.name} extends the deleted class ${className(sup)}",
                    on(sup, DELETE, CREATE) + on(c.id, CREATE, SUPERTYPES))
            if (c.superTypes.any { it in snapshot.classes && c.id in snapshot.withSuperClasses(it) })
                issues += Issue("class ${c.name} inherits from itself", on(c.id, SUPERTYPES, CREATE))
        }
        return issues
    }

    private fun attributeIssues(): List<Issue> {
        val issues = mutableListOf<Issue>()
        for (a in snapshot.attributes.values) {
            if (a.owner !in snapshot.classes)
                issues += Issue("attribute ${a.name} belongs to the missing class ${className(a.owner)}", on(a.id, CREATE) + on(a.owner, DELETE, CREATE))
            if (a.lowerBound < 0) issues += Issue("attribute ${className(a.owner)}.${a.name} has invalid lowerBound ${a.lowerBound}", on(a.id, CREATE, LOWER))
        }
        issues += duplicateNames("attributes", snapshot.attributes.values.map { Triple(it.id, it.owner, it.name) })
        return issues
    }

    private fun referenceIssues(): List<Issue> {
        val issues = mutableListOf<Issue>()
        fun label(r: ReferenceSnap) = "${className(r.owner)}.${r.name}"

        for (r in snapshot.references.values) {
            if (r.owner !in snapshot.classes)
                issues += Issue("reference ${r.name} belongs to the missing class ${className(r.owner)}", on(r.id, CREATE) + on(r.owner, DELETE, CREATE))

            // cible : une classe supprimée laisse la référence sans relation eReferenceType
            if (r.target == null || r.target !in snapshot.classes) {
                val lost = r.target ?: before?.references?.get(r.id)?.target
                issues += Issue("reference ${label(r)} has no target class", on(r.id, CREATE, TARGET) + on(lost, DELETE, CREATE))
            }

            if (r.lowerBound < 0 || r.upperBound == 0 || (r.upperBound > 0 && r.lowerBound > r.upperBound))
                issues += Issue("reference ${label(r)} has invalid bounds ${r.lowerBound}..${r.upperBound}", on(r.id, CREATE, LOWER, UPPER))

            val opposite = r.opposite?.let { snapshot.references[it] }
            if (r.opposite != null && opposite == null) {
                issues += Issue("reference ${label(r)}: its opposite does not exist", on(r.id, CREATE, OPPOSITE) + on(r.opposite, DELETE, CREATE))
            } else if (opposite != null) {
                val pair = on(r.id, CREATE, OPPOSITE) + on(opposite.id, CREATE, OPPOSITE)
                if (opposite.opposite != r.id) issues += Issue("reference ${label(r)}: the opposite ${label(opposite)} does not point back to it", pair)
                if (r.target != opposite.owner || opposite.target != r.owner)
                    issues += Issue("references ${label(r)} and ${label(opposite)} are opposites but their classes do not match",
                        pair + on(r.id, TARGET, OWNER) + on(opposite.id, TARGET, OWNER))
                if (r.containment && opposite.containment)
                    issues += Issue("references ${label(r)} and ${label(opposite)} are opposites and both are containments",
                        pair + on(r.id, CONTAINMENT) + on(opposite.id, CONTAINMENT))
            }
        }
        issues += duplicateNames("references", snapshot.references.values.map { Triple(it.id, it.owner, it.name) })
        return issues
    }

    /** Deux éléments de même nom dans une classe et ses super-classes. [owned] : (identifiant, classe propriétaire, nom). */
    private fun duplicateNames(kind: String, owned: List<Triple<Long, Long, String>>): List<Issue> {
        val issues = mutableListOf<Issue>()
        for (c in snapshot.classes.values) {
            val family = snapshot.withSuperClasses(c.id)
            for ((name, same) in owned.filter { it.second in family }.groupBy { it.third })
                if (same.size > 1) issues += Issue("class ${c.name} has ${same.size} $kind named $name (own or inherited)",
                    same.flatMap { on(it.first, CREATE, NAME, OWNER) })
        }
        return issues
    }
}
