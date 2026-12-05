package geodes.sms.nmf.evolution.pipeline

data class Assessment(
    val verdict: Verdict,
    val reason: String,
    val options: List<Choice> = emptyList(),
    val suggestedValue: String? = null
)