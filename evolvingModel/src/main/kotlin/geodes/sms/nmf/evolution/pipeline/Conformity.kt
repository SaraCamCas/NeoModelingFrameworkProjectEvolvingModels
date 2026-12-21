package geodes.sms.nmf.evolution.pipeline

/**
 * Contrôle que le modèle dans la base respecte un métamodèle. Chaque violation a une clé (règle et identifiant de l'élément),
 * stable quand l'élément est renommé, ce qui permet de comparer avant et après une migration : un défaut déjà présent avant
 * ne bloque pas, un défaut apparu ou aggravé oui (voir [newViolations]).
 */
class Conformity(private val graph: ModelGraph) {

    data class Violation(val count: Long, val message: String)

    fun violations(mm: MetamodelSnapshot): Map<String, Violation> {
        val found = linkedMapOf<String, Violation>()
        fun add(key: String, count: Long, message: String) { if (count > 0) found[key] = Violation(count, "$count $message") }
        fun labels(classId: Long) = mm.withSubClasses(classId).map { mm.classes.getValue(it).name }

        for (r in mm.references.values) {
            if (r.owner !in mm.classes || r.target !in mm.classes) continue
            val sources = labels(r.owner)
            val ref = "${mm.classes.getValue(r.owner).name}.${r.name}"
            val (tooFew, tooMany) = graph.degreeViolations(r.name, sources, r.lowerBound, r.upperBound)
            add("lower:${r.id}", tooFew, "node(s) below the lower bound of $ref")
            add("upper:${r.id}", tooMany, "node(s) above the upper bound of $ref")
            add("target:${r.id}", graph.wrongTargetLinks(r.name, sources, labels(r.target!!)).size.toLong(), "link(s) of $ref to a wrong class")
            add("containment:${r.id}", graph.scalar(
                "MATCH (s)-[e:${graph.quote(r.name)}]->() WHERE labels(s)[0] IN \$labels AND coalesce(e.containment, false) <> \$c RETURN count(e)",
                mapOf("labels" to sources, "c" to r.containment)), "link(s) of $ref with the wrong containment flag")
            val opposite = r.opposite?.let { mm.references[it] }
            if (opposite != null) add("opposite:${r.id}", graph.missingMirrors(r.name, sources, opposite.name).size.toLong(),
                "link(s) of $ref without their opposite ${opposite.name}")
        }

        for (c in mm.classes.values) {
            val own = mm.withSuperClasses(c.id)
            val references = mm.references.values.filter { it.owner in own }.map { it.name }
            val attributes = mm.attributes.values.filter { it.owner in own }
            if (c.abstract) add("abstract:${c.id}", graph.countNodes(listOf(c.name)), "instance(s) of the abstract class ${c.name}")
            add("links:${c.id}", graph.scalar("MATCH (n)-[e]->() WHERE labels(n)[0] = \$label AND NOT type(e) IN \$names RETURN count(e)",
                mapOf("label" to c.name, "names" to references)), "link(s) of ${c.name} instances that no reference declares")
            add("values:${c.id}", graph.scalar("MATCH (n) WHERE labels(n)[0] = \$label UNWIND keys(n) AS k WITH k WHERE NOT k IN \$names RETURN count(k)",
                mapOf("label" to c.name, "names" to attributes.map { it.name })), "value(s) of ${c.name} instances that no attribute declares")
            for (a in attributes.filter { it.lowerBound >= 1 })
                add("required:${c.id}:${a.id}", graph.scalar("MATCH (n) WHERE labels(n)[0] = \$label AND NOT \$name IN keys(n) RETURN count(n)",
                    mapOf("label" to c.name, "name" to a.name)), "${c.name} instance(s) without the mandatory attribute ${a.name}")
            add("containers:${c.id}", graph.scalar(
                "MATCH ()-[e]->(n) WHERE labels(n)[0] = \$label AND e.containment = true WITH n, count(e) AS containers WHERE containers > 1 RETURN count(n)",
                mapOf("label" to c.name)), "${c.name} instance(s) with two containers")
        }
        return found
    }

    /**
     * Les défauts du modèle pour [target] qui n'existaient pas pour [before] ([old] = violations(before), calculées avant la
     * migration), et les instances restées sous le nom d'une classe supprimée.
     */
    fun newViolations(before: MetamodelSnapshot, old: Map<String, Violation>, target: MetamodelSnapshot): List<String> {
        val result = violations(target).filter { (key, v) -> v.count > (old[key]?.count ?: 0) }.map { it.value.message }.toMutableList()
        val names = target.classes.values.map { it.name }.toSet()
        for (c in before.classes.values) if (c.id !in target.classes && c.name !in names) {
            val orphans = graph.countNodes(listOf(c.name))
            if (orphans > 0) result += "$orphans instance(s) of the deleted class ${c.name} remain"
        }
        return result
    }
}
