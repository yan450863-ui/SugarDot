package io.github.jackwener.dsh.core.feedback

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RepositoryWorkTest {
    private val parent = "a".repeat(40)
    private val tree = "b".repeat(40)
    private val commit = "c".repeat(40)
    private val args = buildJsonObject {
        put("repo", "a/b"); put("branch", "task/test"); put("action", "commit_pr")
        put("sha", parent); put("title", "Change"); putJsonArray("files") { add("src/test.kt") }
    }
    private val writes = mutableListOf<String>()
    private fun fixture(conflict: String = "") = RepositoryWork("a/b") { route, data ->
        if (data != null) writes += route
        Json.parseToJsonElement(when {
            route.startsWith("pulls?") -> "[]"
            route == "git/ref/heads/main" -> if (conflict == "base") """{"object":{"sha":"$commit"}}""" else """{"object":{"sha":"$parent"}}"""
            route.startsWith("git/matching-refs/") -> if (conflict == "branch") """[{"ref":"refs/heads/task/test"}]""" else "[]"
            route == "git/commits/$parent" -> """{"tree":{"sha":"$tree"}}"""
            route == "git/trees/$tree?recursive=1" -> when (conflict) {
                "file" -> """{"truncated":false,"tree":[{"path":"src/test.kt","mode":"100755","sha":"$parent"}]}"""
                "parent" -> """{"truncated":false,"tree":[{"path":"src","type":"blob","sha":"$parent"}]}"""
                else -> """{"truncated":false,"tree":[]}"""
            }
            route == "git/blobs" -> {
                assertEquals("YWJj", data!!["content"]!!.jsonPrimitive.content)
                """{"sha":"$parent"}"""
            }
            route == "git/trees" -> {
                assertEquals(JsonPrimitive(tree), data!!["base_tree"])
                assertEquals(JsonPrimitive("src/test.kt"), data.getValue("tree").jsonArray.single().jsonObject["path"])
                """{"sha":"$commit"}"""
            }
            route == "git/commits" -> {
                assertEquals(JsonPrimitive(parent), data!!.getValue("parents").jsonArray.single())
                """{"sha":"$commit"}"""
            }
            route == "git/refs" -> {
                assertEquals(JsonPrimitive("refs/heads/task/test"), data!!["ref"])
                "{}"
            }
            route == "git/ref/heads/task/test" -> """{"object":{"sha":"$commit"}}"""
            route == "pulls" -> {
                assertEquals(JsonPrimitive("main"), data!!["base"])
                assertEquals(JsonPrimitive("task/test"), data["head"])
                """{"number":7}"""
            }
            route == "pulls/7" -> """{"number":7,"html_url":"https://github.com/a/b/pull/7","head":{"ref":"task/test","sha":"$commit","repo":{"full_name":"a/b"}},"base":{"ref":"main","sha":"$parent","repo":{"full_name":"a/b"}}}"""
            route == "pulls/7/files?per_page=100" -> """[{"filename":"src/test.kt"}]"""
            else -> error(route)
        })
    }

    @Test fun createsOnlyNewRefAndVerifiesPull() = runBlocking {
        val result = fixture().write(args, "main") { _, _ -> "abc".toByteArray() }
        assertEquals(listOf("git/blobs", "git/trees", "git/commits", "git/refs", "pulls"), writes)
        assertEquals(JsonPrimitive(commit), result["headSha"])
        assertEquals(args["files"], result["files"])
        assertEquals(JsonPrimitive("https://github.com/a/b/pull/7"), result["html_url"])
    }

    @Test fun conflictsBeforeExport() = runBlocking {
        for (conflict in listOf("base", "branch", "file", "parent", "default")) {
            try {
                val base = if (conflict == "default") "task/test" else "main"
                fixture(conflict).write(args, base) { _, _ -> error("exported") }
                fail(conflict)
            } catch (_: RepositoryWork.Stop) { assertTrue(writes.isEmpty()) }
        }
    }

    @Test fun initAndTagNeverReplaceExistingWork() = runBlocking {
        val work = RepositoryWork("a/b") { route, data ->
            assertNull(data)
            when (route) {
                "git/ref/heads/main" -> throw GitHubFeedbackApi.Rejected(404)
                "branches?per_page=1" -> buildJsonArray { addJsonObject { put("name", "other") } }
                "git/matching-refs/tags/v1" -> Json.parseToJsonElement("""[{"ref":"refs/tags/v1","object":{"type":"tag","sha":"$tree"}}]""")
                "git/tags/$tree" -> Json.parseToJsonElement("""{"object":{"type":"commit","sha":"$parent"}}""")
                else -> error(route)
            }
        }
        assertTrue(runCatching { work.branchInfo("main") }.exceptionOrNull() is GitHubFeedbackApi.Rejected)
        val init = JsonObject(args - "sha" + mapOf("action" to JsonPrimitive("init"), "branch" to JsonPrimitive("main")))
        val tag = buildJsonObject { put("action", "tag"); put("repo", "a/b"); put("tag", "v1"); put("sha", commit) }
        val release = JsonObject(tag + mapOf("action" to JsonPrimitive("release"), "title" to JsonPrimitive("First")))
        assertEquals(JsonPrimitive(parent), work.tagInfo("v1")["sha"])
        for (input in listOf(init, tag, release)) {
            val error = runCatching { work.write(input, "main") { _, _ -> error("export") } }.exceptionOrNull()
            assertTrue(error is RepositoryWork.Stop)
        }
        assertFalse(RepositoryWork.valid(JsonObject(tag - "sha")))
        assertFalse(RepositoryWork.valid(JsonObject(init + ("expected" to buildJsonObject {}))))
    }

    @Test fun rejectsInvalidInputs() {
        fun invalid(key: String, value: JsonElement) = assertFalse(RepositoryWork.valid(JsonObject(args + (key to value))))
        for (name in listOf(".git/config", "key.pem", "x/.env", "../a", "local.properties"))
            invalid("files", buildJsonArray { add(name) })
        invalid("sha", JsonPrimitive("bad"))
        invalid("files", buildJsonArray { repeat(41) { add("f$it") } })
    }
}
