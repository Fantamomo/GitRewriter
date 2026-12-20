package com.fantamomo.git.rewriter.engine

import com.fantamomo.git.rewriter.log.Logger
import com.fantamomo.git.rewriter.model.*
import com.fantamomo.git.rewriter.model.RewriteInput.Selection
import com.fantamomo.git.rewriter.util.LoggingProgressMonitor
import com.fantamomo.git.rewriter.util.counting
import com.github.syari.kgit.KGit
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.lib.*
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevSort
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.TreeWalk
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.writeLines
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.measureTimedValue

object DefaultRewriter : Rewriter {
    override fun rewrite(plan: RewritePlan, logger: Logger): RewriteResult =
        Git.open(plan.input.repository.toFile()).use { git ->
            val repo = git.repository
            val writer = if (plan.options.dryRun) ObjectInserter.Formatter() else repo.newObjectInserter()
            writer.use {
                // a Formatter cannot read; otherwise read through the inserter to see its unflushed objects
                val reader = if (plan.options.dryRun) repo.newObjectReader() else it.newReader()
                reader.use { reader -> Execution(plan, repo, git, it, reader, logger).execute() }
            }
        }
}

private class Execution(
    val plan: RewritePlan,
    val repo: Repository,
    val git: Git,
    val writer: ObjectInserter,
    reader: ObjectReader,
    val log: Logger,
) {
    private val trees = TreeStore(reader, writer, plan.options.dryRun)
    private val preview = plan.rules.any { it.action is RewriteAction.Pending }
    private val replacements = mutableMapOf<ObjectId, List<ObjectId>>()
    private var matched = 0
    private var rewritten = 0
    private var dropped = 0
    private var strippedSignatures = 0
    private val ruleHits = IntArray(plan.rules.size)
    private val droppedCommitsId = mutableSetOf<AnyObjectId>()

    private var start: Instant? = null
    private var finished: Instant? = null

    fun execute(): RewriteResult {
        require(!preview || plan.options.dryRun) { "CLI actions are not implemented. Use --dry-run to preview matches." }
        if (finished != null) throw IllegalStateException("Already executed")
        if (start != null) throw IllegalStateException("Already executing")
        start = Clock.System.now()
        log.info("Starting the executing of $plan")
        if (plan.options.dryRun) log.info("Executing in dry-run mode")
        val inputs = inputs()
        val checkedOut = checkedOutBranch(inputs)
        val range = plan.scope.range
        val excluded = range?.from?.let(::ancestors).orEmpty()
        val included = range?.to?.let(::ancestors)
        RevWalk(repo).use { walk ->
            walk.sort(RevSort.TOPO)
            walk.sort(RevSort.REVERSE, true)
            for (id in inputs.values) walk.markStart(walk.parseCommit(id))
            val monitor = LoggingProgressMonitor("rewrite", log)
            monitor.beginTask("processing commits", ProgressMonitor.UNKNOWN)
            for (commit in walk) {
                val inRange = commit !in excluded && (included == null || commit in included)
                replacements[commit.copy()] = process(commit, inRange)
                monitor.update(1)
            }
            monitor.endTask()
        }
        val updates = if (preview) emptyMap() else publish(inputs)
        if (checkedOut != null && checkedOut in updates) syncWorkTree(checkedOut)
        if (!preview && !plan.options.dryRun) plan.options.commitMap?.let { writeCommitMap(it) }
        finished = Clock.System.now()
        val duration = finished!! - start!!
        log.info("Finished executing of $plan in $duration")
        log.info("$matched commits have been matched, $strippedSignatures commits have been stripped of their signatures, $rewritten commits have been rewritten, $dropped commits have been dropped")
        for ([index, hits] in ruleHits.withIndex()) {
            val rule = plan.rules[index]
            val name = rule.name ?: "#$index"
            if (hits == 0) {
                log.warning("Rule $name has not matched any commits")
            } else {
                log.info("Rule $name has matched $hits commits")
            }
        }
        return RewriteResult(replacements.size, rewritten, dropped, updates, matched, preview)
    }

    private fun ancestors(revision: String): Set<ObjectId> = RevWalk(repo).use { walk ->
        walk.markStart(walk.parseCommit(requireNotNull(repo.resolve("$revision^{commit}")) {
            "Unknown commit: $revision"
        }))
        walk.mapTo(hashSetOf()) { it.copy() }
    }

    private fun inputs(): Map<String, ObjectId> {
        val selection = plan.input.selection
        log.info("collecting inputs for $selection")
        val (value, duration) = measureTimedValue {
            when (selection) {
                Selection.AllRefs -> repo.newObjectReader().use { objectReader ->
                    repo.refDatabase.getRefsByPrefix(Constants.R_HEADS, Constants.R_TAGS)
                        .filterNot { it.isSymbolic }
                        .associate { it.name to (repo.refDatabase.peel(it).peeledObjectId ?: it.objectId) }
                        .filter { [name, id] ->
                            val ignore = objectReader.open(id).type != Constants.OBJ_COMMIT
                            if (ignore) log.info("skipping $name because it does not point to a commit")
                            !ignore
                        }
                }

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
        }
        log.info("resolved ${value.size} inputs in $duration")
        return value
    }

    private fun process(commit: RevCommit, inRange: Boolean): List<ObjectId> {
        val commitId = commit.name()
        log.debug("processing $commitId (inRange: $inRange)")
        val context = CommitContext(commit) { changedPaths(commit) }
        val time = plan.scope.time
        val date = commit.committerIdent.whenAsInstant
        val eligible = inRange && time?.since?.isAfter(date) != true &&
                time?.until?.isBefore(date) != true && plan.scope.matcher.matches(context)
        val rules = if (eligible) plan.rules.filterIndexed { index, rule ->
            val matches = rule.condition.matches(context)
            if (matches) ruleHits[index]++
            matches
        } else emptyList()
        if (rules.isNotEmpty()) matched++
        if (preview) {
            if (rules.isNotEmpty() && plan.options.verbose) println("Matched ${commit.name}")
            return listOf(commit.copy())
        }

        val parents = commit.parents.flatMap { replacements.getValue(it) }.distinct()
        val unchanged = parents == commit.parents.toList()
        if (rules.isEmpty() && unchanged) {
            log.debug("$commitId does not match any rules or needs to be rewritten")
            return listOf(commit.copy())
        }
        if (commit.rawGpgSignature != null) {
            strippedSignatures++
        }
        val builder = CommitBuilder().apply {
            @Suppress("UsePropertyAccessSyntax") // IntelliJ falsely reports this as a warning, but using property access syntax ends with a val can not be reassigned
            setTreeId(commit.tree)
            setParentIds(parents)
            author = commit.authorIdent
            committer = commit.committerIdent
            encoding = commit.encoding
            message = commit.fullMessage
        }
        val before = builder.build()
        val edit = CommitEdit(commit, builder, trees, context, plan)
        log.debug("$commitId matches ${rules.size} rules " + if (rules.isNotEmpty()) "(${rules.joinToString { it.name ?: "${it.action}" }})" else "")
        for (rule in rules) {
            rule.action.apply(edit)
            if (edit.dropped) {
                log.info("$rule dropped $commitId")
                dropped++
                droppedCommitsId.add(commit.id)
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

    private fun retag(tagId: ObjectId, commit: ObjectId): ObjectId = RevWalk(repo).use { walk ->
        val tag = walk.parseTag(tagId)
        require(tag.`object`.type == Constants.OBJ_COMMIT) { "Tag ${tag.name} does not point to a commit" }
        if (tag.rawGpgSignature != null) {
            strippedSignatures++
            log.warning("the signature of tag ${tag.tagName} was stripped")
        }
        val bytes = TagBuilder().apply {
            setObjectId(commit, Constants.OBJ_COMMIT)
            this.tag = tag.tagName
            tagger = tag.taggerIdent
            message = tag.fullMessage
        }.build()
        val id = if (plan.options.dryRun) writer.idFor(Constants.OBJ_TAG, bytes)
        else writer.insert(Constants.OBJ_TAG, bytes)
        log.info("rewrote tag ${tag.tagName}: ${tagId.name} -> ${id.name}")
        id
    }

    private fun publish(inputs: Map<String, ObjectId>): Map<String, String> {
        log.info(
            "publishing rewritten commits " + when (plan.output) {
                is RewriteOutput.Branch -> "in branch ${plan.output.name}"
                RewriteOutput.InPlace -> "in place"
                is RewriteOutput.Repository -> "in repository ${plan.output.path.toAbsolutePath()}"
            }
        )
        val start = Clock.System.now()
        val changes = mutableListOf<org.eclipse.jgit.transport.ReceiveCommand>()
        val result = mutableMapOf<String, String>()
        fun schedule(name: String, old: ObjectId, new: ObjectId) {
            require(Repository.isValidRefName(name)) { "Invalid ref: $name" }
            require((repo.exactRef(name)?.objectId ?: ObjectId.zeroId()) == old) {
                "Ref already exists or changed during the rewrite:: $name"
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
                val current = repo.exactRef(name)?.objectId ?: ObjectId.zeroId()
                val [from, to] = if (current != old && name.startsWith(Constants.R_TAGS)) current to retag(current, new) else old to new
                if (plan.options.backup) schedule("refs/original/$name", ObjectId.zeroId(), from)
                schedule(name, from, to)
                result[name] = to.name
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

            is RewriteOutput.Repository -> {
                val newRepo = KGit.init {
                    setDirectory(output.path.toFile())
                    setBare(repo.isBare)
                }
                TODO("New repository output is not implemented")
            }
        }
        if (!plan.options.dryRun && changes.isNotEmpty()) {
            writer.flush()
            val batch = repo.refDatabase.newBatchUpdate()
            batch.setAllowNonFastForwards(true)
            batch.addCommand(changes)
            RevWalk(repo).use { batch.execute(it, LoggingProgressMonitor("publish", log)) }
            for (change in changes) check(change.result == org.eclipse.jgit.transport.ReceiveCommand.Result.OK) {
                "Could not update ${change.refName}: ${change.result}"
            }
            log.info("published rewritten commits in ${Clock.System.now() - start}")
        } else {
            log.info(
                "skipping publishing rewritten commits because " + when {
                    plan.options.dryRun && changes.isEmpty() -> "it is a dry run and there are no changes"
                    changes.isEmpty() -> "there are no changes"
                    else -> "it is a dry run"
                }
            )
        }
        return result
    }

    private fun writeCommitMap(path: Path) {
        path.toAbsolutePath().parent.createDirectories()
        val extension = path.extension
        if (extension !in setOf("yaml", "yml", "properties")) {
            println("Unsupported commit map format: $extension")
            return
        }
        val delimiter = if (extension == "properties") "=" else ": "
        var lines = 0
        path.writeLines(sequence {
            yield("# commit map")
            for ([old, new] in replacements) {
                if (old in droppedCommitsId) {
                    yield("${old.name}$delimiter")
                } else {
                    val newId = new.single()
                    if (newId == old) continue
                    yield("${old.name}$delimiter${newId.name}")
                }
            }
        }.counting { lines++ })
        log.info("wrote $lines entries to the commit map $path")
    }

    private fun checkedOutBranch(inputs: Map<String, ObjectId>): String? {
        if (plan.output != RewriteOutput.InPlace || plan.options.dryRun || preview || repo.isBare) return null
        val branch = repo.fullBranch?.takeIf { it in inputs } ?: return null
        val status = git.status().call()
        check(!status.hasUncommittedChanges()) {
            "the checked-out branch ${Repository.shortenRefName(branch)} has uncommitted changes " +
                    "(${status.uncommittedChanges.take(3).joinToString()}${if (status.uncommittedChanges.size > 3) ", ..." else ""}); " +
                    "commit or stash them first"
        }
        return branch
    }

    private fun syncWorkTree(branch: String) {
        git.reset()
            .setMode(ResetCommand.ResetType.HARD)
            .setRef(branch)
            .call()
        log.info("reset the index and working tree to the rewritten $branch")
    }
}
