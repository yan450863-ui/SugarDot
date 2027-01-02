package io.github.jackwener.dsh.core.extensions

import kotlinx.serialization.json.JsonNull

object MarketInstall {
    private val packageName = Regex("(?:@[a-z0-9][a-z0-9._~-]*/)?[a-z0-9][a-z0-9._~-]*")
    private val versionPattern = Regex(
        "(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)" +
            "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?",
    )

    internal fun pin(entry: MarketEntry, target: MarketVersion? = entry.installVersion): GithubPin? {
        val version = target ?: return null
        val source = version.source ?: return null
        if (source.type != "git" || source.url == null || source.commit == null) return null
        val spec = MarketIndex.installSpec(entry.name, version.copy(install = null))
        val pin = InstallSource.pinnedGithub(spec) ?: return null
        if (pin.repository != source.url.removeSuffix(".git") || pin.commit != source.commit || pin.path != source.path) return null
        if (version.install != null && version.install.spec != spec) return null
        entry.repository?.let { declared ->
            if (!declared.url.removeSuffix(".git").equals(pin.repository, ignoreCase = true) ||
                declared.directory != null && declared.directory != pin.path) return null
        }
        return pin
    }

    internal fun pin(plugin: ExtPlugin): GithubPin? {
        val source = plugin.source ?: return null
        if (plugin.malformed || source.kind != "github") return null
        val pin = InstallSource.pinnedGithub(source.input) ?: return null
        if (source.repo != null && !source.repo.equals(pin.repository, ignoreCase = true)) return null
        return pin
    }

    /** Latest compatible release on the same source; unknown engine annotations remain install candidates. */
    fun compatibleVersion(entry: MarketEntry): MarketVersion? {
        val basePin = pin(entry)
        entry.defaultVersion?.let { want ->
            entry.versions.firstOrNull { it.version == want && it.compatibility?.compatible != false &&
                pin(entry, it)?.let { base -> basePin == null || base.sameSource(basePin) } == true
            }?.let { return it }
        }
        val candidates = entry.versions.filter { v -> v.compatibility?.compatible != false && pin(entry, v)?.let { base ->
            basePin == null || base.sameSource(basePin)
        } == true }
        val stable = candidates.filter { '-' !in it.version.substringBefore('+') }
        return (stable.ifEmpty { candidates }).firstOrNull()
    }

    /** Pin [entry] to one of its listed versions while keeping the raw catalog identity. */
    fun forVersion(entry: MarketEntry, version: MarketVersion): MarketEntry? {
        if (version !in entry.versions) return null
        val selected = pin(entry, version) ?: return null
        if (pin(entry)?.sameSource(selected) == false) return null
        return entry.copy(defaultVersion = version.version)
    }

    fun isUpdate(entry: MarketEntry, plugin: ExtPlugin): Boolean = blocked(entry, plugin) == null

    internal fun blocked(entry: MarketEntry, installed: ExtPlugin? = null): UserError? {
        val version = entry.installVersion
        if (!validName(entry.name) || version == null || parseVersion(version.version) == null) {
            return UserError("unexpected-package", "市场未提供有效的包名或完整版本号。")
        }
        if (entry.webOnly != null) return UserError("needs-web-services", "此插件需要网页版服务，手机暂不支持。")
        if (version.compatibility?.compatible == false) return UserError("incompatible-version", "此版本与当前引擎不兼容。")
        val target = pin(entry) ?: return UserError("source-mismatch", "无法核对市场仓库、固定提交或插件目录，已停止安装。")
        if (installed == null) return null
        val original = pin(installed)
        if (entry.name != installed.name || original == null || !target.sameSource(original)) {
            return UserError("source-mismatch", "无法确认包名、原仓库和插件目录一致，已停止更新。")
        }
        if (target.commit == original.commit || !newer(version.version, installed.version)) {
            val message = if (version.version == installed.version && target.commit != original.commit)
                "同一版本的提交已变化，请核对原仓库。" else "更新需要更高的版本号和新的提交。"
            return UserError("version-mismatch", message)
        }
        return null
    }

    internal fun isNpmUpdate(plugin: ExtPlugin, version: String): Boolean {
        val source = plugin.source ?: return false
        return !plugin.malformed && plugin.updatable && validName(plugin.name) && source.kind == "npm" &&
            InstallSource.npmSpec(source.spec)?.name == plugin.name && newer(version, plugin.version)
    }

    internal fun checkInspection(input: InstallInput, info: InspectResult): UserError? {
        val pin = input.pin ?: return UserError("source-mismatch", "请重新选择固定提交。")
        info.error?.let { return it }
        if (info.marketSpec == null) return UserError("market-engine-required", "当前引擎无法核验市场安装包，请更新引擎后重试。")
        if (info.marketSpec != input.spec || info.kind != "github" || !pin.repository.equals(info.repo, ignoreCase = true) ||
            !validName(info.name) || parseVersion(info.version) == null || input.name != null && info.name != input.name ||
            input.version != null && info.version != input.version) {
            return UserError("unexpected-package", "安装包的来源、包名或版本与预览目标不一致。")
        }
        if (!info.spec.startsWith("file:/") || !info.spec.endsWith(".tgz") ||
            info.spec.removePrefix("file:/").split('/').any { it.isBlank() || it == "." || it == ".." }) {
            return UserError("inspection-required", "未取得已检查的临时安装包，请重新预览。")
        }
        if (!info.bundle) return UserError("not-bundle")
        if (!info.compatible || info.incompatible != null && info.incompatible != JsonNull) {
            return UserError("incompatible-version", "此版本与当前引擎不兼容。")
        }
        return null
    }

    private fun validName(name: String) = name.length <= 214 && packageName.matches(name)

    private fun parseVersion(version: String?): List<String>? {
        if (version == null || version.length > 256) return null
        val match = versionPattern.matchEntire(version) ?: return null
        val core = match.groupValues.subList(1, 4)
        if (core.any { (it.toLongOrNull() ?: Long.MAX_VALUE) > 9_007_199_254_740_991L }) return null
        val tags = match.groups[4]?.value?.split('.') ?: return core
        if (tags.any { it.length > 1 && it.startsWith('0') && it.all(Char::isDigit) }) return null
        return core + tags
    }

    private fun newer(candidate: String, current: String?): Boolean {
        val target = parseVersion(candidate) ?: return false
        val original = parseVersion(current) ?: return false
        for (index in 0 until minOf(target.size, original.size)) {
            val left = target[index]
            val right = original[index]
            if (left == right) continue
            val leftNumeric = left.all(Char::isDigit)
            val rightNumeric = right.all(Char::isDigit)
            return when {
                leftNumeric != rightNumeric -> rightNumeric
                leftNumeric && left.length != right.length -> left.length > right.length
                else -> left > right
            }
        }
        return if (target.size == 3 || original.size == 3) target.size < original.size else target.size > original.size
    }
}
