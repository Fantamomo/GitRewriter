package com.fantamomo.git.rewriter.util

import java.net.URI
import java.nio.file.*

data object NoOpPath : Path {
    override fun getFileSystem() = throw UnsupportedOperationException()

    override fun isAbsolute() = false

    override fun getRoot() = this

    override fun getFileName() = null

    override fun getParent() = null

    override fun getNameCount() = 0

    override fun getName(index: Int) = throw UnsupportedOperationException()

    override fun subpath(beginIndex: Int, endIndex: Int) = throw UnsupportedOperationException()

    override fun startsWith(other: Path) = false

    override fun endsWith(other: Path) = false

    override fun normalize() = this

    override fun resolve(other: Path) = throw UnsupportedOperationException()

    override fun relativize(other: Path) = throw UnsupportedOperationException()

    override fun toUri(): URI = throw UnsupportedOperationException()

    override fun toAbsolutePath(): Path = throw UnsupportedOperationException()

    override fun toRealPath(vararg options: LinkOption): Path = throw UnsupportedOperationException()

    override fun register(
        watcher: WatchService,
        events: Array<out WatchEvent.Kind<*>>,
        vararg modifiers: WatchEvent.Modifier?
    ): WatchKey = throw UnsupportedOperationException()

    override fun compareTo(other: Path) = if (other === this) 0 else throw UnsupportedOperationException()
}