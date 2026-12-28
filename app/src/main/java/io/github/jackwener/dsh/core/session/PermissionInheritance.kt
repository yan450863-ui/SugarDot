package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.ruleIdOfSession

internal fun usesLocalPermissionDefault(id: String, hostId: String?): Boolean =
    hostId == null && '/' !in id && ruleIdOfSession(id) == null

internal fun effectivePermission(explicit: PermissionPreset?, default: PermissionPreset): PermissionPreset =
    explicit ?: default

internal fun persistedPermission(explicit: PermissionPreset?, actual: PermissionPreset, inherits: Boolean): String? =
    if (inherits) explicit?.id else actual.id

/** Local defaults never grant a different host unattended write access. */
internal fun initialPermission(explicit: PermissionPreset?, default: PermissionPreset, host: String?): PermissionPreset =
    explicit ?: if (host != null && default == PermissionPreset.Full) PermissionPreset.Ask else default

/** Imported history is not evidence of a current grant, even if this device defaults to Full. */
internal fun importedPermission(saved: String?, local: PermissionPreset): String =
    if (local == PermissionPreset.ReadOnly || saved == PermissionPreset.ReadOnly.id) PermissionPreset.ReadOnly.id else PermissionPreset.Ask.id

internal fun permissionSourceMatches(ownerHost: String?, sourceHost: String?, generation: Int, current: Int): Boolean =
    ownerHost == sourceHost && generation == current
