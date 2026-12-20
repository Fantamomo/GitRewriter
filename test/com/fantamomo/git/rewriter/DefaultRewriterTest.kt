package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.engine.DefaultRewriter
import com.fantamomo.git.rewriter.model.*
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.ObjectId
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class DefaultRewriterTest {
    private fun history(test: (Git) -> Unit) {
        val dir = createTempDirectory().toFile()
        try {
            Git.init().setDirectory(dir).setInitialBranch("main").call().use { git ->
                for (message in listOf("first", "second", "third")) {
                    dir.resolve("file").writeText(message)
                    git.add().addFilepattern("file").call()
                    git.commit().setMessage(message).setSign(false)
                        .setAuthor("Test", "t@example.org").setCommitter("Test", "t@example.org").call()
                }
                test(git)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dryRunPredictsDescendantsWithoutWriting() = history { git ->
        val repo = git.repository
        val old = repo.resolve("HEAD")
        val plan = RewritePlan(
            RewriteInput(repo.workTree.toPath()),
            RewriteScope(range = RewriteScope.CommitRange("HEAD~2", "HEAD~1")),
            listOf(
                RewriteRule(
                "edit second", { it.builder.message = "edited" },
                GroupMatcher.AllOf(listOf(CommitMatcher { it.commit.fullMessage == "second" }))
            )
            ),
            RewriteOutput.InPlace,
            RewriteOptions(dryRun = true)
        )
        val preview = DefaultRewriter.rewrite(plan)
        assertEquals(3, preview.visitedCommits)
        assertEquals(1, preview.matchedCommits)
        assertEquals(2, preview.rewrittenCommits)
        val predicted = ObjectId.fromString(preview.updatedRefs.getValue("refs/heads/main"))
        assertFalse(repo.newObjectReader().use { it.has(predicted) })
        assertEquals(old, repo.resolve("HEAD"))
        assertNull(repo.exactRef("refs/original/refs/heads/main"))
        assertEquals(preview, DefaultRewriter.rewrite(plan.copy(options = RewriteOptions())))
        assertEquals(predicted, repo.resolve("HEAD"))
        assertEquals(old, repo.resolve("refs/original/refs/heads/main"))
        assertEquals(listOf("third", "edited", "first"), git.log().call().map { it.fullMessage })
    }

    @Test
    fun removePathDropsMatchingFilesAndEmptyDirectories() {
        val dir = createTempDirectory().toFile()
        try {
            Git.init().setDirectory(dir).setInitialBranch("main").call().use { git ->
                dir.resolve("secrets").mkdirs()
                dir.resolve("src").mkdirs()
                dir.resolve("secrets/key.env").writeText("key")
                dir.resolve("src/main.kt").writeText("main")
                dir.resolve("src/.env").writeText("env")
                git.add().addFilepattern(".").call()
                git.commit().setMessage("add").setSign(false).call()
                val repo = git.repository
                val plan = RewritePlan(
                    RewriteInput(repo.workTree.toPath()),
                    RewriteScope(),
                    listOf(
                        RewriteRule("env", RewriteAction.RemovePath("**/.env")),
                        RewriteRule("secrets", RewriteAction.RemovePath("secrets/**")),
                    ),
                    RewriteOutput.InPlace,
                    RewriteOptions(dryRun = true),
                )
                val preview = DefaultRewriter.rewrite(plan)
                assertEquals(1, preview.rewrittenCommits)
                assertEquals(preview, DefaultRewriter.rewrite(plan.copy(options = RewriteOptions())))
                val head = repo.parseCommit(repo.resolve("HEAD"))
                val paths = org.eclipse.jgit.treewalk.TreeWalk(repo).use { walk ->
                    walk.addTree(head.tree)
                    walk.isRecursive = true
                    buildList { while (walk.next()) add(walk.pathString) }
                }
                assertEquals(listOf("src/main.kt"), paths)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Ignore
    @Test
    fun cliPreviewDoesNotExecutePendingActions() = history { git ->
        val repo = git.repository
        val args = arrayOf("--message", "second", "--drop", repo.workTree.path)
        val output = java.io.ByteArrayOutputStream()
        assertEquals(0, run(args + "--dry-run", out = java.io.PrintStream(output)))
        assertContains(output.toString(), "Matched 1 of 3")
        assertEquals(3, git.log().call().count())
    }
}
