package geodes.sms.nmf.evolution.dsl2

data class DeleteOp (
    val removedWith: List<String> = emptyList()
) : Operation()