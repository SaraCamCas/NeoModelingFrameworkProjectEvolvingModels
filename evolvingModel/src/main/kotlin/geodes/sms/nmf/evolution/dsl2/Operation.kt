package geodes.sms.nmf.evolution.dsl2

abstract class Operation {
}

/* This is how the rest of the structure looks like:

data class CreateOP(
    override val cls: String,
    val name: String,
    val type: String
) : Operation()

data class RenameOp (
    val to: String
) : Operation()

data class UpdateOp (
    val property: String,
    val from: Any?,
    val to: Any?
) : Operation()

data class DeleteOp (
    val removedWith: List<String> = emptyList()
) : Operation()

data class Change (
    val element: Element,
    val op: Operation)

!!!!!!! This is the connection:
data class ChangeOpElem(
    val element: Element,
    val op: Operation)

Example : Change(ClassElem("Book"), RenameOp("Books"))
*/