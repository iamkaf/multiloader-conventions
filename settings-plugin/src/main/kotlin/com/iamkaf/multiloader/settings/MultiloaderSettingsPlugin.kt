package com.iamkaf.multiloader.settings

import com.iamkaf.multiloader.support.BuildToolsVersions
import com.iamkaf.multiloader.support.ConsumerDslPolicy
import com.iamkaf.multiloader.support.GroovyGradleDsl
import com.iamkaf.multiloader.support.MavenMirror
import com.iamkaf.multiloader.support.MultiloaderTargetScope
import com.iamkaf.multiloader.support.VersionPolicy
import com.iamkaf.multiloader.support.adapters.AmberToolchain
import org.gradle.api.Plugin
import org.gradle.api.initialization.Settings
import java.io.File
import java.util.Properties

class MultiloaderSettingsPlugin : Plugin<Settings> {
    override fun apply(settings: Settings) {
        ConsumerDslPolicy.requireKotlinDsl(settings)
        configurePluginRepositories(settings)
        // After the repository policy, which matches plugin repositories by their upstream URL.
        MavenMirror.routeBuild(settings)
        configureConventionPluginVersions(settings)
        applySettingsPlugins(settings)

        val versionDirs = versionDirectories(settings)
        if (versionDirs.isNotEmpty()) {
            val enabledLoadersByVersion = enabledLoadersByVersion(settings, versionDirs)
            val targetScope = MultiloaderTargetScope.fromSettings(settings, enabledLoadersByVersion)
            val includedVersionDirs = versionDirs.filter { targetScope.includesVersion(it.name) }

            configureStonecutterDependencyResolution(settings, includedVersionDirs)
            configureStonecutterRootName(settings, includedVersionDirs)
            configureStonecutterProjects(settings, includedVersionDirs, targetScope)
            return
        }

        configureFlatDependencyResolution(settings)
        configureFlatRootName(settings)
        includeFlatProjects(settings)
    }

    private fun configurePluginRepositories(settings: Settings) =
        SettingsRepositoryPolicy.configurePluginRepositories(settings)

    private fun configureConventionPluginVersions(settings: Settings) {
        val conventionsVersion = settings.providers.gradleProperty("project.plugins").orNull
        val plugins = settings.pluginManagement.plugins

        plugins.id("org.gradle.toolchains.foojay-resolver-convention")
            .version(BuildToolsVersions.required("foojayResolverConventionPlugin"))
        plugins.id("dev.kikugie.stonecutter")
            .version(BuildToolsVersions.required("stonecutterPlugin"))
        plugins.id(AmberToolchain.LOOM)
            .version(BuildToolsVersions.required("amberLoom"))
        plugins.id(AmberToolchain.LOOM_REMAP)
            .version(BuildToolsVersions.required("amberLoom"))
        plugins.id("net.neoforged.moddev")
            .version(BuildToolsVersions.required("neoforgeModDevPlugin"))
        plugins.id("net.neoforged.moddev.legacyforge")
            .version(BuildToolsVersions.required("neoforgeLegacyForgePlugin"))
        plugins.id("net.minecraftforge.gradle")
            .version(BuildToolsVersions.required("forgeGradlePlugin"))
        // The TeaKit plugin runs the same runner as ./teakitw, so the wrapper pin is the only TeaKit runner version.
        teakitWrapperVersion(settings.settingsDir)?.let { plugins.id("com.iamkaf.teakit").version(it) }

        if (!conventionsVersion.isNullOrBlank()) {
            listOf(
                "com.iamkaf.multiloader.core",
                "com.iamkaf.multiloader.common",
                "com.iamkaf.multiloader.fabric",
                "com.iamkaf.multiloader.forge",
                "com.iamkaf.multiloader.neoforge",
                "com.iamkaf.multiloader.paper",
                "com.iamkaf.multiloader.publishing",
                "com.iamkaf.multiloader.translations",
                "com.iamkaf.multiloader.root",
            ).forEach { id ->
                plugins.id(id).version(conventionsVersion)
            }
        }
    }

    private fun teakitWrapperVersion(rootDir: File): String? {
        val wrapper = File(rootDir, "teakitw")
        if (!wrapper.isFile) return null
        return TEAKIT_WRAPPER_PIN.find(wrapper.readText())?.groupValues?.get(1)
            ?: throw IllegalStateException("teakitw has no TEAKIT_RUNNER_PINNED_VERSION")
    }

    private fun applySettingsPlugins(settings: Settings) {
        settings.pluginManager.apply("org.gradle.toolchains.foojay-resolver-convention")
        settings.pluginManager.apply("dev.kikugie.stonecutter")
    }

    private fun configureFlatDependencyResolution(settings: Settings) {
        SettingsRepositoryPolicy.configureDependencyRepositories(settings)

        val mcVersion = settings.providers.gradleProperty("project.minecraft").orNull ?: return
        val catalogCoordinate = settings.providers.gradleProperty("project.catalog-coordinate")
            .orElse(VersionPolicy.catalogCoordinate(mcVersion))
            .get()

        // A server plugin ships one jar for several Minecraft lines. Each line's catalog pins its server build.
        val pluginCatalogs = pluginMinecraftVersions(settings).filter { it != mcVersion }.map { version ->
            CatalogImport(VersionPolicy.catalogName(version), version, VersionPolicy.catalogCoordinate(version))
        }
        importCatalogs(settings, listOf(CatalogImport("libs", mcVersion, catalogCoordinate)) + pluginCatalogs)
    }

    private fun importCatalogs(settings: Settings, catalogs: List<CatalogImport>) {
        val overrides = settings.providers.gradleProperty(CatalogOverrides.PROPERTY).orNull
            ?.takeIf(String::isNotBlank)
            ?.let { CatalogOverrides.parse(it, catalogs.map(CatalogImport::minecraft)) }

        catalogs.forEach { catalog ->
            settings.dependencyResolutionManagement.versionCatalogs.create(catalog.name) {
                from(catalog.coordinate)
                // Declared after from(), these replace the imported versions, and every alias that refers to them.
                if (overrides != null && overrides.minecraft == catalog.minecraft) {
                    overrides.versions.forEach { (alias, value) -> version(alias, value) }
                }
            }
        }
    }

    private data class CatalogImport(val name: String, val minecraft: String, val coordinate: String)

    private fun pluginMinecraftVersions(settings: Settings): List<String> =
        settings.providers.gradleProperty("plugin.minecraft-versions").orNull
            ?.split(",")
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty()

    private fun configureStonecutterDependencyResolution(settings: Settings, versionDirs: List<File>) {
        SettingsRepositoryPolicy.configureDependencyRepositories(settings)

        importCatalogs(
            settings,
            versionDirs.map { dir ->
                CatalogImport(
                    VersionPolicy.catalogName(dir.name),
                    dir.name,
                    catalogCoordinate(versionMetadata(settings, dir), dir.name),
                )
            },
        )
    }

    private fun configureFlatRootName(settings: Settings) {
        val modName = settings.providers.gradleProperty("mod.name").orNull
        if (!modName.isNullOrBlank()) {
            settings.rootProject.name = modName
        }
    }

    private fun configureStonecutterRootName(settings: Settings, versionDirs: List<File>) {
        val modName = settings.providers.gradleProperty("mod.name").orNull
        if (!modName.isNullOrBlank()) {
            settings.rootProject.name = modName
            return
        }

        val firstVersionProps = versionMetadata(settings, versionDirs.first())
        settings.rootProject.name = firstVersionProps.getProperty("mod.name", "Template")
    }

    private fun includeFlatProjects(settings: Settings) {
        maybeInclude(settings, "common")
        parseEnabledLoaders(settings).forEach { loader ->
            maybeInclude(settings, loader)
        }
    }

    private fun configureStonecutterProjects(
        settings: Settings,
        versionDirs: List<File>,
        targetScope: MultiloaderTargetScope,
    ) {
        val versionsWithLoaders = linkedMapOf<String, List<String>>()
        versionDirs.forEach { dir ->
            val props = versionMetadata(settings, dir)
            val loaders = parseEnabledLoaders(props)
            if (loaders.isEmpty()) {
                throw IllegalStateException("No enabled loaders configured for ${dir.name}")
            }
            versionsWithLoaders[dir.name] = targetScope.loadersFor(dir.name)
        }

        val uniqueVersions = versionsWithLoaders.keys.toList()
        val fabricVersions = versionsWithLoaders.filterValues { "fabric" in it }.keys.toTypedArray()
        val forgeVersions = versionsWithLoaders.filterValues { "forge" in it }.keys.toTypedArray()
        val neoForgeVersions = versionsWithLoaders.filterValues { "neoforge" in it }.keys.toTypedArray()
        val allVersions = uniqueVersions.toTypedArray()

        val stonecutter = settings.extensions.getByName("stonecutter")
        GroovyGradleDsl.invoke(
            stonecutter,
            "create",
            settings.rootProject,
            GroovyGradleDsl.closure { tree ->
                GroovyGradleDsl.invoke(tree, "versions", *allVersions)
                configureBranch(tree, "common", allVersions)
                configureBranch(tree, "fabric", fabricVersions)
                configureBranch(tree, "forge", forgeVersions)
                configureBranch(tree, "neoforge", neoForgeVersions)
            },
        )
    }

    private fun configureBranch(tree: Any, name: String, versions: Array<String>) {
        if (versions.isEmpty()) return
        GroovyGradleDsl.invoke(
            tree,
            "branch",
            name,
            GroovyGradleDsl.closure { branch ->
                GroovyGradleDsl.invoke(branch, "versions", *versions)
            },
        )
    }

    private fun parseEnabledLoaders(settings: Settings): List<String> =
        SettingsVersionMatrix.parseEnabledLoaders(settings)

    private fun enabledLoadersByVersion(settings: Settings, versionDirs: List<File>): Map<String, List<String>> =
        SettingsVersionMatrix.enabledLoadersByVersion(versionDirs)

    private fun parseEnabledLoaders(props: Properties): List<String> =
        SettingsVersionMatrix.parseEnabledLoaders(props)

    private fun maybeInclude(settings: Settings, projectName: String) {
        val projectDir = File(settings.settingsDir, projectName)
        if (!projectDir.isDirectory) return

        val buildFile = File(projectDir, "build.gradle.kts")
        if (!buildFile.isFile) return

        settings.include(projectName)
    }

    private fun versionDirectories(settings: Settings): List<File> {
        return SettingsVersionMatrix.versionDirectories(settings)
    }

    private fun versionMetadata(settings: Settings, versionDir: File): Properties {
        return SettingsVersionMatrix.versionMetadata(versionDir)
    }

    private fun catalogCoordinate(props: Properties, mcVersion: String): String =
        SettingsVersionMatrix.catalogCoordinate(props, mcVersion)

    private companion object {
        val TEAKIT_WRAPPER_PIN = Regex("""^TEAKIT_RUNNER_PINNED_VERSION="([^"]+)"""", RegexOption.MULTILINE)
    }
}
