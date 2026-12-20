package com.fantamomo.git.rewriter.model

import org.eclipse.jgit.lib.*
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.util.RawParseUtils

class TreeStore(
    private val reader: ObjectReader,
    private val inserter: ObjectInserter,
    private val dryRun: Boolean,
) {
    private val created = HashMap<ObjectId, ByteArray>()
    private val filtered = HashMap<FilterKey, ObjectId?>()

    private data class FilterKey(val key: Any, val prefix: String, val tree: ObjectId)

    fun removeFiles(tree: AnyObjectId, key: Any, remove: (String) -> Boolean): ObjectId =
        filter(tree.copy(), "", key, remove) ?: insert(TreeFormatter())

    private fun filter(tree: ObjectId, prefix: String, key: Any, remove: (String) -> Boolean): ObjectId? {
        val cacheKey = FilterKey(key, prefix, tree)
        if (cacheKey in filtered) return filtered[cacheKey]
        val formatter = TreeFormatter()
        var changed = false
        var empty = true
        val parser = parser(tree)
        while (!parser.eof()) {
            val name = ByteArray(parser.nameLength).also { parser.getName(it, 0) }
            val path = prefix + RawParseUtils.decode(name)
            val mode = parser.entryFileMode
            val id = parser.entryObjectId
            val kept = when {
                mode == FileMode.TREE -> filter(id, "$path/", key, remove)
                remove(path) -> null
                else -> id
            }
            if (kept != id) changed = true
            if (kept != null) {
                formatter.append(name, 0, name.size, mode, kept)
                empty = false
            }
            parser.next()
        }
        val result = when {
            empty -> null
            changed -> insert(formatter)
            else -> tree
        }
        filtered[cacheKey] = result
        return result
    }

    private fun parser(tree: ObjectId): CanonicalTreeParser =
        created[tree]?.let { bytes -> CanonicalTreeParser().apply { reset(bytes) } }
            ?: CanonicalTreeParser(null, reader, tree)

    private fun insert(formatter: TreeFormatter): ObjectId {
        val bytes = formatter.toByteArray()
        return if (dryRun) inserter.idFor(Constants.OBJ_TREE, bytes).also { created[it] = bytes }
        else inserter.insert(Constants.OBJ_TREE, bytes)
    }
}
