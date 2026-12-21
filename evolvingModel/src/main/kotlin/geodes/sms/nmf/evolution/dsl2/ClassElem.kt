package geodes.sms.nmf.evolution.dsl2

data class ClassElem (
    override val op: Operation,
    override val name: String
) : Element() {
    override val key get() = "class:$name"
}