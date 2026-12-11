package com.iamkaf.multiloader.support

import com.iamkaf.multiloader.support.flat.FlatProjectAccess
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog

object MetadataExpansion {
    fun stonecutter(
        context: MultiloaderProjectContext,
        minecraftVersion: String,
        loader: String,
        catalog: VersionCatalog,
    ): Map<String, Any?> {
        val configuredRange = context.optionalProperty("mod.minecraft-range")
        val minecraftVersionRange = if (loader == LoaderId.FABRIC.id) {
            fabricMinecraftDependency(minecraftVersion, configuredRange)
        } else {
            mavenMinecraftRange(configuredRange)
        }

        return linkedMapOf(
            "version" to context.requiredProperty("project.version"),
            "group" to context.requiredProperty("project.group"),
            "minecraft_version" to minecraftVersion,
            "minecraft_version_range" to minecraftVersionRange,
            "fabric_version_range" to context.optionalProperty("mod.fabric-range"),
            "fabric_version" to context.versionOrNull(catalog, "fabric-api"),
            "fabric_loader_version" to fabricLoaderVersion(
                minecraftVersion,
                context.versionOrNull(catalog, "fabric-loader"),
                context.optionalProperty("mod.fabric-loader-min"),
            ),
            "mod_menu_version" to context.versionOrNull(catalog, "modmenu"),
            "mod_name" to context.requiredProperty("mod.name"),
            "mod_author" to context.optionalProperty("mod.authors"),
            "mod_id" to context.requiredProperty("mod.id"),
            "license" to context.optionalProperty("mod.license"),
            "description" to context.optionalProperty("mod.description"),
            "neoforge_version" to context.versionOrNull(catalog, "neoforge"),
            "neoforge_icon_key" to neoForgeIconKey(minecraftVersion),
            "neoforge_loader_version_range" to context.optionalProperty("mod.neoforge-loader-range"),
            "forge_version" to forgeModVersion(minecraftVersion, context.versionOrNull(catalog, "forge")),
            "forge_loader_version_range" to context.optionalProperty("mod.forge-loader-range"),
            "amber_version" to context.versionOrNull(catalog, "amber"),
            "amber_version_range" to belowNextMajor(loader, context.versionOrNull(catalog, "amber")),
            "konfig_version" to context.versionOrNull(catalog, "konfig"),
            "parchment_minecraft" to context.versionOrNull(catalog, "parchment-minecraft"),
            "parchment_version" to context.versionOrNull(catalog, "parchment"),
            // Templates print a missing value as "null"; an unset credits line stays empty instead.
            "credits" to (context.optionalProperty("mod.credits") ?: ""),
            "java_version" to context.requiredProperty("project.java"),
            "mixin_compat_common" to commonMixinCompatibilityFor(loader, context),
            "mixin_compat_fabric" to context.requiredProperty("mixin.compat.fabric"),
            "mixin_compat_forge" to context.requiredProperty("mixin.compat.forge"),
            "mixin_compat_neoforge" to context.requiredProperty("mixin.compat.neoforge"),
            "pack_format" to VersionPolicy.resourcePackFormat(minecraftVersion),
            "pack_minmax" to VersionPolicy.resourcePackMinMaxSnippet(minecraftVersion),
            "pack_description" to "${context.requiredProperty("mod.name")} resources",
        )
    }

    fun flat(project: Project): Map<String, Any?> =
        linkedMapOf(
            "version" to project.version.toString(),
            "group" to project.group.toString(),
            "minecraft_version" to FlatProjectAccess.versionAlias(project, "minecraft"),
            "minecraft_version_range" to FlatProjectAccess.requiredProperty(project, "mod.minecraft-range"),
            "fabric_version_range" to FlatProjectAccess.optionalProperty(project, "mod.fabric-range"),
            "fabric_version" to FlatProjectAccess.optionalVersionAlias(project, "fabric-api"),
            "fabric_loader_version" to fabricLoaderVersion(
                FlatProjectAccess.versionAlias(project, "minecraft"),
                FlatProjectAccess.optionalVersionAlias(project, "fabric-loader"),
                FlatProjectAccess.optionalProperty(project, "mod.fabric-loader-min"),
            ),
            "mod_menu_version" to FlatProjectAccess.optionalVersionAlias(project, "modmenu"),
            "mod_name" to FlatProjectAccess.requiredProperty(project, "mod.name"),
            "mod_author" to FlatProjectAccess.optionalProperty(project, "mod.authors"),
            "mod_id" to FlatProjectAccess.requiredProperty(project, "mod.id"),
            "license" to FlatProjectAccess.optionalProperty(project, "mod.license"),
            "description" to FlatProjectAccess.optionalProperty(project, "mod.description"),
            "neoforge_version" to FlatProjectAccess.optionalVersionAlias(project, "neoforge"),
            "neoforge_loader_version_range" to FlatProjectAccess.optionalProperty(project, "mod.neoforge-loader-range"),
            "forge_version" to forgeModVersion(
                FlatProjectAccess.versionAlias(project, "minecraft"),
                FlatProjectAccess.optionalVersionAlias(project, "forge"),
            ),
            "forge_loader_version_range" to FlatProjectAccess.optionalProperty(project, "mod.forge-loader-range"),
            "amber_version" to FlatProjectAccess.optionalVersionAlias(project, "amber"),
            "konfig_version" to FlatProjectAccess.optionalVersionAlias(project, "konfig"),
            "parchment_minecraft" to FlatProjectAccess.optionalVersionAlias(project, "parchment-minecraft"),
            "parchment_version" to FlatProjectAccess.optionalVersionAlias(project, "parchment"),
            "credits" to (FlatProjectAccess.optionalProperty(project, "mod.credits") ?: ""),
            "java_version" to FlatProjectAccess.requiredProperty(project, "project.java"),
            "pack_format" to VersionPolicy.resourcePackFormat(FlatProjectAccess.versionAlias(project, "minecraft")),
            "pack_minmax" to VersionPolicy.resourcePackMinMaxSnippet(FlatProjectAccess.versionAlias(project, "minecraft")),
            "pack_description" to "${FlatProjectAccess.requiredProperty(project, "mod.name")} resources",
        )

    /**
     * Forge reports its own mod version without the Minecraft prefix (67.0.2, not 26.4-67.0.2). A range floored at
     * the artifact version compares 67 against 26 and admits every Forge build, so drop the prefix.
     */
    fun forgeModVersion(minecraftVersion: String, artifactVersion: String?): String? =
        artifactVersion?.removePrefix("$minecraftVersion-")

    fun neoForgeIconKey(minecraftVersion: String): String =
        if (VersionPolicy.isMinecraftVersionAtLeast(minecraftVersion, "26.3")) "iconFile" else "logoFile"

    fun jsonSafe(expandProperties: Map<String, Any?>): Map<String, Any?> =
        expandProperties.mapValues { (_, value) ->
            if (value is String) value.replace("\n", "\\n") else value
        }

    private fun fabricMinecraftDependency(minecraftVersion: String?, configuredRange: String?): String? =
        if (
            minecraftVersion == null ||
            minecraftVersion.contains("-rc-") ||
            configuredRange?.contains("-pre.") == true
        ) configuredRange else minecraftVersion

    /**
     * Forge and NeoForge read Maven ranges, where a bare spec such as `>=26.3` is a soft requirement that accepts
     * every version. A Fabric-style `>=` floor becomes a range capped at the next Minecraft line.
     */
    fun mavenMinecraftRange(configuredRange: String?): String? {
        if (configuredRange == null || configuredRange.startsWith("[") || configuredRange.startsWith("(")) {
            return configuredRange
        }
        val floor = configuredRange.removePrefix(">=").trim()
        require(configuredRange.startsWith(">=") && floor.isNotEmpty()) {
            "mod.minecraft-range '$configuredRange' must be a Maven range such as [1.21.1, 1.22) or a floor such as >=1.21.1"
        }
        return "[$floor, ${VersionPolicy.nextMinecraftUpperBound(floor)})"
    }

    /**
     * A dependency range from [version] up to, not including, its next major, the first release allowed to break
     * its API. Lines that never get another release keep loading until then and refuse the next major.
     */
    fun belowNextMajor(loader: String, version: String?): String? {
        if (version == null) return null
        val major = requireNotNull(version.substringBefore('.').toIntOrNull()) {
            "'$version' must start with a numeric major version"
        }
        val ceiling = "${major + 1}.0.0"
        return if (loader == LoaderId.FABRIC.id) ">=$version <$ceiling" else "[$version,$ceiling)"
    }

    private fun fabricLoaderVersion(
        minecraftVersion: String?,
        catalogVersion: String?,
        publishedMinimum: String?,
    ): String? = publishedMinimum ?: if (minecraftVersion == "1.18.2") "0.14.9" else catalogVersion

    private fun commonMixinCompatibilityFor(loader: String, context: MultiloaderProjectContext): String =
        when (loader) {
            LoaderId.FABRIC.id -> context.requiredProperty("mixin.compat.fabric")
            LoaderId.FORGE.id -> context.requiredProperty("mixin.compat.forge")
            LoaderId.NEOFORGE.id -> context.requiredProperty("mixin.compat.neoforge")
            else -> context.requiredProperty("mixin.compat.common")
        }
}
