package co.dbdigital.alfred.llm

class FakeLlmProvider(replies: List<LlmReply>) : LlmProvider {
    private val queue = ArrayDeque(replies)
    val received = mutableListOf<Conversation>()

    constructor(vararg replies: LlmReply) : this(replies.toList())

    override suspend fun complete(conversation: Conversation): LlmReply {
        received += conversation
        return queue.removeFirstOrNull() ?: error("FakeLlmProvider queue is empty")
    }
}
