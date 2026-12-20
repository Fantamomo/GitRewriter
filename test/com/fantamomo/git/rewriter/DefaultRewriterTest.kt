package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.engine.DefaultRewriter
import com.fantamomo.git.rewriter.model.*
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.revwalk.RevWalk
import kotlin.io.path.*
import kotlin.test.*

class DefaultRewriterTest {
    private fun rewrite(plan: RewritePlan) = DefaultRewriter.rewrite(plan)

    private fun dryRunThenRun(plan: RewritePlan): RewriteResult {
        val preview = rewrite(plan.copy(options = plan.options.copy(dryRun = true)))
        val result = rewrite(plan.copy(options = plan.options.copy(dryRun = false)))
        assertEquals(preview, result, "the dry run must predict the real run")
        return result
    }

    // ---------------------------------------------------------------- dry run

    @Test
    fun dryRunPredictsDescendantsWithoutWriting() = TestRepo.linear().use { r ->
        val old = r.resolve("HEAD")
        val plan = r.plan(
            rule({ it.builder.message = "edited" }, "edit second", messageIs("second")),
            scope = RewriteScope(range = RewriteScope.CommitRange("HEAD~2", "HEAD~1")),
            options = RewriteOptions(dryRun = true),
        )
        val preview = rewrite(plan)
        assertEquals(3, preview.visitedCommits)
        assertEquals(1, preview.matchedCommits)
        assertEquals(2, preview.rewrittenCommits)
        val predicted = ObjectId.fromString(preview.updatedRefs.getValue("refs/heads/main"))
        assertFalse(r.has(predicted))
        assertEquals(old, r.resolve("HEAD"))
        assertNull(r.repo.exactRef("refs/original/refs/heads/main"))

        assertEquals(preview, rewrite(plan.copy(options = RewriteOptions())))
        assertEquals(predicted, r.resolve("HEAD"))
        assertEquals(old, r.resolve("refs/original/refs/heads/main"))
        assertEquals(listOf("third", "edited", "first"), r.messages())
    }

    @Test
    fun nothingToRewriteLeavesRefsAlone() = TestRepo.linear().use { r ->
        val old = r.resolve("HEAD")
        val log = RecordingLogger()
        val result = DefaultRewriter.rewrite(r.plan(rule(RewriteAction.Drop, "never", messageIs("nope"))), log)
        assertEquals(RewriteResult(3, 0, 0, emptyMap(), 0), result)
        assertEquals(old, r.resolve("HEAD"))
        assertNull(r.repo.exactRef("refs/original/refs/heads/main"))
        assertContains(log.messages(LogLevel.WARNING), "Rule never has not matched any commits")
    }

    // ---------------------------------------------------------------- actions

    @Test
    fun dropReparentsChildrenAndKeepsTheirTrees() = TestRepo.linear().use { r ->
        val third = r.rev("HEAD")
        val result = dryRunThenRun(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("second")))))
        assertEquals(1, result.droppedCommits)
        assertEquals(1, result.rewrittenCommits)
        assertEquals(listOf("third", "first"), r.messages())
        assertEquals(third.tree, r.rev("HEAD").tree)
    }

    @Test
    fun droppingTheRootMakesItsChildTheRoot() = TestRepo.linear().use { r ->
        dryRunThenRun(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("first")))))
        assertEquals(listOf("third", "second"), r.messages())
        assertEquals(0, r.rev("HEAD~1").parentCount)
    }

    @Test
    fun setAuthorAndCommitterKeepDates() = TestRepo().use { r ->
        r.commit("one", author = "Old <old@example.org>", committer = "Bot <bot@example.org>")
        val old = r.rev("HEAD")
        dryRunThenRun(r.plan(
            rule(RewriteAction.SetAuthor(PersonIdent("New", "new@example.org"))),
            rule(RewriteAction.SetCommitter(PersonIdent("Ci", "ci@example.org"))),
        ))
        val new = r.rev("HEAD")
        assertEquals("New" to "new@example.org", new.authorIdent.name to new.authorIdent.emailAddress)
        assertEquals("Ci" to "ci@example.org", new.committerIdent.name to new.committerIdent.emailAddress)
        assertEquals(old.authorIdent.whenAsInstant, new.authorIdent.whenAsInstant)
        assertEquals(old.authorIdent.zoneId, new.authorIdent.zoneId)
        assertEquals(old.committerIdent.whenAsInstant, new.committerIdent.whenAsInstant)
        assertEquals(old.fullMessage, new.fullMessage)
        assertEquals(old.tree, new.tree)
    }

    @Test
    fun rulesApplyInOrderToTheSameCommit() = TestRepo.linear("fix: [INTERNAL] typo").use { r ->
        dryRunThenRun(r.plan(
            rule(RewriteAction.ReplaceMessage(Regex("""\[INTERNAL]\s*"""), "")),
            rule(RewriteAction.ReplaceMessage(Regex("""^fix: (\w+)"""), "fix($1)")),
        ))
        assertEquals(listOf("fix(typo)"), r.messages())
    }

    @Test
    fun mailmapRewritesAuthorAndCommitter() = TestRepo().use { r ->
        r.commit("by old", author = "Old Name <old@example.org>")
        r.commit("by other", author = "Other <other@example.org>")
        val mailmap = Mailmap.parse("Proper Name <proper@example.org> <OLD@example.org>")
        dryRunThenRun(r.plan(rule(RewriteAction.ApplyMailmap(Path("mailmap"), mailmap))))
        val head = r.rev("HEAD")
        assertEquals("Other", head.authorIdent.name)
        val mapped = r.rev("HEAD~1")
        for (ident in listOf(mapped.authorIdent, mapped.committerIdent)) {
            assertEquals("Proper Name <proper@example.org>", "${ident.name} <${ident.emailAddress}>")
        }
    }

    @Test
    fun removePathDropsMatchingFilesAndEmptyDirectories() = TestRepo().use { r ->
        r.commit("add", "secrets/key.env" to "key", "src/main.kt" to "main", "src/.env" to "env")
        val result = dryRunThenRun(r.plan(
            rule(RewriteAction.RemovePath("**/.env"), "env"),
            rule(RewriteAction.RemovePath("secrets/**"), "secrets"),
        ))
        assertEquals(1, result.rewrittenCommits)
        assertEquals(listOf("src/main.kt"), r.paths())
    }

    @Test
    fun removePathDropsCommitsThatOnlyTouchedRemovedFiles() = TestRepo().use { r ->
        r.commit("one", "file" to "1")
        r.commit("secret", "secret.txt" to "s")
        r.commit("two", "file" to "2")
        val result = dryRunThenRun(r.plan(rule(RewriteAction.RemovePath("secret.txt"))))
        assertEquals(1, result.droppedCommits)
        assertEquals(listOf("two", "one"), r.messages())
        assertEquals(listOf("file"), r.paths())
    }

    @Test
    fun removePathKeepsEmptyCommitsWhenAsked() = TestRepo().use { r ->
        r.commit("one", "file" to "1")
        r.commit("secret", "secret.txt" to "s")
        r.commit("two", "file" to "2")
        val result = dryRunThenRun(r.plan(
            rule(RewriteAction.RemovePath("secret.txt")),
            options = RewriteOptions(removeEmptyCommits = false),
        ))
        assertEquals(0, result.droppedCommits)
        assertEquals(listOf("two", "secret", "one"), r.messages())
        assertEquals(r.rev("HEAD~2").tree, r.rev("HEAD~1").tree)
        assertEquals(listOf("file"), r.paths())
    }

    // ---------------------------------------------------------------- scope

    @Test
    fun timeScopeIsInclusive() = TestRepo.linear().use { r ->
        val second = r.rev("HEAD~1").committerIdent.whenAsInstant
        val log = RecordingLogger()
        val result = DefaultRewriter.rewrite(r.plan(
            rule(RewriteAction.Drop, "drop"),
            scope = RewriteScope(time = RewriteScope.TimeRange(second, second)),
        ), log)
        assertEquals(1, result.matchedCommits)
        assertEquals(listOf("third", "first"), r.messages())
        assertContains(log.messages(LogLevel.INFO), "Rule drop has matched 1 commits")
    }

    @Test
    fun scopeMatcherLimitsEveryRule() = TestRepo.linear("keep a", "drop b", "drop c").use { r ->
        val result = dryRunThenRun(r.plan(
            rule(RewriteAction.Drop),
            scope = RewriteScope(matcher = GroupMatcher.AllOf(listOf(CommitMatcher.Message(Regex("^drop"))))),
        ))
        assertEquals(2, result.matchedCommits)
        assertEquals(listOf("keep a"), r.messages())
    }

    @Test
    fun countsHitsPerRule() = TestRepo.linear("a", "b", "ab").use { r ->
        val log = RecordingLogger()
        DefaultRewriter.rewrite(r.plan(
            rule({}, "has-a", CommitMatcher.Message(Regex("a"))),
            rule({}, "has-b", CommitMatcher.Message(Regex("b"))),
            rule({}, null, CommitMatcher.Message(Regex("c"))),
            options = RewriteOptions(dryRun = true),
        ), log)
        val info = log.messages(LogLevel.INFO)
        assertContains(info, "Rule has-a has matched 2 commits")
        assertContains(info, "Rule has-b has matched 2 commits")
        assertContains(log.messages(LogLevel.WARNING), "Rule #2 has not matched any commits")
    }

    // ---------------------------------------------------------------- input

    @Test
    fun branchSelectionRewritesOnlyThoseBranches() = TestRepo.linear().use { r ->
        r.git.checkout().setCreateBranch(true).setName("dev").setStartPoint("HEAD~1").call()
        r.commit("dev only")
        val main = r.resolve("refs/heads/main")
        val result = dryRunThenRun(r.plan(
            rule(RewriteAction.ReplaceMessage(Regex("^"), "x ")),
            input = RewriteInput.Selection.Branches(listOf("dev")),
        ))
        assertEquals(setOf("refs/heads/dev"), result.updatedRefs.keys)
        assertEquals(main, r.resolve("refs/heads/main"))
        assertEquals(listOf("x dev only", "x second", "x first"), r.messages("dev"))
    }

    @Test
    fun unknownInputsFail() = TestRepo.linear().use { r ->
        val drop = rule(RewriteAction.Drop)
        assertContains(assertFailsWith<IllegalArgumentException> {
            rewrite(r.plan(drop, input = RewriteInput.Selection.Branches(listOf("nope"))))
        }.message!!, "Unknown branch: nope")
        assertContains(assertFailsWith<IllegalArgumentException> {
            rewrite(r.plan(drop, scope = RewriteScope(range = RewriteScope.CommitRange("nope", null))))
        }.message!!, "Unknown commit: nope")
    }

    @Test
    fun inPlaceNeedsALocalRef() = TestRepo.linear().use { r ->
        val head = r.resolve("HEAD")!!.name
        val error = assertFailsWith<IllegalArgumentException> {
            rewrite(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("third"))), input = RewriteInput.Selection.UpTo(head)))
        }
        assertContains(error.message!!, "Use branch output")
    }

    // ---------------------------------------------------------------- output

    @Test
    fun branchOutputLeavesTheInputAndWorkTreeAlone() = TestRepo.linear().use { r ->
        val main = r.resolve("refs/heads/main")
        val result = dryRunThenRun(r.plan(
            rule(RewriteAction.Drop, conditions = arrayOf(messageIs("second"))),
            input = RewriteInput.Selection.UpTo("HEAD"),
            output = RewriteOutput.Branch("clean"),
        ))
        assertEquals(setOf("refs/heads/clean"), result.updatedRefs.keys)
        assertEquals(main, r.resolve("refs/heads/main"))
        assertEquals(listOf("third", "first"), r.messages("clean"))
        assertEquals("refs/heads/main", r.repo.fullBranch)
        assertNull(r.repo.exactRef("refs/original/refs/heads/main"))
    }

    @Test
    fun branchOutputRefusesExistingBranchesAndSeveralTips() = TestRepo.linear().use { r ->
        val drop = rule(RewriteAction.Drop, conditions = arrayOf(messageIs("second")))
        assertContains(assertFailsWith<IllegalArgumentException> {
            rewrite(r.plan(drop, input = RewriteInput.Selection.UpTo("HEAD"), output = RewriteOutput.Branch("main")))
        }.message!!, "refs/heads/main")
        r.git.branchCreate().setName("old").setStartPoint("HEAD~1").call()
        assertContains(assertFailsWith<IllegalArgumentException> {
            rewrite(r.plan(drop, output = RewriteOutput.Branch("clean")))
        }.message!!, "one distinct input tip")
        assertNull(r.resolve("refs/heads/clean"))
    }

    @Test
    fun withoutBackupNoOriginalRefsAreKept() = TestRepo.linear().use { r ->
        rewrite(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("second"))), options = RewriteOptions(backup = false)))
        assertEquals(listOf("third", "first"), r.messages())
        assertEquals(emptyList(), r.repo.refDatabase.getRefsByPrefix("refs/original/"))
    }

    @Test
    fun anExistingBackupStopsTheNextRewrite() = TestRepo.linear().use { r ->
        rewrite(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("third")))))
        val head = r.resolve("HEAD")
        val error = assertFailsWith<IllegalArgumentException> {
            rewrite(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("second")))))
        }
        assertContains(error.message!!, "refs/original/refs/heads/main")
        assertEquals(head, r.resolve("HEAD"))
    }

    @Test
    fun mergeCommitsGetEveryRewrittenParent() = TestRepo().use { r ->
        r.commit("base")
        r.git.checkout().setCreateBranch(true).setName("side").call()
        r.commit("side work", "side.txt" to "s")
        r.git.checkout().setName("main").call()
        r.commit("main work", "main.txt" to "m")
        val mainWork = r.resolve("HEAD")
        r.git.merge().include(r.resolve("side")).setCommit(false).call()
        r.commit("merge")
        val merge = r.rev("main")
        assertEquals(2, merge.parentCount)

        dryRunThenRun(r.plan(
            rule(RewriteAction.ReplaceMessage(Regex("side work"), "side, reworded"), conditions = arrayOf(messageIs("side work"))),
        ))
        val rewritten = r.rev("main")
        assertEquals(mainWork, rewritten.parents[0])
        assertEquals("side, reworded", r.rev(rewritten.parents[1].name).fullMessage)
        assertEquals(r.resolve("side"), rewritten.parents[1])
        assertEquals(merge.tree, rewritten.tree)
    }

    // ---------------------------------------------------------------- tags

    @Test
    fun annotatedTagsAreRewrittenWithTheirCommits() = TestRepo.linear().use { r ->
        val tagger = r.ident("Releaser <rel@example.org>")
        r.git.tag().setName("v1").setObjectId(r.rev("HEAD~1")).setAnnotated(true)
            .setMessage("release one\n").setTagger(tagger).setSigned(false).call()
        r.git.tag().setName("light").setObjectId(r.rev("HEAD~1")).setAnnotated(false).call()
        val oldTag = r.repo.exactRef("refs/tags/v1").objectId

        val result = dryRunThenRun(r.plan(rule(RewriteAction.ReplaceMessage(Regex("first"), "1st"))))
        assertEquals(setOf("refs/heads/main", "refs/tags/v1", "refs/tags/light"), result.updatedRefs.keys)

        val newTagId = r.repo.exactRef("refs/tags/v1").objectId
        assertEquals(newTagId.name, result.updatedRefs["refs/tags/v1"])
        RevWalk(r.repo).use { walk ->
            val tag = walk.parseTag(newTagId)
            assertEquals("v1", tag.tagName)
            assertEquals("release one\n", tag.fullMessage)
            assertEquals(tagger, tag.taggerIdent)
            assertEquals(Constants.OBJ_COMMIT, tag.`object`.type)
            assertEquals(r.resolve("main~1"), tag.`object`.id)
        }
        assertEquals(oldTag, r.resolve("refs/original/refs/tags/v1"))
        assertEquals(r.resolve("main~1"), r.repo.exactRef("refs/tags/light").objectId)
        assertEquals("1st", r.rev("v1~1").fullMessage)
    }

    @Test
    fun untouchedTagsStay() = TestRepo.linear().use { r ->
        r.git.tag().setName("v0").setObjectId(r.rev("HEAD~2")).setAnnotated(true).setMessage("zero").setSigned(false).call()
        val tag = r.repo.exactRef("refs/tags/v0").objectId
        val result = rewrite(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("third")))))
        assertEquals(setOf("refs/heads/main"), result.updatedRefs.keys)
        assertEquals(tag, r.repo.exactRef("refs/tags/v0").objectId)
    }

    // ---------------------------------------------------------------- work tree

    @Test
    fun checkedOutBranchIsSyncedAfterAnInPlaceRewrite() = TestRepo().use { r ->
        r.commit("add", "file" to "1", "secret.txt" to "s")
        r.commit("change", "file" to "2")
        r.dir.resolve("untracked.txt").writeText("u")
        rewrite(r.plan(rule(RewriteAction.RemovePath("secret.txt"))))
        assertFalse(r.dir.resolve("secret.txt").exists())
        assertEquals("2", r.dir.resolve("file").readText())
        assertTrue(r.dir.resolve("untracked.txt").exists(), "untracked files must survive")
        val status = r.git.status().call()
        assertFalse(status.hasUncommittedChanges(), "${status.uncommittedChanges}")
    }

    @Test
    fun uncommittedChangesOnTheCheckedOutBranchStopTheRewrite() = TestRepo.linear().use { r ->
        val old = r.resolve("HEAD")
        r.dir.resolve("file").writeText("dirty")
        val error = assertFailsWith<IllegalStateException> {
            rewrite(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("second")))))
        }
        assertContains(error.message!!, "uncommitted changes")
        assertEquals(old, r.resolve("HEAD"))
        assertEquals("dirty", r.dir.resolve("file").readText())
        // a dry run or a branch output does not touch the work tree, so it may go ahead
        rewrite(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("second"))), options = RewriteOptions(dryRun = true)))
        rewrite(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("second"))),
            input = RewriteInput.Selection.UpTo("HEAD"), output = RewriteOutput.Branch("clean")))
        assertEquals("dirty", r.dir.resolve("file").readText())
    }

    // ---------------------------------------------------------------- commit map

    private fun readMap(file: java.nio.file.Path, delimiter: String): Map<String, String> {
        val lines = file.readLines()
        assertEquals("# commit map", lines.first())
        return lines.drop(1).associate { it.substringBefore(delimiter) to it.substringAfter(delimiter) }
    }

    @Test
    fun commitMapListsRewrittenAndDroppedCommits() = TestRepo.linear().use { r ->
        val [third, second, first] = listOf("HEAD", "HEAD~1", "HEAD~2").map { r.resolve(it)!!.name }
        val dir = createTempDirectory("map")
        val file = dir.resolve("nested/dir/map.yaml")
        try {
            rewrite(r.plan(rule(RewriteAction.Drop, conditions = arrayOf(messageIs("second"))), options = RewriteOptions(commitMap = file)))
            // the unchanged first commit is left out, the dropped one maps to nothing
            assertEquals(mapOf(second to "", third to r.resolve("HEAD")!!.name), readMap(file, ": "))
            assertFalse(first in readMap(file, ": "))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun commitMapFormats() = TestRepo.linear().use { r ->
        val dir = createTempDirectory("map")
        try {
            val plan = r.plan(rule(RewriteAction.ReplaceMessage(Regex("third"), "3rd")))
            val properties = dir.resolve("map.properties")
            rewrite(plan.copy(options = RewriteOptions(commitMap = properties, dryRun = true)))
            assertFalse(properties.exists(), "a dry run writes no commit map")

            val old = r.resolve("HEAD")!!.name
            rewrite(plan.copy(options = RewriteOptions(commitMap = properties)))
            assertEquals(mapOf(old to r.resolve("HEAD")!!.name), readMap(properties, "="))

            val unsupported = dir.resolve("map.txt")
            rewrite(r.plan(rule(RewriteAction.ReplaceMessage(Regex("3rd"), "third")), options = RewriteOptions(commitMap = unsupported, backup = false)))
            assertFalse(unsupported.exists())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
