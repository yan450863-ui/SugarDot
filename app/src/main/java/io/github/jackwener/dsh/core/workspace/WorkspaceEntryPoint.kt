package io.github.jackwener.dsh.core.workspace

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WorkspaceEntryPoint {
    fun workspaces(): WorkspaceRepository
}
