import LibraryDatabase.Companion.apply
import LibraryDatabase.Companion.createTargets
import LibraryDatabase.Companion.linkTo
import LibraryDatabase.Companion.reject
import LibraryDatabase.Companion.withDefault
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit

/** Exécute un test sur une bibliothèque neuve. */
private fun library(test: LibraryDatabase.() -> Unit) = LibraryDatabase().use(test)

/** Après une évolution acceptée en entier : tout est écrit et la base est cohérente. */
private fun LibraryDatabase.assertCommitted(run: Run) {
    assertTrue(run.result.committed, run.text)
    assertEquals(emptyList<String>(), run.refused, run.text)
    assertConsistent()
}

/** Après un changement refusé seul : la base est identique, identifiants compris. */
private fun LibraryDatabase.assertNothingChanged(before: List<String>, run: Run) {
    assertFalse(run.result.committed, run.text)
    assertEquals(before, dump(), run.text)
}

/**
 * Tests de production de la co-évolution : des versions successives d'une application de bibliothèque, sur ses données.
 * Neo4j + APOC requis, sur une base qui ne contient pas les noms de [LibraryDatabase.NAMES].
 */
@Timeout(value = 3, unit = TimeUnit.MINUTES) // un verrou ou une base perdue ne doit pas bloquer la suite
internal class ProductionTest {

    // ================================================================== changements sans question
    @Nested
    inner class Automatic {
        @Test @DisplayName("A01 ajouts facultatifs : aucune question, aucun objet modifié")
        fun additions() = library {
            val data = shape()
            val run = evolve {
                newClass("Publisher")
                newAttr("Book", "isbn", "EString")
                newRef("Book", "publisher", "Publisher", false, 0, 1)
            }
            assertCommitted(run)
            assertTrue(hasClass("Publisher") && hasFeature("Book", "isbn") && hasFeature("Book", "publisher"))
            assertEquals(data, shape())
        }

        @Test @DisplayName("A02 renommer classe, attribut, références : toutes les données sont conservées")
        fun renames() = library {
            val run = evolve {
                set("Book", "name", "Publication")
                set("Book.title", "name", "heading")
                set("Book.writtenBy", "name", "authoredBy")
                set("Book.copies", "name", "exemplars")
            }
            assertCommitted(run)
            assertEquals(0L, count("Book"))
            assertEquals(books.toLong(), count("Publication"))
            assertEquals((0 until books).map { "Book $it" }.toSet(), values("Publication", "heading").toSet())
            assertEquals(emptyList<Any>(), values("Publication", "title"))
            assertEquals(writtenByLinks.toLong(), links("authoredBy"))
            assertEquals(0L, links("writtenBy") + links("copies"))
            assertEquals(copies.toLong(), scalar("MATCH (:Publication)-[r:exemplars]->() WHERE r.containment RETURN count(r)"))
        }

        @Test @DisplayName("A03 assouplir une borne : accepté sans question")
        fun relaxBound() = library {
            val data = shape()
            assertCommitted(evolve { set("Loan.copy", "lowerBound", 0) })
            assertEquals(data, shape())
        }

        @Test @DisplayName("A04 ajouter une opposée : les liens retour sont créés")
        fun opposite() = library {
            val run = evolve {
                newRef("Author", "books", "Book")
                pair("Author.books", "Book.writtenBy")
            }
            assertCommitted(run)
            assertEquals(writtenByLinks.toLong(), scalar("MATCH (a:Author)-[:books]->(b:Book)-[:writtenBy]->(a) RETURN count(*)"))
            assertEquals(writtenByLinks.toLong(), scalar("MATCH (:Author)-[r:books]->() RETURN count(r)"))
        }

        @Test @DisplayName("A05 aucune modification : rien n'est écrit")
        fun nothing() = library {
            val before = dump()
            assertNothingChanged(before, evolve { })
        }
    }

    // ================================================================== changements avec décision
    @Nested
    inner class Decisions {
        @Test @DisplayName("D01 attribut obligatoire, valeur par défaut : tous les livres la reçoivent")
        fun mandatoryAttribute() = library {
            val run = evolve(mapOf("attr:Book.year" to withDefault("2000"))) { newAttr("Book", "year", "EInt", 1) }
            assertCommitted(run)
            assertEquals(List(books) { 2000L }, values("Book", "year"))
        }

        @Test @DisplayName("D02 attribut obligatoire refusé : base identique")
        fun mandatoryAttributeRefused() = library {
            val before = dump()
            val run = evolve(mapOf("attr:Book.year" to reject)) { newAttr("Book", "year", "EInt", 1) }
            assertNothingChanged(before, run)
        }

        @Test @DisplayName("D03 changer un type sur des données sales : convertit, remplace seulement les valeurs illisibles")
        fun typeChange() = library {
            val run = evolve(mapOf("attr:Book.pages" to withDefault("0"))) { set("Book.pages", "eType", "EInt") }
            assertCommitted(run)
            val expected = (0 until books).map { if (it % 20 == 1) 0L else 100L + it }
            assertEquals(expected.sorted(), values("Book", "pages").map { it as Long }.sorted())
            assertTrue(run.asked.single().second.reason.startsWith("$dirtyPages value(s)"), run.asked.single().second.reason)
        }

        @Test @DisplayName("D04 supprimer un attribut : ses valeurs disparaissent, les autres restent")
        fun deleteAttribute() = library {
            val run = evolve(mapOf("attr:Book.pages" to apply)) { deleteAttr("Book.pages") }
            assertCommitted(run)
            assertEquals(emptyList<Any>(), values("Book", "pages"))
            assertEquals(books, values("Book", "title").size)
        }

        @Test @DisplayName("D05 supprimer une référence simple : les liens partent, les auteurs restent")
        fun deleteReference() = library {
            val run = evolve(mapOf("ref:Book.writtenBy" to apply)) { deleteRef("Book.writtenBy") }
            assertCommitted(run)
            assertEquals(0L, links("writtenBy"))
            assertEquals(authors.toLong(), count("Author"))
        }

        @Test @DisplayName("D06 retirer une fonctionnalité entière : membres et prêts supprimés, exemplaires conservés")
        fun removeFeature() = library {
            val run = evolve(mapOf("ref:Library.members" to apply)) {
                deleteRef("Library.members")
                deleteClass("Member")
            }
            assertCommitted(run)
            assertFalse(hasClass("Member"))
            assertEquals(0L, count("Member") + count("Loan"))
            assertEquals(copies.toLong(), count("Copy"))
            assertEquals(books.toLong(), count("Book"))
        }

        @Test @DisplayName("D07 référence obligatoire, relier à l'existant : tous les livres ont le même éditeur")
        fun mandatoryReferenceLink() = library {
            assertCommitted(evolve { newClass("Publisher"); newAttr("Publisher", "name", "EString") })
            val publisher = insert("Publisher", "name", "Presses")
            val run = evolve(mapOf("ref:Book.publisher" to linkTo(publisher))) {
                newRef("Book", "publisher", "Publisher", false, 1, 1)
            }
            assertCommitted(run)
            assertEquals(books.toLong(), scalar("MATCH (:Book)-[r:publisher]->(p:Publisher) WHERE id(p) = $publisher RETURN count(r)"))
            assertEquals(1L, count("Publisher"))
        }

        @Test @DisplayName("D08 référence obligatoire, créer les cibles : un éditeur neuf par livre")
        fun mandatoryReferenceCreate() = library {
            val run = evolve(mapOf("ref:Book.publisher" to createTargets)) {
                newClass("Publisher")
                newAttr("Publisher", "name", "EString", 1)
                newRef("Book", "publisher", "Publisher", false, 1, 1)
            }
            assertCommitted(run)
            assertEquals(books.toLong(), count("Publisher"))
            assertEquals(books.toLong(), scalar("MATCH (:Book)-[:publisher]->(p:Publisher) RETURN count(DISTINCT p)"))
        }

        @Test @DisplayName("D09 relever un minimum : les livres sans auteur sont reliés")
        fun raiseLowerBound() = library {
            val anonymous = insert("Author", "name", "Anonymous")
            val run = evolve(mapOf("ref:Book.writtenBy" to linkTo(anonymous))) { set("Book.writtenBy", "lowerBound", 1) }
            assertCommitted(run)
            assertEquals(0L, scalar("MATCH (b:Book) WHERE NOT (b)-[:writtenBy]->() RETURN count(b)"))
            assertEquals(booksWithoutAuthor.toLong(), scalar("MATCH (:Book)-[r:writtenBy]->(a) WHERE id(a) = $anonymous RETURN count(r)"))
        }

        @Test @DisplayName("D10 changer la classe cible : les liens devenus faux sont retirés")
        fun retarget() = library {
            val run = evolve(mapOf("ref:Book.writtenBy" to apply)) {
                newClass("Writer")
                retarget("Book.writtenBy", "Writer")
            }
            assertCommitted(run)
            assertEquals(0L, links("writtenBy"))
            assertEquals(authors.toLong(), count("Author"))
        }
    }

    // ================================================================== changements refusés par l'outil
    @Nested
    inner class Refused {
        private fun refused(change: Lab.() -> Unit) = library {
            val before = dump()
            assertNothingChanged(before, evolve(change = change))
        }

        @Test @DisplayName("R01 resserrer un maximum dépassé par les données")
        fun tightenUpper() = refused { set("Book.writtenBy", "upperBound", 1) }

        @Test @DisplayName("R02 supprimer un containment qui casserait les prêts")
        fun breakingDeletion() = refused { deleteRef("Library.books") }

        @Test @DisplayName("R03 supprimer une classe encore visée par des références")
        fun deleteTargetedClass() = refused { deleteClass("Author") }

        @Test @DisplayName("R04 changer l'héritage d'une classe existante")
        fun superClass() = refused { get("Loan").createOutRef("eSuperTypes", get("Book")) }

        @Test @DisplayName("R05 rendre un attribut obligatoire")
        fun attributeLowerBound() = refused { set("Book.pages", "lowerBound", 1) }

        @Test @DisplayName("R06 échanger les noms de deux attributs")
        fun swapNames() = refused {
            val title = get("Book.title")
            val pages = get("Book.pages")
            title.putProperty("name", "pages")
            pages.putProperty("name", "title")
        }

        @Test @DisplayName("R07 lien en containment vers des objets déjà contenus")
        fun twoContainers() = refused { set("Loan.copy", "containment", true) }

        @Test @DisplayName("R08 valeur par défaut du mauvais type : refusée, rien n'est effacé")
        fun invalidDefault() = library {
            val before = dump()
            val run = evolve(mapOf("attr:Book.year" to withDefault("abc"))) { newAttr("Book", "year", "EInt", 1) }
            assertNothingChanged(before, run)
        }

        @Test @DisplayName("R09 nom de classe partagé avec un autre métamodèle : refus par prudence")
        fun sharedName() = library {
            manager().use { db ->
                val other = db.createNode("EPackage").also { it.putProperty("name", LibraryDatabase.OTHER_PACKAGE) }
                other.createChild("eClassifiers", "EClass").putProperty("name", "Book")
                db.saveChanges()
            }
            val before = dump()
            assertNothingChanged(before, evolve { set("Book", "name", "Publication") })
        }
    }

    // ================================================================== atomicité et robustesse
    @Nested
    inner class Atomicity {
        @Test @DisplayName("T01 version mixte de 6 changements, 2 refusés : exactement 4 dans le métamodèle et le modèle")
        fun mixedRelease() = library {
            val run = evolve(mapOf("attr:Book.pages" to reject)) {
                set("Book", "name", "Publication")
                newAttr("Book", "isbn", "EString")
                set("Member.name", "name", "fullName")
                deleteAttr("Book.pages")
                set("Book.writtenBy", "upperBound", 1)
                newClass("Publisher")
            }
            assertTrue(run.result.committed, run.text)
            assertEquals(4, run.applied.size, run.text)
            assertEquals(2, run.refused.size, run.text)
            assertTrue(hasClass("Publication") && hasClass("Publisher") && hasFeature("Publication", "isbn"))
            assertTrue(hasFeature("Publication", "pages"), "l'attribut dont la suppression est refusée reste")
            assertEquals(books, values("Publication", "pages").size)
            assertEquals(members, values("Member", "fullName").size)
            assertEquals(writtenByLinks.toLong(), links("writtenBy"))
            assertConsistent()
        }

        @Test @DisplayName("T02 l'utilisateur ne confirme pas : base identique")
        fun notConfirmed() = library {
            val before = dump()
            var shown = 0
            val run = evolve(confirm = { shown = it.size; false }) {
                set("Book", "name", "Publication")
                newClass("Publisher")
            }
            assertEquals(2, shown)
            assertNothingChanged(before, run)
        }

        @Test @DisplayName("T03 panne au milieu de la migration : base identique")
        fun crash() = library {
            val before = dump()
            var questions = 0
            assertThrows(IllegalStateException::class.java) {
                evolve(mapOf("attr:Book.pages" to apply, "ref:Book.writtenBy" to apply),
                    onQuestion = { if (++questions == 2) error("panne simulée") }) {
                    set("Book", "name", "Publication")
                    deleteAttr("Book.pages")
                    deleteRef("Book.writtenBy")
                }
            }
            assertEquals(before, dump())
        }

        @Test @DisplayName("T04 erreur dans le code qui modifie le métamodèle : base identique")
        fun failingChange() = library {
            val before = dump()
            assertThrows(IllegalStateException::class.java) {
                evolve {
                    set("Book", "name", "Publication")
                    newClass("Publisher")
                    db.saveChanges()
                    error("bug de l'application")
                }
            }
            assertEquals(before, dump())
        }

        @Test @DisplayName("T05 un refus entraîne les changements qui en dépendent")
        fun dependency() = library {
            val before = dump()
            val run = evolve(mapOf("ref:Library.members" to reject)) {
                deleteRef("Library.members")
                deleteClass("Member")
            }
            assertNothingChanged(before, run)
        }

        @Test @DisplayName("T06 un autre utilisateur ajoute un livre pendant une question : la base reste cohérente")
        fun concurrentWriteDuringQuestion() = library {
            val run = evolve(mapOf("attr:Book.year" to withDefault("2000")), onQuestion = { insert("Book", "title", "Concurrent") }) {
                newAttr("Book", "year", "EInt", 1)
            }
            assertEquals((books + 1).toLong(), count("Book"))
            if (run.result.committed) assertConsistent() else assertEquals(emptyList<Any>(), values("Book", "year"))
        }

        @Test @DisplayName("T07 trois versions successives sur les mêmes données")
        fun threeReleases() = library {
            assertCommitted(evolve { newAttr("Book", "isbn", "EString"); newClass("Publisher") })
            assertCommitted(evolve(mapOf("attr:Book.pages" to withDefault("0"))) { set("Book.pages", "eType", "EInt") })
            assertCommitted(evolve { set("Book", "name", "Publication"); set("Publication.writtenBy", "name", "authoredBy") })
            assertEquals(books.toLong(), count("Publication"))
            assertEquals(writtenByLinks.toLong(), links("authoredBy"))
        }
    }

    // ================================================================== classes abstraites
    @Nested
    inner class AbstractClasses {
        @Test @DisplayName("B01 référence obligatoire vers une classe abstraite : aucune instance n'en est créée")
        fun noAbstractTarget() = library {
            val run = evolve {
                newClass("Publisher")
                set("Publisher", "abstract", true)
                newRef("Book", "publisher", "Publisher", false, 1, 1)
            }
            assertTrue(run.result.committed, run.text)
            assertEquals(1, run.refused.size, run.text)
            assertTrue(run.result.refused.single().reason.contains("Publisher is abstract"), run.text)
            assertTrue(hasClass("Publisher") && !hasFeature("Book", "publisher"), run.text)
            assertEquals(0L, count("Publisher"))
            assertConsistent()
        }

        @Test @DisplayName("B02 rendre abstraite une classe qui a des instances : refusé, base identique")
        fun abstractWithInstances() = library {
            val before = dump()
            val run = evolve { set("Book", "abstract", true) }
            assertNothingChanged(before, run)
            assertTrue(run.text.contains("an abstract class cannot have instances"), run.text)
        }

        @Test @DisplayName("B03 une classe sans instance devient abstraite, puis concrète")
        fun toggleWithoutInstances() = library {
            val data = shape()
            assertCommitted(evolve { newClass("Publisher") })
            assertCommitted(evolve { set("Publisher", "abstract", true) })
            assertTrue(snapshot().classes.values.single { it.name == "Publisher" }.abstract)
            assertCommitted(evolve { set("Publisher", "abstract", false) })
            assertFalse(snapshot().classes.values.single { it.name == "Publisher" }.abstract)
            assertEquals(data, shape())
        }

        @Test @DisplayName("B04 les instances disparaissent dans la même évolution : la classe peut devenir abstraite")
        fun abstractAfterRemoval() = library {
            val run = evolve(mapOf("ref:Library.members" to apply)) {
                set("Member", "abstract", true)
                deleteRef("Library.members")
            }
            assertCommitted(run)
            assertEquals(0L, count("Member"))
        }
    }

    // ================================================================== mode « modèle seul »
    @Nested
    inner class ModelOnly {
        private val release: Lab.() -> Unit = {
            set("Book", "name", "Publication")
            set("Member.name", "name", "fullName")
            newAttr("Book", "year", "EInt", 1)
        }
        private val answers = mapOf("attr:Publication.year" to withDefault("2000"))

        @Test @DisplayName("M01 métamodèle déjà modifié : le modèle est adapté")
        fun adaptsModel() = library {
            val report = migrateModelOnly(answers, release)
            assertTrue(report.all { it.startsWith("DONE") }, report.joinToString("\n"))
            assertEquals(books.toLong(), count("Publication"))
            assertEquals(List(books) { 2000L }, values("Publication", "year"))
            assertConsistent()
        }

        @Test @DisplayName("M02 tout accepté : migrate et CoEvolution donnent le même modèle")
        fun sameResultInBothModes() {
            var byMigrate = emptyList<String>()
            var byCoEvolution = emptyList<String>()
            library { migrateModelOnly(answers, release); byMigrate = shape() }
            library {
                evolve(mapOf("attr:Publication.year" to withDefault("2000")), change = release)
                byCoEvolution = shape()
            }
            assertEquals(byCoEvolution, byMigrate)
        }

        @Test @DisplayName("M03 refus : migrate laisse le métamodèle modifié (différence voulue avec CoEvolution)")
        fun refusalKeepsMetamodelChange() = library {
            migrateModelOnly(mapOf("attr:Book.pages" to reject)) { deleteAttr("Book.pages") }
            assertFalse(hasFeature("Book", "pages"), "le métamodèle reste modifié")
            assertEquals(books, values("Book", "pages").size, "les valeurs restent")
        }

        @Test @DisplayName("M04 métamodèle incohérent : le changement en cause n'est pas migré")
        fun incoherentMetamodel() = library {
            val report = migrateModelOnly { deleteClass("Author") }
            assertTrue(report.any { it.startsWith("REJECTED") }, report.joinToString("\n"))
            assertEquals(authors.toLong(), count("Author"))
            assertEquals(writtenByLinks.toLong(), links("writtenBy"))
        }
    }

    // ================================================================== limites connues
    /**
     * Ces tests PASSENT tant que le défaut existe : ils le reproduisent et le documentent.
     * Si l'un d'eux échoue un jour, c'est que la limite a été corrigée : il faut alors inverser son assertion.
     */
    @Nested
    inner class KnownLimits {
        @Test @DisplayName("L01 CoEvolution : un objet ajouté pendant la confirmation n'est pas contrôlé")
        fun concurrentWriteDuringConfirmation() = library {
            val run = evolve(mapOf("attr:Book.year" to withDefault("2000")),
                confirm = { insert("Book", "title", "Concurrent"); true }) { newAttr("Book", "year", "EInt", 1) }
            assertTrue(run.result.committed, run.text)
            assertEquals(1L, scalar("MATCH (b:Book) WHERE b.year IS NULL RETURN count(b)"))
        }

        @Test @DisplayName("L02 CoEvolution : une suppression annulée par ricochet manque dans le compte rendu")
        fun silentRevert() = library {
            val run = evolve {
                deleteAttr("Author.name")
                db.saveChanges()
                deleteClass("Author")
            }
            assertFalse(run.result.committed, run.text)
            assertTrue(hasFeature("Author", "name"))
            assertFalse(run.text.contains("delete attribute Author.name"), run.text)
        }

        @Test @DisplayName("L03 migrate : échanger deux noms de classe renomme les données de la mauvaise classe")
        fun swappedClasses() = library {
            migrateModelOnly {
                val author = get("Author")
                val member = get("Member")
                author.putProperty("name", "Member")
                member.putProperty("name", "Author")
                set("Author.name", "name", "fullName")
            }
            assertEquals(members, values("Member", "fullName").size, "les membres ont été renommés à la place des auteurs")
            assertEquals(authors, values("Author", "name").size)
        }

        @Test @DisplayName("L04 migrate : après un renommage refusé, l'étape suivante touche l'autre référence")
        fun refusedRenameThenContainment() = library {
            boxWithTwoReferences()
            migrateModelOnly(mapOf("ref:Box.kept" to reject)) {
                deleteRef("Box.kept")
                db.saveChanges()
                set("Box.moved", "name", "kept")
                set("Box.moved", "containment", true)
            }
            assertEquals(1L, scalar("MATCH (:Box)-[r:kept]->() WHERE r.containment RETURN count(r)"),
                "l'ancien lien kept est devenu un containment")
        }

        @Test @DisplayName("L05 migrate : recréer un attribut après un refus de suppression écrase les valeurs")
        fun recreatedAttribute() = library {
            migrateModelOnly(mapOf("attr:Book.pages:delete" to reject, "attr:Book.pages" to withDefault("0"))) {
                deleteAttr("Book.pages")
                db.saveChanges()
                newAttr("Book", "pages", "EInt", 1)
            }
            assertEquals(List(books) { 0L }, values("Book", "pages"))
        }

        /** Un petit métamodèle en plus : Box a deux références simples vers des Item libres. */
        private fun LibraryDatabase.boxWithTwoReferences() {
            assertCommitted(evolve {
                newClass("Box"); newClass("Item")
                newRef("Box", "kept", "Item"); newRef("Box", "moved", "Item")
            })
            manager().use { db ->
                val box = db.createNode("Box")
                box.createOutRef("kept", db.createNode("Item"))
                box.createOutRef("moved", db.createNode("Item"))
                db.saveChanges()
            }
        }
    }
}
