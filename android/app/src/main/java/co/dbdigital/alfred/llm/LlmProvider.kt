package co.dbdigital.alfred.llm

interface LlmProvider {
    /** @throws LlmError on any failure. */
    suspend fun complete(conversation: Conversation): LlmReply
}
