package geodes.sms.nmf.evolution.dsl2

data class UpdateOp (
    val property: Property,
    val from: String?,
    val to: String?
) : Operation()