package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager

/** Le sort d'un changement de l'utilisateur. */
data class ChangeReport(val change: String, val applied: Boolean, val reason: String)

/** [committed] : la base a été modifiée. Sinon rien n'a changé, ni métamodèle ni modèle. */
data class MigrationResult(val changes: List<ChangeReport>, val committed: Boolean, val note: String = "") {
    val applied get() = if (committed) changes.filter { it.applied } else emptyList()
    val refused get() = changes.filter { !it.applied }

    fun lines(): List<String> {
        val lines = changes.map {
            val status = if (!it.applied) "REJECTED " else if (committed) "DONE     " else "CANCELLED"
            "$status ${it.change}: ${it.reason}"
        }
        val summary = if (committed) "METAMODEL AND MODEL MODIFIED: ${applied.size} of ${changes.size} change(s)"
        else "NOTHING WAS MODIFIED (neither metamodel nor model)${if (note.isEmpty()) "" else ": $note"}"
        return lines + summary
    }
}

/**
 * Modifie un métamodèle ET son modèle ensemble. Ce module est une couche en plus : sans appel à [evolve], l'API NeoMF
 * s'utilise comme avant.
 *
 * 1. dans une transaction, les modifications de l'utilisateur sont exécutées puis lues, et la transaction est ANNULÉE ;
 * 2. dans une nouvelle transaction, les changements acceptés sont rejoués sur le métamodèle et migrés sur le modèle ;
 * 3. quand un changement est refusé, la transaction est annulée et rejouée sans lui ni ce qui en dépend
 *    (les réponses déjà données sont réutilisées) ;
 * 4. le modèle est contrôlé contre le nouveau métamodèle, l'utilisateur confirme, et la transaction est validée.
 *
 * La base contient donc à la fin : le métamodèle d'avant + les changements acceptés, et un modèle conforme ; ou rien n'a changé.
 */
class CoEvolution(
    private val newManager: () -> IGraphManager,
    private val decider: Decider = ConsoleDecider,
    private val confirm: (List<ChangeReport>) -> Boolean = ConsoleDecider::confirm,
    private val packageId: Long? = null // limite la lecture du métamodèle à un paquetage
) {
    /** Ce que les modifications de l'utilisateur ont donné, avant leur annulation. */
    private class Capture(
        val before: MetamodelSnapshot, val after: MetamodelSnapshot, val written: Map<Long, MetaNode>,
        val unhandled: List<String>, val newInNewPackage: Set<Long>
    )

    /**
     * [changes] modifie le métamodèle avec l'API NeoMF, sur le gestionnaire reçu (et sur lui seul : un autre gestionnaire
     * écrirait hors de la co-évolution). Il ne doit modifier que le métamodèle.
     */
    fun evolve(changes: (IGraphManager) -> Unit): MigrationResult = newManager().use { db ->
        try {
            migrate(db, capture(db, changes))
        } finally {
            if (db.inTransaction) db.rollback() // une erreur en cours de route ne laisse aucune trace
        }
    }

    private fun capture(db: IGraphManager, changes: (IGraphManager) -> Unit): Capture {
        db.beginTransaction()
        val before = Metamodel.read(db, packageId)
        val dumpBefore = Metamodel.dump(db, packageId)
        db.clearCache()
        changes(db)
        check(db.inTransaction) { "the changes must not commit or roll back the transaction" }
        db.saveChanges()
        db.clearCache()
        val after = Metamodel.read(db, packageId)
        val dumpAfter = Metamodel.dump(db, packageId)
        db.rollback()
        val newPackages = dumpAfter.values.filter { it.label == "EPackage" && it.id !in dumpBefore }
        return Capture(before, after, dumpAfter, Metamodel.unhandledChanges(dumpBefore, dumpAfter),
            newPackages.flatMap { p -> p.links.map { it.second } }.toSet())
    }

    private fun migrate(db: IGraphManager, capture: Capture): MigrationResult {
        val before = capture.before
        val set = ChangeSet(before, capture.after)
        val graph = ModelGraph(db)
        val analyzer = Analyzer(db, graph)
        val executor = Executor(db, graph)
        val conformity = Conformity(graph)
        val violationsBefore = conformity.violations(before)
        val shared = graph.sharedClassNames(before) // lu avant toute écriture

        val refused = linkedMapOf<Change, String>()
        for (id in capture.newInNewPackage) refused[Change(ChangeKind.CREATE, id)] = "created in a new package: not supported"
        val answers = hashMapOf<Pair<Change, String>, Decision>()
        val unhandled = capture.unhandled.map { ChangeReport(it, false, "not handled by the co-evolution: change the metamodel with the API") }

        replay@ while (true) {
            val target = set.closeOver(refused)
            val steps = Diff.between(before, target)
            val unsupported = steps.mapNotNull { step ->
                val change = step.change?.takeIf { it !in refused } ?: return@mapNotNull null
                val reason = if (step.element == null) step.note else step.ambiguity(shared)
                reason?.let { change to it }
            }
            if (unsupported.isNotEmpty()) {
                for ((change, reason) in unsupported) refused.getOrPut(change) { reason }
                continue
            }
            // une incohérence qu'aucun changement n'explique (défaut déjà présent dans le métamodèle) : rien n'est écrit
            val inconsistencies = steps.filter { it.element == null }.map { it.note }
            if (inconsistencies.isNotEmpty()) {
                val report = set.changes.map { ChangeReport(set.describe(it), false, refused[it] ?: "not applied") } + unhandled
                return MigrationResult(report, false, inconsistencies.joinToString("; "))
            }

            db.beginTransaction()
            val writer = MetamodelWriter(db, target, capture.written)
            val done = linkedMapOf<Change, String>()
            for (step in steps) {
                val change = step.change!!
                val assessment = analyzer.assess(step)
                val decision = when (assessment.verdict) {
                    Verdict.SAFE -> Decision(Choice.APPLY)
                    Verdict.REJECTED -> Decision(Choice.REJECT)
                    Verdict.NEEDS_DECISION -> answers.getOrPut(change to assessment.reason) {
                        decider.decide(step, assessment).also {
                            require(it.choice in assessment.options) { "Choice ${it.choice} is not allowed for ${step.element}" }
                        }
                    }
                }
                var failure = if (decision.choice != Choice.REJECT) null
                else if (assessment.verdict == Verdict.REJECTED) assessment.reason else "refused by the user (${assessment.reason})"
                if (failure == null) try {
                    writer.write(step)
                    executor.apply(step, decision)
                    db.saveChanges()
                } catch (e: IllegalArgumentException) { // réponse invalide (identifiant inconnu...)
                    failure = e.message ?: "invalid answer"
                }
                if (failure != null) {
                    refused[change] = failure
                    db.rollback()
                    continue@replay
                }
                done[change] = assessment.reason
            }
            writer.link()
            val written = Metamodel.read(db, packageId).describe()
            val expected = target.describe()

            val report = set.changes.mapNotNull { change ->
                val reason = refused[change] ?: done[change]
                reason?.let { ChangeReport(set.describe(change), change !in refused, it) }
            } + unhandled
            if (written != expected) {
                db.rollback()
                return MigrationResult(report, false, "the metamodel written differs from the expected one: " +
                    "missing ${expected - written.toSet()}, unexpected ${written - expected.toSet()}")
            }
            val violations = conformity.newViolations(before, violationsBefore, target)
            if (violations.isNotEmpty()) {
                db.rollback()
                return MigrationResult(report, false, "the model would not conform to the metamodel: ${violations.joinToString("; ")}")
            }
            if (report.none { it.applied }) {
                db.rollback()
                return MigrationResult(report, false, "no change to apply")
            }
            if (!confirm(report)) {
                db.rollback()
                return MigrationResult(report, false, "cancelled by the user")
            }
            db.commit()
            return MigrationResult(report, true)
        }
    }
}
