package geodes.sms.nmf.evolution.pipeline

import geodes.sms.nmf.evolution.dsl2.AttributeElem
import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.Element
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp

/**
 * Représente une étape de la migration
 * labels = noms des classes avec instances touchées
 * element = si null, changement non géré (rejeté)
 * note = pourquoi le changement est rejeté
**/
data class Step(val element: Element?, val labels: List<String> = emptyList(), val note: String = "")

/**
 * Compare deux snapshot
 * ordre simple : classe puis attributs (suppression, modification, création)
 */
fun diff(before: MetamodelSnapshot, after: MetamodelSnapshot): List<Step> {
    val steps = mutableListOf<Step>()

    fun nowName(classId: Long): String = (after.classes[classId] ?: before.classes.getValue(classId)).name
    fun labels(snapshot: MetamodelSnapshot, classId: Long) = snapshot.withSubClasses(classId).map(::nowName)

    // Classes
    for (c in after.classes.values) {
        if (c.id !in before.classes) steps += Step(ClassElem(CreateOp(), c.name))
    }
    for (c in after.classes.values) {
       val old = before.classes[c.id] ?: continue
       if (old.name != c.name) steps += Step(ClassElem(RenameOp(c.name), old.name))
       if (old.superTypes != c.superTypes) steps += Step(null,
           note = "superclasses of ${c.name} changed: not supported")
    }
    for (c in before.classes.values) {
        if (c.id in after.classes) continue
        val attributes = before.attributes.values.filter { it.owner == c.id }.joinToString { it.name } // builds a text listing the attribute of deleted class
        steps += Step(ClassElem(DeleteOp, c.name), labels(before, c.id), attributes) // erases instances in the database and prints the attributes erased
    }

    // Attributs
    for (a in before.attributes.values) {
        // Suppression
        if (a.id in after.attributes) continue
        if (a.owner !in after.classes) continue // supprimé avec sa classe : couvert par la suppression de la classe
        steps += Step(AttributeElem(DeleteOp, a.name, nowName(a.owner)), labels(before, a.owner))
    }
    for (a in after.attributes.values) {
        val old = before.attributes[a.id] ?: continue
        // Modification
        if (old.owner != a.owner) {
            steps += Step(null, note = "attribute ${old.name} moved to another class: not supported")
            continue
        }
        val cls = nowName(a.owner)
        val labels = labels(before, a.owner)
        if (old.name != a.name) steps += Step(AttributeElem(RenameOp(a.name), old.name, cls), labels)
        if (old.type != a.type) steps += Step(AttributeElem(UpdateOp("eType", old.type, a.type), a.name, cls), labels)
        if (old.lowerBound != a.lowerBound) steps += Step(null, note = "bounds of $cls.${a.name} changed: not supported")
    }
    for (a in after.attributes.values) {
        // Création
        if (a.id in before.attributes) continue
        steps += Step(AttributeElem(CreateOp(a.type, a.lowerBound), a.name, nowName(a.owner)), labels(after, a.owner))
    }
    // Référence : unmanaged en l'état
    for (r in after.references.values) {
        val old = before.references[r.id]
        if (old == null) steps += Step(null, note = "reference ${nowName(r.owner)}.${r.name} created: not supported")
        else if (old != r) steps += Step(null, note = "reference ${nowName(r.owner)}.${old.name} modified: not supported")
    }
    for (r in before.references.values) {
        if (r.id !in after.references && r.owner in after.classes)
            steps += Step(null, note = "reference ${nowName(r.owner)}.${r.name} removed: not supported")
    }
    return steps
}