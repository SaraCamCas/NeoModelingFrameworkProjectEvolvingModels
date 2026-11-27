package geodes.sms.nmf.evolution.dsl2

data class ReferenceElem(
    val name: String,
    val cls: String,
    val containment: Boolean = false
) : Element()

/*

Examples of containment:
val contents = ReferenceElem("contents", "Bookshelf", containment = true)


*/