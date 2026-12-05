package geodes.sms.nmf.evolution.pipeline

fun interface Decider {
    fun decide(step: Step, assessment: Assessment): Decision
}