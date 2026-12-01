package geodes.sms.nmf.evolution.dsl2

abstract class Element {
    abstract val operation : Operation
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