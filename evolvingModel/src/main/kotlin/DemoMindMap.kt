import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.neo4j.io.type.AsObject
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.MetamodelSnapshot
import geodes.sms.nmf.evolution.pipeline.Diff
import geodes.sms.nmf.evolution.pipeline.ModelMigration
import java.util.logging.Level
import java.util.logging.Logger

/*
 * Co-evolution demo on the MindMap example: a menu, one case per kind of metamodel change.
 *
 * For each case:
 *   1. the MindMap metamodel and the "Trip" model are recreated identically (initial state);
 *   2. PAUSE: show the metamodel + the model in Neo4j Browser (queries are printed);
 *   3. the metamodel is modified with the NMF API, then the co-evolution is run:
 *          val before = metamodel.snapshot()
 *          ... metamodel modification + saveChanges() ...
 *          val after = metamodel.snapshot()
 *          ModelMigration(model).migrate(before, after)
 *   4. PAUSE: show the result in Neo4j Browser;
 *   5. Enter: everything is deleted, the database goes back to its state before the case.
 *
 * Run all cases:  .\gradlew.bat :evolvingModel:demoMindMap --console=plain -q
 */

private const val MM_PACKAGE = "mindMapsDemo"

// Labels the instances can carry during the demo (Branch = renamed MainTopic).
private val MM_LABELS = listOf("MindMap", "CentralTopic", "MainTopic", "Branch", "SubTopic", "Marker", "Topic")
private val MM_PROPERTIES = listOf("title", "name", "label", "testNumber", "priority", "comment", "note")
private val MM_LABEL_FILTER = MM_LABELS.joinToString(" OR ") { "n:$it" }

private val QUERY_METAMODEL = "MATCH (p:EPackage {name:'$MM_PACKAGE'})-[r*1..3]->(x) RETURN p, r, x"
private val QUERY_MODEL = "MATCH (n) WHERE $MM_LABEL_FILTER OPTIONAL MATCH (n)-[r]->(m) RETURN n, r, m"
private val QUERY_MODEL_TABLE = "MATCH (n) WHERE $MM_LABEL_FILTER RETURN labels(n)[0] AS class, properties(n) AS data ORDER BY class"

/** Neo4j ids of the metamodel elements, by key: "Topic", "Topic.name", "SubTopic.crossRef"... */
private class MmIds(private val ids: Map<String, Long>) {
    operator fun get(key: String): Long = ids.getValue(key)
}

private class MmScenario(
    val group: String,
    val title: String,
    val kind: String,     // shown in the menu
    val inNeo4j: String,  // what to look for in Neo4j
    val plan: List<String> = emptyList(), // steps announced in the terminal before the case starts
    val change: (IGraphManager, MmIds) -> Unit
)

private fun IGraphManager.cls(ids: MmIds, key: String) = loadNode(ids[key], "EClass")
private fun IGraphManager.attr(ids: MmIds, key: String) = loadNode(ids[key], "EAttribute")
private fun IGraphManager.ref(ids: MmIds, key: String) = loadNode(ids[key], "EReference")

private fun INodeController.addAttribute(name: String, type: String, lowerBound: Int = 0) =
    createChild("eAttributes", "EAttribute").also {
        it.putProperty("name", name)
        it.putProperty("eType", type)
        it.putProperty("lowerBound", lowerBound)
    }

private val scenarios = listOf(
    // ------------------------------------------------------------------ classes
    MmScenario("Classes", "Create a class (Note)", "nothing to migrate",
        "nothing changes: a new class has no instance.") { db, ids ->
        db.loadNode(ids["pkg"], "EPackage").createChild("eClassifiers", "EClass").putProperty("name", "Note")
    },
    MmScenario("Classes", "Rename a class (MainTopic -> Branch)", "modifies data",
        "the 2 :MainTopic nodes become :Branch; their relationships and properties stay.") { db, ids ->
        db.cls(ids, "MainTopic").putProperty("name", "Branch")
    },
    MmScenario("Classes", "Delete a class (Marker)", "question + rejected",
        "the references markers and marker still point to Marker: reported as an invalid metamodel (rejected). Answer 1: the 2 markers are DELETED. Answer 2: nothing changes.") { db, ids ->
        db.loadNode(ids["pkg"], "EPackage").removeChild("eClassifiers", db.cls(ids, "Marker"))
    },
    MmScenario("Classes", "Change a super-class (SubTopic also inherits from Marker)", "rejected",
        "nothing changes: the super-class change is rejected.") { db, ids ->
        db.cls(ids, "SubTopic").createOutRef("eSuperTypes", db.cls(ids, "Marker"))
    },

    // ------------------------------------------------------------------ attributes
    MmScenario("Attributes", "Create an optional attribute (Topic.comment)", "nothing to migrate",
        "nothing changes: an optional attribute does not need a value.") { db, ids ->
        db.cls(ids, "Topic").addAttribute("comment", "EString")
    },
    MmScenario("Attributes", "Create a mandatory attribute (Topic.priority : EInt, bound 1)", "question",
        "answer 1 then a value (e.g. 1): the 5 topics get priority. Answer 2: nothing changes.") { db, ids ->
        db.cls(ids, "Topic").addAttribute("priority", "EInt", 1)
    },
    MmScenario("Attributes", "Rename an inherited attribute (Topic.name -> label)", "modifies data",
        "name becomes label on CentralTopic, MainTopic and SubTopic (subclasses of Topic).") { db, ids ->
        db.attr(ids, "Topic.name").putProperty("name", "label")
    },
    MmScenario("Attributes", "Change a type, all convertible (Topic.testNumber : ELong -> EString)", "modifies data",
        "testNumber: the numbers (12, 3, 7, 5) become text (quotes).") { db, ids ->
        db.attr(ids, "Topic.testNumber").putProperty("eType", "EString")
    },
    MmScenario("Attributes", "Change a type, non-convertible values (Topic.name : EString -> EInt)", "question",
        "answer 1 then 0: the names (\"Trip\"...) become 0. Answer 2: nothing changes.") { db, ids ->
        db.attr(ids, "Topic.name").putProperty("eType", "EInt")
    },
    MmScenario("Attributes", "Delete an attribute that has values (Marker.name)", "question",
        "answer 1: name disappears from the 2 Markers. Answer 2: nothing changes.") { db, ids ->
        db.cls(ids, "Marker").removeChild("eAttributes", db.attr(ids, "Marker.name"))
    },
    MmScenario("Attributes", "Delete an attribute without values (Topic.note)", "nothing to migrate",
        "nothing changes in the model: no node has a note.") { db, ids ->
        db.cls(ids, "Topic").removeChild("eAttributes", db.attr(ids, "Topic.note"))
    },
    MmScenario("Attributes", "Move an attribute (testNumber from Topic to Marker)", "question",
        "seen as a deletion + a creation: answer 1 -> the testNumber values are LOST.") { db, ids ->
        db.cls(ids, "Topic").removeChild("eAttributes", db.attr(ids, "Topic.testNumber"))
        db.cls(ids, "Marker").addAttribute("testNumber", "ELong")
    },

    // ------------------------------------------------------------------ references
    MmScenario("References", "Rename a reference (SubTopic.crossRef -> related)", "modifies data",
        "the relationship Quebec -> Montreal is now called related (it was crossRef); its other properties stay.") { db, ids ->
        db.ref(ids, "SubTopic.crossRef").putProperty("name", "related")
    },

    MmScenario("References", "Delete a reference (SubTopic.crossRef)", "question",
        "answer 1: the crossRef relationship Quebec -> Montreal disappears, both nodes stay. Answer 2: nothing changes.") { db, ids ->
        db.cls(ids, "SubTopic").removeChild("eReferences", db.ref(ids, "SubTopic.crossRef"))
    },
    MmScenario("References", "Delete a containment reference (CentralTopic.mainTopics)", "question: data loss",
        "answer 1: the 2 main topics, their 2 sub topics and the marker 'urgent' are DELETED (5 nodes). Answer 2: nothing changes.") { db, ids ->
        db.cls(ids, "CentralTopic").removeChild("eReferences", db.ref(ids, "CentralTopic.mainTopics"))
    },

    MmScenario("References", "Create an optional reference (Topic.links -> Topic)", "nothing to migrate",
        "nothing changes: a new optional reference needs no link. More reference cases: .\\gradlew.bat :evolvingModel:refLab --console=plain -q") { db, ids ->
        val links = db.cls(ids, "Topic").createChild("eReferences", "EReference")
        links.putProperty("name", "links")
        links.putProperty("containment", false)
        links.putProperty("lowerBound", 0)
        links.putProperty("upperBound", -1)
        links.createOutRef("eReferenceType", db.cls(ids, "Topic"))
    },

    // ------------------------------------------------------------------ rejected
    MmScenario("Rejected", "Make an attribute mandatory (bound of Topic.name: 0 -> 1)", "rejected",
        "nothing changes: the bound change is rejected.") { db, ids ->
        db.attr(ids, "Topic.name").putProperty("lowerBound", 1)
    },

    // ------------------------------------------------------------------ combinations and limits
    MmScenario("Combinations", "Several changes at once", "questions",
        "MainTopic -> Branch, name -> label, then a question for Marker.name, then one for priority (mandatory).",
        plan = listOf(
            "Rename class MainTopic -> Branch",
            "Rename attribute Topic.name -> label",
            "Create mandatory attribute Topic.priority : EInt (bound 1)",
            "Delete attribute Marker.name"
        )) { db, ids ->
        db.cls(ids, "MainTopic").putProperty("name", "Branch")
        db.attr(ids, "Topic.name").putProperty("name", "label")
        db.cls(ids, "Topic").addAttribute("priority", "EInt", 1)
        db.cls(ids, "Marker").removeChild("eAttributes", db.attr(ids, "Marker.name"))
    },
    MmScenario("Known limits", "Swap two names (Topic.name <-> Topic.testNumber)", "DANGER",
        "accepted without warning, but values are LOST (known limit: order of the steps).") { db, ids ->
        db.attr(ids, "Topic.name").putProperty("name", "testNumber")
        db.attr(ids, "Topic.testNumber").putProperty("name", "name")
    },
    MmScenario("Known limits", "Change upperBound of an attribute (Topic.name)", "not detected",
        "nothing changes: the snapshot does not read this property.") { db, ids ->
        db.attr(ids, "Topic.name").putProperty("upperBound", -1)
    }
)

/**
 * Selection for the presentation, in storytelling order: from the simplest to the riskiest.
 * Each entry is the beginning of the title of a case of the full list above.
 */
private val SELECTION = listOf(
    "Rename a class",                        // 1. the model follows the metamodel (labels)
    "Rename an inherited attribute",         // 2. propagation through inheritance
    "Change a type, all convertible",        // 3. automatic conversion of the values
    "Create a mandatory attribute",          // 4. question: default value
    "Change a type, non-convertible",        // 5. question: replacement value
    "Delete an attribute that has values",   // 6. question: data loss
    "Several changes",                       // 7. the whole pipeline in one migration
    "Delete a class"                         // 8. invalid metamodel reported + question
)

// ===================================================================== run

/**
 * No argument: all the cases. With the argument "selection": only those of [SELECTION].
 * Run the selection:  .\gradlew.bat :evolvingModel:demoMindMapSelection --console=plain -q
 */
fun main(args: Array<String>) {
    // the Neo4j driver writes INFO lines at each connection: keep only the warnings
    Logger.getLogger("").handlers.forEach { it.level = Level.WARNING }
    if (!mmDatabaseIsReady()) return

    val selection = "selection" in args
    val menu = if (selection) SELECTION.map { start -> scenarios.first { it.title.startsWith(start) } } else scenarios

    while (true) {
        println("\n==================== TEST CASES (MindMap${if (selection) ", selection" else ""}) ====================")
        var group = ""
        menu.forEachIndexed { i, s ->
            if (s.group != group) { group = s.group; println("-- $group") }
            println("%2d. %-80s [%s]".format(i + 1, s.title, s.kind))
        }
        print("Case number (q to quit): ")
        val input = readLine()?.trim() ?: return
        if (input == "q") return
        if (input.isEmpty()) continue
        val scenario = input.toIntOrNull()?.let { menu.getOrNull(it - 1) }
        if (scenario == null) println("Invalid choice.") else mmRun(scenario)
    }
}

private fun mmRun(scenario: MmScenario) {
    val ids = mmCreateInitialState()
    try {
        println("\n=== ${scenario.title}")
        if (scenario.plan.isNotEmpty()) {
            println("Steps applied to the metamodel:")
            scenario.plan.forEachIndexed { i, step -> println("  ${i + 1}. $step") }
        }
        println("Expected in Neo4j: ${scenario.inNeo4j}")
        mmPrintMetamodel("BEFORE", Metamodel({ mmManager() }, ids["pkg"]).snapshot())
        mmPrintModel("BEFORE")
        mmPause(
            "PAUSE 1/2 - Initial state created. In Neo4j Browser:\n" +
                "  metamodel : $QUERY_METAMODEL\n  model     : $QUERY_MODEL\n  table     : $QUERY_MODEL_TABLE"
        )

        // ---------- the co-evolution API, as a user calls it
        val metamodel = Metamodel({ mmManager() }, ids["pkg"])
        val before = metamodel.snapshot()
        mmManager().use { db ->
            scenario.change(db, ids) // regular NMF API
            db.saveChanges()
        }
        val after = metamodel.snapshot()

        val steps = Diff.between(before, after) // only to display the DSL; migrate() computes it again
        println("\nChanges detected between the two snapshots (DSL):")
        if (steps.isEmpty()) println("  none")
        steps.forEach { println("  ${it.element ?: "not handled: ${it.note}"}") }

        println("\nmigrate(model, before, after)")
        mmManager().use { model -> ModelMigration(model).migrate(before, after).forEach { println(">>> $it") } }

        mmPrintMetamodel("AFTER", after)
        mmPrintModel("AFTER")
        mmPause("PAUSE 2/2")
    } catch (e: Exception) {
        println("ERROR during this case: $e")
    } finally {
        mmCleanUp(ids["pkg"])
    }
}

private fun mmManager() =
    IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)

/** Checks that Neo4j answers and that no MindMap data is present (the migration acts on ALL the nodes of a label). */
private fun mmDatabaseIsReady(): Boolean {
    val leftovers = try {
        mmManager().use { db ->
            MM_LABELS.any { db.loadNodes(it, 1) { n -> n }.isNotEmpty() } ||
                db.loadNodes("EPackage", Int.MAX_VALUE) { it }.any { it.getProperty("name", AsString) == MM_PACKAGE }
        }
    } catch (e: Exception) {
        println("Cannot read Neo4j (${DBCredentials.dbUri}). Check that the database is running,")
        println("that config/src/main/kotlin/DBCredentials.kt holds its password and that APOC is installed.")
        println(e.message)
        return false
    }
    if (leftovers) {
        println("MindMap data is already in the database (left over from a demo, or a model loaded by the Loader).")
        println("For safety the demo does not start: the migration would modify these nodes too.")
        println("WARNING: these labels are generic, first check that these nodes are not yours.")
        println("Delete them in Neo4j Browser (one query at a time):")
        println("  MATCH (n) WHERE $MM_LABEL_FILTER DETACH DELETE n")
        println("  MATCH (:EPackage {name:'$MM_PACKAGE'})-[*0..{containment:true}]->(n) DETACH DELETE n")
    }
    return !leftovers
}

/** Creates the MindMaps.ecore metamodel (package name mindMapsDemo + attribute Topic.note) and the "Trip" model. */
private fun mmCreateInitialState(): MmIds = mmManager().use { db ->
    // ---------- metamodel
    val pkg = db.createNode("EPackage")
    pkg.putProperty("name", MM_PACKAGE)
    val nodes = linkedMapOf<String, INodeController>("pkg" to pkg)

    fun eClass(name: String): INodeController =
        pkg.createChild("eClassifiers", "EClass").also { it.putProperty("name", name); nodes[name] = it }

    fun eAttribute(owner: INodeController, className: String, name: String, type: String) {
        nodes["$className.$name"] = owner.addAttribute(name, type)
    }

    fun eReference(owner: INodeController, className: String, name: String, target: INodeController,
                   containment: Boolean, lower: Int, upper: Int) {
        val ref = owner.createChild("eReferences", "EReference")
        ref.putProperty("name", name)
        ref.putProperty("containment", containment)
        ref.putProperty("lowerBound", lower)
        ref.putProperty("upperBound", upper)
        ref.createOutRef("eReferenceType", target)
        nodes["$className.$name"] = ref
    }

    val mindMap = eClass("MindMap")
    val central = eClass("CentralTopic")
    val main = eClass("MainTopic")
    val sub = eClass("SubTopic")
    val marker = eClass("Marker")
    val topic = eClass("Topic")
    for (c in listOf(central, main, sub)) c.createOutRef("eSuperTypes", topic)

    eAttribute(mindMap, "MindMap", "title", "EString")
    eAttribute(topic, "Topic", "name", "EString")
    eAttribute(topic, "Topic", "testNumber", "ELong")
    eAttribute(topic, "Topic", "note", "EString") // added for the demo: an attribute no node uses
    eAttribute(marker, "Marker", "name", "EString")

    eReference(mindMap, "MindMap", "centralTopic", central, true, 1, 1)
    eReference(mindMap, "MindMap", "markers", marker, true, 0, -1)
    eReference(central, "CentralTopic", "mainTopics", main, true, 0, -1)
    eReference(main, "MainTopic", "subTopics", sub, true, 0, -1)
    eReference(sub, "SubTopic", "subsubTopics", sub, true, 0, -1)
    eReference(sub, "SubTopic", "crossRef", sub, false, 0, 1)
    eReference(topic, "Topic", "marker", marker, true, 0, 5)

    // ---------- "Trip" model
    val trip = db.createNode("MindMap")
    trip.putProperty("title", "Trip")
    val centralTopic = trip.createChild("centralTopic", "CentralTopic")
    centralTopic.putProperty("name", "Trip")
    centralTopic.putProperty("testNumber", 12L)
    val destinations = centralTopic.createChild("mainTopics", "MainTopic")
    destinations.putProperty("name", "Destinations")
    destinations.putProperty("testNumber", 3L)
    val budget = centralTopic.createChild("mainTopics", "MainTopic")
    budget.putProperty("name", "Budget") // no testNumber
    val quebec = destinations.createChild("subTopics", "SubTopic")
    quebec.putProperty("name", "Quebec")
    quebec.putProperty("testNumber", 7L)
    val montreal = destinations.createChild("subTopics", "SubTopic")
    montreal.putProperty("name", "Montreal")
    montreal.putProperty("testNumber", 5L)
    quebec.createOutRef("crossRef", montreal)
    trip.createChild("markers", "Marker").putProperty("name", "important")
    budget.createChild("marker", "Marker").putProperty("name", "urgent")

    db.saveChanges() // the ids are known after this call
    MmIds(nodes.mapValues { it.value._id })
}

/** Prints the metamodel as the snapshot sees it. */
private fun mmPrintMetamodel(moment: String, snapshot: MetamodelSnapshot) {
    println("\nMetamodel ($moment):")
    for (c in snapshot.classes.values) {
        val supers = c.superTypes.mapNotNull { snapshot.classes[it]?.name }
        println("  ${c.name}" + if (supers.isEmpty()) "" else " extends ${supers.joinToString()}")
        snapshot.attributes.values.filter { it.owner == c.id }.forEach {
            println("      attr ${it.name}: ${it.type}" + if (it.lowerBound > 0) " [${it.lowerBound}..]" else "")
        }
        snapshot.references.values.filter { it.owner == c.id }.forEach {
            println("      ref  ${it.name} -> ${snapshot.classes[it.target]?.name}" + if (it.containment) " (containment)" else "")
        }
    }
}

/** Prints the instances as they are in the database. Text is quoted, numbers are not. */
private fun mmPrintModel(moment: String) = mmManager().use { db ->
    println("\nModel in Neo4j ($moment):")
    for (label in MM_LABELS) {
        for (node in db.loadNodes(label, 100) { it }) {
            val values = MM_PROPERTIES.mapNotNull { name ->
                node.getProperty(name, AsObject)?.let { v -> "$name=" + if (v is String) "\"$v\"" else "$v" }
            }
            println("  (:$label) ${values.joinToString(", ")}")
        }
    }
}

/** Waits for Enter. Any other text is refused so that a case number is not swallowed by a pause. */
private fun mmPause(message: String) {
    println("\n$message")
    print("[Enter] ")
    while (true) {
        val typed = readLine() ?: return
        if (typed.isBlank()) return
        print("This is a pause, not the menu: only press Enter. ")
    }
}

/** Puts the database back in its state before the case: model (cascade from MindMap), then metamodel (cascade from the package). */
private fun mmCleanUp(packageId: Long) {
    try {
        mmManager().use { db ->
            db.loadNodes("MindMap", Int.MAX_VALUE) { it }.forEach { it.remove() } // cascade: the whole model
            db.saveChanges()
        }
    } catch (e: Exception) {
        println("ERROR while cleaning the model: $e")
    }
    try {
        mmManager().use { db ->
            for (label in MM_LABELS) db.loadNodes(label, Int.MAX_VALUE) { it }.forEach { it.remove() } // safety net
            db.loadNode(packageId, "EPackage").remove() // cascade: classes, attributes, references
            db.saveChanges()
        }
        println("Data of this case deleted: the database is back to its initial state.")
    } catch (e: Exception) {
        println("ERROR while cleaning the metamodel: $e")
    }
}
