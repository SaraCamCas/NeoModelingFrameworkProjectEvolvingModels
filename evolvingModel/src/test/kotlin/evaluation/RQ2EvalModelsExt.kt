package evaluation

import geodes.sms.nmf.loader.emf2neo4j.EmfModelLoader
import geodes.sms.nmf.neo4j.io.GraphBatchWriter
import org.eclipse.emf.common.util.URI
import org.eclipse.emf.ecore.EPackage
import org.eclipse.emf.ecore.resource.Resource
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl
import org.junit.jupiter.api.Test
import org.neo4j.driver.AuthTokens
import org.neo4j.driver.GraphDatabase
import java.io.File

class RQ2EvalModelsExt {
    private val dbUri = DBCredentials.dbUri
    private val username = DBCredentials.username
    private val password = DBCredentials.password

    @Test
    fun loadEvalData() {
        val rootDir = File("../EvaluationExtension/dataset")
        val metamodelDir = File("../Evaluation/dataset/metamodels")
        require(rootDir.exists() && rootDir.isDirectory) {
            "Directory not found: ${rootDir.absolutePath}"
        }

        // the runs below empty the database, so only start if it is already empty
        check(countNodes() == 0) { "The database is not empty" }

        // Iterate over each subfolder that is named after a metamodel
        val subfolders = rootDir.listFiles()
            ?.filter { it.isDirectory && File(metamodelDir, "${it.name}.ecore").exists() }
            ?: emptyList()
        println("Found ${subfolders.size} subfolders to process")

        val graphWriter = GraphBatchWriter(dbUri, username, password)
        for (subfolder in subfolders) {
            println("Processing subfolder: ${subfolder.name}")

            // the .xmi files need their metamodel to be registered first
            registerMetamodel(File(metamodelDir, "${subfolder.name}.ecore"))

            // Load all .xmi files in the same subfolder
            val filesToLoad = subfolder.walkTopDown()
                .filter { it.isFile && it.extension.equals("xmi", ignoreCase = true) }
                .map { it.absolutePath }
                .toList()

            println("Files to load in ${subfolder.name}: ${filesToLoad.size}")

            // 1 run for a first try, then change to 1..30
            for (i in 1..1) {
                graphWriter.clearDB()
                runEval(filesToLoad, graphWriter, i, "../EvaluationExtension/results/RQ2Models/",
                    subfolder.name)
            }

            // Reset database before next subfolder
            println("Resetting database for next subfolder")
            graphWriter.clearDB()
        }

        graphWriter.close()
    }

    fun runEval(files: List<String>, graphWriter: GraphBatchWriter, i: Int, baseEvalPath: String,
                metamodelName: String) {
        println("Running evaluation number: $i")

        // ONE folder per metamodel
        val folderResultPath = File(baseEvalPath, metamodelName)
        folderResultPath.mkdirs()

        val resFile = File(folderResultPath, "run_$i.csv")
        resFile.writeText("")
        resFile.appendText("model,ext,nodes,edges,time,mem\n")

        for (model in files) {
            try {
                garbageCollector()
                val beforeMemory = getUsedMemoryKB()
                val writeStartTime = System.currentTimeMillis()

                println("Loading model ${getModelName(model)}")

                val (nodeCount, edgeCount) = EmfModelLoader.load(model, graphWriter)
                val writeTime = System.currentTimeMillis() - writeStartTime
                val mem = getUsedMemoryKB() - beforeMemory

                resFile.appendText(
                    "${getModelName(model)},${File(model).extension},$nodeCount,$edgeCount,$writeTime,$mem\n"
                )
            } catch (e: Exception) {
                println("Error loading model: ${getModelName(model)} with message: ${e.message}")
            }
        }
    }

    // Helper functions
    fun registerMetamodel(ecoreFile: File) {
        Resource.Factory.Registry.INSTANCE.extensionToFactoryMap["ecore"] = EcoreResourceFactoryImpl()
        val ecore = ResourceSetImpl().getResource(URI.createFileURI(ecoreFile.absolutePath), true)
        val metamodel = ecore.contents[0] as EPackage
        EPackage.Registry.INSTANCE[metamodel.nsURI] = metamodel
    }

    fun countNodes(): Int {
        val login = AuthTokens.basic(username, password)
        GraphDatabase.driver(dbUri, login).use { driver ->
            driver.session().use { session ->
                return session.run("MATCH (n) RETURN count(n)").single()[0].asInt()
            }
        }
    }

    fun getModelName(model: String): String = File(model).name.removeSuffix(".xmi")

    fun getUsedMemoryKB(): Long {
        val runtime = Runtime.getRuntime()
        return (runtime.totalMemory() - runtime.freeMemory()) / 1024
    }

    fun garbageCollector() {
        System.gc()
        Thread.sleep(100)
    }
}