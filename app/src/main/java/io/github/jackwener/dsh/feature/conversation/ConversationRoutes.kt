package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_MODEL
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_PROVIDER
import io.github.jackwener.dsh.core.magpie.retiredMagpieRoute
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.session.ResolvedModel

/** Historical phone catalogs used a synthetic owner. A missing owner is possible after upgrade. */
internal fun retiredPhoneRoute(provider: String?, model: String?): Boolean =
    retiredMagpieRoute(provider, model) || provider == UNAVAILABLE_PROVIDER ||
        (provider.isNullOrEmpty() && model == UNAVAILABLE_MODEL)

internal val ModelChoice.retiredRoute get() = retiredPhoneRoute(provider?.id, model)
internal val ResolvedModel.retiredRoute get() = retiredPhoneRoute(selection.provider, selection.model) || choice.retiredRoute

internal fun List<ProviderConfig>.directChatProviders(): List<ProviderConfig> = mapNotNull { provider ->
    if (retiredPhoneRoute(provider.id, null)) return@mapNotNull null
    if (provider.models.none { retiredPhoneRoute(provider.id, it) }) return@mapNotNull provider
    val models = provider.models.filterNot { retiredPhoneRoute(provider.id, it) }
    if (models.isEmpty()) null else provider.copy(models = models)
}
