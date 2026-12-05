package geodes.sms.nmf.evolution.pipeline

object ConsoleDecider : Decider {
    override fun decide(step: Step, assessment: Assessment): Decision {
        println("Breaking change: ${step.element}")
        println("  ${assessment.reason}")
        assessment.options.forEachIndexed { i, choice -> println("  ${i + 1}. $choice") }
        print("Your choice [1]: ")
        val index = (readLine()?.toIntOrNull() ?: 1).coerceIn(1, assessment.options.size)
        val choice = assessment.options[index - 1]
        if (choice != Choice.APPLY_WITH_DEFAULT) return Decision(choice)
        print("Default value [${assessment.suggestedValue}]: ")
        return Decision(choice, readLine()?.takeIf { it.isNotBlank() } ?: assessment.suggestedValue)
    }
}