package geodes.sms.nmf.evolution.pipeline

/**
 * Les changements entre deux métamodèles, et le métamodèle que l'on obtient quand on en refuse certains.
 * [before] et [after] sont les snapshots avant et après les modifications de l'utilisateur.
 */
class ChangeSet(private val before: MetamodelSnapshot, private val after: MetamodelSnapshot) {

    /** Tous les changements que l'utilisateur a faits. */
    val changes: Set<Change> by lazy {
        val found = linkedSetOf<Change>()
        fun add(kind: ChangeKind, id: Long) { found += Change(kind, id) }
        fun <T> compare(old: Map<Long, T>, new: Map<Long, T>, modified: (Long, T, T) -> Unit) {
            for (id in new.keys) if (id !in old) add(ChangeKind.CREATE, id)
            for (id in old.keys) if (id !in new) add(ChangeKind.DELETE, id)
            for ((id, n) in new) old[id]?.let { modified(id, it, n) }
        }
        compare(before.classes, after.classes) { id, o, n ->
            if (o.name != n.name) add(ChangeKind.NAME, id)
            if (o.superTypes != n.superTypes) add(ChangeKind.SUPERTYPES, id)
            if (o.abstract != n.abstract) add(ChangeKind.ABSTRACT, id)
        }
        compare(before.attributes, after.attributes) { id, o, n ->
            if (o.name != n.name) add(ChangeKind.NAME, id)
            if (o.type != n.type) add(ChangeKind.TYPE, id)
            if (o.lowerBound != n.lowerBound) add(ChangeKind.LOWER, id)
            if (o.owner != n.owner) add(ChangeKind.OWNER, id)
        }
        compare(before.references, after.references) { id, o, n ->
            if (o.name != n.name) add(ChangeKind.NAME, id)
            // cible perdue parce que sa classe est supprimée : c'est la suppression de la classe qui porte le changement
            if (o.target != n.target && (n.target != null || o.target in after.classes)) add(ChangeKind.TARGET, id)
            if (o.upperBound != n.upperBound) add(ChangeKind.UPPER, id)
            if (o.lowerBound != n.lowerBound) add(ChangeKind.LOWER, id)
            if (o.containment != n.containment) add(ChangeKind.CONTAINMENT, id)
            if (o.opposite != n.opposite) add(ChangeKind.OPPOSITE, id)
            if (o.owner != n.owner) add(ChangeKind.OWNER, id)
        }
        found
    }

    /** Le métamodèle « après » dans lequel les changements [refused] n'ont pas eu lieu. */
    fun without(refused: Set<Change>): MetamodelSnapshot {
        val classes = LinkedHashMap(after.classes)
        val attributes = LinkedHashMap(after.attributes)
        val references = LinkedHashMap(after.references)

        // Une suppression refusée : l'élément revient, avec tout ce que la suppression avait emporté en cascade
        for (change in refused.filter { it.kind == ChangeKind.DELETE }) {
            val id = change.id
            before.classes[id]?.let { classes[id] = it
                before.attributes.values.filter { a -> a.owner == id }.forEach { a -> attributes[a.id] = a }
                before.references.values.filter { r -> r.owner == id }.forEach { r -> references[r.id] = r }
                for (r in references.values.toList()) if (r.target == null && before.references[r.id]?.target == id) references[r.id] = r.copy(target = id)
                for (c in classes.values.toList()) if (before.classes[c.id]?.superTypes?.contains(id) == true)
                    classes[c.id] = c.copy(superTypes = c.superTypes + id)
            }
            before.attributes[id]?.let { attributes[id] = it }
            before.references[id]?.let { references[id] = it }
        }
        // les opposées perdues avec une référence restaurée
        for (r in references.values.toList()) {
            val old = before.references[r.id] ?: continue
            val partner = old.opposite ?: continue
            if (r.opposite == null && partner in references && Change(ChangeKind.DELETE, partner) in refused) references[r.id] = r.copy(opposite = partner)
        }

        for (change in refused) {
            val id = change.id
            if (change.kind == ChangeKind.CREATE) { classes.remove(id); attributes.remove(id); references.remove(id); continue }
            classes[id]?.let { c -> before.classes[id]?.let { o ->
                if (change.kind == ChangeKind.NAME) classes[id] = classes.getValue(id).copy(name = o.name)
                if (change.kind == ChangeKind.SUPERTYPES) classes[id] = classes.getValue(id).copy(superTypes = o.superTypes)
                // relu dans la map : un renommage refusé du même élément est déjà appliqué
                if (change.kind == ChangeKind.ABSTRACT) classes[id] = classes.getValue(id).copy(abstract = o.abstract)
            } }
            attributes[id]?.let { a -> before.attributes[id]?.let { o ->
                when (change.kind) {
                    ChangeKind.NAME -> attributes[id] = a.copy(name = o.name)
                    ChangeKind.TYPE -> attributes[id] = a.copy(type = o.type)
                    ChangeKind.LOWER -> attributes[id] = a.copy(lowerBound = o.lowerBound)
                    ChangeKind.OWNER -> attributes[id] = a.copy(owner = o.owner)
                    else -> {}
                }
            } }
            references[id]?.let { r -> before.references[id]?.let { o ->
                when (change.kind) {
                    ChangeKind.NAME -> references[id] = r.copy(name = o.name)
                    ChangeKind.TARGET -> references[id] = r.copy(target = o.target)
                    ChangeKind.UPPER -> references[id] = r.copy(upperBound = o.upperBound)
                    ChangeKind.LOWER -> references[id] = r.copy(lowerBound = o.lowerBound)
                    ChangeKind.CONTAINMENT -> references[id] = r.copy(containment = o.containment)
                    ChangeKind.OPPOSITE -> references[id] = r.copy(opposite = o.opposite)
                    ChangeKind.OWNER -> references[id] = r.copy(owner = o.owner)
                    else -> {}
                }
            } }
        }
        return MetamodelSnapshot(classes, attributes, references)
    }

    /**
     * Ajoute à [refused] tous les changements qui en dépendent : tant que le métamodèle obtenu est incohérent, les changements
     * en cause sont refusés aussi. Renvoie le métamodèle cohérent obtenu. La raison de chaque refus est ajoutée à [refused].
     */
    fun closeOver(refused: MutableMap<Change, String>): MetamodelSnapshot {
        while (true) {
            val target = without(refused.keys)
            val added = MetamodelValidator(target, before).issuesSince(before)
                .flatMap { issue -> issue.suspects.filter { it in changes && it !in refused }.map { it to issue.message } }
            if (added.isEmpty()) return target
            for ((change, message) in added) refused.getOrPut(change) { "depends on a refused or impossible change: $message" }
        }
    }

    /** Une phrase qui désigne le changement, pour le compte rendu. */
    fun describe(change: Change): String {
        val id = change.id
        fun path(s: MetamodelSnapshot): String? =
            s.classes[id]?.let { "class ${it.name}" }
                ?: s.attributes[id]?.let { "attribute ${s.classes[it.owner]?.name}.${it.name}" }
                ?: s.references[id]?.let { "reference ${s.classes[it.owner]?.name}.${it.name}" }
        val element = path(before) ?: path(after) ?: "element $id"
        fun upper(n: Int?) = if (n != null && n < 0) "*" else "$n"
        fun target(s: MetamodelSnapshot) = s.classes[s.references[id]?.target]?.name ?: "none"
        fun opposite(s: MetamodelSnapshot) = s.references[s.references[id]?.opposite]?.name ?: "none"
        return when (change.kind) {
            ChangeKind.CREATE -> "create ${path(after)}"
            ChangeKind.DELETE -> "delete $element"
            ChangeKind.NAME -> "rename $element -> ${after.classes[id]?.name ?: after.attributes[id]?.name ?: after.references[id]?.name}"
            ChangeKind.TYPE -> "type of $element: ${before.attributes[id]?.type} -> ${after.attributes[id]?.type}"
            ChangeKind.LOWER -> "lowerBound of $element: ${before.references[id]?.lowerBound ?: before.attributes[id]?.lowerBound} -> " +
                "${after.references[id]?.lowerBound ?: after.attributes[id]?.lowerBound}"
            ChangeKind.UPPER -> "upperBound of $element: ${upper(before.references[id]?.upperBound)} -> ${upper(after.references[id]?.upperBound)}"
            ChangeKind.CONTAINMENT -> "containment of $element: ${before.references[id]?.containment} -> ${after.references[id]?.containment}"
            ChangeKind.TARGET -> "target of $element: ${target(before)} -> ${target(after)}"
            ChangeKind.OPPOSITE -> "opposite of $element: ${opposite(before)} -> ${opposite(after)}"
            ChangeKind.SUPERTYPES -> "superclasses of $element"
            ChangeKind.ABSTRACT -> "abstract of $element: ${before.classes[id]?.abstract} -> ${after.classes[id]?.abstract}"
            ChangeKind.OWNER -> "move $element to another class"
        }
    }
}
