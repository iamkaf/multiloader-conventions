package com.iamkaf.multiloader.settings

import org.gradle.testkit.runner.GradleRunner
import spock.lang.Specification
import spock.lang.TempDir

class MultiloaderSettingsPluginFunctionalTest extends Specification {

    @TempDir
    File testProjectDir

    def setup() {
        new File(testProjectDir, 'settings.gradle.kts').text = '''
plugins {
    id("com.iamkaf.multiloader.settings")
}
'''.stripIndent()

        new File(testProjectDir, 'build.gradle.kts').text = '''
tasks.register("printProjectPaths") {
    doLast {
        println(rootProject.allprojects.map { it.path }.sorted().joinToString("\\n"))
    }
}
'''.stripIndent()

        new File(testProjectDir, 'gradle.properties').text = '''
project.plugins=3.0-SNAPSHOT
mod.name=Settings Test
'''.stripIndent()

        ['common', 'fabric', 'forge', 'neoforge'].each { branch ->
            def dir = new File(testProjectDir, branch)
            dir.mkdirs()
            new File(dir, 'build.gradle.kts').text = ''
        }

        writeVersion('26.1.2', 'fabric,neoforge')
        writeVersion('26.2', 'fabric,forge,neoforge')
    }

    def "no target properties includes the full Stonecutter graph"() {
        when:
        def result = runner('printProjectPaths').build()
        def paths = projectPaths(result.output)

        then:
        paths.containsAll([
            ':common:26.1.2',
            ':common:26.2',
            ':fabric:26.1.2',
            ':fabric:26.2',
            ':forge:26.2',
            ':neoforge:26.1.2',
            ':neoforge:26.2',
        ])
    }

    def "target versions and loaders limit included Stonecutter projects"() {
        when:
        def result = runner(
            'printProjectPaths',
            '-Pmultiloader.target.versions=26.2',
            '-Pmultiloader.target.loaders=forge',
        ).build()
        def paths = projectPaths(result.output)

        then:
        paths.contains(':common:26.2')
        paths.contains(':forge:26.2')
        !paths.contains(':fabric:26.2')
        !paths.contains(':neoforge:26.2')
        !paths.contains(':common:26.1.2')
        !paths.contains(':neoforge:26.1.2')
    }

    def "settings integrations can infer a target before applying the plugin"() {
        given:
        new File(testProjectDir, 'settings.gradle.kts').text = '''
plugins {
    id("com.iamkaf.multiloader.settings") apply false
}

extensions.extraProperties.set("multiloader.target.versions", "26.2")
extensions.extraProperties.set("multiloader.target.loaders", "fabric")
pluginManager.apply("com.iamkaf.multiloader.settings")
'''.stripIndent()

        when:
        def result = runner('printProjectPaths').build()
        def paths = projectPaths(result.output)

        then:
        paths.contains(':common:26.2')
        paths.contains(':fabric:26.2')
        !paths.contains(':forge:26.2')
        !paths.contains(':neoforge:26.2')
        !paths.contains(':common:26.1.2')
    }

    def "loader filter ignores loaders unavailable for the selected version"() {
        when:
        def result = runner(
            'printProjectPaths',
            '-Pmultiloader.target.versions=26.1.2',
            '-Pmultiloader.target.loaders=forge',
        ).build()
        def paths = projectPaths(result.output)

        then:
        paths.contains(':common:26.1.2')
        !paths.any { it.startsWith(':forge:') }
        !paths.any { it.startsWith(':fabric:') }
        !paths.any { it.startsWith(':neoforge:') }
    }

    def "unknown target versions fail in settings"() {
        when:
        def result = runner('projects', '-Pmultiloader.target.versions=26.3').buildAndFail()

        then:
        result.output.contains('Unknown multiloader.target.versions: 26.3')
    }

    def "unknown target loaders fail in settings"() {
        when:
        def result = runner('projects', '-Pmultiloader.target.loaders=quilt').buildAndFail()

        then:
        result.output.contains('Unknown multiloader.target.loaders: quilt')
    }

    def "legacy Kikugie plugin repository is removed after settings plugin applies"() {
        given:
        new File(testProjectDir, 'settings.gradle.kts').text = '''
import org.gradle.api.artifacts.repositories.MavenArtifactRepository

pluginManagement {
    repositories {
        maven("https://maven.kikugie.dev/snapshots") {
            name = "KikuGie Snapshots"
        }
    }
}

plugins {
    id("com.iamkaf.multiloader.settings")
}

gradle.rootProject {
    tasks.register("printPluginRepositoryUrls") {
        doLast {
            println(pluginManagement.repositories
                .filterIsInstance<MavenArtifactRepository>()
                .joinToString("\\n") { it.url.toString() })
        }
    }
}
'''.stripIndent()

        when:
        def result = runner('printPluginRepositoryUrls').build()

        then:
        !result.output.contains('https://maven.kikugie.dev/snapshots')
        result.output.contains('https://maven.kaf.sh')
    }

    def "Groovy build scripts are rejected for v3 consumers"() {
        given:
        new File(testProjectDir, 'fabric/build.gradle.kts').delete()
        new File(testProjectDir, 'fabric/build.gradle').text = ''

        when:
        def result = runner('projects').buildAndFail()

        then:
        result.output.contains('Multiloader Conventions 3.0 requires Kotlin DSL build scripts')
        result.output.contains('fabric/build.gradle')
    }

    def "root Groovy build script is rejected for v3 consumers"() {
        given:
        new File(testProjectDir, 'build.gradle').text = ''

        when:
        def result = runner('projects').buildAndFail()

        then:
        result.output.contains('Multiloader Conventions 3.0 requires Kotlin DSL build scripts')
        result.output.contains('build.gradle')
    }

    def "Groovy settings script is rejected for v3 consumers"() {
        given:
        new File(testProjectDir, 'settings.gradle.kts').delete()
        new File(testProjectDir, 'settings.gradle').text = '''
plugins {
    id 'com.iamkaf.multiloader.settings'
}
'''.stripIndent()

        when:
        def result = runner('projects').buildAndFail()

        then:
        result.output.contains('Multiloader Conventions 3.0 requires Kotlin DSL build scripts')
        result.output.contains('settings.gradle')
    }

    def "auxiliary Groovy Gradle scripts are rejected for v3 consumers"() {
        given:
        def script = new File(testProjectDir, 'gradle/legacy-loader-glue.gradle')
        script.parentFile.mkdirs()
        script.text = ''

        when:
        def result = runner('projects').buildAndFail()

        then:
        result.output.contains('Multiloader Conventions 3.0 requires Kotlin DSL build scripts')
        result.output.contains('gradle/legacy-loader-glue.gradle')
    }

    def "a flat server plugin loads one catalog per listed Minecraft line"() {
        given:
        new File(testProjectDir, 'versions').deleteDir()
        new File(testProjectDir, 'gradle.properties') << '''
project.minecraft=26.2
plugin.minecraft-versions=26.2, 26.3
'''.stripIndent()
        new File(testProjectDir, 'build.gradle.kts') << '''
tasks.register("printCatalogs") {
    val names = project.extensions.getByType<VersionCatalogsExtension>().catalogNames.sorted()
    doLast { println("CATALOGS " + names.joinToString()) }
}
'''.stripIndent()

        when:
        def result = runner('printCatalogs').build()

        then:
        result.output.contains('CATALOGS libs, libsMc263')
    }

    def "the TeaKit plugin version comes from the TeaKit wrapper pin"() {
        given:
        new File(testProjectDir, 'teakitw').text = '''#!/usr/bin/env sh
TEAKIT_RUNNER_PINNED_VERSION="9.8.7"
'''.stripIndent()
        new File(testProjectDir, 'build.gradle.kts').text = '''
plugins {
    id("com.iamkaf.teakit")
}
'''.stripIndent()

        when:
        // Offline resolution fails, and the failure names the version the settings plugin requested.
        def result = runner('help', '--offline').buildAndFail()

        then:
        result.output.contains("id: 'com.iamkaf.teakit', version: '9.8.7'")
    }

    def "catalog overrides replace a Stonecutter line's versions and the aliases that use them"() {
        given:
        printCatalogVersions()

        when:
        def result = runner('printCatalogVersions', '-PcatalogOverrides=26.2:forge=26.2-99.0.0,neoforge=26.2.0.999').build()

        then:
        result.output.contains('libsMc262 forge=26.2-99.0.0')
        result.output.contains('libsMc262 neoforge=26.2.0.999')
        result.output.contains('libsMc262 library forge=26.2-99.0.0')
    }

    def "catalog overrides leave other lines and other versions unchanged"() {
        given:
        printCatalogVersions()

        when:
        def pinned = catalogLines(runner('printCatalogVersions').build().output)
        def overridden = catalogLines(runner('printCatalogVersions', '-PcatalogOverrides=26.2:forge=26.2-99.0.0').build().output)

        then:
        pinned.any { it.startsWith('libsMc2612 forge=') }
        overridden.findAll { it.startsWith('libsMc2612 ') } == pinned.findAll { it.startsWith('libsMc2612 ') }
        overridden.contains(pinned.find { it.startsWith('libsMc262 fabric-loader=') })
        overridden.contains('libsMc262 forge=26.2-99.0.0')
        !pinned.contains('libsMc262 forge=26.2-99.0.0')
    }

    def "catalog overrides apply to the flat libs catalog through a system property"() {
        given:
        new File(testProjectDir, 'versions').deleteDir()
        new File(testProjectDir, 'gradle.properties') << 'project.minecraft=26.2\n'
        printCatalogVersions()

        when:
        def result = runner('printCatalogVersions', '-Dorg.gradle.project.catalogOverrides=26.2:forge=26.2-99.0.0').build()

        then:
        result.output.contains('libs forge=26.2-99.0.0')
    }

    def "a malformed catalog override fails in settings"() {
        when:
        def result = runner('projects', '-PcatalogOverrides=26.2:forge').buildAndFail()

        then:
        result.output.contains("Invalid catalogOverrides '26.2:forge'")
    }

    private void writeVersion(String version, String loaders) {
        def file = new File(testProjectDir, "versions/${version}/gradle.properties")
        file.parentFile.mkdirs()
        file.text = """
project.minecraft=${version}
project.version=9.9.9+${version}
project.java=25
project.enabled-loaders=${loaders}
""".stripIndent()
    }

    private void printCatalogVersions() {
        new File(testProjectDir, 'build.gradle.kts') << '''
tasks.register("printCatalogVersions") {
    val catalogs = project.extensions.getByType<VersionCatalogsExtension>()
    val lines = catalogs.catalogNames.sorted().flatMap { name ->
        val catalog = catalogs.named(name)
        listOf("forge", "neoforge", "fabric-loader").map { "$name $it=${catalog.findVersion(it).get().requiredVersion}" } +
            "$name library forge=${catalog.findLibrary("forge").get().get().version}"
    }
    doLast { lines.forEach { println("CATALOG $it") } }
}
'''.stripIndent()
    }

    private static List<String> catalogLines(String output) {
        output.readLines()
            .findAll { it.startsWith('CATALOG ') }
            .collect { it.substring('CATALOG '.length()) }
    }

    private GradleRunner runner(String... args) {
        GradleRunner.create()
            .withProjectDir(testProjectDir)
            .withPluginClasspath()
            .withArguments((args as List<String>) + ['--stacktrace'])
    }

    private static Set<String> projectPaths(String output) {
        output.readLines()
            .findAll { it.startsWith(':') }
            .toSet()
    }
}
