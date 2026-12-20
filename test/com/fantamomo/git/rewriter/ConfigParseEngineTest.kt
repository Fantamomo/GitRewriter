package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.engine.ConfigParseEngine
import com.fantamomo.git.rewriter.engine.config.ConfigParseException
import com.fantamomo.git.rewriter.model.*
import com.fantamomo.git.rewriter.util.NoOpPath
import java.time.Instant
import kotlin.io.path.Path
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeText
import kotlin.test.*

class ConfigParseEngineTest {
    private fun plan(vararg args: String): RewritePlan =
        assertIs<ParsedConfig.Run>(ConfigParseEngine.parse(arrayOf(*args))).plan

    @Test
    fun defaults() {
        val plan = plan("--drop")
        assertEquals(RewriteInput(Path("."), RewriteInput.Selection.AllRefs), plan.input)
        assertEquals(RewriteScope.ALL, plan.scope)
        // command-line rules have no name unless --name gives one
        assertEquals(listOf(RewriteRule(null, RewriteAction.Drop)), plan.rules)
        assertEquals(RewriteOutput.InPlace, plan.output)
        assertEquals(RewriteOptions.DEFAULT, plan.options)
    }

    @Test
    fun input() {
        assertEquals(
            RewriteInput(Path("repo"), RewriteInput.Selection.Branches(listOf("main", "dev"))),
            plan("repo", "-b", "main", "--branch=dev", "--drop").input,
        )
        assertEquals(RewriteInput.Selection.UpTo("v1.0"), plan("--up-to", "v1.0", "--drop").input.selection)
    }

    @Test
    fun scope() {
        val scope = plan(
            "--range", "abc..", "--since", "2026-01-01T00:00:00Z", "--until", "2026-02-01T00:00:00Z",
            "--author", "old@example.com", "--path", "*.log", "--match", "any", "--drop",
        ).scope
        assertEquals(RewriteScope.CommitRange("abc", null), scope.range)
        assertEquals(
            RewriteScope.TimeRange(Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-02-01T00:00:00Z")),
            scope.time,
        )
        val matchers = assertIs<GroupMatcher.AnyOf<CommitMatcher>>(scope.matcher).matchers
        assertEquals("old@example.com", assertIs<CommitMatcher.Author>(matchers[0]).pattern.pattern)
        assertEquals(CommitMatcher.Path("*.log"), matchers[1])
    }

    @Test
    fun countedMatchMode() {
        val matcher = plan("--author", "a", "--message", "b", "--match", "at-least:1", "--drop").scope.matcher
        assertEquals(1, assertIs<GroupMatcher.AtLeast<CommitMatcher>>(matcher).count)
    }

    @Test
    fun rulesKeepOrder() {
        val rules = plan(
            "--set-author", "New Name <new@example.com>", "--name", "change author",
            "--remove-path", "secret.txt",
            "--set-committer", "Ci <ci@example.com>",
        ).rules
        assertEquals(
            listOf(
                RewriteRule("change author", RewriteAction.SetAuthor(PersonIdent("New Name", "new@example.com"))),
                RewriteRule(null, RewriteAction.RemovePath("secret.txt")),
                RewriteRule(null, RewriteAction.SetCommitter(PersonIdent("Ci", "ci@example.com"))),
            ),
            rules,
        )
    }

    @Test
    fun ruleNamesAreUnique() {
        assertFailsWith<ConfigParseException> { plan("--drop", "--name", "x", "--drop", "--name", "x") }
        assertFailsWith<ConfigParseException> { plan("--drop", "--name", "x", "--name", "y") }
    }

    @Test
    fun options() {
        assertEquals(
            RewriteOptions(
                dryRun = true, verbose = true, backup = false, logLevel = LogLevel.DEBUG, logFile = Path("x.log"),
                removeEmptyCommits = false, commitMap = Path("out/map.properties"),
            ),
            plan(
                "--drop", "-n", "-v", "--no-backup", "--log-level", "debug", "--log-file", "x.log",
                "--no-remove-empty-commits", "--commit-map", "out/map.properties",
            ).options,
        )
        assertEquals(NoOpPath, plan("--drop", "--no-log-file").options.logFile)
        assertTrue(plan("--drop", "--remove-empty-commits").options.removeEmptyCommits)
        assertFailsWith<ConfigParseException> { plan("--drop", "--log-level", "loud") }
        assertFailsWith<ConfigParseException> { plan("--drop", "--commit-map", " ") }
    }

    @Test
    fun mailmap() {
        val file = createTempFile("people", ".mailmap")
        try {
            file.writeText("# team\nJane Doe <jane@new> <jane@old>\nBob <bob@old>\n")
            val action = assertIs<RewriteAction.ApplyMailmap>(plan("--mailmap", file.toString()).rules.single().action)
            assertEquals(file, action.file)
            assertEquals(listOf("jane@old", "bob@old"), action.mailmap.entries.map { it.commitEmail })
        } finally {
            file.deleteIfExists()
        }
        val missing = assertFailsWith<ConfigParseException> { plan("--mailmap", "does-not-exist.mailmap") }
        assertContains(missing.message!!, "invalid mailmap file")
    }

    @Test
    fun ruleConditions() {
        val rules = plan(
            "--author", "example.com",                                   // scope, not a condition
            "--set-author", "X <x@new>", "--if-author", "a@old",
            "--set-author", "Y <y@new>", "--if-author", "b@old", "--if-message", "WIP", "--if-match", "any",
            "--remove-path", "secret.txt",
        ).rules
        assertEquals(3, rules.size)

        val first = assertIs<GroupMatcher.AllOf<CommitMatcher>>(rules[0].condition).matchers.single()
        assertEquals("a@old", assertIs<CommitMatcher.Author>(first).pattern.pattern)
        assertEquals(RewriteAction.SetAuthor(PersonIdent("X", "x@new")), rules[0].action)

        val second = assertIs<GroupMatcher.AnyOf<CommitMatcher>>(rules[1].condition).matchers
        assertEquals(2, second.size)
        assertEquals(RewriteAction.SetAuthor(PersonIdent("Y", "y@new")), rules[1].action)

        assertEquals(GroupMatcher.Any, rules[2].condition)
    }

    @Test
    fun output() {
        assertEquals(RewriteOutput.Branch("clean"), plan("--to-branch", "clean", "--drop").output)
        assertEquals(RewriteOutput.Repository(Path("out")), plan("-o", "out", "--drop").output)
    }

    @Test
    fun argumentFile() {
        val file = createTempFile("args", ".txt")
        try {
            file.writeText("--message 'fix typo' --replace-message \"typo\" 'spelling'")
            val plan = plan("@$file")
            val replace = assertIs<RewriteAction.ReplaceMessage>(plan.rules.single().action)
            assertEquals("typo", replace.pattern.pattern)
            assertEquals("spelling", replace.replacement)
        } finally {
            file.deleteIfExists()
        }
    }

    @Test
    fun errors() {
        for (args in listOf(
            arrayOf(),                                          // no rule
            arrayOf("--author", "x"),                           // scope without rule
            arrayOf("--drop", "--unknown"),
            arrayOf("--drop", "--to-branch"),                   // missing value
            arrayOf("--drop", "--drop=x"),                      // value on a flag
            arrayOf("--drop", "-b", "a", "--up-to", "b"),       // two input selections
            arrayOf("--drop", "--in-place", "-o", "x"),         // two outputs
            arrayOf("--drop", "a", "b"),                        // two repositories
            arrayOf("--drop", "--range", "abc"),                // no '..'
            arrayOf("--drop", "--range", ".."),
            arrayOf("--drop", "--since", "yesterday"),
            arrayOf("--drop", "--since", "2026-02-01", "--until", "2026-01-01"),
            arrayOf("--drop", "--author", "("),                 // bad regex
            arrayOf("--set-author", "nobody"),                  // bad ident
            arrayOf("--drop", "--author", "a", "--match", "at-least:5"),
            arrayOf("--if-author", "a", "--drop"),              // condition before any rule
            arrayOf("--drop", "--if-author", "a", "--if-match", "exactly:2"),
            arrayOf("--drop", "--if-match", "sometimes"),
        )) {
            assertFailsWith<ConfigParseException>(args.joinToString(" ")) { ConfigParseEngine.parse(args) }
        }
    }
}
