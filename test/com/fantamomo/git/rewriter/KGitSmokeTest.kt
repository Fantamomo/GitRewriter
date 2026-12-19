package com.fantamomo.git.rewriter

import com.github.syari.kgit.KGit
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KGitSmokeTest {
    @Test
    fun initAddCommitLog() {
        val dir = createTempDirectory("kgit").toFile()
        try {
            KGit.init { setDirectory(dir) }.use { git ->
                dir.resolve("a.txt").writeText("hello")
                git.add { addFilepattern("a.txt") }
                git.commit {
                    message = "first"
                    setAuthor("t", "t@t")
                    setCommitter("t", "t@t")
                    setSign(false)
                }
                assertEquals("first", git.log().first().fullMessage)
                assertTrue(git.status().isClean)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
