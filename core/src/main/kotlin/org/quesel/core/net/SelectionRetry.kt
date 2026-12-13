package org.quesel.core.net

import org.quesel.core.settings.AfterSelection

/**
 * The translation route a selection action began with. [Local] is the on-device translator,
 * [Provider] a pinned online translator, and [Settings] the settings' engine chain when it holds
 * no online engine. A chain that could upload is not kept as a plan: it cannot be repeated
 * without the user's consent.
 */
sealed interface TranslationPlan {
    /** The engine a run with this plan passes to the translator; null is the settings' chain. */
    val engine: String?

    data object Local : TranslationPlan {
        override val engine: String get() = TranslationRoute.LOCAL
    }

    data class Provider(val id: String) : TranslationPlan {
        override val engine: String get() = id
    }

    data object Settings : TranslationPlan {
        override val engine: String? get() = null
    }
}

/** What an interrupted selection action does when its area is shown again. */
enum class RetryDecision {
    /** Repeat the action at once, with the stored plan carried into the new run. */
    AUTOMATIC,

    /** The run cannot continue as planned: offer "Run again" and wait for the user's tap. */
    RUN_AGAIN,
}

/**
 * Decisions for a selection action that switching areas interrupted, and for the On device /
 * Online source switch. Pure: the caller supplies the plan stored at the start, the route as it
 * resolves now, and whether a read could upload.
 */
object SelectionRetry {
    /**
     * Whether [action] may run again by itself. [plan] is the translation plan stored when the
     * action began, [current] the plan the route resolves to now (null when no safe plan
     * resolves), and [cloudOcr] whether reading the region again could upload it. A local plan
     * reruns only while the route still resolves to the same plan; an online, changed or
     * unpinned plan would repeat an upload or follow a choice the user did not make, so it waits
     * for a tap.
     */
    fun afterInterruption(
        action: AfterSelection,
        plan: TranslationPlan?,
        current: TranslationPlan?,
        cloudOcr: Boolean,
    ): RetryDecision = when (action) {
        AfterSelection.IMAGE -> RetryDecision.RUN_AGAIN
        AfterSelection.NONE -> RetryDecision.AUTOMATIC
        AfterSelection.TEXT -> if (cloudOcr) RetryDecision.RUN_AGAIN else RetryDecision.AUTOMATIC
        AfterSelection.TRANSLATE -> when {
            cloudOcr -> RetryDecision.RUN_AGAIN
            plan == null || plan != current -> RetryDecision.RUN_AGAIN
            plan is TranslationPlan.Provider -> RetryDecision.RUN_AGAIN
            else -> RetryDecision.AUTOMATIC
        }
    }

    /** Whether changing the On device / Online source changes [action]'s answer. */
    fun usesSource(action: AfterSelection): Boolean =
        action == AfterSelection.TEXT || action == AfterSelection.TRANSLATE
}
