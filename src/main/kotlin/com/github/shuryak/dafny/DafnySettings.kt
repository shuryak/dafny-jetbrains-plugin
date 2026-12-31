package com.github.shuryak.dafny

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.util.messages.Topic

internal interface DafnyServerControl {
    fun restart()

    companion object {
        val TOPIC = Topic(DafnyServerControl::class.java, Topic.BroadcastDirection.NONE)
    }
}

@Service(Service.Level.PROJECT)
@State(name = "ShuryakDafny", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
internal class DafnySettings : SerializablePersistentStateComponent<DafnyOptions>(DafnyOptions()) {
    fun replace(options: DafnyOptions) {
        updateState { options }
    }
}
