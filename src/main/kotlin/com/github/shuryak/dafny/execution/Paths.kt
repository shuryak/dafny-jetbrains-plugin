package com.github.shuryak.dafny.execution

import java.nio.file.InvalidPathException
import java.nio.file.Path

/** A path written by a user or Dafny, which can be relative to [directory]. Null if the system doesn't allow it. */
internal fun pathIn(directory: Path?, value: String): Path? = try {
    (directory?.resolve(value) ?: Path.of(value)).normalize()
} catch (_: InvalidPathException) {
    null
}
