import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.neo4j.io.controllers.INodeController
import geodes.sms.neo4j.io.type.AsString
import geodes.sms.nmf.evolution.pipeline.Assessment
import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.CoEvolution
import geodes.sms.nmf.evolution.pipeline.Conformity
import geodes.sms.nmf.evolution.pipeline.MetamodelValidator
import geodes.sms.nmf.evolution.pipeline.MigrationResult
import geodes.sms.nmf.evolution.pipeline.ConsoleDecider
import geodes.sms.nmf.evolution.pipeline.Decider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.MetamodelSnapshot
import geodes.sms.nmf.evolution.pipeline.ModelGraph
import geodes.sms.nmf.evolution.pipeline.Step
import geodes.sms.nmf.evolution.pipeline.EcoreValues
import java.util.logging.Level
import java.util.logging.Logger

/*
 * RefLab : banc d'essai de la co-évolution (classes, attributs, références) sur l'exemple MindMap, à lancer depuis un menu.
 *
 *   .\gradlew.bat :evolvingModel:refLab --console=plain -q
 *
 * Chaque cas : (1) le métamodèle MindMap et le modèle "Trip" sont recréés à l'identique, éventuellement complétés par le cas
 * (prepare) ; (2) CoEvolution.evolve reçoit les modifications du métamodèle écrites avec l'API NeoMF (change) et migre le
 * métamodèle et le modèle ensemble ; (3) le résultat est vérifié (check), plus, pour tous les cas, la conformité du modèle au
 * métamodèle ; (4) tout est supprimé : la base revient dans son état initial.
 *
 * Commandes du menu :
 *   N              cas N, INTERACTIF : vous répondez aux questions, pauses pour regarder Neo4j Browser
 *   s N            cas N avec les réponses prévues (scripted) + pauses pour regarder Neo4j Browser + vérification
 *   a N | a 3-7 | a 1,4,9 | a <groupe> | a all
 *                  cas automatiques, sans pause : une ligne PASS / FAIL par cas
 *   l              réafficher le menu          q  quitter
 * Les mêmes cas tournent dans RefLabTest (gradle test), qui s'ignore si Neo4j est injoignable.
 */

const val LAB_PACKAGE = "mindMapsLab"
const val OTHER_PACKAGE = "otherLab" // un second métamodèle dans la même base, pour les noms de classe partagés

/** Les labels que les instances peuvent porter pendant les essais (Branch et Leaf = classes renommées). */
val LAB_LABELS = listOf("MindMap", "CentralTopic", "MainTopic", "Branch", "SubTopic", "Leaf", "Marker", "Tag", "Topic", "Person", "Note")

private val LAB_FILTER = LAB_LABELS.joinToString(" OR ") { "n:$it" }
private val QUERY_METAMODEL = "MATCH (p:EPackage {name:'$LAB_PACKAGE'})-[r*1..3]->(x) RETURN p, r, x"
private val QUERY_MODEL = "MATCH (n) WHERE $LAB_FILTER OPTIONAL MATCH (n)-[r]->(m) RETURN n, r, m"
private val QUERY_EDGES = "MATCH (a)-[r]->(b) WHERE ${LAB_FILTER.replace("n:", "a:")} " +
    "RETURN labels(a)[0] AS from, coalesce(a.name, a.title) AS fromName, type(r) AS ref, r.containment AS containment, labels(b)[0] AS to, coalesce(b.name, b.title) AS toName"

/** Une réponse prévue à une question de la migration. [value] null : la valeur suggérée par la migration (id d'une instance, valeur par défaut). */
class Answer(val choice: Choice, val value: String? = null)

/**
 * Le métamodèle et le modèle pendant un cas. Les éléments sont désignés par une clé : "Topic" (classe), "Topic.name" (attribut ou
 * référence), "pkg", et "@Quebec" (instance). Un élément déjà enregistré dans cette session est réutilisé tel quel (charger deux fois
 * le même nœud détacherait le premier contrôleur) ; les autres sont chargés par leur identifiant.
 */
class Lab(val db: IGraphManager, private val known: MutableMap<String, Long>, private val kinds: MutableMap<String, String>) {
    private val live = linkedMapOf<String, INodeController>()

    private fun register(key: String, kind: String, c: INodeController): INodeController { live[key] = c; kinds[key] = kind; return c }
    fun get(key: String): INodeController = live[key] ?: register(key, kinds.getValue(key), db.loadNode(known.getValue(key), kinds.getValue(key)))

    /** Retient l'identifiant d'un attribut du métamodèle de base, pour le désigner par "Classe.attribut" dans un cas. */
    fun findAttribute(owner: String, name: String) {
        val attribute = get(owner).loadOutConnectedNodes("eAttributes", "EAttribute", Int.MAX_VALUE)
            .first { it.getProperty("name", AsString) == name }
        known["$owner.$name"] = attribute._id
        kinds["$owner.$name"] = "EAttribute"
    }

    /** Enregistre les identifiants définitifs des éléments créés : à appeler après saveChanges(). */
    fun commit() { db.saveChanges(); live.forEach { (k, c) -> known[k] = c._id } }

    // ---------------------------------------------------------------- métamodèle
    fun newClass(name: String, vararg supers: String): INodeController {
        val c = get("pkg").createChild("eClassifiers", "EClass")
        c.putProperty("name", name)
        register(name, "EClass", c)
        for (s in supers) c.createOutRef("eSuperTypes", get(s))
        return c
    }

    fun newAttr(owner: String, name: String, type: String, lower: Int = 0) {
        val a = get(owner).createChild("eAttributes", "EAttribute")
        a.putProperty("name", name); a.putProperty("eType", type); a.putProperty("lowerBound", lower)
        register("$owner.$name", "EAttribute", a)
    }

    fun newRef(owner: String, name: String, target: String, containment: Boolean = false, lower: Int = 0, upper: Int = -1) {
        val r = get(owner).createChild("eReferences", "EReference")
        r.putProperty("name", name); r.putProperty("containment", containment)
        r.putProperty("lowerBound", lower); r.putProperty("upperBound", upper)
        r.createOutRef("eReferenceType", get(target))
        register("$owner.$name", "EReference", r)
    }

    /** Retire la classe cible d'une référence, sans en mettre une autre. */
    fun dropTarget(refKey: String) {
        val ref = get(refKey)
        ref.removeOutRef("eReferenceType", ref.loadOutConnectedNodes("eReferenceType", "EClass", 1).first())
    }

    /** Une classe d'un AUTRE métamodèle de la base (paquetage [OTHER_PACKAGE]). */
    fun classOfAnotherMetamodel(name: String) {
        val pkg = db.createNode("EPackage")
        pkg.putProperty("name", OTHER_PACKAGE)
        pkg.createChild("eClassifiers", "EClass").putProperty("name", name)
    }

    fun deleteRef(key: String) = get(key.substringBefore('.')).removeChild("eReferences", get(key))
    fun deleteClass(name: String) = get("pkg").removeChild("eClassifiers", get(name))
    fun set(key: String, property: String, value: Any) = EcoreValues.putAny(get(key), property, value)

    /** Change la classe cible d'une référence. */
    fun retarget(refKey: String, newClass: String) {
        val ref = get(refKey)
        val old = ref.loadOutConnectedNodes("eReferenceType", "EClass", 1).first()
        ref.removeOutRef("eReferenceType", old)
        ref.createOutRef("eReferenceType", get(newClass))
    }

    fun pair(a: String, b: String) { get(a).createOutRef("eOpposite", get(b)); get(b).createOutRef("eOpposite", get(a)) }
    fun unpair(a: String, b: String) { get(a).removeOutRef("eOpposite", get(b)); get(b).removeOutRef("eOpposite", get(a)) }

    // ---------------------------------------------------------------- modèle
    fun node(name: String, label: String, vararg props: Pair<String, Any>): INodeController {
        val n = db.createNode(label)
        props.forEach { EcoreValues.putAny(n, it.first, it.second) }
        return register("@$name", label, n)
    }

    fun child(parent: String, ref: String, name: String, label: String, vararg props: Pair<String, Any>): INodeController {
        val n = get("@$parent").createChild(ref, label)
        props.forEach { EcoreValues.putAny(n, it.first, it.second) }
        return register("@$name", label, n)
    }

    fun link(from: String, ref: String, to: String) = get("@$from").createOutRef(ref, get("@$to"))

    /** Le métamodèle MindMap (voir MindMaps.ecore) et le modèle "Trip" : 8 nœuds, 7 références. */
    fun buildBase() {
        val pkg = db.createNode("EPackage")
        pkg.putProperty("name", LAB_PACKAGE)
        register("pkg", "EPackage", pkg)
        listOf("MindMap", "Marker", "Topic").forEach { newClass(it) }
        listOf("CentralTopic", "MainTopic", "SubTopic").forEach { newClass(it, "Topic") }
        newAttr("MindMap", "title", "EString")
        newAttr("Topic", "name", "EString"); newAttr("Topic", "testNumber", "ELong"); newAttr("Topic", "note", "EString")
        newAttr("Marker", "name", "EString")
        newRef("MindMap", "centralTopic", "CentralTopic", true, 1, 1)
        newRef("MindMap", "markers", "Marker", true, 0, -1)
        newRef("CentralTopic", "mainTopics", "MainTopic", true, 0, -1)
        newRef("MainTopic", "subTopics", "SubTopic", true, 0, -1)
        newRef("SubTopic", "subsubTopics", "SubTopic", true, 0, -1)
        newRef("SubTopic", "crossRef", "SubTopic", false, 0, 1)
        newRef("Topic", "marker", "Marker", true, 0, 5)

        node("Trip", "MindMap", "title" to "Trip")
        child("Trip", "centralTopic", "Central", "CentralTopic", "name" to "Trip", "testNumber" to 12L)
        child("Central", "mainTopics", "Destinations", "MainTopic", "name" to "Destinations", "testNumber" to 3L)
        child("Central", "mainTopics", "Budget", "MainTopic", "name" to "Budget")
        child("Destinations", "subTopics", "Quebec", "SubTopic", "name" to "Quebec", "testNumber" to 7L)
        child("Destinations", "subTopics", "Montreal", "SubTopic", "name" to "Montreal", "testNumber" to 5L)
        link("Quebec", "crossRef", "Montreal")
        child("Trip", "markers", "important", "Marker", "name" to "important")
        child("Budget", "marker", "urgent", "Marker", "name" to "urgent")
    }
}

/** Un cas : [prepare] complète l'état initial, [change] modifie le métamodèle, [answers] répondent aux questions, [check] vérifie le résultat. */
class LabCase(
    val group: String, val title: String, val expect: String,
    val answers: List<Answer> = emptyList(),
    val prepare: Lab.() -> Unit = {},
    val change: Lab.() -> Unit,
    val confirm: Boolean = true,        // réponse à la confirmation finale
    val crashAtQuestion: Int = 0,       // simule une panne à la n-ième question (0 : jamais)
    val apiOnly: Boolean = false,       // modification par l'API seule, sans co-évolution
    val check: Probe.() -> Unit
)

/** Ce qu'un [LabCase.check] peut observer. Chaque vérification qui échoue ajoute un message à [failures]. */
class Probe(
    val report: List<String>, val asked: List<Assessment>, val graph: ModelGraph, private val ids: Map<String, Long>,
    private val mmBefore: MetamodelSnapshot, val mm: MetamodelSnapshot, val result: MigrationResult?, val crashed: Boolean
) {
    val failures = mutableListOf<String>()

    // ------------------------------------------------ le métamodèle dans la base
    val metamodelUntouched get() = mmBefore.describe() == mm.describe()
    private fun classId(name: String) = mm.classes.values.firstOrNull { it.name == name }?.id
    fun hasClass(name: String) = classId(name) != null
    fun ref(cls: String, name: String) = mm.references.values.firstOrNull { it.owner == classId(cls) && it.name == name }
    fun attr(cls: String, name: String) = mm.attributes.values.firstOrNull { it.owner == classId(cls) && it.name == name }
    val done get() = report.count { it.startsWith("DONE") }
    val rejected get() = report.count { it.startsWith("REJECTED") }

    fun id(instance: String) = ids.getValue("@$instance")
    fun edges(type: String) = graph.scalar("MATCH ()-[r:`$type`]->() RETURN count(r)")
    fun containmentEdges(type: String, flag: Boolean) = graph.scalar("MATCH ()-[r:`$type`]->() WHERE r.containment = $flag RETURN count(r)")
    fun nodes(label: String) = graph.scalar("MATCH (n:`$label`) RETURN count(n)")
    fun nodesWith(label: String, property: String) = graph.scalar("MATCH (n:`$label`) WHERE n.`$property` IS NOT NULL RETURN count(n)")
    fun edge(from: String, type: String, to: String) =
        graph.scalar("MATCH (a)-[r:`$type`]->(b) WHERE id(a) = ${id(from)} AND id(b) = ${id(to)} RETURN count(r)") > 0

    fun expect(what: String, expected: Any?, actual: Any?) {
        if (expected.toString() != actual.toString()) failures += "$what: expected $expected, got $actual"
    }
    fun expectTrue(what: String, condition: Boolean) { if (!condition) failures += what }
    fun expectOptions(question: Int, vararg options: Choice) {
        val actual = asked.getOrNull(question)?.options
        if (actual != options.toList()) failures += "question ${question + 1}: expected options ${options.toList()}, got $actual"
    }
}

class LabResult(val case: LabCase, val failures: List<String>, val report: List<String>) {
    val passed get() = failures.isEmpty()
}

/** Répond avec les réponses prévues et note les questions posées. */
private class SimulatedCrash : RuntimeException("simulated failure during the migration")

private class ScriptedDecider(answers: List<Answer>, private val inner: Decider? = null, private val crashAt: Int = 0) : Decider {
    private val queue = ArrayDeque(answers)
    val asked = mutableListOf<Assessment>()
    val failures = mutableListOf<String>()

    override fun decide(step: Step, assessment: Assessment): Decision {
        asked += assessment
        if (asked.size == crashAt) throw SimulatedCrash()
        if (inner != null) return inner.decide(step, assessment)
        if (queue.isEmpty()) { failures += "unexpected question: ${assessment.reason}"; return Decision(Choice.REJECT) }
        // l'ordre des questions suit l'ordre de lecture du métamodèle, que Neo4j ne garantit pas : première réponse prévue proposée ici
        val answer = queue.firstOrNull { it.choice in assessment.options }
        if (answer == null) { failures += "choice ${queue.first().choice} not offered ${assessment.options}: ${assessment.reason}"; return Decision(Choice.REJECT) }
        queue.remove(answer)
        return Decision(answer.choice, answer.value ?: assessment.suggestedValue)
    }

    fun leftovers() { if (queue.isNotEmpty()) failures += "${queue.size} expected question(s) were not asked" }
}

object RefLab {
    private fun manager() = IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)

    /** null si la base est prête ; sinon la raison. La migration agit sur TOUS les nœuds d'un label : la base ne doit pas en contenir. */
    fun databaseProblem(): String? = try {
        manager().use { db ->
            if (LAB_LABELS.any { db.loadNodes(it, 1) { n -> n }.isNotEmpty() } ||
                db.loadNodes("EPackage", Int.MAX_VALUE) { it }.any { it.getProperty("name", AsString) in listOf(LAB_PACKAGE, OTHER_PACKAGE) } ||
                db.loadNodes("EClass", Int.MAX_VALUE) { it }.any { it.getProperty("name", AsString) in LAB_LABELS })
                "Neo4j already holds nodes with the labels $LAB_LABELS, or classes with these names, or the package $LAB_PACKAGE. " +
                    "Check they are not yours, then delete them:\n" +
                    "  MATCH (n) WHERE $LAB_FILTER DETACH DELETE n\n" +
                    "  MATCH (:EPackage {name:'$LAB_PACKAGE'})-[*0..{containment:true}]->(n) DETACH DELETE n"
            else null
        }
    } catch (e: Exception) {
        "Cannot read Neo4j (${DBCredentials.dbUri}): ${e.message}. Check that the database runs, that DBCredentials.kt holds its password and that APOC is installed."
    }

    /**
     * Joue un cas. [mode] : AUTO (réponses prévues, silencieux), SCRIPTED (réponses prévues + pauses), INTERACTIVE (vous répondez + pauses).
     * Dans tous les cas la base est nettoyée à la fin.
     */
    fun run(case: LabCase, mode: Mode): LabResult {
        val verbose = mode != Mode.AUTO
        val known = linkedMapOf<String, Long>()
        val kinds = linkedMapOf<String, String>()
        val decider = ScriptedDecider(case.answers, if (mode == Mode.INTERACTIVE) ConsoleDecider else null, case.crashAtQuestion)
        var report = emptyList<String>()
        val failures = mutableListOf<String>()
        try {
            manager().use { db -> Lab(db, known, kinds).also { it.buildBase(); case.prepare(it); it.commit() } }
            val metamodel = Metamodel({ manager() }, known.getValue("pkg"))
            val before = metamodel.snapshot()
            val violationsBefore = ModelGraph.fromCredentials().use { Conformity(it).violations(before) }
            if (verbose) {
                println("\n=== ${case.group}: ${case.title}\nExpected: ${case.expect}")
                printMetamodel("BEFORE", before)
                printModel("BEFORE")
                pause("PAUSE 1/2 - initial state. In Neo4j Browser:\n  metamodel: $QUERY_METAMODEL\n  model    : $QUERY_MODEL\n  edges    : $QUERY_EDGES")
            }
            // les modifications de l'utilisateur, sur le gestionnaire que leur donne la co-évolution
            val change: (IGraphManager) -> Unit = { db ->
                Lab(db, LinkedHashMap(known), LinkedHashMap(kinds)).also { case.change(it); db.saveChanges() }
            }
            var result: MigrationResult? = null
            var crashed = false
            if (case.apiOnly) manager().use(change)
            else try {
                result = CoEvolution({ manager() }, decider, { changes ->
                    if (mode == Mode.INTERACTIVE) ConsoleDecider.confirm(changes) else case.confirm
                }, known.getValue("pkg")).evolve(change)
            } catch (e: SimulatedCrash) {
                crashed = true
            }
            report = result?.lines().orEmpty()
            val after = metamodel.snapshot()
            if (verbose) {
                println()
                report.forEach { println(">>> $it") }
                if (crashed) println(">>> SIMULATED FAILURE in the middle of the migration")
                if (case.apiOnly) println(">>> Metamodel changed with the API alone: no co-evolution")
            }
            ModelGraph.fromCredentials().use { graph ->
                val probe = Probe(report, decider.asked, graph, known, before, after, result, crashed)
                try { case.check(probe) } catch (e: Exception) { probe.failures += "check failed: $e" }
                if (!case.apiOnly) { // quel que soit le cas : métamodèle valide et modèle conforme
                    MetamodelValidator(after).problemsSince(before).forEach { probe.failures += "invalid metamodel: $it" }
                    Conformity(graph).newViolations(before, violationsBefore, after).forEach { probe.failures += "model not conform: $it" }
                }
                failures += probe.failures
            }
            if (verbose) {
                printMetamodel("AFTER", after)
                printModel("AFTER")
                println(if (failures.isEmpty() && mode != Mode.INTERACTIVE) "\nCHECK: PASS" else if (failures.isEmpty()) "" else "\nCHECK: FAIL\n  " + failures.joinToString("\n  "))
                pause("PAUSE 2/2 - result. Same queries in Neo4j Browser.")
            }
        } catch (e: Exception) {
            failures += "exception: $e"
        } finally {
            cleanUp(known["pkg"])
        }
        if (mode != Mode.INTERACTIVE) { decider.leftovers(); failures += decider.failures }
        return LabResult(case, failures, report)
    }

    enum class Mode { AUTO, SCRIPTED, INTERACTIVE }

    private fun printMetamodel(moment: String, s: MetamodelSnapshot) {
        println("\nMetamodel in Neo4j ($moment):")
        s.describe().forEach { println("  $it") }
    }

    private fun printModel(moment: String) = ModelGraph.fromCredentials().use { graph ->
        println("\nModel in Neo4j ($moment):")
        graph.describe(LAB_LABELS).forEach { println("  $it") }
    }

    private fun pause(message: String) {
        println("\n$message")
        print("[Enter] ")
        while (true) {
            val typed = readLine() ?: return
            if (typed.isBlank()) return
            print("This is a pause, not the menu: only press Enter. ")
        }
    }

    /** Remet la base dans son état d'avant le cas : le modèle (par label), puis le métamodèle (cascade depuis le paquetage). */
    private fun cleanUp(packageId: Long?) {
        try {
            manager().use { db ->
                for (label in LAB_LABELS) db.loadNodes(label, Int.MAX_VALUE) { it }.forEach { it.remove() }
                db.saveChanges()
            }
            if (packageId != null) manager().use { db -> db.loadNode(packageId, "EPackage").remove(); db.saveChanges() }
            manager().use { db ->
                db.loadNodes("EPackage", Int.MAX_VALUE) { it }.filter { it.getProperty("name", AsString) == OTHER_PACKAGE }
                    .forEach { it.remove() }
                db.saveChanges()
            }
        } catch (e: Exception) {
            println("ERROR while cleaning the database: $e")
            println("Delete the leftovers by hand (see the queries at the start of the menu).")
        }
    }
}

// ===================================================================== menu
fun main() {
    Logger.getLogger("").handlers.forEach { it.level = Level.WARNING } // le driver Neo4j écrit des lignes INFO à chaque connexion
    RefLab.databaseProblem()?.let { println(it); return }
    val cases = LabCases.all
    printMenu(cases)
    while (true) {
        print("\nCommand (l = list, q = quit): ")
        val input = readLine()?.trim() ?: return
        when {
            input.isEmpty() -> continue
            input == "q" -> return
            input == "l" -> printMenu(cases)
            input.startsWith("a ") -> autoRun(cases, input.removePrefix("a ").trim())
            input.startsWith("s ") -> pick(cases, input.removePrefix("s ").trim()).forEach { RefLab.run(it, RefLab.Mode.SCRIPTED).also(::printResult) }
            else -> pick(cases, input).forEach { RefLab.run(it, RefLab.Mode.INTERACTIVE) }
        }
    }
}

private fun printMenu(cases: List<LabCase>) {
    println("\n==================== CO-EVOLUTION TEST CASES (MindMap) ====================")
    var group = ""
    cases.forEachIndexed { i, c ->
        if (c.group != group) { group = c.group; println("-- $group") }
        println("%3d. %s".format(i + 1, c.title))
    }
    println("\n  N = interactive | s N = scripted answers + pauses | a N, a 3-7, a 1,4,9, a <group>, a all = automatic with PASS/FAIL")
}

/** "5", "3-7", "1,4,9", un nom de groupe, ou "all". */
private fun pick(cases: List<LabCase>, spec: String): List<LabCase> {
    if (spec == "all") return cases
    val byGroup = cases.filter { it.group.equals(spec, ignoreCase = true) }
    if (byGroup.isNotEmpty()) return byGroup
    val numbers = spec.split(",").flatMap { part ->
        val range = part.trim().split("-")
        if (range.size == 2) (range[0].toIntOrNull() ?: 0)..(range[1].toIntOrNull() ?: 0) else listOf(part.trim().toIntOrNull() ?: 0)
    }
    val picked = numbers.mapNotNull { cases.getOrNull(it - 1) }
    if (picked.isEmpty()) println("Invalid choice: $spec")
    return picked
}

private fun printResult(r: LabResult) {
    println((if (r.passed) "PASS " else "FAIL ") + "${r.case.group}: ${r.case.title}")
    r.failures.forEach { println("       - $it") }
}

private fun autoRun(cases: List<LabCase>, spec: String) {
    val results = pick(cases, spec).map { c -> RefLab.run(c, RefLab.Mode.AUTO).also(::printResult) }
    println("\n${results.count { it.passed }} / ${results.size} passed")
}
