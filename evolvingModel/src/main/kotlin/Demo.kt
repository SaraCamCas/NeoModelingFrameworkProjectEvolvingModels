import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.neo4j.io.type.AsObject
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.Diff
import geodes.sms.nmf.evolution.pipeline.ModelMigration
import java.util.logging.Level
import java.util.logging.Logger

/*
 * Interactive co-evolution demo: a menu with one case per metamodel change. Each case does exactly what a user does:
 *
 *     val before = metamodel.snapshot()
 *     ... change the metamodel with the NMF API, then saveChanges() ...
 *     val after = metamodel.snapshot()
 *     ModelMigration(model).migrate(before, after)
 *
 * Each case creates its own small metamodel and model ("Demo..." labels) and deletes them at the end.
 * Run:  .\gradlew.bat :evolvingModel:demo --console=plain -q
 */

private const val PACKAGE_NAME = "demoCoevolution"
private val INSTANCE_LABELS = listOf("DemoBook", "DemoNovel", "DemoAuthor", "DemoPublication", "DemoPublisher")
private val PROPERTIES = listOf("title", "heading", "year", "pages", "isbn", "summary", "genre", "language", "name")

private const val LABEL_FILTER = "n:DemoBook OR n:DemoNovel OR n:DemoAuthor OR n:DemoPublication OR n:DemoPublisher"
private const val QUERY_TABLE =
    "MATCH (n) WHERE $LABEL_FILTER RETURN labels(n)[0] AS class, properties(n) AS data ORDER BY class"

// ===================================================================== test cases

/** Identifiers of the elements of the demo metamodel, used to load them with the NMF API. */
private class Ids(
    val pkg: Long, val book: Long, val author: Long,
    val title: Long, val year: Long, val pages: Long, val isbn: Long, val summary: Long,
    val authorReference: Long
)

private class Scenario(
    val title: String,
    val kind: String,    // shown in the menu
    val inNeo4j: String, // what to expect in the model
    val changeMetamodel: (IGraphManager, Ids) -> Unit
)

private val scenarios = listOf(
    Scenario("Create a class (DemoPublisher)", "nothing to change",
        "nothing changes: a new class has no instance.") { db, ids ->
        db.loadNode(ids.pkg, "EPackage").createChild("eClassifiers", "EClass").putProperty("name", "DemoPublisher")
    },
    Scenario("Rename a class (DemoBook -> DemoPublication)", "changes data",
        "the two DemoBook nodes get the label DemoPublication.") { db, ids ->
        db.loadNode(ids.book, "EClass").putProperty("name", "DemoPublication")
    },
    Scenario("Delete a class (DemoAuthor)", "rejected",
        "nothing changes: class deletion is rejected.") { db, ids ->
        db.loadNode(ids.pkg, "EPackage").removeChild("eClassifiers", db.loadNode(ids.author, "EClass"))
    },
    Scenario("Change superclasses (DemoAuthor extends DemoBook)", "rejected",
        "nothing changes: superclass changes are rejected.") { db, ids ->
        db.loadNode(ids.author, "EClass").createOutRef("eSuperTypes", db.loadNode(ids.book, "EClass"))
    },
    Scenario("Create an optional attribute (language)", "nothing to change",
        "nothing changes: an optional attribute needs no value.") { db, ids ->
        val language = db.loadNode(ids.book, "EClass").createChild("eAttributes", "EAttribute")
        language.putProperty("name", "language")
        language.putProperty("eType", "EString")
    },
    Scenario("Create a mandatory attribute (language)", "question",
        "answer 1 then a value such as en: the three books get it. Answer 2: nothing changes.") { db, ids ->
        val language = db.loadNode(ids.book, "EClass").createChild("eAttributes", "EAttribute")
        language.putProperty("name", "language")
        language.putProperty("eType", "EString")
        language.putProperty("lowerBound", 1)
    },
    Scenario("Rename an inherited attribute (title -> heading)", "changes data",
        "title becomes heading on the books AND on the novel.") { db, ids ->
        db.loadNode(ids.title, "EAttribute").putProperty("name", "heading")
    },
    Scenario("Change a type, all values convertible (pages: EString -> EInt)", "changes data",
        "pages loses its quotes: it is now a number.") { db, ids ->
        db.loadNode(ids.pages, "EAttribute").putProperty("eType", "EInt")
    },
    Scenario("Change a type, one value not convertible (year -> EInt)", "question",
        "answer 1: years become numbers and \"unknown\" becomes the default. Answer 2: nothing changes.") { db, ids ->
        db.loadNode(ids.year, "EAttribute").putProperty("eType", "EInt")
    },
    Scenario("Delete an attribute that has values (isbn)", "question",
        "answer 1: isbn disappears. Answer 2: nothing changes.") { db, ids ->
        db.loadNode(ids.book, "EClass").removeChild("eAttributes", db.loadNode(ids.isbn, "EAttribute"))
    },
    Scenario("Delete an attribute without values (summary)", "nothing to change",
        "nothing changes: no node has a summary.") { db, ids ->
        db.loadNode(ids.book, "EClass").removeChild("eAttributes", db.loadNode(ids.summary, "EAttribute"))
    },
    Scenario("Make an attribute mandatory (lower bound of title: 0 -> 1)", "rejected",
        "nothing changes: bound changes are rejected.") { db, ids ->
        db.loadNode(ids.title, "EAttribute").putProperty("lowerBound", 1)
    },
    Scenario("Create a reference (DemoAuthor.works)", "rejected",
        "nothing changes: references are rejected.") { db, ids ->
        val works = db.loadNode(ids.author, "EClass").createChild("eReferences", "EReference")
        works.putProperty("name", "works")
        works.createOutRef("eReferenceType", db.loadNode(ids.book, "EClass"))
    },
    Scenario("Rename a reference (author -> writer)", "rejected",
        "nothing changes: the relationship keeps the name author.") { db, ids ->
        db.loadNode(ids.authorReference, "EReference").putProperty("name", "writer")
    },
    Scenario("Delete a reference (author)", "rejected",
        "nothing changes: the relationship stays.") { db, ids ->
        db.loadNode(ids.book, "EClass").removeChild("eReferences", db.loadNode(ids.authorReference, "EReference"))
    },
    Scenario("Move an attribute (isbn from DemoBook to DemoAuthor)", "question",
        "seen as a deletion plus a creation. Answer 1: the isbn values are lost.") { db, ids ->
        db.loadNode(ids.book, "EClass").removeChild("eAttributes", db.loadNode(ids.isbn, "EAttribute"))
        val isbn = db.loadNode(ids.author, "EClass").createChild("eAttributes", "EAttribute")
        isbn.putProperty("name", "isbn")
        isbn.putProperty("eType", "EString")
    },
    Scenario("Several changes at once", "question",
        "new label DemoPublication, title becomes heading, then one question for isbn and one for year.") { db, ids ->
        val book = db.loadNode(ids.book, "EClass")
        book.putProperty("name", "DemoPublication")
        db.loadNode(ids.title, "EAttribute").putProperty("name", "heading")
        db.loadNode(ids.year, "EAttribute").putProperty("eType", "EInt")
        book.removeChild("eAttributes", db.loadNode(ids.isbn, "EAttribute"))
    },
    Scenario("Swap two names (title <-> isbn)", "DANGER",
        "accepted without warning, but one of the two values is LOST (known limit: ordering).") { db, ids ->
        db.loadNode(ids.title, "EAttribute").putProperty("name", "isbn")
        db.loadNode(ids.isbn, "EAttribute").putProperty("name", "title")
    },
    Scenario("Change the upperBound of an attribute", "not detected",
        "nothing changes: the snapshot does not read this property.") { db, ids ->
        db.loadNode(ids.title, "EAttribute").putProperty("upperBound", -1)
    }
)

// ===================================================================== execution

fun main() {
    // the Neo4j driver logs INFO lines on every connection: keep warnings only
    Logger.getLogger("").handlers.forEach { it.level = Level.WARNING }
    if (!databaseIsReady()) return

    while (true) {
        println("\n==================== TEST CASES ====================")
        scenarios.forEachIndexed { i, s -> println("%2d. %-62s [%s]".format(i + 1, s.title, s.kind)) }
        print("Case number (q to quit): ")
        val input = readLine()?.trim() ?: return
        if (input == "q") return
        if (input.isEmpty()) continue
        val scenario = input.toIntOrNull()?.let { scenarios.getOrNull(it - 1) }
        if (scenario == null) println("Invalid choice.") else runScenario(scenario)
    }
}

private fun runScenario(scenario: Scenario) {
    val ids = createDemo()
    try {
        println("\n=== ${scenario.title}")
        println("Expected in Neo4j: ${scenario.inNeo4j}")
        printModel("BEFORE")
        pause("PAUSE 1/2 - The data is created. Run this query in Neo4j Browser:\n  $QUERY_TABLE")

        // ---------- the co-evolution API, as a user calls it
        val metamodel = Metamodel({ newManager() }, ids.pkg)
        val before = metamodel.snapshot()
        newManager().use { db ->
            scenario.changeMetamodel(db, ids) // plain NMF API
            db.saveChanges()
        }
        val after = metamodel.snapshot()

        val changes = Diff.between(before, after) // only to show the DSL; migrate() computes it again
        println("\nChanges between the two snapshots (DSL):")
        if (changes.isEmpty()) println("  none")
        changes.forEach { println("  ${it.element ?: "not supported: ${it.note}"}") }

        println("\nmigrate(model, before, after)")
        newManager().use { model -> ModelMigration(model).migrate(before, after).forEach { println(">>> $it") } }

        printModel("AFTER")
        pause("PAUSE 2/2 - Run the query again and compare. Enter will delete the data of this case.")


    } catch (e: Exception) {
        println("ERROR during this case: $e")
    } finally {
        cleanUp(ids.pkg)
    }
}

private fun newManager() =
    IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)

/** Checks that Neo4j answers and that no demo data is left over (nothing is deleted without telling you). */
private fun databaseIsReady(): Boolean {
    val leftovers = try {
        newManager().use { db ->
            INSTANCE_LABELS.any { db.loadNodes(it, 1) { n -> n }.isNotEmpty() } ||
                db.loadNodes("EPackage", Int.MAX_VALUE) { it }.any { it.getProperty("name", AsString) == PACKAGE_NAME }
        }
    } catch (e: Exception) {
        println("Cannot read Neo4j (${DBCredentials.dbUri}). Check that the database is running,")
        println("that config/src/main/kotlin/DBCredentials.kt holds its password, and that the APOC plugin is installed.")
        println(e.message)
        return false
    }
    if (leftovers) {
        println("Data from a previous demo is left over. Delete it in Neo4j Browser (one query at a time):")
        println("  MATCH (n) WHERE $LABEL_FILTER DETACH DELETE n")
        println("  MATCH (:EPackage {name:'$PACKAGE_NAME'})-[*0..{containment:true}]->(n) DETACH DELETE n")
    }
    return !leftovers
}

/** Creates the initial metamodel and model. */
private fun createDemo(): Ids = newManager().use { db ->
    // ---------- metamodel
    val pkg = db.createNode("EPackage")
    pkg.putProperty("name", PACKAGE_NAME)

    fun eClass(name: String): INodeController =
        pkg.createChild("eClassifiers", "EClass").also { it.putProperty("name", name) }

    fun eAttribute(owner: INodeController, name: String): INodeController =
        owner.createChild("eAttributes", "EAttribute").also {
            it.putProperty("name", name)
            it.putProperty("eType", "EString")
        }

    val book = eClass("DemoBook")
    val novel = eClass("DemoNovel")
    val author = eClass("DemoAuthor")
    novel.createOutRef("eSuperTypes", book)

    val title = eAttribute(book, "title")
    val year = eAttribute(book, "year")
    val pages = eAttribute(book, "pages")
    val isbn = eAttribute(book, "isbn")
    val summary = eAttribute(book, "summary")
    eAttribute(novel, "genre")
    eAttribute(author, "name")

    val authorReference = book.createChild("eReferences", "EReference")
    authorReference.putProperty("name", "author")
    authorReference.putProperty("containment", false)
    authorReference.putProperty("lowerBound", 0)
    authorReference.putProperty("upperBound", 1)
    authorReference.createOutRef("eReferenceType", author)

    // ---------- model: two books, one novel (subclass) and its author
    fun instance(label: String, vararg values: Pair<String, String>): INodeController {
        val node = db.createNode(label)
        for ((name, value) in values) node.putProperty(name, value)
        return node
    }
    instance("DemoBook", "title" to "Emma", "year" to "1815", "pages" to "474", "isbn" to "111")
    instance("DemoBook", "title" to "Beowulf", "year" to "unknown", "pages" to "300")
    val dune = instance("DemoNovel", "title" to "Dune", "year" to "1965", "pages" to "412", "isbn" to "222", "genre" to "SF")
    dune.createOutRef("author", instance("DemoAuthor", "name" to "Herbert"))

    db.saveChanges() // the identifiers are known after this
    Ids(pkg._id, book._id, author._id, title._id, year._id, pages._id, isbn._id, summary._id, authorReference._id)
}

/** Prints the instances as they are in the database. Text is quoted, numbers are not. */
private fun printModel(moment: String) = newManager().use { db ->
    println("\nModel in Neo4j ($moment):")
    for (label in INSTANCE_LABELS) {
        for (node in db.loadNodes(label, 100) { it }) {
            val values = PROPERTIES.mapNotNull { name ->
                node.getProperty(name, AsObject)?.let { value -> "$name=" + if (value is String) "\"$value\"" else "$value" }
            }
            println("  ($label) ${values.joinToString(", ")}")
        }
    }
}

/** Waits for Enter. Anything typed here is refused, so that a case number is not swallowed by a pause. */
private fun pause(message: String) {
    println("\n$message")
    print("[Press Enter] ")
    while (true) {
        val typed = readLine() ?: return
        if (typed.isBlank()) return
        print("This is a pause, not the menu: type nothing, just press Enter. ")
    }
}

private fun cleanUp(packageId: Long) = newManager().use { db ->
    for (label in INSTANCE_LABELS) db.loadNodes(label, Int.MAX_VALUE) { it }.forEach { it.remove() }
    db.loadNode(packageId, "EPackage").remove() // cascade: classes, attributes and references
    db.saveChanges()
    println("Data of this case deleted.")
}


