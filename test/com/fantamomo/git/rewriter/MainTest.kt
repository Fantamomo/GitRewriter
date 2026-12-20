package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.engine.Rewriter
import com.fantamomo.git.rewriter.model.RewriteResult
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class MainTest {
    private class Output {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()

        fun run(vararg args: String, rewriter: Rewriter = Rewriter.NotImplemented): Int =
            run(arrayOf(*args), rewriter, PrintStream(out, true), PrintStream(err, true))
    }

    @Test
    fun helpPrintsUsage() {
        val o = Output()
        assertEquals(0, o.run("--help"))
        assertContains(o.out.toString(), "Usage: git-rewriter")
    }

    @Test
    fun invalidArgumentsExitWith2() {
        val o = Output()
        assertEquals(2, o.run("--bogus"))
        assertContains(o.err.toString(), "unknown option '--bogus'")
    }

    @Test
    fun passesPlanToRewriter() {
        val o = Output()
        val code = o.run("--drop", "--dry-run", rewriter = { plan, _ ->
            assertEquals(true, plan.options.dryRun)
            RewriteResult(visitedCommits = 3, rewrittenCommits = 1, droppedCommits = 1, updatedRefs = mapOf("refs/heads/main" to "abc"))
        })
        assertEquals(0, code)
        assertContains(o.out.toString(), "would rewrite 1 of 3 commits, dropped 1")
        assertContains(o.out.toString(), "refs/heads/main -> abc")
    }

    @Test
    fun unimplementedRewriterExitsWith1() {
        val o = Output()
        assertEquals(1, o.run("--drop"))
        assertContains(o.err.toString(), "not implemented")
    }

    // ---------------------------------------------------------------- end to end, with the real rewriter

    @Test
    fun dryRunReportsWithoutChangingAnything() = TestRepo.linear().use { r ->
        val head = r.resolve("HEAD")
        val o = Output()
        assertEquals(0, o.run(r.dir.path, "--message", "^second$", "--drop", "--dry-run", "--no-log-file", rewriter = Rewriter.Default))
        assertContains(o.out.toString(), "would rewrite 1 of 3 commits, dropped 1")
        assertContains(o.out.toString(), "refs/heads/main -> ")
        assertEquals(head, r.resolve("HEAD"))
        assertEquals(3, r.messages().size)
    }

    @Test
    fun rewritesInPlace() = TestRepo.linear().use { r ->
        val o = Output()
        assertEquals(0, o.run(r.dir.path, "--message", "^second$", "--drop", "--no-log-file", rewriter = Rewriter.Default))
        assertContains(o.out.toString(), "rewrote 1 of 3 commits, dropped 1")
        assertContains(o.out.toString(), "refs/heads/main -> ${r.resolve("HEAD")!!.name}")
        assertEquals(listOf("third", "first"), r.messages())
    }

    @Test
    fun verboseListsEveryCommit() = TestRepo.linear().use { r ->
        val stdout = System.out
        val captured = java.io.ByteArrayOutputStream()
        // the rewriter prints verbose lines to System.out
        System.setOut(PrintStream(captured, true))
        try {
            assertEquals(0, Output().run(r.dir.path, "--message", "^second$", "--drop", "-v", "-n", "--no-log-file", rewriter = Rewriter.Default))
        } finally {
            System.setOut(stdout)
        }
        val second = r.resolve("HEAD~1")!!.name
        assertContains(captured.toString(), "Dropped $second")
        assertContains(captured.toString(), "${r.resolve("HEAD")!!.name} -> ")
    }

    @Test
    fun failingRewritesExitWith1() = TestRepo.linear().use { r ->
        r.dir.resolve("file").writeText("dirty")
        val o = Output()
        assertEquals(1, o.run(r.dir.path, "--drop", "--message", "second", "--no-log-file", rewriter = Rewriter.Default))
        assertContains(o.err.toString(), "error: rewrite failed: ")
        assertContains(o.err.toString(), "uncommitted changes")
    }

    @Test
    fun writesTheLogFile() = TestRepo.linear().use { r ->
        val log = r.dir.resolve("../${r.dir.name}.log").toPath()
        try {
            assertEquals(0, Output().run(r.dir.path, "--drop", "--message", "nope", "-n", "--log-file", log.toString(), rewriter = Rewriter.Default))
            val text = kotlin.io.path.Path(log.toString()).toFile().readText()
            assertContains(text, "Executing in dry-run mode")
            assertContains(text, "has not matched any commits")
        } finally {
            log.toFile().delete()
        }
    }
}
