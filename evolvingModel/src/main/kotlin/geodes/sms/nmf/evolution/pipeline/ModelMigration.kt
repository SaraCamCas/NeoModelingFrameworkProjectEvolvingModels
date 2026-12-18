package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager
import java.io.File

/**
 * Migre le MODÈLE seul, pour un métamodèle déjà modifié. Pour modifier les deux ensemble, voir [CoEvolution].
 * [graph] : accès Cypher au même modèle ; par défaut il passe par [model] (même connexion, même base, même transaction).
 */
class ModelMigration(
    private val model: IGraphManager,
    private val decider: Decider = ConsoleDecider,
    graph: ModelGraph? = null
) {
    private val graph: ModelGraph = graph ?: ModelGraph(model)

    /**
     * Compare les deux métamodèles puis migre le modèle. Un changement qui rend le métamodèle incohérent (et ceux qui en
     * dépendent) n'est pas migré ; le métamodèle, lui, reste tel quel. Pour garder les deux cohérents, utiliser [CoEvolution].
     */
    fun migrate(before: MetamodelSnapshot, after: MetamodelSnapshot): List<String> {
        val changes = ChangeSet(before, after)
        // La base contient déjà « après » : un nom porté deux fois « avant » reste ambigu même si une seule classe le porte encore
        val shared = graph.sharedClassNames(after) +
            before.classes.values.groupBy { it.name }.filterValues { it.size > 1 }.keys
        val refused = linkedMapOf<Change, String>()
        while (true) {
            val target = changes.closeOver(refused)
            val steps = Diff.between(before, target)
            val ambiguous = steps.mapNotNull { step ->
                val change = step.change?.takeIf { it !in refused } ?: return@mapNotNull null
                step.ambiguity(shared)?.let { change to it }
            }
            if (ambiguous.isEmpty()) {
                val rejected = refused.map { (change, reason) -> Step(null, note = "${changes.describe(change)}: $reason") }
                return execute(rejected + steps)
            }
            // un refus change le métamodèle visé : les étapes qui suivent sont recalculées (noms d'avant)
            for ((change, reason) in ambiguous) refused.getOrPut(change) { reason }
        }
    }

    /** Lance un fichier de modification (voir [PlanFile]). */
    fun execute(planFile: File): List<String> = execute(PlanFile.read(planFile))

    /** Exécute les étapes dans l'ordre. Renvoie un compte rendu, une ligne par étape. */
    fun execute(steps: List<Step>): List<String> {
        // Un métamodèle incohérent (référence sans cible, opposée à sens unique...) : rien n'est migré, les instances ne sont pas touchées
        if (steps.any { it.element == null && it.note.startsWith(Step.INVALID_METAMODEL) })
            return steps.map { step ->
                if (step.element == null) "REJECTED  ${step.note}" else "REJECTED  ${step.element}: the new metamodel is invalid, nothing is migrated"
            }
        val analyzer = Analyzer(model, graph)
        val executor = Executor(model, graph)
        val report = mutableListOf<String>()
        for (step in steps) {
            val assessment = analyzer.assess(step)
            val decision = when (assessment.verdict) {
                Verdict.SAFE -> Decision(Choice.APPLY)
                Verdict.REJECTED -> Decision(Choice.REJECT)
                Verdict.NEEDS_DECISION -> decider.decide(step, assessment).also {
                    require(it.choice in assessment.options) { "Choice ${it.choice} is not allowed for ${step.element}" }
                }
            }
            if (decision.choice == Choice.REJECT) {
                report += "REJECTED  ${step.element ?: "?"}: ${assessment.reason}"
                continue
            }
            try {
                executor.apply(step, decision)
            } catch (e: IllegalArgumentException) { // réponse invalide, vérifiée avant toute écriture
                report += "REJECTED  ${step.element}: ${e.message}"
                continue
            }
            model.saveChanges()
            report += "DONE      ${step.element}: ${assessment.reason}"
        }
        return report
    }
}
