package geodes.sms.nmf.evolution.dsl2

data class ReferenceElem(
    override val op: Operation,
    override val name: String,
    val cls: String
) : Element() {
    override val key get() = "ref:$cls.$name"
}