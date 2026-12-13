package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.system.Os
import android.util.Base64
import android.util.Log
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate

/**
 * Configures Android Node in the dedicated :engine process.
 *
 * The app's Bundle is combined with Android defaults and runtime values before the child is launched.
 *  - NODE_EXTRA_CA_CERTS: the Android trust store exported as PEM ([CaBundle]).
 *  - NODE_COMPILE_CACHE: V8 code cache for every loaded module (Node ≥ 22.1), in cacheDir so the
 *    system may reclaim it; Node keys entries by file content and Node version, so engine updates
 *    simply miss and repopulate.
 *  - NODE_OPTIONS: app options + [RUNTIME_NODE_OPTIONS], de-duplicated by flag name.
 *  - HTTP(S)_PROXY / NO_PROXY: Android's proxy for the default network ([EngineProxy]), read once
 *    per engine start (EngineManager restarts an idle engine when it changes).
 */
object EngineRuntimeEnv {
    private const val TAG = "EngineRuntimeEnv"

    /**
     * Extra Node options (#66): 兼容模式's `--jitless` and the user's 引擎启动参数 (设置 → 关于),
     * composed by Settings.engineExtraNodeOptions and merged into NODE_OPTIONS.
     */
    const val EXTRA_OPTIONS_ENV = "DSH_ENGINE_NODE_OPTIONS"

    /**
     * V8 without a JIT (no executable memory at run time): the standard way around JIT crashes such
     * as Android 16 + PAC's bare SIGSEGV (#66). Slower, and WebAssembly is unavailable.
     */
    const val JITLESS = "--jitless"

    /**
     * Node flags a user may not inject: they load or evaluate code before the engine's entry
     * script (a saved option would run it at every engine start), open a debugger port, or make
     * Node do something other than run the engine (print and exit, watch, test).
     */
    internal val REFUSED_EXTRA_OPTIONS = setOf(
        "--expose-internals", "-r", "--require", "--import", "-e", "--eval", "-p", "--print",
        "--input-type", "--loader", "--experimental-loader", "--experimental-default-type",
        "-c", "--check", "-i", "--interactive", "-v", "--version", "-h", "--help", "--v8-options",
        "--test", "--watch", "--watch-path", "--run", "--env-file", "--env-file-if-exists", "--completion-bash",
    )
    private val FLAG = Regex("^--?[A-Za-z0-9][A-Za-z0-9_-]*(=\\S+)?$")

    private fun tokens(raw: String?) = raw.orEmpty().split(' ', '\t', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    private fun accepted(token: String): Boolean {
        val name = token.substringBefore('=')
        return FLAG.matches(token) && name !in REFUSED_EXTRA_OPTIONS && !name.startsWith("--inspect") && !name.startsWith("--debug")
    }

    /**
     * Splits a user-typed option string into flags. Anything that is not a flag (a stray value
     * would otherwise become an entry-script path in argv), the [REFUSED_EXTRA_OPTIONS] and
     * duplicates are dropped. Node splits NODE_OPTIONS on whitespace too, so a spaced value is
     * simply two tokens and is rejected here.
     */
    fun parseExtraNodeOptions(raw: String?): List<String> = tokens(raw).filter(::accepted).distinct()

    /** The tokens of [raw] that [parseExtraNodeOptions] drops, for the settings field to name. */
    fun rejectedNodeOptions(raw: String?): List<String> = tokens(raw).filterNot(::accepted).distinct()

    /**
     * Options appended to NODE_OPTIONS for the native engine and child Node processes such as pnpm.
     *
     * Happy-eyeballs attempt timeout: with several addresses for a host, Node's `net.connect`
     * gives each but the last 250 ms (the default) and then *closes* it and moves on; it does not
     * keep earlier attempts racing like curl does. On a high-latency or lossy path (mainland China →
     * Fastly: cdn.jsdelivr.net has 4 IPv4 addresses) a 250 ms SYN/SYN-ACK round trip is common, so
     * the first three addresses are dropped just before they would connect and the whole 10 s
     * connect timeout rides on the last one ("Connect Timeout Error (attempted addresses: …4…,
     * timeout 10000ms)") while curl connects in a second. 1.5 s covers a slow round trip and one
     * lost SYN and still leaves the last address most of undici's 10 s.
     */
    internal val RUNTIME_NODE_OPTIONS = listOf("--network-family-autoselection-attempt-timeout=1500")

    fun prepare(context: Context, env: Bundle, engineDir: File): Array<String> {
        val vars = LinkedHashMap<String, String>()
        env.keySet().forEach { if (it != EXTRA_OPTIONS_ENV) vars[it] = env.getString(it) ?: "" }
        vars += io.github.jackwener.dsh.core.privacy.PrivacyRepository.environment(context)
        CaBundle.export(context)?.let { vars["NODE_EXTRA_CA_CERTS"] = it.path }
        vars["NODE_COMPILE_CACHE"] = File(context.cacheDir, "node24-android-cache").apply { mkdirs() }.path
        val extraOptions = parseExtraNodeOptions(env.getString(EXTRA_OPTIONS_ENV))
        mergeNodeOptions(vars["NODE_OPTIONS"], RUNTIME_NODE_OPTIONS + extraOptions)
            .takeIf { it.isNotEmpty() }?.let { vars["NODE_OPTIONS"] = it }
        // V8 --jitless disables WebAssembly. Tell the Android LLM adapter to reject image
        // projections before dsh-attachment reaches sharp's WASM build.
        if (extraOptions.any { it.substringBefore('=') == JITLESS }) {
            vars["DSH_ANDROID_DISABLE_WASM_IMAGES"] = "1"
        } else {
            vars.remove("DSH_ANDROID_DISABLE_WASM_IMAGES")
        }
        val proxy = systemProxy(context)
        Log.i(TAG, proxy?.let { "engine proxy ${it.host}:${it.port}, ${it.exclusions.size} exclusions" } ?: "no engine proxy (none, or PAC, which Node cannot evaluate)")
        val proxyEnv = EngineProxy.env(proxy)
        vars += proxyEnv
        val native = File(context.applicationInfo.nativeLibraryDir)
        vars["DSH_NATIVE_DIR"] = native.path
        vars["DSH_NODE_BIN"] = File(native, "libdshnode.so").path
        vars["DSH_RG_PATH"] = File(native, "librg.so").path
        vars["DSH_RUNTIME"] = "android"
        vars["SHELL"] = "/system/bin/sh"
        vars["PATH"] = "/system/bin:/system/xbin"
        vars["LANG"] = "C.UTF-8"
        if (proxyEnv.isNotEmpty()) vars["NODE_USE_ENV_PROXY"] = "1"
        for (key in listOf("HOME", "TMPDIR", "DSH_HOME")) {
            val dir = File(vars.getValue(key))
            check(dir.isDirectory || dir.mkdirs()) { "Cannot create $key" }
        }
        vars.forEach { (k, v) -> Os.setenv(k, v, true) }
        // Zygote processes can ignore NODE_OPTIONS and NODE_COMPILE_CACHE (AT_SECURE).
        val bundle = File(engineDir, "node_modules/@dsh-android/bundle-android")
        return buildList {
            add("--expose-internals")
            addAll(tokens(vars["NODE_OPTIONS"]))
            if (proxyEnv.isNotEmpty()) add("--use-env-proxy")
            add("--require")
            add(File(bundle, "android-env.cjs").path)
            add(File(bundle, "main.mjs").path)
        }.toTypedArray()
    }

    /**
     * The proxy HttpURLConnection would use: [ConnectivityManager.getDefaultProxy] (Wi-Fi, global
     * or VPN proxy of the default network), else the `http(s).proxyHost` properties Android sets in
     * every app process. A PAC proxy is skipped: Node has no PAC evaluator. Also read by
     * EngineManager, which restarts an idle engine when it changes.
     */
    fun systemProxy(context: Context): EngineProxy.Proxy? = runCatching {
        val info = context.getSystemService(ConnectivityManager::class.java)?.defaultProxy
        if (info != null && info.pacFileUrl != null && info.pacFileUrl != Uri.EMPTY) return null
        if (info != null && !info.host.isNullOrBlank() && info.port > 0)
            return EngineProxy.Proxy(info.host, info.port, info.exclusionList.orEmpty().toList())
        val host = System.getProperty("https.proxyHost")?.takeIf { it.isNotBlank() } ?: System.getProperty("http.proxyHost")?.takeIf { it.isNotBlank() } ?: return null
        val port = (System.getProperty("https.proxyPort") ?: System.getProperty("http.proxyPort"))?.toIntOrNull() ?: 80
        EngineProxy.Proxy(host, port, EngineProxy.parseNonProxyHosts(System.getProperty("http.nonProxyHosts")))
    }.onFailure { Log.w(TAG, "reading the system proxy failed; engine connects directly", it) }.getOrNull()

    /** Joins option lists; a later `--flag[=value]` replaces an earlier one with the same name. */
    fun mergeNodeOptions(base: String?, extra: List<String>): String {
        val out = LinkedHashMap<String, String>()
        (base.orEmpty().split(' ').filter { it.isNotBlank() } + extra).forEach { out[it.substringBefore('=')] = it }
        return out.values.joinToString(" ")
    }

    /**
     * Exports `AndroidCAStore` — the system CAs minus those the user disabled, plus user-installed
     * CAs — to `files/certs/android-ca.pem` for NODE_EXTRA_CA_CERTS (Node's bundled Mozilla roots
     * stay in place; this adds the device's view, incl. Conscrypt APEX updates and corporate/proxy
     * CAs). The file is rewritten only when the digest of the store's aliases and certificates
     * changes; reading the store costs a few tens of ms per engine start.
     */
    object CaBundle {
        fun export(context: Context): File? = runCatching {
            val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            val certs = ks.aliases().toList().sorted().mapNotNull { a -> (ks.getCertificate(a) as? X509Certificate)?.let { a to it } }
            if (certs.isEmpty()) return null
            val md = MessageDigest.getInstance("SHA-256")
            certs.forEach { (alias, c) -> md.update(alias.toByteArray()); md.update(c.encoded) }
            val digest = md.digest().joinToString("") { "%02x".format(it) }
            val dir = File(context.filesDir, "certs").apply { mkdirs() }
            val pem = File(dir, "android-ca.pem")
            val stamp = File(dir, "android-ca.sha256")
            if (pem.exists() && stamp.takeIf { it.exists() }?.readText()?.trim() == digest) return pem
            val tmp = File(dir, "android-ca.pem.tmp")
            tmp.bufferedWriter().use { w ->
                certs.forEach { (alias, c) ->
                    w.write("# $alias\n-----BEGIN CERTIFICATE-----\n")
                    w.write(Base64.encodeToString(c.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n"))
                    w.write("\n-----END CERTIFICATE-----\n")
                }
            }
            check(tmp.renameTo(pem)) { "rename failed" }
            stamp.writeText(digest)
            Log.i(TAG, "exported ${certs.size} CA certificates (${certs.count { it.first.startsWith("user:") }} user-installed)")
            pem
        }.onFailure { Log.w(TAG, "CA export failed; Node uses its bundled roots only", it) }.getOrNull()
    }
}
