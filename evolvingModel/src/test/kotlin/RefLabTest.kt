import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * Joue tous les cas du RefLab (voir RefLab.kt) avec leurs réponses prévues. Nécessite Neo4j + APOC :
 * ignoré si la base est injoignable ou contient déjà des nœuds des labels de test.
 * Pour les regarder un par un dans Neo4j : .\gradlew.bat :evolvingModel:refLab --console=plain -q
 */
internal class RefLabTest {
    @TestFactory
    fun everyCase(): List<DynamicTest> {
        val problem = RefLab.databaseProblem()
        assumeTrue(problem == null, problem ?: "")
        return LabCases.all.map { case ->
            DynamicTest.dynamicTest("${case.group}: ${case.title}") {
                val result = RefLab.run(case, RefLab.Mode.AUTO)
                org.junit.jupiter.api.Assertions.assertTrue(result.passed, result.failures.joinToString("\n"))
            }
        }
    }
}
