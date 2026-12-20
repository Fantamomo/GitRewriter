package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.engine.config.ConfigFileException
import com.fantamomo.git.rewriter.engine.ConfigParseEngine
import com.fantamomo.git.rewriter.engine.config.ConfigParseException
import com.fantamomo.git.rewriter.engine.Rewriter
import com.fantamomo.git.rewriter.model.*
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.time.Instant
import kotlin.io.path.*
import kotlin.test.*

class ConfigFileTest {
    private val dir = createTempDirectory("config-test")

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun yml(text: String, name: String = "c${dir.listDirectoryEntries().size}.yml"): String =
        dir.resolve(name).apply { writeText(text.trimIndent()) }.toString()

    private fun parse(vararg args: String) = ConfigParseEngine.parse(arrayOf(*args))
    private fun plan(vararg args: String): RewritePlan = assertIs<ParsedConfig.Run>(parse(*args)).plan
    private fun fails(vararg args: String): ConfigParseException =
        assertFailsWith<ConfigParseException>(args.joinToString(" ")) { parse(*args) }

    private fun issues(text: String): List<String> =
        assertFailsWith<ConfigFileException> { ConfigParseEngine.readConfig(Path(yml(text))) }.issues.map { it.toString() }

    @Test
    fun loggingOptions() {
        val file = yml("version: 1\noptions: { log-level: Warning, log-file: rewrite.log }")
        val layer = ConfigParseEngine.readConfig(Path(file))
        assertEquals(LogLevel.WARNING, layer.logLevel)
        // relative to the config file's directory, not the working directory
        assertEquals(Path(file).toAbsolutePath().parent.resolve("rewrite.log"), layer.logFile)
        val absolute = Path(file).toAbsolutePath().root.resolve("var/log/rewrite.log")
        assertEquals(absolute, ConfigParseEngine.readConfig(Path(yml("version: 1\noptions: { log-file: '$absolute' }"))).logFile)
        assertEquals(Path(file).toAbsolutePath().parent.resolve("logs/x.log"),
            ConfigParseEngine.readConfig(Path(yml("version: 1\noptions: { log-file: ./sub/../logs/x.log }"))).logFile)

        val errors = issues("version: 1\noptions: { log-level: invalid, log-file: [] }")
        assertTrue(errors.any { "options.log-level" in it && "unknown log level" in it })
        assertTrue(errors.any { "options.log-file" in it })
    }

    private val full = """
        version: 1
        repository: some/repo
        input:
          branches: [main, develop]
        scope:
          range: { from: 094821dc, to: HEAD }
          since: "2025-01-01T00:00:00Z"
          until: 2026-12-31T00:00:00Z
          match: at-least:1
          conditions:
            - field: author
              regex: '.*@example\.com'
            - { field: path, glob: "private/**" }
            - { field: hash, prefix: "abc1" }
        rules:
          - name: change-author
            if:
              match: any
              conditions:
                - { field: author, regex: 'alice@example\.com' }
                - { field: committer, regex: 'bob' }
            action: { type: set-author, value: "Fantamomo <me@fantamomo.com>" }
          - action: { type: replace-message, regex: '\[INTERNAL\]\s*(\w+)', replacement: "$1" }
          - action: { type: remove-path, glob: "**/.env" }
          - name: drop-private
            if: { conditions: [ { field: message, regex: '^PRIVATE:' } ] }
            action: { type: drop }
        output: { type: branch, name: public }
        options: { dry-run: true, verbose: true, backup: false }
    """

    // ---------------------------------------------------------------- reading

    @Test
    fun readsEverySetting() {
        val plan = plan("--config", yml(full))
        assertEquals(RewriteInput(Path("some/repo"), RewriteInput.Selection.Branches(listOf("main", "develop"))), plan.input)
        assertEquals(RewriteScope.CommitRange("094821dc", "HEAD"), plan.scope.range)
        assertEquals(RewriteScope.TimeRange(Instant.parse("2025-01-01T00:00:00Z"), Instant.parse("2026-12-31T00:00:00Z")), plan.scope.time)
        val scope = assertIs<GroupMatcher.AtLeast<CommitMatcher>>(plan.scope.matcher)
        assertEquals(listOf(CommitMatcher.Path("private/**"), CommitMatcher.Hash("abc1")), scope.matchers.drop(1))

        assertEquals(4, plan.rules.size)
        assertEquals(RewriteAction.SetAuthor(PersonIdent("Fantamomo", "me@fantamomo.com")), plan.rules[0].action)
        assertEquals(2, assertIs<GroupMatcher.AnyOf<CommitMatcher>>(plan.rules[0].condition).matchers.size)
        assertEquals("$1", assertIs<RewriteAction.ReplaceMessage>(plan.rules[1].action).replacement)
        assertEquals(RewriteAction.RemovePath("**/.env"), plan.rules[2].action)
        assertEquals(RewriteAction.Drop, plan.rules[3].action)
        assertIs<GroupMatcher.AllOf<CommitMatcher>>(plan.rules[3].condition)

        assertEquals(RewriteOutput.Branch("public"), plan.output)
        assertEquals(RewriteOptions(dryRun = true, verbose = true, backup = false), plan.options)
    }

    @Test
    fun shortForms() {
        val plan = plan("--config", yml("""
            version: 1
            input: { branches: main }
            scope: { range: "abc.." }
            rules: [ { action: { type: drop } } ]
        """))
        assertEquals(RewriteInput.Selection.Branches(listOf("main")), plan.input.selection)
        assertEquals(RewriteScope.CommitRange("abc", null), plan.scope.range)
    }

    @Test
    fun reportsEveryProblemWithLine() {
        val problems = issues("""
            version: 1
            repository: 42
            input:
              branches: [main, main]
              up-to: v1
            scope:
              sinse: "2025-01-01"
              match: at-least:3
              conditions:
                - { field: autor, regex: x }
                - { field: path, regex: x }
            rules:
              - action: { type: drop, value: x }
              - action: { type: set-author, value: nobody }
              - action: { type: replace-message, regex: '(', replacement: x }
              - action: { type: replace-message, regex: 'a', replacement: '$2' }
              - name: a
                action: { type: drop }
              - name: a
                action: { type: dorp }
            output: { type: repository }
            options: { dry-run: yes }
        """)
        val expected = listOf(
            "line 2, repository: expected text, got the number '42'",
            "line 5, input.up-to: give either 'branches' or 'up-to', not both",
            "line 7, scope.sinse: unknown key 'sinse' (did you mean 'since'?)",
            "line 10, scope.conditions[0].field: unknown field 'autor' (did you mean 'author'?)",
            "line 11, scope.conditions[1].regex: field 'path' does not take 'regex'",
            "line 13, rules[0].action.value: action 'drop' does not take 'value'",
            "line 14, rules[1].action.value: expected 'Name <email>'",
            "line 15, rules[2].action.regex: invalid regex",
            "line 16, rules[3].action.replacement: invalid replacement",
            "line 20, rules[5].action.type: unknown action 'dorp' (did you mean 'drop'?)",
            "line 21, output: missing 'path'",
            "line 22, options.dry-run: expected true or false, got the text 'yes'",
        )
        for (prefix in expected) assertTrue(problems.any { it.startsWith(prefix) }, "missing '$prefix' in:\n${problems.joinToString("\n")}")
    }

    @Test
    fun rejectsStructuralMistakes() {
        assertContains(issues("rules: [ { action: { type: drop } } ]").single(), "missing 'version'")
        assertContains(issues("version: 2").single(), "unsupported version 2")
        assertContains(issues("").single(), "empty")
        assertContains(issues("- a\n- b").single(), "expected a mapping")
        assertContains(issues("version: 1\nversion: 1").single(), "duplicate key 'version'")
        assertContains(issues("version: 1\nrules: [").single(), "not valid YAML")
        assertContains(issues("version: 1\nscope: {}").single(), "'scope' is empty")
        assertContains(issues("version: 1\nrules: []").single(), "'rules' is empty")
        assertContains(issues("version: 1\nscope: { match: any }").single(), "no conditions to combine")
        assertContains(issues("version: 1\nscope: { since: '2026-02-01', until: '2026-01-01' }").single(), "is after until")
        assertContains(issues("version: 1\nrules: [ { if: { match: any }, action: { type: drop } } ]").single(), "missing 'conditions'")
        assertContains(issues("version: 1\nrules: [ { name: x } ]").single(), "missing 'action'")
        assertContains(issues("version: 1\nscope: { conditions: [ { field: hash, prefix: 'xyz' } ] }").single(), "not a commit id prefix")
        assertContains(issues("version: 1\ninput: { branches: 'bad..name' }").single(), "not a valid branch name")
        assertContains(issues("version: 1\nscope: { conditions: [ { field: hash, prefix: 1234 } ] }").single(), "put it in quotes")
    }

    @Test
    fun missingOrHugeFile() {
        assertContains(fails("--config", dir.resolve("nope.yml").toString(), "--drop").message!!, "file not found")
        val big = yml("version: 1\n# " + "x".repeat(1 shl 20))
        assertContains(fails("--config", big, "--drop").message!!, "too large")
    }

    @Test
    fun mailmapAndCommitMapAreRelativeToTheConfigFile() {
        dir.resolve("team").createDirectories().resolve("people.mailmap").writeText("Jane <jane@new> <jane@old>\n")
        val config = yml("""
            version: 1
            rules: [ { action: { type: mailmap, file: team/people.mailmap } } ]
            options: { commit-map: maps/commits.yaml, remove-empty-commits: false }
        """)
        val plan = plan("--config", config)
        val action = assertIs<RewriteAction.ApplyMailmap>(plan.rules.single().action)
        assertEquals(dir.toAbsolutePath().resolve("team/people.mailmap"), action.file.toAbsolutePath())
        assertEquals(Mailmap(listOf(Mailmap.Entry("Jane", "jane@new", null, "jane@old"))), action.mailmap)
        assertEquals(dir.toAbsolutePath().resolve("maps/commits.yaml"), plan.options.commitMap)
        assertFalse(plan.options.removeEmptyCommits)

        // the export keeps them, and reading the export gives the same plan
        val exported = export("--config", config).content
        assertContains(exported, "type: mailmap")
        assertContains(exported, "commit-map:")
        assertContains(exported, "remove-empty-commits: false")
        assertEquals(plan.toString(), plan("--config", yml(exported)).toString())

        val missing = issues("version: 1\nrules: [ { action: { type: mailmap, file: nope.mailmap } } ]")
        assertTrue(missing.single().startsWith("line 2, rules[0].action.file: invalid mailmap file"), missing.single())
        assertContains(issues("version: 1\nrules: [ { action: { type: mailmap } } ]").single(), "missing 'file'")
    }

    // ---------------------------------------------------------------- precedence

    @Test
    fun laterSourceWins() {
        val config = yml("version: 1\noutput: { type: branch, name: from-config }\noptions: { dry-run: true }")
        assertEquals(RewriteOutput.Branch("from-config"), plan("-o", "cli", "--config", config, "--drop").output)
        assertEquals(RewriteOutput.Repository(Path("cli")), plan("--config", config, "-o", "cli", "--drop").output)
        // a later config file wins over an earlier one
        val other = yml("version: 1\noutput: { type: in-place }")
        assertEquals(RewriteOutput.InPlace, plan("--config", config, "--config", other, "--drop").output)
        // options can be switched off again
        assertFalse(plan("--config", config, "--no-dry-run", "--drop").options.dryRun)
        // settings the file does not give stay as the command line gave them
        assertTrue(plan("-v", "--config", config, "--drop").options.verbose)
    }

    @Test
    fun commandLineMayGiveASettingOnlyOnce() {
        val config = yml("version: 1\noutput: { type: in-place }")
        assertContains(fails("-o", "a", "--config", config, "-o", "b", "--drop").message!!, "may be given only once")
        assertContains(fails("-o", "a", "--config", config, "--to-branch", "b", "--drop").message!!, "only one output")
        fails("--drop", "-n", "-n")
        fails("--drop", "-n", "--no-dry-run")
        fails("--drop", "--since", "2026-01-01", "--config", config, "--since", "2026-01-02")
        fails("--drop", "--config", config, "--if-author", "x")    // rule settings must follow a command-line rule
        fails("--drop", "--if-match", "any", "--if-match", "all")
    }

    @Test
    fun repeatableOptionsAppendWithinASourceAndReplaceAcross() {
        val branches = yml("version: 1\ninput: { branches: [x] }")
        val upTo = yml("version: 1\ninput: { up-to: v1 }")
        val empty = yml("version: 1\noutput: { type: in-place }")
        fun selection(vararg args: String) = plan(*args, "--drop").input.selection

        assertEquals(RewriteInput.Selection.Branches(listOf("b")), selection("-b", "a", "--config", branches, "-b", "b"))
        assertEquals(RewriteInput.Selection.Branches(listOf("a", "b")), selection("-b", "a", "--config", empty, "-b", "b"))
        assertEquals(RewriteInput.Selection.UpTo("v1"), selection("-b", "a", "--config", upTo))
        assertEquals(RewriteInput.Selection.UpTo("v2"), selection("--config", branches, "--up-to", "v2"))
        fails("-b", "a", "--config", empty, "--up-to", "v2", "--drop")

        val rules = yml("version: 1\nrules: [ { action: { type: drop } } ]")
        assertEquals(1, plan("--set-author", "A <a>", "--config", rules).rules.size)
        assertEquals(listOf(RewriteAction.Drop, RewriteAction.Drop), plan("--config", rules, "--drop", "--drop").rules.map { it.action })
    }

    @Test
    fun mergedValuesAreCheckedTogether() {
        val since = yml("version: 1\nscope: { since: '2026-02-01' }")
        assertContains(fails("--until", "2026-01-01", "--config", since, "--drop").message!!, "is after until")
        val match = yml("version: 1\nscope: { match: at-least:2, conditions: [ { field: author, regex: a }, { field: author, regex: b } ] }")
        assertContains(fails("--config", match, "--author", "x", "--drop").message!!, "needs at least 2 conditions")
    }

    // ---------------------------------------------------------------- validate

    @Test
    fun validateCommand() {
        val good = yml(full)
        val partial = yml("version: 1\noutput: { type: in-place }")
        val bad = yml("version: 1\nrules: [ { action: { type: nope } } ]")
        val result = assertIs<ParsedConfig.Validate>(parse("validate", good, partial, bad))
        assertEquals(listOf(true, true, false), result.reports.map { it.valid })
        assertEquals(listOf(true, false, false), result.reports.map { it.complete })
        assertFalse(result.valid)

        val (code, out, err) = main("validate", good, bad)
        assertEquals(2, code)
        assertContains(out, "$good: valid")
        assertContains(err, "unknown action 'nope'")
        fails("validate")
        fails("validate", "--drop")
    }

    // ---------------------------------------------------------------- export

    private fun export(vararg args: String) = assertIs<ParsedConfig.Export>(parse("export", *args))

    @Test
    fun yamlExportRoundTrips() {
        val first = export("--config", yml(full)).content
        val second = export("--config", yml(first)).content
        assertEquals(first, second)
        assertEquals(plan("--config", yml(full)).toString(), plan("--config", yml(first)).toString())
    }

    @Test
    fun argsExportRoundTripsBothWays() {
        val args = export("--config", yml(full), "--export-format", "args").content.trim()
        assertTrue(args.startsWith("--branch main --branch develop --range 094821dc..HEAD"), args)
        assertContains(args, "--name change-author")
        assertContains(args, "--author \".*@example\\\\.com\"")

        // as an argument file
        val file = dir.resolve("args.txt")
        assertIs<ParsedConfig.Export>(parse("export", "--config", yml(full), "--export-file", file.toString()))
            .let { file.writeText(it.content) }
        val fromArgs = export("@$file").content
        assertEquals(export("--config", yml(full)).content, fromArgs)
        assertEquals(plan("--config", yml(full)).toString(), plan("@$file").toString())
    }

    @Test
    fun exportKeepsOnlyWhatWasGiven() {
        val partial = export("-b", "main", "-o", "out")
        assertFalse(partial.complete)
        assertEquals("# git-rewriter configuration\nversion: 1\ninput:\n  branches:\n    - main\noutput:\n  type: repository\n  path: out\n", partial.content)
        assertEquals("--branch main --output out --dry-run\n", export("-b", "main", "-o", "out", "-n", "--export-format=args").content)
        fails("export")
        fails("--drop", "--export-format", "args")    // export options only with the export command
        fails("export", "--drop", "--export-format", "xml")
    }

    @Test
    fun quotingRoundTripsThroughArgumentFiles() {
        val tricky = listOf("", "a b", "it's", "back\\slash \\d+", "\$HOME", "say \"hi\"", "line\nbreak", "@at", "-dash", "~tilde", "x=y")
        for ((i, value) in tricky.withIndex()) {
            val args = export("--message=$value", "--drop", "--export-format", "args").content
            val file = dir.resolve("q$i.args").apply { writeText(args) }
            val matcher = assertIs<GroupMatcher.AllOf<CommitMatcher>>(plan("@$file").scope.matcher).matchers.single()
            assertEquals(value, assertIs<CommitMatcher.Message>(matcher).pattern.pattern, "exported as: $args")
        }
    }

    @Test
    fun exportWritesFiles() {
        val target = dir.resolve("out.yml")
        assertEquals(0, main("export", "--drop", "--export-file", target.toString()).first)
        assertContains(target.readText(), "type: drop")
        val (code, _, err) = main("export", "--drop", "-n", "--export-file", target.toString())
        assertEquals(2, code)
        assertContains(err, "--force")
        assertEquals(0, main("export", "--drop", "-n", "--export-file", target.toString(), "--force").first)
        assertContains(target.readText(), "dry-run: true")
    }

    private fun main(vararg args: String): Triple<Int, String, String> {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = run(arrayOf(*args), Rewriter.NotImplemented, PrintStream(out, true), PrintStream(err, true))
        return Triple(code, out.toString(), err.toString())
    }
}
