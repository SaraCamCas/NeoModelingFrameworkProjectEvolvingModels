package geodes.sms.nmf.evolution.dsl2

sealed class Element {
    abstract val op: Operation
    abstract val name: String
    abstract val key: String // id de l'élément
}

/* This is how the rest of the structure looks like:
data class ClassElem (
    val name: String
) : Element()

data class AttributeElem (
    val name: String,
    val cls: String
) : Element()

data class ReferenceElem(
    val name: String,
    val cls: String,
    val containment: Boolean = false
) : Element()

Examples of containment:
val contents = ReferenceElem("contents", "Bookshelf", containment = true)


*/