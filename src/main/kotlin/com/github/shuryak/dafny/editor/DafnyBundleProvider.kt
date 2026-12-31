package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.dafnyFileIcon
import com.github.shuryak.dafny.isDafnySource
import com.intellij.ide.FileIconProvider
import com.intellij.openapi.extensions.PluginAware
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.textmate.api.TextMateBundleProvider
import org.jetbrains.plugins.textmate.api.TextMateBundleProvider.PluginBundle

internal class DafnyFileIconProvider : FileIconProvider, DumbAware {
    override fun getIcon(file: VirtualFile, flags: Int, project: Project?) =
        if (!file.isDirectory && file.isDafnySource) dafnyFileIcon else null
}

internal class DafnyBundleProvider : TextMateBundleProvider, PluginAware {
    private lateinit var bundle: PluginBundle

    override fun setPluginDescriptor(pluginDescriptor: PluginDescriptor) {
        bundle = PluginBundle("Dafny", pluginDescriptor.pluginPath.resolve("textmate"))
    }

    override fun getBundles() = listOf(bundle)
}
