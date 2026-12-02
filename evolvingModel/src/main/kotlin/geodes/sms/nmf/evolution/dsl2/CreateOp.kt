package geodes.sms.nmf.evolution.dsl2

data class CreateOp(
    val type: String? = null,
    val lowerBound: Int = 0
) : Operation()