import geodes.sms.nmf.evolution.dsl2.ClassElem
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.pipeline.Assessment
import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.ConsoleDecider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.Step
import geodes.sms.nmf.evolution.pipeline.Verdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Les réponses tapées à la console. Sans base de données. */
internal class ConsoleDeciderTest {
    private val step = Step(ClassElem(DeleteOp, "Person"))
    private val question = Assessment(Verdict.NEEDS_DECISION, "1 instance will be DELETED", listOf(Choice.APPLY, Choice.REJECT))

    private fun typed(text: String): Decision {
        val console = System.`in`
        System.setIn(text.byteInputStream())
        try { return ConsoleDecider.decide(step, question) } finally { System.setIn(console) }
    }

    @Test
    fun anythingButAValidNumberAsksAgain() {
        assertEquals(Choice.REJECT, typed("n\nnon\n\n7\n2\n").choice)
    }

    @Test
    fun aValidNumberIsTheChoice() {
        assertEquals(Choice.APPLY, typed("1\n").choice)
    }

    @Test
    fun endOfInputRefuses() {
        assertEquals(Choice.REJECT, typed("n\n").choice)
    }
}
