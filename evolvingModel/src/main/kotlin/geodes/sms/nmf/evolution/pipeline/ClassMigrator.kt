package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.nmf.evolution.dsl2.ClassElem

/**
 * Suppression d'une classe du métamodèle : ses instances disparaissent avec tout ce qu'elles contiennent.
 *
 * Cette étape est la DERNIÈRE du plan : les références supprimées ou redéfinies et les attributs sont déjà migrés, il ne reste
 * que les instances. Les sous-classes ne sont pas touchées ici : une sous-classe qui perd sa super-classe est rejetée par [Diff].
 *
 * - aucune instance : SAFE ;
 * - une référence obligatoire d'un nœud qui reste tomberait sous son minimum : REJECTED ;
 * - sinon l'utilisateur décide, en connaissant le décompte des nœuds supprimés.
 * Step.ref.mandatoryRefs = les références obligatoires du nouveau métamodèle.
 */
class ClassMigrator(private val graph: ModelGraph) {

    fun assess(step: Step, e: ClassElem): Assessment {
        val roots = graph.nodesOf(step.labels)
        if (roots.isEmpty()) return Assessment(Verdict.SAFE, "no instance of ${e.name}")
        val removed = graph.containedFrom(roots.map { it.first })
        val broken = graph.brokenMandatory(step.ref?.mandatoryRefs.orEmpty(), removed.map { it.first })
        if (broken.isNotEmpty()) return Assessment(Verdict.REJECTED,
            "deleting ${e.name} deletes ${removed.size} node(s) and would break the model: ${broken.joinToString("; ")}")
        val byLabel = removed.groupingBy { it.second }.eachCount().entries.joinToString(", ") { "${it.value} ${it.key}" }
        return Assessment(Verdict.NEEDS_DECISION,
            "${roots.size} instance(s) of ${e.name} will be DELETED with everything they contain (${removed.size} node(s): $byLabel)" +
                lostLinks(graph, removed.map { it.first }),
            listOf(Choice.APPLY, Choice.REJECT))
    }

    /** Supprime chaque instance par l'API : le nœud et son sous-arbre de containment. */
    fun apply(step: Step, db: IGraphManager) {
        for (node in Executor.instances(db, step.labels)) node.remove()
    }

    companion object {
        /** La fin du message d'une suppression : les liens que d'autres objets perdent parce que leur cible disparaît. */
        fun lostLinks(graph: ModelGraph, removedIds: List<Long>): String {
            val lost = graph.incomingLinks(removedIds)
            return if (lost == 0L) "" else "; $lost link(s) from remaining objects to them will be removed"
        }
    }
}
