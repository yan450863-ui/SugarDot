package io.github.jackwener.dsh.core.extensions

import kotlinx.serialization.json.JsonPrimitive
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class ExtensionDraft(val name: String, val description: String, val body: String, val plugin: Boolean) {
    val validName get() = name.length in 1..48 && name.matches(Regex("[a-z][a-z0-9]*(-[a-z0-9]+)*"))
    val valid get() = validName && description.isNotBlank() && body.isNotBlank()

    fun writeTo(output: OutputStream) {
        require(valid)
        val summary = JsonPrimitive(description.trim())
        ZipOutputStream(output).use { zip ->
            fun entry(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            if (!plugin) {
                entry("$name/SKILL.md", "---\nname: \"$name\"\ndescription: $summary\n---\n\n$body\n")
                return
            }
            entry("package.json", """{
                |  "name": "$name", "version": "1.0.0", "description": $summary,
                |  "type": "module", "main": "index.js",
                |  "exports": {".": "./index.js", "./package.json": "./package.json"},
                |  "dependencies": {"@deepseek-ai/dsh-tools": "0.2.2-rc.5"},
                |  "dsh": {"bundle": {"patch": "./cordis.patch.yml"}}
                |}""".trimMargin())
            entry("cordis.patch.yml", "- insert:\n    - id: row-$name\n      name: '$name'\n")
            entry("index.js", """import { defineTool } from '@deepseek-ai/dsh-tools'
                |export const name = '$name'
                |export const inject = ['tools']
                |export function apply(ctx) {
                |  ctx.tools.register(defineTool({
                |    name: '${name.replace('-', '_')}', description: $summary, parameters: {},
                |    output: { schema: { type: 'string' }, render: (_, value) => [{ type: 'text', text: value }] },
                |    async execute() { return ${JsonPrimitive(body)} }
                |  }))
                |}""".trimMargin())
        }
    }
}
