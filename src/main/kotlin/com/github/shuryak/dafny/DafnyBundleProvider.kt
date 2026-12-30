package com.github.shuryak.dafny

import com.intellij.ide.FileIconProvider
import com.intellij.openapi.extensions.PluginAware
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.textmate.api.TextMateBundleProvider
import org.jetbrains.plugins.textmate.api.TextMateBundleProvider.PluginBundle

internal val dafnyFileIcon get() = IconLoader.getIcon("/icons/dafnyFile.svg", DafnyFileIconProvider::class.java)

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
