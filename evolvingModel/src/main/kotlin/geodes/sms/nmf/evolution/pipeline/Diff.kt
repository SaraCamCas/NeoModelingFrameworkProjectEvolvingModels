package geodes.sms.nmf.evolution.pipeline

import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.Element
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.Property
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp

/**
 * Représente une étape de la migration
 * labels = noms des classes avec instances touchées
 * element = si null, changement non géré (rejeté)
 * note = pourquoi le changement est rejeté
 * ref = contexte d'une étape sur une référence (cible, opposée...), null pour les classes et les attributs
**/
data class Step(
    val element: Element?, val labels: List<String> = emptyList(), val note: String = "", val ref: RefContext? = null,
    val change: Change? = null // le changement que migre cette étape (null : incohérence du métamodèle)
) {
    companion object {
        /** Début de la note d'une étape qui signale un métamodèle incohérent : l'exécution s'arrête (voir [ModelMigration.execute]). */
        const val INVALID_METAMODEL = "invalid metamodel"
    }

    /**
     * La raison de refuser l'étape quand elle lit ou modifie des instances que leur label ne désigne pas à coup sûr (un nom de
     * [shared], voir [ModelGraph.sharedClassNames]), sinon null.
     */
    fun ambiguity(shared: Set<String>): String? {
        val classOp = (element as? ClassElem)?.takeIf { it.op !is CreateOp } // créer une classe ne touche aucune instance
        val used = labels + ref?.targetLabels.orEmpty() + ref?.oppositeLabels.orEmpty() +
            listOfNotNull(classOp?.name, (classOp?.op as? RenameOp)?.to)
        return used.firstOrNull { it in shared }
            ?.let { "several classes of the database are named $it: their instances cannot be told apart" }
    }
}

/** Compare deux snapshots et en tire la liste ordonnée des étapes de la migration. */
object Diff {

    /** Les étapes, dans l'ordre : classes, suppressions de références, attributs, références, suppressions de classes. */
    fun between(before: MetamodelSnapshot, after: MetamodelSnapshot): List<Step> {
        val steps = mutableListOf<Step>()

        fun nowName(classId: Long): String = (after.classes[classId] ?: before.classes.getValue(classId)).name
        fun labels(snapshot: MetamodelSnapshot, classId: Long) = snapshot.withSubClasses(classId).map(::nowName)

        // Classes
        for (c in after.classes.values) {
            if (c.id !in before.classes) steps += Step(ClassElem(CreateOp(), c.name), change = Change(ChangeKind.CREATE, c.id))
        }
        for (c in after.classes.values) {
           val old = before.classes[c.id] ?: continue
           if (old.name != c.name) {
               // le nom est encore celui d'une autre classe d'avant : renommer le label mélangerait les instances des deux classes
               if (before.classes.values.any { it.id != c.id && it.name == c.name })
                   steps += Step(null, note = "class ${old.name} renamed to ${c.name}, the name of another class: not supported",
                       change = Change(ChangeKind.NAME, c.id))
               else steps += Step(ClassElem(RenameOp(c.name), old.name), change = Change(ChangeKind.NAME, c.id))
           }
           if (old.superTypes != c.superTypes) steps += Step(null,
               note = "superclasses of ${c.name} changed: not supported", change = Change(ChangeKind.SUPERTYPES, c.id))
        }
        // Suppression d'une référence : avant les suppressions de classes (ses arêtes partent d'instances qui existent encore).
        // Une référence supprimée avec sa classe est couverte par la suppression de la classe.
        // Les références obligatoires qui restent sont jointes à l'étape : la suppression d'un sous-arbre pourrait les faire passer sous leur minimum.
        // Leur nom est celui d'avant : les renommages de références viennent plus tard.
        val mandatory = before.references.values
            .filter { (after.references[it.id]?.lowerBound ?: 0) >= 1 }
            .map { MandatoryRef(it.name, labels(before, it.owner), after.references.getValue(it.id).lowerBound) }
        for (r in before.references.values) {
            if (r.id in after.references || r.owner !in after.classes) continue
            val context = RefContext(containment = r.containment, mandatoryRefs = mandatory)
            steps += Step(ReferenceElem(DeleteOp, r.name, nowName(r.owner)), labels(before, r.owner), ref = context, change = Change(ChangeKind.DELETE, r.id))
        }

        // Attributs
        for (a in before.attributes.values) {
            // Suppression
            if (a.id in after.attributes) continue
            if (a.owner !in after.classes) continue // supprimé avec sa classe : couvert par la suppression de la classe
            steps += Step(AttributeElem(DeleteOp, a.name, nowName(a.owner)), labels(before, a.owner), change = Change(ChangeKind.DELETE, a.id))
        }
        for (a in after.attributes.values) {
            val old = before.attributes[a.id] ?: continue
            // Modification
            if (old.owner != a.owner) {
                steps += Step(null, note = "attribute ${old.name} moved to another class: not supported", change = Change(ChangeKind.OWNER, a.id))
                continue
            }
            val cls = nowName(a.owner)
            val labels = labels(before, a.owner)
            if (old.name != a.name) {
                // échange ou chaîne de noms : sur un objet qui porte les deux attributs (même classe, ou classe mère et sous-classe),
                // les valeurs de l'un écraseraient celles de l'autre
                val mine = labels.toSet()
                val collision = before.attributes.values.any {
                    it.id != a.id && it.name == a.name && it.id in after.attributes && labels(before, it.owner).any(mine::contains)
                }
                if (collision) {
                    steps += Step(null, note = "attribute ${old.name} renamed to ${a.name}, the name of another attribute that the same objects hold: not supported",
                        change = Change(ChangeKind.NAME, a.id))
                    continue // les autres étapes de cet attribut liraient la propriété de l'autre
                }
                steps += Step(AttributeElem(RenameOp(a.name), old.name, cls), labels, change = Change(ChangeKind.NAME, a.id))
            }
            if (old.type != a.type) steps += Step(AttributeElem(UpdateOp(Property.E_TYPE, old.type, a.type), a.name, cls), labels,
                change = Change(ChangeKind.TYPE, a.id))
            if (old.lowerBound != a.lowerBound) steps += Step(null, note = "bounds of $cls.${a.name} changed: not supported",
                change = Change(ChangeKind.LOWER, a.id))
        }
        for (a in after.attributes.values) {
            // Création
            if (a.id in before.attributes) continue
            steps += Step(AttributeElem(CreateOp(a.type, a.lowerBound), a.name, nowName(a.owner)), labels(after, a.owner), change = Change(ChangeKind.CREATE, a.id))
        }
        // Références. Deux passes : tous les renommages d'abord, pour que les noms de références joints aux étapes suivantes
        // (références obligatoires) soient déjà les noms finaux ; puis créations et modifications.
        // Renommer en un nom que porte encore une autre référence de la classe (échange de noms, rotation) : les arêtes des deux
        // références se mélangeraient. Refusé ; les autres étapes de ces références sont ignorées (leur nom ne désigne plus les mêmes arêtes).
        val swapped = mutableSetOf<Long>()
        for (r in after.references.values) {
            val old = before.references[r.id] ?: continue
            if (old.owner == r.owner && old.name != r.name && before.references.values.any { it.id != r.id && it.owner == r.owner && it.name == r.name && it.id in after.references }) {
                swapped += r.id
                steps += Step(null, note = "reference ${old.name} renamed to ${r.name}, the name of another reference of ${nowName(r.owner)}: not supported",
                    change = Change(ChangeKind.NAME, r.id))
            }
        }
        for (r in after.references.values) {
            val old = before.references[r.id] ?: continue
            if (r.id in swapped) continue
            if (old.owner == r.owner && old.name != r.name)
                steps += Step(ReferenceElem(RenameOp(r.name), old.name, nowName(r.owner)), labels(before, r.owner), ref = RefContext(containment = old.containment),
                    change = Change(ChangeKind.NAME, r.id))
        }
        for (r in after.references.values) {
            if (r.id in swapped) continue
            val old = before.references[r.id]
            val cls = nowName(r.owner)
            if (old == null) {
                if (r.target != null) steps += Step(
                    ReferenceElem(CreateOp(nowName(r.target), r.lowerBound, r.upperBound, r.containment, r.opposite?.let { after.references[it]?.name }), r.name, cls),
                    labels(after, r.owner), ref = context(r, after, ::labels), change = Change(ChangeKind.CREATE, r.id))
                continue // sans cible : signalé par la validation
            }
            if (old.owner != r.owner) {
                steps += Step(null, note = "reference ${old.name} moved to another class: not supported", change = Change(ChangeKind.OWNER, r.id))
                continue
            }
            // Une étape par propriété modifiée, dans cet ordre ; le contexte de chaque étape est l'état de la référence APRÈS elle.
            var cur = old.copy(name = r.name)
            fun update(property: Property, kind: ChangeKind, from: Any?, to: Any?, next: ReferenceSnap) {
                cur = next
                steps += Step(ReferenceElem(UpdateOp(property, from?.toString(), to?.toString()), r.name, cls), labels(before, r.owner),
                    ref = context(next, after, ::labels), change = Change(kind, r.id))
            }
            if (cur.target != r.target && r.target != null)
                update(Property.TARGET, ChangeKind.TARGET, cur.target?.let(::nowName), nowName(r.target), cur.copy(target = r.target))
            if (cur.upperBound != r.upperBound) update(Property.UPPER_BOUND, ChangeKind.UPPER, cur.upperBound, r.upperBound, cur.copy(upperBound = r.upperBound))
            if (cur.lowerBound != r.lowerBound) update(Property.LOWER_BOUND, ChangeKind.LOWER, cur.lowerBound, r.lowerBound, cur.copy(lowerBound = r.lowerBound))
            if (cur.containment != r.containment) update(Property.CONTAINMENT, ChangeKind.CONTAINMENT, cur.containment, r.containment, cur.copy(containment = r.containment))
            if (cur.opposite != r.opposite)
                update(Property.OPPOSITE, ChangeKind.OPPOSITE, cur.opposite?.let { (after.references[it] ?: before.references[it])?.name },
                    r.opposite?.let { after.references[it]?.name }, cur.copy(opposite = r.opposite))
        }
        // Suppression de classe : en dernier. Les références (supprimées, redéfinies) et les attributs sont déjà migrés,
        // il ne reste que les instances de la classe, qui sont supprimées avec ce qu'elles contiennent.
        val mandatoryAfter = after.references.values.filter { it.lowerBound >= 1 }.map { MandatoryRef(it.name, labels(after, it.owner), it.lowerBound) }
        for (c in before.classes.values) {
            if (c.id !in after.classes) steps += Step(ClassElem(DeleteOp, c.name), listOf(c.name), ref = RefContext(mandatoryRefs = mandatoryAfter), change = Change(ChangeKind.DELETE, c.id))
        }
        // Classe qui devient (ou cesse d'être) abstraite : après toutes les suppressions, pour juger les instances qui RESTENT
        for (c in after.classes.values) {
            val old = before.classes[c.id] ?: continue
            if (old.abstract != c.abstract) steps += Step(ClassElem(UpdateOp(Property.ABSTRACT, old.abstract.toString(), c.abstract.toString()), c.name),
                listOf(c.name), change = Change(ChangeKind.ABSTRACT, c.id))
        }
        // Incohérences du nouveau métamodèle (référence sans cible, opposée mal formée...) : rejetées, jamais ignorées
        for (problem in MetamodelValidator(after).problemsSince(before)) steps += Step(null, note = "${Step.INVALID_METAMODEL}: $problem")
        return steps
    }

    /**
     * Le contexte d'une étape sur la référence [r] (voir [RefContext]) : sa cible, ses bornes, son opposée, et ce qu'il faut pour
     * créer des cibles. mandatoryRefs = toutes les références obligatoires du métamodèle (celles dont les propriétaires incluent la cible
     * disent que les nouvelles cibles ne seraient pas conformes ; les autres disent ce qu'une suppression de nœuds peut casser).
     */
    private fun context(r: ReferenceSnap, snapshot: MetamodelSnapshot, labels: (MetamodelSnapshot, Long) -> List<String>): RefContext {
        val opposite = r.opposite?.let { snapshot.references[it] }
        val hierarchy = r.target?.let { snapshot.withSuperClasses(it) }.orEmpty() // la cible et ses super-classes : ce qu'un nouveau nœud doit satisfaire
        return RefContext(
            targetLabels = r.target?.let { labels(snapshot, it) }.orEmpty(),
            targetAbstract = snapshot.classes[r.target]?.abstract ?: false,
            containment = r.containment, lowerBound = r.lowerBound, upperBound = r.upperBound,
            oppositeName = opposite?.name,
            oppositeLabels = opposite?.let { labels(snapshot, it.owner) }.orEmpty(),
            oppositeLowerBound = opposite?.lowerBound ?: 0, oppositeUpperBound = opposite?.upperBound ?: 1,
            oppositeContainment = opposite?.containment ?: false,
            targetAttributes = snapshot.attributes.values.filter { it.owner in hierarchy && it.lowerBound >= 1 }.map { it.name to it.type },
            mandatoryRefs = snapshot.references.values.filter { it.lowerBound >= 1 }.map { MandatoryRef(it.name, labels(snapshot, it.owner), it.lowerBound) }
        )
    }
}
