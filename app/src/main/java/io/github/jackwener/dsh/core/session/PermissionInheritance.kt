package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.ruleIdOfSession

internal fun usesLocalPermissionDefault(id: String, hostId: String?): Boolean =
    hostId == null && '/' !in id && ruleIdOfSession(id) == null

internal fun effectivePermission(explicit: PermissionPreset?, default: PermissionPreset): PermissionPreset =
    explicit ?: default

internal fun persistedPermission(explicit: PermissionPreset?, actual: PermissionPreset, inherits: Boolean): String? =
    if (inherits) explicit?.id else actual.id
