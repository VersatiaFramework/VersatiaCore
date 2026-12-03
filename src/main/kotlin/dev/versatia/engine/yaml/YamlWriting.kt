package dev.versatia.engine.yaml

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** [text] as a double-quoted YAML scalar, which reads back exactly as [text]. */
internal fun doubleQuoted(text: String) = buildString {
    append('"')
    for (c in text) when (c) {
        '\\', '"' -> append('\\').append(c)
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        else -> append(c)
    }
    append('"')
}

/**
 * Adds [text], lines of YAML, at the end of [file] after a blank line, in the line breaks the file uses, replacing the
 * file in one step so that a failure never leaves half of it; a link an admin put in its place is written through, and
 * the permissions of the file are kept where the file system has them. Throws an `IOException` when it cannot.
 */
internal fun appendYaml(file: File, text: String) {
    val path = file.toPath().let { if (Files.isSymbolicLink(it)) it.toRealPath() else it.toAbsolutePath() }
    val content = if (Files.exists(path)) Files.readString(path) else ""
    val lineBreak = if ("\r\n" in content) "\r\n" else "\n"
    val gap = when {
        content.isEmpty() || content.endsWith("\n\n") || content.endsWith("\r\n\r\n") -> ""
        content.endsWith("\n") -> lineBreak
        else -> lineBreak + lineBreak
    }
    val next = content + gap + text.replace("\r\n", "\n").replace("\n", lineBreak)
    Files.createDirectories(path.parent)
    val temporary = Files.createTempFile(path.parent, ".${path.fileName}", ".tmp")
    try {
        Files.writeString(temporary, next)
        if (Files.exists(path)) runCatching { Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(path)) }
        try {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temporary)
    }
}
