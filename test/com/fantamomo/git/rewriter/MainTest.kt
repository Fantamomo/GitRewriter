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
}
