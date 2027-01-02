package com.github.shuryak.dafny

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal interface DafnyServerControl {
    fun restart()

    companion object {
        val TOPIC = Topic(DafnyServerControl::class.java, Topic.BroadcastDirection.NONE)
    }
}

/** Preferences of one person. The [TeamOptions] in them always have default values, which the IDE does not save. */
@Service(Service.Level.PROJECT)
@State(name = "ShuryakDafny", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
internal class LocalSettings : SerializablePersistentStateComponent<DafnyOptions>(DafnyOptions()) {
    fun replace(options: DafnyOptions) {
        updateState { options }
    }
}

/** Settings in a file that the project can keep under version control. */
@Service(Service.Level.PROJECT)
@State(name = "DafnyTeamSettings", storages = [Storage("dafny.xml")])
internal class TeamSettings(private val project: Project, private val scope: CoroutineScope) :
    SerializablePersistentStateComponent<TeamOptions>(TeamOptions()) {
    @Volatile private var ready = false

    override fun initializeComponent() {
        ready = true
    }

    /** The IDE calls it again when the file changes, for example after a pull. */
    override fun loadState(state: TeamOptions) {
        val before = DafnyOptions().with(this.state).serverCommand()
        super.loadState(state)
        if (!ready || DafnyOptions().with(state).serverCommand() == before) return
        scope.launch(Dispatchers.EDT) { project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart() }
    }

    fun replace(options: TeamOptions) {
        updateState { options }
    }
}

@Service(Service.Level.PROJECT)
internal class DafnySettings(project: Project) {
    private val local = project.service<LocalSettings>()
    private val team = project.service<TeamSettings>()

    val state get() = local.state.with(team.state)

    fun replace(options: DafnyOptions) {
        local.replace(options.with(TeamOptions()))
        team.replace(options.team)
    }
}
