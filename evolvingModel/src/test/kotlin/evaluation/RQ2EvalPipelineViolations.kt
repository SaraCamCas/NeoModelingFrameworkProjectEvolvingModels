package evaluation
import geodes.sms.nmf.evolution.pipeline.Choice
import kotlin.random.Random
import geodes.sms.neo4j.io.controllers.IGraphManager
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

class RQ2EvalPipelineViolations {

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
    fun allChanges() {
        val names = listOf("mprologTermReference")
            .filter { it.isNotBlank() } // metamodel name

        val count = ModelGraph.fromCredentials().use { it.scalar("MATCH (n) RETURN count(n)") }
        check(count == 0L) { "The database is not empty" }

        val file = File("../EvaluationExtension/results/RQ2Correctness/violations_debug.csv")
        file.parentFile.mkdirs()
        file.writeText("metamodel,instance,change,verdict,committed,reason,note,time," +
                "objects_before,objects_after,values_before,values_after,violations_before,violations_after\n")

        // text between quotes, so a comma does not split the column
        fun quote(text: String) = "\"" + text.replace("\"", "'").replace("\n", " ") + "\""

        for (name in names){ // metamodel name

            val folder = File("../EvaluationExtension/dataset/$name")
            val instances = folder.walkTopDown()
                .filter { it.extension == "xmi" }
                .map { it.relativeTo(folder).path.removeSuffix(".xmi") }
                .toList() // turn each File into text, example: "model0/result0_100"


            for (instance in instances) {

                // load
                loadIntoEmptyDatabase(name, instance) // Loads ecore (the metamodel) and xmi (the instance)

                // measure before
                val before = measure()
                val mm = Metamodel(newDb).snapshot() // what the metamodel contains

                // asked, coEvolution
                val askedReasons = hashSetOf<String>() // the cases where a decision was needed
                val coEvolution = CoEvolution(
                    newDb,
                    decider = Decider { _, assessment ->
                        askedReasons.add(assessment.reason)
                        // first answer that applies the change by itself
                        val choice = assessment.options.firstOrNull {
                            it != Choice.REJECT && it != Choice.LINK_TO_EXISTING
                        } ?: Choice.REJECT
                        Decision(choice, assessment.suggestedValue)
                    },
                    confirm = { true }
                )

                // All changes
                var rows: List<String> // one per change: change, verdict, committed, reason, note
                val start = System.currentTimeMillis()
                try {
                    val result = coEvolution.evolve { db ->
                        val random = Random(42) // same seed, same picks for every instance

                        // free = classes with no subclass and no reference to them: safe to delete
                        val free = mm.classes.values.filter { cls ->
                            mm.classes.values.none { cls.id in it.superTypes } &&
                                    mm.references.values.none { it.target == cls.id }
                        }.sortedBy { it.name }.shuffled(random)
                        val c = free[0] // the class we modify
                        val gone = free[1] // the class we delete

                        val goneParent = mm.classes.values.sortedBy { it.name }.firstOrNull { cls ->
                            mm.classes.values.any { cls.id in it.superTypes } &&
                                    mm.references.values.none { it.target == cls.id }
                        } // the class with subclasses and no reference

                        val attributes = mm.attributes.values.filter { it.owner != gone.id && it.owner != goneParent?.id }
                            .sortedBy { mm.classes.getValue(it.owner).name + it.name }.shuffled(random)
                        val a = attributes[0] // the attribute we modify
                        val goneA = attributes[1] // the attribute we delete

                        val references = mm.references.values.filter { it.owner != gone.id && it.owner != goneParent?.id && it.target != null }
                            .sortedBy { mm.classes.getValue(it.owner).name + it.name }.shuffled(random)
                        val r = references[0] // the reference we modify
                        val goneR = references[1] // the reference we delete

                        val others = mm.classes.values
                            .filter { it.id != c.id && it.id != gone?.id && it.id != goneParent?.id }
                            .sortedBy { it.name }

                        val pickedClass = db.loadNode(c.id, "EClass")
                        val attribute = db.loadNode(a.id, "EAttribute")
                        val reference = db.loadNode(r.id, "EReference")

                        // CLASSES
                        // create a class
                        db.loadNodes("EPackage", Int.MAX_VALUE) { it }.first()
                            .createChild("eClassifiers", "EClass").putProperty("name", "NewClass")
                        // rename a class
                        pickedClass.putProperty("name", "${c.name}Renamed")
                        // delete a class
                        db.loadNode(gone.id, "EClass").remove()
                        if (goneParent != null) db.loadNode(goneParent.id, "EClass").remove()
                        // change abstract
                        pickedClass.putProperty("abstract", !c.abstract)
                        // add a superclass
                        val parent = others.filter { it.id !in c.superTypes }.random(random)
                        pickedClass.createOutRef("eSuperTypes", db.loadNode(parent.id, "EClass"))

                        // ATTRIBUTES
                        // create an optional attribute
                        val optional = pickedClass.createChild("eAttributes", "EAttribute")
                        optional.putProperty("name", "newOptional")
                        optional.putProperty("eType", "EString")
                        // create a mandatory attribute
                        val mandatory = pickedClass.createChild("eAttributes", "EAttribute")
                        mandatory.putProperty("name", "newMandatory")
                        mandatory.putProperty("eType", "EInt")
                        mandatory.putProperty("lowerBound", 1)
                        // rename an attribute
                        attribute.putProperty("name", "${a.name}Renamed")
                        // change an attribute type
                        attribute.putProperty("eType", if (a.type == "EInt") "EString" else "EInt")
                        // change an attribute bound
                        attribute.putProperty("lowerBound", if (a.lowerBound == 0) 1 else 0)
                        // delete an attribute
                        db.loadNode(goneA.id, "EAttribute").remove()

                        // REFERENCES
                        // create a reference
                        val newReference = pickedClass.createChild("eReferences", "EReference")
                        newReference.putProperty("name", "newReference")
                        newReference.putProperty("containment", false)
                        newReference.putProperty("lowerBound", 0)
                        newReference.putProperty("upperBound", 1)
                        newReference.createOutRef("eReferenceType", db.loadNode(others.random(random).id, "EClass"))
                        // rename a reference
                        reference.putProperty("name", "${r.name}Renamed")
                        // delete a reference
                        db.loadNode(goneR.id, "EReference").remove()
                        // change a reference target
                        val newTarget = others.filter { it.id != r.target }.random(random)
                        reference.removeOutRef("eReferenceType", db.loadNode(r.target!!, "EClass"))
                        reference.createOutRef("eReferenceType", db.loadNode(newTarget.id, "EClass"))
                        // change the lower bound
                        reference.putProperty("lowerBound", if (r.lowerBound == 0) 1 else 0)
                        // change the upper bound
                        reference.putProperty("upperBound", if (r.upperBound == 1) -1 else 1)
                        // change containment
                        reference.putProperty("containment", !r.containment)
                    }

                    rows = result.changes.map {
                        val verdict = when {
                            !it.applied -> "REJECTED"
                            it.reason in askedReasons -> "NEEDS_DECISION"
                            else -> "SAFE"
                        }
                        "${quote(it.change)},$verdict,${result.committed},${quote(it.reason)},${quote(result.note)}"
                    }
                } catch (e: Exception) { // a crash is also a result
                    rows = listOf(",ERROR,false,${quote(e.message.toString())},")
                }
                val time = System.currentTimeMillis() - start

                // measure after
                val after = measure()

                // one CSV line per change
                // time and counts are for all the changes together
                for (row in rows) {
                    val line = "$name,$instance,$row,$time,${before.objects},${after.objects}," +
                            "${before.values},${after.values},${before.violations},${after.violations}"
                    file.appendText(line + "\n")
                    println("RESULT $line")
                }
            }
        }
    }

    private fun measure(): State = ModelGraph.fromCredentials().use { graph ->
        val metamodel = Metamodel(newDb).snapshot()
        val found = Conformity(graph).violations(metamodel).values
        found.forEach { println("VIOLATION ${it.message}") }
        State(
            graph.scalar("$instanceNodes RETURN count(n)"),
            graph.scalar("$instanceNodes RETURN sum(size(keys(n)))"),
            found.map { it.count }.sum()
        )
    }

    private fun loadIntoEmptyDatabase(name: String, instance: String) {

        val ecorePath = "../Evaluation/dataset/metamodels/$name.ecore"
        Resource.Factory.Registry.INSTANCE.extensionToFactoryMap["ecore"] = EcoreResourceFactoryImpl()
        val ecore = ResourceSetImpl().getResource(URI.createFileURI(File(ecorePath).absolutePath), true)
        val metamodel = ecore.contents[0] as EPackage
        EPackage.Registry.INSTANCE[metamodel.nsURI] = metamodel

        val writer = GraphBatchWriter(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)
        writer.clearDB()
        EmfModelLoader.load(ecorePath, writer)
        EmfModelLoader.load("../EvaluationExtension/dataset/$name/$instance.xmi", writer)
        writer.close()
    }
}