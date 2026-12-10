package com.personal.assistant.brain

import com.personal.assistant.skills.SkillRegistry

/**
 * The assistant's "brain": takes what the user said, decides which skills to run,
 * and returns the reply to speak.
 *
 * Only [GeminiBrain] exists today. To switch to Claude or an on-device model,
 * write another implementation and change the one line in AssistantController that creates it.
 */
interface Brain {
    suspend fun respond(userText: String, skills: SkillRegistry): String

    /** Forget the conversation so far. */
    fun reset()
}
