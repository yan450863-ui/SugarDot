package io.github.jackwener.dsh.core.feedback

import io.github.jackwener.dsh.core.capability.str
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okio.ByteString.Companion.toByteString

/** Create a new ref only after all files and the commit are ready. Never update a ref. */
internal class RepositoryWork(private val repo: String, private val send: suspend (String, JsonObject?) -> JsonElement) {
    class Stop(message: String) : Exception(message)
    private suspend fun get(route: String) = send(route, null).jsonObject
    private suspend fun post(route: String, data: JsonObjectBuilder.() -> Unit) = send(route, buildJsonObject(data)).jsonObject
    private fun JsonObject.sha() = str("sha")!!.also { check(hash.matches(it)) }
    private suspend fun head(name: String) = get("git/ref/heads/$name").getValue("object").jsonObject.sha()

    suspend fun pull(number: Int): JsonObject {
        val row = get("pulls/$number")
        val files = send("pulls/$number/files?per_page=100", null).jsonArray
        return buildJsonObject {
            for (key in listOf("number", "html_url", "state", "title", "changed_files", "merged")) row[key]?.let { put(key, it) }
            for (key in listOf("base", "head")) {
                val ref = row.getValue(key).jsonObject
                put(key, ref.str("ref")); put(key + "Sha", ref.sha())
                put(key + "Repo", ref["repo"]?.let { it as? JsonObject }?.str("full_name"))
            }
            putJsonArray("files") { files.forEach { add(it.jsonObject.str("filename")!!) } }
        }
    }

    suspend fun write(args: JsonObject, base: String, read: (String, Int) -> ByteArray): JsonObject {
        require(valid(args) && args.str("repo") == repo)
        val action = args.str("action")
        val title = args.str("title")
        val body = args.str("body").orEmpty()
        val name = args.str("branch").orEmpty()
        when (action) {
            "issue", "comment", "release" -> {
                val route = when (action) {
                    "issue" -> "issues"
                    "comment" -> "issues/" + args.str("number") + "/comments"
                    else -> {
                        get("git/ref/tags/" + args.str("tag"))
                        "releases"
                    }
                }
                val row = post(route) {
                    if (action == "release") { put("tag_name", args.str("tag")); put("name", title) }
                    if (action == "issue") put("title", title)
                    put("body", body)
                }
                return JsonObject(row.filterKeys { it in setOf("number", "id", "html_url", "tag_name", "state") })
            }
        }
        if (!branch(base) || base == name) throw Stop("Use a separate feature branch and an existing default branch.")
        val existing = send("pulls?state=open&head=" + repo.substringBefore('/') + ":$name&base=$base", null).jsonArray
        if (existing.isNotEmpty()) throw Stop("PR already exists. Inspect github_account prs for $name. No write.")
        val sha = if (action == "pr") {
            head(name).also { if (it != args.str("sha")) throw Stop("Branch changed. Review its head before opening a PR.") }
        } else {
            commit(args, base, name, read)
        }
        if (action == "commit") return buildJsonObject { put("repo", repo); put("branch", name); put("sha", sha) }
        try {
            val created = post("pulls") { put("base", base); put("head", name); put("title", title); put("body", body) }
            val receipt = pull(created.getValue("number").jsonPrimitive.int)
            check(receipt.str("headSha") == sha && receipt.str("head") == name && receipt.str("base") == base &&
                receipt.str("baseRepo").equals(repo, true) && receipt.str("headRepo").equals(repo, true))
            return receipt
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val status = (e as? GitHubFeedbackApi.Rejected)?.status
            throw Stop("Verified $repo $name at $sha. PR unverified (" + (status ?: "unknown") +
                "). Check prs by branch and Pull requests write permission. Do not push again.")
        }
    }

    private suspend fun commit(args: JsonObject, base: String, name: String, read: (String, Int) -> ByteArray): String {
        val parent = args.str("sha")!!
        if (head(base) != parent) throw Stop("Default branch changed. Recheck files and base SHA.")
        val matches = send("git/matching-refs/heads/$name", null).jsonArray
        if (matches.any { it.jsonObject.str("ref") == "refs/heads/$name" }) throw Stop("Branch already exists. Inspect it before continuing.")
        val tree = get("git/commits/$parent").getValue("tree").jsonObject.sha()
        val listing = get("git/trees/$tree?recursive=1")
        if (listing["truncated"] != JsonPrimitive(false)) throw Stop("Incomplete repository tree. No files sent.")
        val entries = listing.getValue("tree").jsonArray.associate { it.jsonObject.str("path")!! to it.jsonObject }
        val updates = args["expected"]?.jsonObject.orEmpty()
        var remaining = 2 * 1024 * 1024
        val files = args.getValue("files").jsonArray.associate { value ->
            val local = value.jsonPrimitive.content
            val target = args.str("prefix")?.let { "$it/$local" } ?: local
            val old = entries[target]
            for (i in target.indices) if (target[i] == '/') {
                val ancestor = entries[target.substring(0, i)] ?: continue
                if (ancestor.str("type") != "tree") throw Stop("Parent path conflict at $target. No files sent.")
            }
            if (old?.str("sha") != updates[target]?.jsonPrimitive?.content ||
                old != null && old.str("mode") !in setOf("100644", "100755")) throw Stop("Conflict at $target. Inspect before updating. No files sent.")
            val bytes = read(local, minOf(remaining, 524288) + 1)
            remaining -= bytes.size
            require(remaining >= 0 && bytes.size <= 524288)
            target to bytes
        }
        val changes = buildJsonArray {
            for ((target, bytes) in files) {
                val blob = post("git/blobs") { put("encoding", "base64"); put("content", bytes.toByteString().base64()) }
                addJsonObject {
                    put("path", target); put("mode", entries[target]?.str("mode") ?: "100644")
                    put("type", "blob"); put("sha", blob.sha())
                }
            }
        }
        val next = post("git/trees") { put("base_tree", tree); put("tree", changes) }.sha()
        if (next == tree) throw Stop("No changes to commit.")
        val sha = post("git/commits") {
            put("message", args.str("title")); put("tree", next); putJsonArray("parents") { add(parent) }
        }.sha()
        if (head(base) != parent) throw Stop("Base changed. No branch created. Review again.")
        post("git/refs") { put("ref", "refs/heads/$name"); put("sha", sha) }
        if (head(name) != sha) throw Stop("Branch verification failed. Inspect $name before continuing.")
        return sha
    }

    companion object {
        val actions = listOf("commit", "commit_pr", "pr", "issue", "comment", "release")
        private val hash = Regex("[a-f0-9]{40}")
        fun branch(value: String) = value.length in 1..180 && ".." !in value && value.split('/').all {
            it.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")) && !it.endsWith('.') && !it.endsWith(".lock")
        }
        fun path(value: String) = value.length in 1..512 && value.split('/').all {
            it.isNotBlank() && it !in setOf(".", "..") && it.none { c -> c.isISOControl() || c.code == 92 || c == ':' }
        }
        private fun source(value: String) = path(value) && value.lowercase().split('/').none {
            it in setOf(".git", ".ssh", "local.properties", "key.properties", "id_rsa", "id_ed25519") ||
                it.startsWith(".env") || it.substringAfterLast('.') in setOf("jks", "keystore", "pem", "p12", "key")
        }
        fun valid(args: JsonObject): Boolean {
            val action = args.str("action")
            if (action !in actions || !RepositoryAccess.validRepo(args.str("repo").orEmpty())) return false
            val keys = mutableSetOf("action", "repo", "body")
            if (action == "comment") {
                if ((args["number"] as? JsonPrimitive)?.intOrNull?.let { it > 0 } != true || args.str("body").isNullOrBlank()) return false
                keys += "number"
            } else {
                if (args.str("title").isNullOrBlank() || args.str("title")!!.length > 256) return false
                keys += "title"
            }
            if (action == "release") {
                if (!RepositoryApi.validTag(args.str("tag").orEmpty())) return false
                keys += "tag"
            }
            if (action in setOf("commit", "commit_pr", "pr")) {
                if (!branch(args.str("branch").orEmpty()) || !hash.matches(args.str("sha").orEmpty())) return false
                keys += listOf("branch", "sha")
            }
            if (action in setOf("commit", "commit_pr")) {
                val files = args["files"] as? JsonArray ?: return false
                val prefix = args.str("prefix")?.let { "$it/" }.orEmpty()
                if (files.size !in 1..40 || files.distinct().size != files.size || files.any {
                    it !is JsonPrimitive || !it.isString || !source(prefix + it.content) || !source(it.content)
                }) return false
                if ("expected" in args) {
                    val expected = args["expected"] as? JsonObject ?: return false
                    if (expected.any { (k,v) -> files.none { prefix + it.jsonPrimitive.content == k } ||
                        v !is JsonPrimitive || !v.isString || !hash.matches(v.content) }) return false
                }
                keys += listOf("files", "prefix", "expected")
            }
            return args.str("body").orEmpty().length <= 32000 && args.all { (k,v) -> k in keys &&
                (k in setOf("files", "expected", "number") || v is JsonPrimitive && v.isString) }
        }
    }
}
