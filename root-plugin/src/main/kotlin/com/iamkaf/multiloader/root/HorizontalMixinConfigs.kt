package com.iamkaf.multiloader.root

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Relocated merges give each loader its own copy of a clashing class, suffixed `_<loader>`. Forgix renames the
 * entries in each loader's mixin config to match, except entries in a subpackage such as `client.ScreenMixin`, which
 * then load another loader's copy. These helpers give each loader its own config and repair those entries.
 */
object HorizontalMixinConfigs {
    private val mixinKeys = listOf("mixins", "client", "server")
    private val tomlMetadata = listOf("META-INF/mods.toml", "META-INF/neoforge.mods.toml")
    private val tomlConfig = Regex("""(?m)^\s*config\s*=\s*["']([^"']+)["']""")

    /**
     * Renames each mixin config [loader]'s jar declares to `<name>_<loader>.json` and points its metadata at the new
     * name. Forgix splits a config the loaders share only when a later pass sees their copies differ, and a race
     * between its parallel jobs can skip that pass, leaving every loader on one loader's config. Distinct names up
     * front leave nothing to split. Returns the renames.
     */
    fun split(jar: File, loader: String): Map<String, String> {
        val renamed = linkedMapOf<String, String>()
        val replaced = linkedMapOf<String, ByteArray>()
        ZipFile(jar).use { zip ->
            fun text(path: String): String? =
                zip.getEntry(path)?.let { entry -> zip.getInputStream(entry).use { it.readBytes().toString(StandardCharsets.UTF_8) } }

            val fabric = text("fabric.mod.json")
            val tomls = tomlMetadata.mapNotNull { path -> text(path)?.let { path to it } }
            val manifest = zip.getEntry("META-INF/MANIFEST.MF")?.let { entry -> zip.getInputStream(entry).use(::Manifest) }
            val manifestConfigs = manifest?.mainAttributes?.getValue(MANIFEST_MIXIN_CONFIGS)
                ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()

            val declared = fabricConfigs(fabric) + tomls.flatMap { (_, content) -> tomlConfig.findAll(content).map { it.groupValues[1] } } + manifestConfigs
            declared.distinct().filter { it.endsWith(".json") && zip.getEntry(it) != null }.forEach { config ->
                renamed[config] = config.removeSuffix(".json") + "_$loader.json"
            }
            if (renamed.isEmpty()) return renamed

            fun repoint(content: String): String =
                renamed.entries.fold(content) { text, (from, to) -> text.replace("\"$from\"", "\"$to\"") }
            fabric?.let { replaced["fabric.mod.json"] = repoint(it).toByteArray(StandardCharsets.UTF_8) }
            tomls.forEach { (path, content) -> replaced[path] = repoint(content).toByteArray(StandardCharsets.UTF_8) }
            if (manifest != null && manifestConfigs.isNotEmpty()) {
                manifest.mainAttributes.putValue(MANIFEST_MIXIN_CONFIGS, manifestConfigs.joinToString(",") { renamed[it] ?: it })
                replaced["META-INF/MANIFEST.MF"] = ByteArrayOutputStream().also(manifest::write).toByteArray()
            }
        }
        rewrite(jar, replaced, renamed)
        return renamed
    }

    private fun fabricConfigs(metadata: String?): List<String> {
        val parsed = metadata?.let { JsonSlurper().parseText(it) } as? Map<*, *> ?: return emptyList()
        return (parsed["mixins"] as? List<*>).orEmpty().mapNotNull { value ->
            when (value) {
                is String -> value
                is Map<*, *> -> value["config"]?.toString()
                else -> null
            }
        }
    }

    /** The loader's own copy of [className] when the merge relocated it and [className] is someone else's. */
    fun loaderCopy(classPaths: Set<String>, loader: String, className: String): String? {
        val suffix = "_$loader"
        if (className.endsWith(suffix)) return null
        return (className + suffix).takeIf { classPath(it) in classPaths }
    }

    fun classPath(className: String): String = className.trim().replace('.', '/') + ".class"

    fun qualify(mixinPackage: String, relativeName: String): String =
        when {
            mixinPackage.isBlank() -> relativeName
            relativeName.startsWith("$mixinPackage.") -> relativeName
            else -> "$mixinPackage.$relativeName"
        }

    /** Points every `*_<loader>.json` mixin config entry at that loader's copy. Returns the rewritten entries. */
    fun repair(jar: File, loaders: List<String>): List<String> {
        val rewrites = mutableListOf<String>()
        val replaced = linkedMapOf<String, ByteArray>()
        ZipFile(jar).use { zip ->
            val classPaths = zip.entries().asSequence().map(ZipEntry::getName).filter { it.endsWith(".class") }.toSet()
            zip.entries().asSequence()
                .filter { !it.isDirectory && !it.name.contains('/') && it.name.endsWith(".json") }
                .forEach { entry ->
                    val loader = loaders.firstOrNull { entry.name.endsWith("_$it.json") } ?: return@forEach
                    val parsed = zip.getInputStream(entry).use { JsonSlurper().parse(it) } as? Map<*, *>
                        ?: return@forEach
                    val config = parsed.entries.associateTo(linkedMapOf<String, Any?>()) { it.key.toString() to it.value }
                    val mixinPackage = config["package"]?.toString()?.trim() ?: return@forEach
                    var changed = false
                    mixinKeys.forEach { key ->
                        val mixins = config[key] as? List<*> ?: return@forEach
                        config[key] = mixins.map { value ->
                            val name = value?.toString() ?: return@map value
                            if (loaderCopy(classPaths, loader, qualify(mixinPackage, name)) == null) return@map value
                            changed = true
                            rewrites += "${entry.name}: $name -> ${name}_$loader"
                            "${name}_$loader"
                        }
                    }
                    if (changed) {
                        replaced[entry.name] = JsonOutput.prettyPrint(JsonOutput.toJson(config))
                            .toByteArray(StandardCharsets.UTF_8)
                    }
                }
        }
        if (replaced.isNotEmpty()) rewrite(jar, replaced)
        return rewrites
    }

    private fun rewrite(jar: File, replaced: Map<String, ByteArray>, renamed: Map<String, String> = emptyMap()) {
        val temporary = File(jar.parentFile, "${jar.name}.repairing")
        ZipFile(jar).use { zip ->
            ZipOutputStream(temporary.outputStream()).use { out ->
                zip.entries().asSequence().forEach { entry ->
                    out.putNextEntry(ZipEntry(renamed[entry.name] ?: entry.name).apply { time = entry.time })
                    val bytes = replaced[entry.name]
                    if (bytes != null) out.write(bytes) else zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
        Files.move(temporary.toPath(), jar.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    const val MANIFEST_MIXIN_CONFIGS = "MixinConfigs"
}
