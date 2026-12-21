import geodes.sms.neo4j.io.GraphManager
import geodes.sms.neo4j.io.controllers.INodeController

/**
 * Les éléments du métamodèle Library du rapport (figure du diagramme), tels que renvoyés par [buildLibraryMetamodel].
 * Les deux exemples (évolution d'un attribut, suppression en cascade) partent de CE métamodèle, construit une seule fois ici.
 */
internal class LibraryMetamodel(
    val pkg: INodeController,
    // les six classes
    val library: INodeController,
    val bookshelf: INodeController,
    val libraryContent: INodeController,
    val book: INodeController,
    val magazine: INodeController,
    val author: INodeController,
    // les attributs
    val libraryName: INodeController,
    val address: INodeController,
    val category: INodeController,
    val title: INodeController,
    val year: INodeController,
    val authorName: INodeController,
    // les références
    val shelves: INodeController,
    val contents: INodeController,
    val authors: INodeController,
    val works: INodeController
) {
    /** Noms courts utilisés par les tests pour écrire les événements attendus (@year, @bookshelf...). */
    val named: Map<String, INodeController> = mapOf(
        "pkg" to pkg,
        "library" to library, "bookshelf" to bookshelf, "libraryContent" to libraryContent,
        "book" to book, "magazine" to magazine, "author" to author,
        "libraryName" to libraryName, "address" to address, "category" to category,
        "title" to title, "year" to year, "authorName" to authorName,
        "shelves" to shelves, "contents" to contents, "authors" to authors, "works" to works
    )
}

/**
 * Construit le métamodèle Library du diagramme avec l'API NMF (GraphManager / INodeController), puis l'enregistre en base.
 *
 * Représentation (la même que celle de l'EcoreLoader) :
 *  - un nœud par élément : EPackage, EClass, EAttribute, EReference, dont le nom, le type et les bornes sont des propriétés ;
 *  - une relation de CONTENANCE de l'élément vers son parent (createChild) : eClassifiers, eAttributes, eReferences ;
 *  - une relation ORDINAIRE entre éléments (createOutRef) : eSuperTypes, eReferenceType, eOpposite.
 *
 * Le code est volontairement écrit "à plat", sans fonction utilitaire, pour pouvoir être cité tel quel dans le rapport.
 */
internal fun buildLibraryMetamodel(graphManager: GraphManager): LibraryMetamodel {
    // 1. Le paquetage racine
    val pkg = graphManager.createNode("EPackage")
    pkg.putProperty("name", "library")

    // 2. Les six classes, contenues dans le paquetage
    val library = pkg.createChild("eClassifiers", "EClass")
    library.putProperty("name", "Library")
    val bookshelf = pkg.createChild("eClassifiers", "EClass")
    bookshelf.putProperty("name", "Bookshelf")
    val libraryContent = pkg.createChild("eClassifiers", "EClass")
    libraryContent.putProperty("name", "LibraryContent")
    val book = pkg.createChild("eClassifiers", "EClass")
    book.putProperty("name", "Book")
    val magazine = pkg.createChild("eClassifiers", "EClass")
    magazine.putProperty("name", "Magazine")
    val author = pkg.createChild("eClassifiers", "EClass")
    author.putProperty("name", "Author")

    // 3. L'héritage : Book et Magazine étendent LibraryContent
    book.createOutRef("eSuperTypes", libraryContent)
    magazine.createOutRef("eSuperTypes", libraryContent)

    // 4. Les attributs, contenus dans leur classe (tous de type texte au départ)
    val libraryName = library.createChild("eAttributes", "EAttribute")
    libraryName.putProperty("name", "name")
    libraryName.putProperty("eType", "EString")
    val address = library.createChild("eAttributes", "EAttribute")
    address.putProperty("name", "address")
    address.putProperty("eType", "EString")
    val category = bookshelf.createChild("eAttributes", "EAttribute")
    category.putProperty("name", "category")
    category.putProperty("eType", "EString")
    val title = libraryContent.createChild("eAttributes", "EAttribute")
    title.putProperty("name", "title")
    title.putProperty("eType", "EString")
    val year = libraryContent.createChild("eAttributes", "EAttribute")
    year.putProperty("name", "year")
    year.putProperty("eType", "EString")
    val authorName = author.createChild("eAttributes", "EAttribute")
    authorName.putProperty("name", "name")
    authorName.putProperty("eType", "EString")

    // 5. Les références, contenues dans leur classe et typées par une relation eReferenceType
    //    Library -> Bookshelf : agrégation (containment=false), 0..*
    val shelves = library.createChild("eReferences", "EReference")
    shelves.putProperty("name", "shelves")
    shelves.putProperty("lowerBound", 0)
    shelves.putProperty("upperBound", -1)
    shelves.putProperty("containment", false)
    shelves.createOutRef("eReferenceType", bookshelf)

    //    Bookshelf -> LibraryContent : composition (containment=true), 0..*
    val contents = bookshelf.createChild("eReferences", "EReference")
    contents.putProperty("name", "contents")
    contents.putProperty("lowerBound", 0)
    contents.putProperty("upperBound", -1)
    contents.putProperty("containment", true)
    contents.createOutRef("eReferenceType", libraryContent)

    //    LibraryContent <-> Author : association bidirectionnelle (deux références opposées)
    val authors = libraryContent.createChild("eReferences", "EReference")
    authors.putProperty("name", "authors")
    authors.putProperty("lowerBound", 1)
    authors.putProperty("upperBound", -1)
    authors.putProperty("containment", false)
    authors.createOutRef("eReferenceType", author)

    val works = author.createChild("eReferences", "EReference")
    works.putProperty("name", "works")
    works.putProperty("lowerBound", 0)
    works.putProperty("upperBound", -1)
    works.putProperty("containment", false)
    works.createOutRef("eReferenceType", libraryContent)

    authors.createOutRef("eOpposite", works)
    works.createOutRef("eOpposite", authors)

    // 6. Un seul commit : tout ce qui précède est écrit en base d'un coup
    graphManager.saveChanges()

    return LibraryMetamodel(
        pkg, library, bookshelf, libraryContent, book, magazine, author,
        libraryName, address, category, title, year, authorName,
        shelves, contents, authors, works
    )
}
