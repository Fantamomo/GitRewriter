package com.fantamomo.git.rewriter.engine

import com.fantamomo.git.rewriter.log.Logger
import com.fantamomo.git.rewriter.model.*
import com.fantamomo.git.rewriter.model.RewriteInput.Selection
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.*
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevSort
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.TreeWalk

object DefaultRewriter : Rewriter {
    override fun rewrite(plan: RewritePlan, logger: Logger): RewriteResult =
        Git.open(plan.input.repository.toFile()).use { git ->
            val repo = git.repository
            val writer = if (plan.options.dryRun) ObjectInserter.Formatter() else repo.newObjectInserter()
            writer.use { Execution(plan, repo, it, logger).execute() }
        }
}

private class Execution(
    val plan: RewritePlan,
    val repo: Repository,
    val writer: ObjectInserter,
    val log: Logger,
) {
    private val preview = plan.rules.any { it.action is RewriteAction.Pending }
    private val replacements = mutableMapOf<ObjectId, List<ObjectId>>()
    private var matched = 0
    private var rewritten = 0
    private var dropped = 0

    fun execute(): RewriteResult {
        require(!preview || plan.options.dryRun) { "CLI actions are not implemented. Use --dry-run to preview matches." }
        val inputs = inputs()
        val range = plan.scope.range
        val excluded = range?.from?.let(::ancestors).orEmpty()
        val included = range?.to?.let(::ancestors)
        RevWalk(repo).use { walk ->
            walk.sort(RevSort.TOPO)
            walk.sort(RevSort.REVERSE, true)
            for (id in inputs.values) walk.markStart(walk.parseCommit(id))
            for (commit in walk) {
                val inRange = commit !in excluded && (included == null || commit in included)
                replacements[commit.copy()] = process(commit, inRange)
            }
        }
        val updates = if (preview) emptyMap() else publish(inputs)
        return RewriteResult(replacements.size, rewritten, dropped, updates, matched, preview)
    }

    private fun ancestors(revision: String): Set<ObjectId> = RevWalk(repo).use { walk ->
        walk.markStart(walk.parseCommit(requireNotNull(repo.resolve("$revision^{commit}")) {
            "Unknown commit: $revision"
        }))
        walk.mapTo(hashSetOf()) { it.copy() }
    }

    private fun inputs(): Map<String, ObjectId> = when (val selection = plan.input.selection) {
        Selection.AllRefs -> repo.refDatabase.getRefsByPrefix(Constants.R_HEADS, Constants.R_TAGS)
            .filterNot { it.isSymbolic }
            .associate { it.name to (repo.refDatabase.peel(it).peeledObjectId ?: it.objectId) }

        is Selection.Branches -> selection.names.associate { branch ->
            val name = Constants.R_HEADS + branch
            name to requireNotNull(repo.exactRef(name)?.objectId) { "Unknown branch: $branch" }
        }

        is Selection.UpTo -> {
            val rev = selection.revision
            val name = repo.findRef(rev)?.leaf?.name ?: rev
            mapOf(name to requireNotNull(repo.resolve("$rev^{commit}")) { "Unknown commit: $rev" })
        }
    }

    private fun process(commit: RevCommit, inRange: Boolean): List<ObjectId> {
        val context = CommitContext(commit) { changedPaths(commit) }
        val time = plan.scope.time
        val date = commit.committerIdent.whenAsInstant
        val eligible = inRange && time?.since?.isAfter(date) != true &&
                time?.until?.isBefore(date) != true && plan.scope.matcher.matches(context)
        val rules = if (eligible) plan.rules.filter { it.condition.matches(context) } else emptyList()
        if (rules.isNotEmpty()) matched++
        if (preview) {
            if (rules.isNotEmpty() && plan.options.verbose) println("Matched ${commit.name}")
            return listOf(commit.copy())
        }

        val parents = commit.parents.flatMap { replacements.getValue(it) }.distinct()
        val unchanged = parents == commit.parents.toList()
        if (rules.isEmpty() && unchanged) return listOf(commit.copy())
        @Suppress("UsePropertyAccessSyntax") // IntelliJ falsely reports this as a warning, but using property access syntax ends with a val can not be reassigned
        val builder = CommitBuilder().apply {
            setTreeId(commit.tree)
            setParentIds(parents)
            setAuthor(commit.authorIdent)
            setCommitter(commit.committerIdent)
            setEncoding(commit.encoding)
            setMessage(commit.fullMessage)
        }
        val before = builder.build()
        val edit = CommitEdit(commit, builder)
        for (rule in rules) {
            rule.action.apply(edit)
            if (edit.dropped) {
                dropped++
                if (plan.options.verbose) println("Dropped ${commit.name}")
                return parents
            }
        }
        val bytes = builder.build()
        if (unchanged && bytes.contentEquals(before)) return listOf(commit.copy())
        val id = if (plan.options.dryRun) writer.idFor(Constants.OBJ_COMMIT, bytes)
        else writer.insert(Constants.OBJ_COMMIT, bytes)
        if (id != commit) {
            rewritten++
            if (plan.options.verbose) println("${commit.name} -> ${id.name}")
        }
        return listOf(id)
    }

    private fun changedPaths(commit: RevCommit): Set<String> = TreeWalk(repo).use { walk ->
        walk.addTree(commit.tree)
        for (parent in commit.parents) walk.addTree(parent.tree)
        walk.isRecursive = true
        buildSet {
            while (walk.next()) {
                if (commit.parentCount == 0 || (1..commit.parentCount).any {
                        !walk.idEqual(0, it) || walk.getRawMode(0) != walk.getRawMode(it)
                    }) add(walk.pathString)
            }
        }
    }

    private fun publish(inputs: Map<String, ObjectId>): Map<String, String> {
        val changes = mutableListOf<org.eclipse.jgit.transport.ReceiveCommand>()
        val result = mutableMapOf<String, String>()
        fun schedule(name: String, old: ObjectId, new: ObjectId) {
            require(Repository.isValidRefName(name)) { "Invalid ref: $name" }
            require((repo.exactRef(name)?.objectId ?: ObjectId.zeroId()) == old) {
                "Ref already exists, changed, or is an annotated tag: $name"
            }
            changes += org.eclipse.jgit.transport.ReceiveCommand(old, new, name)
        }

        fun tip(id: ObjectId) = requireNotNull(replacements.getValue(id).singleOrNull()) {
            "Rewritten tip ${id.name} must resolve to one commit"
        }
        when (val output = plan.output) {
            RewriteOutput.InPlace -> for ([name, old] in inputs) {
                val new = tip(old)
                if (old == new) continue
                require(name.startsWith(Constants.R_HEADS) || name.startsWith(Constants.R_TAGS)) {
                    "Use branch output for a revision without a local ref"
                }
                if (plan.options.backup) schedule("refs/original/$name", ObjectId.zeroId(), old)
                schedule(name, old, new)
                result[name] = new.name
            }

            is RewriteOutput.Branch -> {
                val old = requireNotNull(inputs.values.distinct().singleOrNull()) {
                    "Branch output requires one distinct input tip"
                }
                val name = Constants.R_HEADS + output.name
                val new = tip(old)
                schedule(name, ObjectId.zeroId(), new)
                result[name] = new.name
            }

            is RewriteOutput.Repository -> error("New repository output is not implemented")
        }
        if (!plan.options.dryRun && changes.isNotEmpty()) {
            writer.flush()
            val batch = repo.refDatabase.newBatchUpdate()
            batch.setAllowNonFastForwards(true)
            batch.addCommand(changes)
            RevWalk(repo).use { batch.execute(it, NullProgressMonitor.INSTANCE) }
            for (change in changes) check(change.result == org.eclipse.jgit.transport.ReceiveCommand.Result.OK) {
                "Could not update ${change.refName}: ${change.result}"
            }
        }
        return result
    }
}
