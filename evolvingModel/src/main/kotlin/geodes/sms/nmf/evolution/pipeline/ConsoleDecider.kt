package geodes.sms.nmf.evolution.pipeline

/** Le dialogue avec l'utilisateur dans la console : les questions de la migration et la confirmation finale. */
object ConsoleDecider : Decider {
    override fun decide(step: Step, assessment: Assessment): Decision {
        println("Breaking change: ${step.element}")
        println("  ${assessment.reason}")
        assessment.options.forEachIndexed { i, choice -> println("  ${i + 1}. $choice") }
        // pas de choix par défaut : le premier est souvent une suppression. Tout ce qui n'est pas un numéro proposé est redemandé
        var chosen: Choice? = null
        while (chosen == null) {
            print("Your choice (1-${assessment.options.size}): ")
            // fin du flux d'entrée : on ne supprime rien sans réponse
            val line = readLine() ?: return Decision(Choice.REJECT)
            chosen = line.trim().toIntOrNull()?.let { assessment.options.getOrNull(it - 1) }
        }
        val choice: Choice = chosen
        val prompt = when (choice) {
            Choice.APPLY_WITH_DEFAULT -> "Default value"
            Choice.LINK_TO_EXISTING -> "Id(s) of the instance(s) to link, separated by commas"
            else -> return Decision(choice)
        }
        print("$prompt [${assessment.suggestedValue}]: ")
        return Decision(choice, readLine()?.takeIf { it.isNotBlank() } ?: assessment.suggestedValue)
    }

    /** Demande à l'utilisateur de valider ce qui va être écrit. Fin du flux d'entrée : non. */
    fun confirm(changes: List<ChangeReport>): Boolean {
        println("\nThis will be written to the metamodel AND the model:")
        changes.filter { it.applied }.forEach { println("  + ${it.change}") }
        val refused = changes.filter { !it.applied }
        if (refused.isNotEmpty()) println("This will NOT be written:")
        refused.forEach { println("  - ${it.change}: ${it.reason}") }
        print("Commit? [y/n]: ")
        return readLine()?.trim()?.lowercase() in listOf("y", "yes", "o", "oui")
    }
}
