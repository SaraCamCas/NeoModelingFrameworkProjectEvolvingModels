import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.pipeline.Assessment
import geodes.sms.nmf.evolution.pipeline.ChangeReport
import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.CoEvolution
import geodes.sms.nmf.evolution.pipeline.Conformity
import geodes.sms.nmf.evolution.pipeline.Decider
import geodes.sms.nmf.evolution.pipeline.Decision
import geodes.sms.nmf.evolution.pipeline.Metamodel
import geodes.sms.nmf.evolution.pipeline.MetamodelSnapshot
import geodes.sms.nmf.evolution.pipeline.MetamodelValidator
import geodes.sms.nmf.evolution.pipeline.MigrationResult
import geodes.sms.nmf.evolution.pipeline.ModelGraph
import geodes.sms.nmf.evolution.pipeline.Step
import geodes.sms.nmf.evolution.pipeline.ModelMigration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.math.max

/** Ce qu'une évolution a donné : le résultat et les questions posées (élément visé et analyse). */
class Run(val result: MigrationResult, val asked: List<Pair<Step, Assessment>>) {
    val applied get() = result.applied.map { it.change }
    val refused get() = result.refused.map { it.change }
    val text get() = result.lines().joinToString("\n")
}

/**
 * La base des tests de production : une application de bibliothèque (métamodèle et données), de taille réglable.
 * Elle est créée avant chaque test et supprimée après, avec l'API NeoMF, comme le ferait une vraie application.
 *
 *   Library --books-->   Book --copies--> Copy <--copy (1..1)-- Loan
 *           --authors--> Author <--writtenBy-- Book
 *           --members--> Member --loans--> Loan                 (--> pleines : containment sauf writtenBy et copy)
 */
class LibraryDatabase(val books: Int = 60) {
    val authors = max(2, books / 5)
    val members = max(1, books / 10)
    val loans = books / 5
    val copies = books + (0 until books).count { it % 4 == 0 }
    val dirtyPages = (0 until books).count { it % 20 == 1 }        // pages = "unknown" au lieu d'un nombre
    val booksWithoutAuthor = (0 until books).count { it % 10 == 5 }
    val writtenByLinks = books - booksWithoutAuthor + (0 until books).count { it % 10 == 0 }

    private val known = linkedMapOf<String, Long>()   // "pkg", "Book", "Book.title" -> identifiant Neo4j
    private val kinds = linkedMapOf<String, String>()

    fun manager(): IGraphManager = IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)
    private val packageId get() = known.getValue("pkg")

    // ================================================================== préparation et nettoyage
    /** Joue [test] sur une bibliothèque neuve. Le test est ignoré si Neo4j est injoignable ou si la base contient déjà ces noms. */
    fun use(test: LibraryDatabase.() -> Unit) {
        assumeTrue(unreachable == null, unreachable ?: "")
        val problem = databaseProblem()
        assumeTrue(problem == null, problem ?: "")
        try {
            build()
            test()
        } finally {
            delete()
        }
    }

    private fun databaseProblem(): String? = manager().use { db ->
        val found = db.query(
            "MATCH (n) WHERE labels(n)[0] IN \$names OR (n:EClass AND n.name IN \$names) OR (n:EPackage AND n.name IN \$packages)" +
                " RETURN count(n) AS n", mapOf("names" to NAMES, "packages" to PACKAGES)
        ).single()["n"] as Long
        if (found == 0L) null else "La base contient déjà $found nœud(s) utilisant les noms des tests $NAMES : test ignoré"
    }

    private fun delete() = manager().use { db ->
        db.query("MATCH (n) WHERE labels(n)[0] IN \$names DETACH DELETE n", mapOf("names" to NAMES))
        db.query(
            "MATCH (p:EPackage) WHERE p.name IN \$packages MATCH (p)-[*0..{containment:true}]->(x) WITH DISTINCT x DETACH DELETE x",
            mapOf("packages" to PACKAGES)
        )
    }

    private fun build() {
        manager().use { db ->
            val pkg = db.createNode("EPackage").also { it.putProperty("name", PACKAGE) }
            db.saveChanges()
            known["pkg"] = pkg._id
            kinds["pkg"] = "EPackage"
        }
        manager().use { db ->
            Lab(db, known, kinds).apply {
                listOf("Library", "Book", "Author", "Copy", "Member", "Loan").forEach { newClass(it) }
                newAttr("Library", "name", "EString", 1)
                newAttr("Book", "title", "EString", 1); newAttr("Book", "pages", "EString")
                newAttr("Author", "name", "EString", 1)
                newAttr("Copy", "code", "EString", 1)
                newAttr("Member", "name", "EString", 1)
                newAttr("Loan", "date", "EString", 1)
                newRef("Library", "books", "Book", true)
                newRef("Library", "authors", "Author", true)
                newRef("Library", "members", "Member", true)
                newRef("Book", "writtenBy", "Author")
                newRef("Book", "copies", "Copy", true)
                newRef("Member", "loans", "Loan", true)
                newRef("Loan", "copy", "Copy", false, 1, 1)
                commit()
            }
        }
        manager().use { db ->
            val library = db.createNode("Library").also { it.putProperty("name", "Central") }
            val writers = (0 until authors).map { i -> library.createChild("authors", "Author").also { it.putProperty("name", "Author $i") } }
            val firstCopies = (0 until books).map { i ->
                val book = library.createChild("books", "Book")
                book.putProperty("title", "Book $i")
                book.putProperty("pages", if (i % 20 == 1) "unknown" else "${100 + i}")
                if (i % 10 != 5) book.createOutRef("writtenBy", writers[i % authors])
                if (i % 10 == 0) book.createOutRef("writtenBy", writers[(i + 1) % authors])
                val copy = book.createChild("copies", "Copy").also { it.putProperty("code", "C$i") }
                if (i % 4 == 0) book.createChild("copies", "Copy").putProperty("code", "C$i-bis")
                copy
            }
            val readers = (0 until members).map { i -> library.createChild("members", "Member").also { it.putProperty("name", "Member $i") } }
            for (i in 0 until loans) {
                val loan = readers[i % members].createChild("loans", "Loan")
                loan.putProperty("date", "loan-$i")
                loan.createOutRef("copy", firstCopies[i])
            }
            db.saveChanges()
        }
    }

    // ================================================================== faire évoluer
    /**
     * Co-évolution. [answers] : la réponse à chaque question, désignée par l'élément ("attr:Book.year", "ref:Book.publisher",
     * "class:Member"). Une question imprévue, ou une réponse prévue jamais demandée, fait échouer le test.
     */
    fun evolve(
        answers: Map<String, Decision> = emptyMap(),
        confirm: (List<ChangeReport>) -> Boolean = { true },
        onQuestion: (String) -> Unit = {},
        change: Lab.() -> Unit
    ): Run {
        val asked = mutableListOf<Pair<Step, Assessment>>()
        val result = CoEvolution({ manager() }, decider(answers, asked, onQuestion), confirm, packageId).evolve { db ->
            Lab(db, LinkedHashMap(known), LinkedHashMap(kinds)).change()
        }
        if (result.committed) refresh()
        assertEquals(answers.keys, asked.map { key(it.first, answers) }.toSet(), "questions posées\n${result.lines().joinToString("\n")}")
        return Run(result, asked)
    }

    /** Mode « modèle seul » : le métamodèle est modifié avec l'API, puis migrate adapte le modèle. */
    fun migrateModelOnly(answers: Map<String, Decision> = emptyMap(), change: Lab.() -> Unit): List<String> {
        val before = snapshot()
        manager().use { db -> Lab(db, LinkedHashMap(known), LinkedHashMap(kinds)).change(); db.saveChanges() }
        val after = snapshot()
        refresh()
        val asked = mutableListOf<Pair<Step, Assessment>>()
        val report = manager().use { model -> ModelMigration(model, decider(answers, asked) {}).migrate(before, after) }
        assertEquals(answers.keys, asked.map { key(it.first, answers) }.toSet(), "questions posées\n${report.joinToString("\n")}")
        return report
    }

    private fun decider(answers: Map<String, Decision>, asked: MutableList<Pair<Step, Assessment>>, onQuestion: (String) -> Unit) =
        Decider { step, assessment ->
            asked += step to assessment
            val key = key(step, answers)
            onQuestion(key)
            val answer = answers[key] ?: fail<Nothing>("question imprévue sur $key : ${assessment.reason}")
            assertTrue(answer.choice in assessment.options, "$key propose ${assessment.options}, pas ${answer.choice}")
            answer
        }

    /** Le nom d'une question ; "…:delete" départage une suppression et une création qui portent le même nom. */
    private fun key(step: Step, answers: Map<String, Decision>): String {
        val element = step.element!!
        val deletion = "${element.key}:delete"
        return if (element.op is DeleteOp && deletion in answers) deletion else element.key
    }

    /** Relit les identifiants des éléments du métamodèle (ils changent quand un élément est créé ou renommé). */
    private fun refresh() {
        val mm = snapshot()
        val pkg = packageId
        known.clear(); kinds.clear()
        fun put(key: String, kind: String, id: Long) { known[key] = id; kinds[key] = kind }
        put("pkg", "EPackage", pkg)
        mm.classes.values.forEach { put(it.name, "EClass", it.id) }
        mm.attributes.values.forEach { a -> mm.classes[a.owner]?.let { put("${it.name}.${a.name}", "EAttribute", a.id) } }
        mm.references.values.forEach { r -> mm.classes[r.owner]?.let { put("${it.name}.${r.name}", "EReference", r.id) } }
    }

    /** Ajoute des objets au modèle, comme le ferait l'application entre deux versions. Renvoie l'identifiant du nœud créé. */
    fun insert(label: String, property: String, value: String): Long = manager().use { db ->
        val node = db.createNode(label).also { it.putProperty(property, value) }
        db.saveChanges()
        node._id
    }

    // ================================================================== observer
    fun snapshot(): MetamodelSnapshot = Metamodel({ manager() }, packageId).snapshot()

    fun hasClass(name: String) = snapshot().classes.values.any { it.name == name }
    fun hasFeature(cls: String, name: String): Boolean {
        val mm = snapshot()
        val id = mm.classes.values.firstOrNull { it.name == cls }?.id
        return mm.attributes.values.any { it.owner == id && it.name == name } || mm.references.values.any { it.owner == id && it.name == name }
    }

    fun scalar(cypher: String): Long = manager().use { ModelGraph(it).scalar(cypher) }
    fun count(label: String) = scalar("MATCH (n:`$label`) RETURN count(n)")
    fun links(type: String) = scalar("MATCH ()-[r:`$type`]->() RETURN count(r)")
    fun values(label: String, property: String): List<Any> = manager().use { db ->
        db.query("MATCH (n:`$label`) WHERE n.`$property` IS NOT NULL RETURN n.`$property` AS v").map { it.getValue("v")!! }
    }

    /** Toute la base, identifiants compris : deux photos égales = rien n'a été modifié. */
    fun dump(): List<String> = manager().use { db ->
        fun props(value: Any?) = (value as Map<*, *>).entries.map { "${it.key}=${it.value}" }.sorted().joinToString()
        val nodes = db.query("MATCH (n) RETURN id(n) AS id, labels(n)[0] AS label, properties(n) AS p")
            .map { "node ${it["id"]} ${it["label"]} {${props(it["p"])}}" }
        val edges = db.query("MATCH (a)-[r]->(b) RETURN id(a) AS a, type(r) AS t, properties(r) AS p, id(b) AS b")
            .map { "edge ${it["a"]} -${it["t"]}-> ${it["b"]} {${props(it["p"])}}" }
        (nodes + edges).sorted()
    }

    /** Le modèle sans identifiants (objets et liens décrits par leurs valeurs), pour comparer deux migrations. */
    fun shape(): List<String> = manager().use { db ->
        fun node(label: Any?, value: Any?) =
            "$label{" + (value as Map<*, *>).entries.map { "${it.key}=${it.value}" }.sorted().joinToString() + "}"
        val nodes = db.query("MATCH (n) WHERE labels(n)[0] IN \$names RETURN labels(n)[0] AS l, properties(n) AS p", mapOf("names" to NAMES))
            .map { node(it["l"], it["p"]) }
        val edges = db.query(
            "MATCH (a)-[r]->(b) WHERE labels(a)[0] IN \$names RETURN labels(a)[0] AS al, properties(a) AS ap, type(r) AS t," +
                " r.containment AS c, labels(b)[0] AS bl, properties(b) AS bp", mapOf("names" to NAMES)
        ).map { "${node(it["al"], it["ap"])} -${it["t"]}/${it["c"]}-> ${node(it["bl"], it["bp"])}" }
        (nodes + edges).sorted()
    }

    /** L'exigence de production : métamodèle valide, modèle conforme, et chaque valeur du type déclaré. */
    fun assertConsistent() {
        val mm = snapshot()
        assertEquals(emptyList<String>(), MetamodelValidator(mm).problems(), "métamodèle incohérent")
        val violations = manager().use { db -> Conformity(ModelGraph(db)).violations(mm).values.map { it.message } }
        assertEquals(emptyList<String>(), violations, "modèle non conforme")
        for (a in mm.attributes.values) for (label in mm.withSubClasses(a.owner).map { mm.classes.getValue(it).name }) {
            val expected: Class<*> = when (a.type) {
                "EInt", "ELong", "EShort", "EByte" -> java.lang.Long::class.java
                "EDouble", "EFloat" -> java.lang.Double::class.java
                "EBoolean" -> java.lang.Boolean::class.java
                else -> String::class.java
            }
            val wrong = values(label, a.name).filterNot { expected.isInstance(it) }
            assertEquals(emptyList<Any>(), wrong.take(3), "$label.${a.name} devrait être ${a.type}")
        }
    }

    companion object {
        /** Vérifié une seule fois : sans base, chaque essai de connexion attend 30 secondes. */
        private val unreachable: String? by lazy {
            try {
                IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password)
                    .use { it.query("RETURN 1") }
                null
            } catch (e: Exception) {
                "Neo4j injoignable : ${e.message}"
            }
        }

        const val PACKAGE = "prodLibrary"
        const val OTHER_PACKAGE = "prodArchive"
        private val PACKAGES = listOf(PACKAGE, OTHER_PACKAGE)

        /** Tous les noms de classe que les tests utilisent : la base ne doit en contenir aucun avant de commencer. */
        val NAMES = listOf("Library", "Book", "Publication", "Author", "Writer", "Copy", "Exemplar", "Member", "Loan",
            "Publisher", "Magazine", "Box", "Item")

        val apply = Decision(Choice.APPLY)
        val reject = Decision(Choice.REJECT)
        fun withDefault(value: String) = Decision(Choice.APPLY_WITH_DEFAULT, value)
        fun linkTo(id: Long) = Decision(Choice.LINK_TO_EXISTING, "$id")
        val createTargets = Decision(Choice.CREATE_TARGETS)
    }
}

/** Ce que Lab ne sait pas encore faire : retirer un attribut. */
fun Lab.deleteAttr(key: String) = get(key.substringBefore('.')).removeChild("eAttributes", get(key))
