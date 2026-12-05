package geodes.sms.nmf.evolution.dsl2

sealed class Element {
    abstract val op: Operation
    abstract val name: String
    abstract val key: String // id de l'élément
}