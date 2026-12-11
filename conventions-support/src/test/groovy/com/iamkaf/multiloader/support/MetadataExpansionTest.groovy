package com.iamkaf.multiloader.support

import org.gradle.api.artifacts.VersionCatalog
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification
import spock.lang.TempDir

import java.lang.reflect.Proxy
import java.util.Optional

class MetadataExpansionTest extends Specification {

    def "NeoForge icons retain legacy metadata before 26.3"() {
        expect:
        MetadataExpansion.INSTANCE.neoForgeIconKey(version) == key

        where:
        version  | key
        '1.21.1' | 'logoFile'
        '26.2'   | 'logoFile'
        '26.3'   | 'iconFile'
        '26.4'   | 'iconFile'
    }

    def "Forge dependency floors use the version Forge reports at runtime"() {
        expect:
        MetadataExpansion.INSTANCE.forgeModVersion(minecraft, artifact) == version

        where:
        minecraft | artifact          | version
        '26.4'    | '26.4-67.0.2'     | '67.0.2'
        '1.17.1'  | '1.17.1-37.1.1'   | '37.1.1'
        '1.20.1'  | '47.4.16'         | '47.4.16'
        '26.4'    | null              | null
    }

    def "Forge and NeoForge get a capped Maven range from a Fabric-style floor"() {
        expect:
        MetadataExpansion.INSTANCE.mavenMinecraftRange(configured) == range

        where:
        configured       | range
        '>=26.3'         | '[26.3, 27)'
        '>=1.21.1'       | '[1.21.1, 1.22)'
        '[1.21, 1.21.1]' | '[1.21, 1.21.1]'
        null             | null
    }

    def "Forge and NeoForge reject a Minecraft range they would read as any version"() {
        when:
        MetadataExpansion.INSTANCE.mavenMinecraftRange('26.3')

        then:
        thrown(IllegalArgumentException)
    }

    @TempDir
    File testProjectDir

    def "loader resource expansion uses loader compatibility for common mixin configs"() {
        given:
        def root = ProjectBuilder.builder()
            .withName('root')
            .withProjectDir(testProjectDir)
            .build()
        def forge = ProjectBuilder.builder()
            .withName('forge')
            .withParent(root)
            .withProjectDir(new File(testProjectDir, 'forge'))
            .build()
        def project = ProjectBuilder.builder()
            .withName('1.20.6')
            .withParent(forge)
            .withProjectDir(new File(testProjectDir, 'forge/versions/1.20.6'))
            .build()
        new File(testProjectDir, 'versions/1.20.6').mkdirs()
        root.extensions.extraProperties.set('project.group', 'com.example')
        root.extensions.extraProperties.set('project.version', '1.0.0+1.20.6')
        root.extensions.extraProperties.set('mod.id', 'examplemod')
        root.extensions.extraProperties.set('mod.name', 'Example Mod')

        when:
        def expanded = MetadataExpansion.INSTANCE.stonecutter(
            MultiloaderProjectContext.of(project),
            '1.20.6',
            'forge',
            emptyCatalog(),
        )

        then:
        expanded.mixin_compat_common == 'JAVA_17'
        expanded.mixin_compat_forge == 'JAVA_17'
        expanded.mixin_compat_fabric == 'JAVA_21'
    }

    def "published Fabric loader minimum can differ from the build loader"() {
        given:
        def root = ProjectBuilder.builder()
            .withName('root')
            .withProjectDir(testProjectDir)
            .build()
        def fabric = ProjectBuilder.builder()
            .withName('fabric')
            .withParent(root)
            .withProjectDir(new File(testProjectDir, 'fabric'))
            .build()
        def project = ProjectBuilder.builder()
            .withName('1.21.1')
            .withParent(fabric)
            .withProjectDir(new File(testProjectDir, 'fabric/versions/1.21.1'))
            .build()
        new File(testProjectDir, 'versions/1.21.1').mkdirs()
        root.extensions.extraProperties.set('project.group', 'com.example')
        root.extensions.extraProperties.set('project.version', '1.0.0+1.21.1')
        root.extensions.extraProperties.set('mod.id', 'examplemod')
        root.extensions.extraProperties.set('mod.name', 'Example Mod')
        root.extensions.extraProperties.set('mod.fabric-loader-min', '0.18.4')

        when:
        def expanded = MetadataExpansion.INSTANCE.stonecutter(
            MultiloaderProjectContext.of(project),
            '1.21.1',
            'fabric',
            emptyCatalog(),
        )

        then:
        expanded.fabric_loader_version == '0.18.4'
    }

    def "Fabric metadata preserves a configured prerelease Minecraft floor"() {
        given:
        def root = ProjectBuilder.builder()
            .withName('root')
            .withProjectDir(testProjectDir)
            .build()
        def fabric = ProjectBuilder.builder()
            .withName('fabric')
            .withParent(root)
            .withProjectDir(new File(testProjectDir, 'fabric'))
            .build()
        def project = ProjectBuilder.builder()
            .withName('26.3')
            .withParent(fabric)
            .withProjectDir(new File(testProjectDir, 'fabric/versions/26.3'))
            .build()
        def versionDirectory = new File(testProjectDir, 'versions/26.3')
        versionDirectory.mkdirs()
        new File(versionDirectory, 'gradle.properties').text = 'mod.minecraft-range=>=26.3-pre.1\n'
        root.extensions.extraProperties.set('project.group', 'com.example')
        root.extensions.extraProperties.set('project.version', '1.0.0+26.3')
        root.extensions.extraProperties.set('project.java', '25')
        root.extensions.extraProperties.set('mod.id', 'examplemod')
        root.extensions.extraProperties.set('mod.name', 'Example Mod')
        root.extensions.extraProperties.set('mod.minecraft-range', '>=26.3-pre.1')
        ['common', 'fabric', 'forge', 'neoforge'].each {
            root.extensions.extraProperties.set("mixin.compat.$it", 'JAVA_25')
        }

        when:
        def expanded = MetadataExpansion.INSTANCE.stonecutter(
            MultiloaderProjectContext.of(project),
            '26.3',
            'fabric',
            emptyCatalog(),
        )

        then:
        expanded.minecraft_version_range == '>=26.3-pre.1'
    }

    def "unset credits expand to an empty string instead of null"() {
        given:
        def root = ProjectBuilder.builder()
            .withName('root')
            .withProjectDir(testProjectDir)
            .build()
        def neoforge = ProjectBuilder.builder()
            .withName('neoforge')
            .withParent(root)
            .withProjectDir(new File(testProjectDir, 'neoforge'))
            .build()
        def project = ProjectBuilder.builder()
            .withName('26.3')
            .withParent(neoforge)
            .withProjectDir(new File(testProjectDir, 'neoforge/versions/26.3'))
            .build()
        new File(testProjectDir, 'versions/26.3').mkdirs()
        root.extensions.extraProperties.set('project.group', 'com.example')
        root.extensions.extraProperties.set('project.version', '1.0.0+26.3')
        root.extensions.extraProperties.set('project.java', '25')
        root.extensions.extraProperties.set('mod.id', 'examplemod')
        root.extensions.extraProperties.set('mod.name', 'Example Mod')
        root.extensions.extraProperties.set('mod.credits', '')
        ['common', 'fabric', 'forge', 'neoforge'].each {
            root.extensions.extraProperties.set("mixin.compat.$it", 'JAVA_25')
        }

        when:
        def expanded = MetadataExpansion.INSTANCE.stonecutter(
            MultiloaderProjectContext.of(project),
            '26.3',
            'neoforge',
            emptyCatalog(),
        )

        then:
        expanded.credits == ''
    }

    private static VersionCatalog emptyCatalog() {
        Proxy.newProxyInstance(
            VersionCatalog.classLoader,
            [VersionCatalog] as Class[],
            { proxy, method, args ->
                if (method.name == 'findVersion' || method.name == 'findLibrary' || method.name == 'findBundle') {
                    return Optional.empty()
                }
                if (method.name == 'getLibraryAliases' || method.name == 'getBundleAliases' || method.name == 'getVersionAliases') {
                    return []
                }
                if (method.name == 'toString') {
                    return 'emptyCatalog'
                }
                throw new UnsupportedOperationException(method.name)
            },
        ) as VersionCatalog
    }
}
