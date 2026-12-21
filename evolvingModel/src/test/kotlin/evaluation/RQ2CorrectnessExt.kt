package evaluation
import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.nmf.evolution.pipeline.CoEvolution
import geodes.sms.nmf.evolution.pipeline.Conformity
import geodes.sms.nmf.evolution.pipeline.Decider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.ModelGraph
import geodes.sms.nmf.loader.emf2neo4j.EmfModelLoader
import geodes.sms.nmf.neo4j.io.GraphBatchWriter
import org.eclipse.emf.common.util.URI
import org.eclipse.emf.ecore.EPackage
import org.eclipse.emf.ecore.resource.Resource
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl
import org.junit.jupiter.api.Test
import java.io.File

class RQ2CorrectnessExt{

    private val newDb = {
        IGraphManager.getDefaultManager(
            DBCredentials.dbUri,
            DBCredentials.username,
            DBCredentials.password)
    }

    // nodes of the instance
    private val instanceNodes = "MATCH (n) WHERE NOT labels(n)[0] IN " +
            "['EPackage', 'EClass', 'EAttribute', 'EReference', 'EEnum', 'EEnumLiteral']"

    private data class State(
        val objects: Long, // nodes the instance has
        val values: Long, // attribute values are stored on those nodes
        val violations: Long) // times the instance breaks

    @Test
    fun oneChange() {
        val names = File("../EvaluationExtension/dataset/succeeded_metamodels.txt").readLines()
            .filter { it.isNotBlank() } // metamodel name

        for (name in names){
        val changeName = "rename class" // change to make

        val folder = File("../EvaluationExtension/dataset/$name")
        val instances = folder.walkTopDown()
            .filter { it.extension == "xmi" }
            .map { it.relativeTo(folder).path.removeSuffix(".xmi") }
            .toList() // turn each File into text, example: "model0/result0_100"

        val count = ModelGraph.fromCredentials().use { it.scalar("MATCH (n) RETURN count(n)") }
        check(count == 0L) { "The database is not empty" }

        for (instance in instances)    {

            // load
            loadIntoEmptyDatabase(name, instance) // Loads ecore (the metamodel) and xmi (the instance)

            // measure before
            val before = measure()

            // asked, coEvolution
            var asked = false // true when the pipeline needs a decision
            val coEvolution = CoEvolution(
                newDb,
                decider = Decider { _, assessment ->
                    asked = true
                    Decision(assessment.options.first(), assessment.suggestedValue) // always accept
                },
                confirm = { true }
            )

            // evolve (your change)
            val start = System.currentTimeMillis()
            val result = coEvolution.evolve { db ->
                // THE CHANGE
                db.loadNodes("EClass", Int.MAX_VALUE) { it }
                    .first { it.getProperty("name", AsString) == "waitDirective" }
                    .putProperty("name", "pauseDirective")
            }
            val time = System.currentTimeMillis() - start
            val after = measure()

            // measure after
            result.lines().forEach(::println)

            val verdict = when {
                result.applied.isEmpty() -> "REJECTED"
                asked -> "NEEDS_DECISION"
                else -> "SAFE"
            }
            val file = File("../EvaluationExtension/results/RQ2Correctness/results.csv")
            file.parentFile.mkdirs()
            if (!file.exists()) file.writeText(
                "metamodel,instance,change,verdict,time,objects_before,objects_after," +
                        "values_before,values_after,violations_before,violations_after\n"
            )
            val line = "$name,$instance,$changeName,$verdict,$time,${before.objects},${after.objects}," +
                    "${before.values},${after.values},${before.violations},${after.violations}"
            file.appendText(line + "\n")
            println("RESULT $line")
        }
    }
    }

    private fun measure(): State = ModelGraph.fromCredentials().use { graph ->
        val metamodel = Metamodel(newDb).snapshot()
        State(
            graph.scalar("$instanceNodes RETURN count(n)"),
            graph.scalar("$instanceNodes RETURN sum(size(keys(n)))"),
            Conformity(graph).violations(metamodel).values.map { it.count }.sum()
        )
    }

    private fun loadIntoEmptyDatabase(name: String, instance: String) {


        val ecorePath = "../Evaluation/dataset/metamodels/$name.ecore"
        Resource.Factory.Registry.INSTANCE.extensionToFactoryMap["ecore"] = EcoreResourceFactoryImpl()
        val ecore = ResourceSetImpl().getResource(URI.createFileURI(File(ecorePath).absolutePath), true)
        val metamodel = ecore.contents[0] as EPackage
        EPackage.Registry.INSTANCE[metamodel.nsURI] = metamodel

        val writer = GraphBatchWriter(
            DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)
        writer.clearDB() // remove the previous instance
        EmfModelLoader.load(ecorePath, writer)
        EmfModelLoader.load("../EvaluationExtension/dataset/$name/$instance.xmi", writer)
        writer.close()
    }
}