package com.iamkaf.multiloader.support

import org.gradle.api.credentials.HttpHeaderCredentials
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification

class MavenMirrorTest extends Specification {
    def "routes third-party repositories through the mirror, including ones added later"() {
        given:
        def project = ProjectBuilder.builder().build()
        def repositories = project.repositories
        repositories.maven { name = 'NeoForge'; url = 'https://maven.neoforged.net/releases/' }

        when:
        MavenMirror.INSTANCE.route(repositories, 'token')
        repositories.maven { name = 'Mojang'; url = 'https://libraries.minecraft.net' }

        then:
        repositories.getByName('NeoForge').url.toString() ==
            'https://minecraft-build-cache.iamkaf.workers.dev/maven/maven.neoforged.net/releases'
        repositories.getByName('Mojang').url.toString() ==
            'https://minecraft-build-cache.iamkaf.workers.dev/maven/libraries.minecraft.net'
        with(repositories.getByName('Mojang').getCredentials(HttpHeaderCredentials)) {
            name == 'Authorization'
            value == 'Bearer token'
        }
    }

    def "routes Maven Central and the plugin portal but leaves Kaf Maven and local repositories alone"() {
        given:
        def project = ProjectBuilder.builder().build()
        def repositories = project.repositories
        repositories.mavenLocal()
        repositories.mavenCentral()
        repositories.gradlePluginPortal()
        repositories.maven { name = 'Kaf Maven'; url = 'https://maven.kaf.sh' }
        def local = repositories.getByName('MavenLocal').url.toString()

        when:
        MavenMirror.INSTANCE.route(repositories, 'token')

        then:
        repositories.collect { it.url.toString() } == [
            local,
            'https://minecraft-build-cache.iamkaf.workers.dev/maven/repo.maven.apache.org/maven2',
            'https://minecraft-build-cache.iamkaf.workers.dev/maven/plugins.gradle.org/m2',
            'https://maven.kaf.sh',
        ]
    }

    def "routes Forge projects whose ForgeGradle hands their repositories to Mavenizer"() {
        given:
        def root = ProjectBuilder.builder().withName('mod').build()
        def forge = ProjectBuilder.builder().withName('forge').withParent(root).build()
        def project = ProjectBuilder.builder().withName('1.21.1').withParent(forge).build()
        project.buildscript.repositories.maven { name = 'Forge'; url = 'https://maven.minecraftforge.net' }
        project.repositories.maven { name = 'Forge'; url = 'https://maven.minecraftforge.net' }

        when:
        MavenMirror.INSTANCE.routeProject(project, 'token')

        then:
        project.buildscript.repositories.getByName('Forge').url.toString() ==
            'https://minecraft-build-cache.iamkaf.workers.dev/maven/maven.minecraftforge.net'
        project.repositories.getByName('Forge').url.toString() ==
            'https://minecraft-build-cache.iamkaf.workers.dev/maven/maven.minecraftforge.net'
    }
}
