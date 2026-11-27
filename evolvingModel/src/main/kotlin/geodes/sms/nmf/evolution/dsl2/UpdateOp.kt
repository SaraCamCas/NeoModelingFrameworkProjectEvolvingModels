package geodes.sms.nmf.evolution.dsl2

data class UpdateOp (
    val property: String,
    val from: Any?,
    val to: Any?
) : Operation()