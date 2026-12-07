import com.iamkaf.multiloader.support.MavenMirror
import com.iamkaf.multiloader.support.RepositoryPolicy
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.attributes.java.TargetJvmVersion

buildscript {
    repositories {
        mavenCentral()
    }
    dependencies {
        classpath("com.iamkaf.multiloader:conventions-support")
    }
}

val catalogs = providers.gradleProperty("catalogs").get().split(" ").filter(String::isNotBlank)

// One project per catalog, from settings.
subprojects {
    // Its attribute rules let a Java 21 build pick a library built for Java 8, as a mod build does.
    apply(plugin = "java-base")

    RepositoryPolicy.configureProjectRepositories(project)
    repositories {
        // Mod builds also get these from the settings plugin and the loader plugins.
        maven("https://maven.fabricmc.net")
        maven("https://maven.minecraftforge.net")
        maven("https://libraries.minecraft.net")
        gradlePluginPortal()
    }
    MavenMirror.token()?.let { MavenMirror.route(repositories, it) }

    // Projects without a build script have no catalogs extension; the catalogs belong to the whole build.
    val libs = rootProject.extensions.getByType<VersionCatalogsExtension>().named("catalog${catalogs.indexOf(name)}")
    val javaVersion = libs.findVersion("java").map { it.requiredVersion.toInt() }.orElse(25)

    val aliases: Map<String, Configuration> = buildMap<String, Dependency> {
        libs.libraryAliases.forEach { alias ->
            put(alias, dependencies.create(libs.findLibrary(alias).get().get()))
        }
        libs.pluginAliases.forEach { alias ->
            val plugin = libs.findPlugin(alias).get().get()
            val marker = "${plugin.pluginId}:${plugin.pluginId}.gradle.plugin:${plugin.version.requiredVersion}"
            put("plugin $alias", dependencies.create(marker))
        }
    }.mapValues { (_, dependency) ->
        configurations.detachedConfiguration(dependency).apply {
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
                attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
                attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
                attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
                attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, javaVersion)
            }
        }
    }

    val catalog = name
    tasks.register("warmBuildCache") {
        description = "Resolves every catalog alias with its transitive dependencies through the build cache."
        doLast {
            if (MavenMirror.token() == null) {
                throw GradleException("Set ${MavenMirror.TOKEN_VARIABLE}; without it nothing reaches the build cache")
            }
            val skipped = mutableListOf<String>()
            val unreachable = mutableListOf<String>()
            aliases.forEach { (alias, configuration) ->
                val view = configuration.incoming.artifactView { lenient(true) }
                view.files.files
                val failures = configuration.incoming.resolutionResult.allDependencies
                    .filterIsInstance<UnresolvedDependencyResult>()
                    .map { it.failure } + view.artifacts.failures
                failures.forEach { failure ->
                    // Aliases that are not plain libraries, such as Minecraft itself, fail to resolve. Only a
                    // repository that could not answer means the cache is missing something.
                    val causes = generateSequence(failure) { it.cause }
                    val network = causes.any {
                        it is java.io.IOException ||
                            it.javaClass.simpleName in setOf("HttpErrorStatusCodeException", "HttpRequestException")
                    }
                    val line = "$alias: ${causes.last().message?.lineSequence()?.first()}"
                    if (network) unreachable += line else skipped += line
                }
            }
            logger.lifecycle("$catalog: resolved ${aliases.size} aliases.")
            skipped.distinct().forEach { logger.lifecycle("$catalog: not a plain library, skipped: $it") }
            if (unreachable.isNotEmpty()) {
                throw GradleException("$catalog: repositories did not answer:\n" + unreachable.distinct().joinToString("\n"))
            }
        }
    }
}
