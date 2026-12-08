package com.iamkaf.multiloader.root

import org.gradle.api.GradleException
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HorizontalJarValidatorTest extends Specification {
    private static final String MOD_ID = 'examplemod'

    @TempDir
    File testDir

    def "stable validation covers metadata mixins entrypoints access assets and common paths"() {
        given:
        def fixture = stableFixture()

        expect:
        validate(fixture.merged, fixture.sources, HorizontalMergeTier.STABLE)
    }

    def "stable validation accepts classfile reserialization at the same binary path"() {
        given:
        def fixture = stableFixture()
        def entries = new LinkedHashMap<String, byte[]>(fixture.mergedEntries)
        entries['com/example/Common.class'] = bytes('forgix-reserialized-common-class')

        expect:
        validate(
            jar('stable-reserialized.jar', entries),
            fixture.sources,
            HorizontalMergeTier.STABLE,
        )
    }

    def "stable validation rejects broken merged jar surfaces"() {
        given:
        def fixture = stableFixture()
        def entries = new LinkedHashMap<String, byte[]>(fixture.mergedEntries)
        mutation(entries)

        when:
        HorizontalJarValidator.INSTANCE.validate(
            jar("broken-${expectedMessage.hashCode()}.jar", entries),
            fixture.sources,
            MOD_ID,
            HorizontalMergeTier.STABLE,
        )

        then:
        def error = thrown(GradleException)
        error.message.contains(expectedMessage)

        where:
        expectedMessage                                | mutation
        'fabric.mod.json changed mod id'                | { it['fabric.mod.json'] = fabricMetadata('wrong', 'common.mixins.json', 'example.accesswidener') }
        'Mixin from common.mixins.json'                 | { it.remove('com/example/mixin/CommonMixin.class') }
        'Fabric entrypoint references a missing class'  | { it.remove('com/example/FabricMain.class') }
        'Fabric access widener references a missing'    | { it.remove('example.accesswidener') }
        'asset/data entry changed bytes'                | { it['assets/examplemod/lang/en_us.json'] = bytes('changed') }
        'stable common entry was renamed or removed'    | { it.remove('com/example/Common.class') }
    }

    def "unreadable output fails ZIP validation"() {
        given:
        def fixture = stableFixture()
        def unreadable = new File(testDir, 'not-a-jar.jar')
        unreadable.text = 'not zip data'

        when:
        HorizontalJarValidator.INSTANCE.validate(unreadable, fixture.sources, MOD_ID, HorizontalMergeTier.STABLE)

        then:
        def error = thrown(GradleException)
        error.message.contains('not a readable ZIP')
    }

    def "unsafe acknowledged tier accepts Forgix loader suffixes but validates references"() {
        given:
        def fixture = unsafeFixture()

        expect:
        validate(fixture.merged, fixture.sources, HorizontalMergeTier.UNSTABLE_RELOCATED)
    }

    def "unsafe validation rejects a mixin config that loads another loader's copy until the merge repairs it"() {
        given: 'Forgix suffixed the subpackage mixin class but left the Fabric and NeoForge entries pointing at Forge\'s copy'
        def fixture = unsafeFixture()
        def entries = new LinkedHashMap<String, byte[]>(fixture.mergedEntries)
        ['fabric', 'forge', 'neoforge'].each { loader ->
            entries["common.mixins_${loader}.json".toString()] =
                bytes("""{"package":"com.example.mixin","mixins":["CommonMixin_${loader}"],"client":["client.ScreenMixin"]}""")
        }
        entries['com/example/mixin/client/ScreenMixin.class'] = bytes('forge-screen-mixin')
        entries['com/example/mixin/client/ScreenMixin_fabric.class'] = bytes('fabric-screen-mixin')
        entries['com/example/mixin/client/ScreenMixin_neoforge.class'] = bytes('neoforge-screen-mixin')
        def merged = jar('unsafe-misreferenced.jar', entries)

        when:
        validate(merged, fixture.sources, HorizontalMergeTier.UNSTABLE_RELOCATED)

        then:
        def error = thrown(GradleException)
        error.message.contains("common.mixins_fabric.json loads another loader's com.example.mixin.client.ScreenMixin")
        error.message.contains("common.mixins_neoforge.json loads another loader's com.example.mixin.client.ScreenMixin")
        !error.message.contains('common.mixins_forge.json')

        when:
        def rewrites = HorizontalMixinConfigs.INSTANCE.repair(merged, ['fabric', 'forge', 'neoforge'])

        then:
        rewrites == [
            'common.mixins_fabric.json: client.ScreenMixin -> client.ScreenMixin_fabric',
            'common.mixins_neoforge.json: client.ScreenMixin -> client.ScreenMixin_neoforge',
        ]
        validate(merged, fixture.sources, HorizontalMergeTier.UNSTABLE_RELOCATED)
    }

    def "unsafe validation rejects one loader's relocated config shared by every loader"() {
        given: 'Forgix skipped its config split, so Fabric and Forge load the NeoForge config and its copies'
        def fixture = unsafeFixture()
        def entries = new LinkedHashMap<String, byte[]>(fixture.mergedEntries)
        ['fabric', 'forge', 'neoforge'].each { entries.remove("common.mixins_${it}.json".toString()) }
        entries['common.mixins.json'] = mixinConfig('com.example.mixin', 'CommonMixin_neoforge')
        entries['fabric.mod.json'] = fabricMetadata("${MOD_ID}_fabric", 'common.mixins.json', 'example_fabric.accesswidener', 'com.example.FabricMain_fabric')
        entries['META-INF/mods.toml'] = tomlMetadata("${MOD_ID}_forge", null)
        entries['META-INF/MANIFEST.MF'] = bytes('Manifest-Version: 1.0\r\nMixinConfigs: common.mixins.json\r\n\r\n')
        entries['META-INF/neoforge.mods.toml'] = tomlMetadata(MOD_ID, 'common.mixins.json')

        when:
        validate(jar('unsafe-shared-config.jar', entries), fixture.sources, HorizontalMergeTier.UNSTABLE_RELOCATED)

        then:
        def error = thrown(GradleException)
        error.message.contains("Mixin from common.mixins.json loads neoforge's com.example.mixin.CommonMixin_neoforge for fabric")
        error.message.contains("Mixin from common.mixins.json loads neoforge's com.example.mixin.CommonMixin_neoforge for forge")
        !error.message.contains('for neoforge')
    }

    def "splitting gives each loader its own mixin configs and repoints its metadata"() {
        given:
        def fabric = jar('split-fabric.jar', [
            'fabric.mod.json': bytes('{"id":"examplemod","mixins":["common.mixins.json",{"config":"fabric.mixins.json","environment":"client"}]}'),
            'common.mixins.json': mixinConfig('com.example.mixin', 'CommonMixin'),
            'fabric.mixins.json': mixinConfig('com.example.mixin', 'FabricMixin'),
        ])
        def forge = jar('split-forge.jar', [
            'META-INF/MANIFEST.MF': bytes('Manifest-Version: 1.0\r\nMixinConfigs: common.mixins.json\r\n\r\n'),
            'META-INF/mods.toml': tomlMetadata(MOD_ID, null),
            'common.mixins.json': mixinConfig('com.example.mixin', 'CommonMixin'),
        ])
        def neoForge = jar('split-neoforge.jar', [
            'META-INF/neoforge.mods.toml': tomlMetadata(MOD_ID, 'common.mixins.json'),
            'common.mixins.json': mixinConfig('com.example.mixin', 'CommonMixin'),
        ])

        when:
        def fabricRenames = HorizontalMixinConfigs.INSTANCE.split(fabric, 'fabric')
        HorizontalMixinConfigs.INSTANCE.split(forge, 'forge')
        HorizontalMixinConfigs.INSTANCE.split(neoForge, 'neoforge')

        then:
        fabricRenames == ['common.mixins.json': 'common.mixins_fabric.json', 'fabric.mixins.json': 'fabric.mixins_fabric.json']
        def fabricEntries = read(fabric)
        !fabricEntries.containsKey('common.mixins.json')
        fabricEntries['common.mixins_fabric.json'] == mixinConfig('com.example.mixin', 'CommonMixin')
        text(fabricEntries, 'fabric.mod.json').contains('"mixins":["common.mixins_fabric.json",{"config":"fabric.mixins_fabric.json"')
        text(read(forge), 'META-INF/MANIFEST.MF').contains('MixinConfigs: common.mixins_forge.json')
        read(forge).containsKey('common.mixins_forge.json')
        text(read(neoForge), 'META-INF/neoforge.mods.toml').contains('config = "common.mixins_neoforge.json"')
        read(neoForge).containsKey('common.mixins_neoforge.json')
    }

    def "policy requires an acknowledgement for each unsafe version"() {
        expect:
        HorizontalMergePolicy.INSTANCE.requireSupported('26.1.2', [] as Set) == HorizontalMergeTier.STABLE
        HorizontalMergePolicy.INSTANCE.requireSupported('1.21.1', ['1.21.1'] as Set) == HorizontalMergeTier.UNSTABLE_RELOCATED
        HorizontalMergePolicy.INSTANCE.requireSupported('1.21.11', ['1.21.11'] as Set) == HorizontalMergeTier.UNSTABLE_RELOCATED

        when:
        HorizontalMergePolicy.INSTANCE.requireSupported('1.21.11', [] as Set)

        then:
        def error = thrown(GradleException)
        error.message.contains('acknowledgeUnsafeVersion("1.21.11")')
        error.message.contains('ordinary Fabric, Forge, and NeoForge jars are unaffected')

        when:
        HorizontalMergePolicy.INSTANCE.requireSupported('1.20.1', [] as Set)

        then:
        def unsupported = thrown(GradleException)
        unsupported.message.contains('Cannot create a horizontal multi-loader jar for Minecraft 1.20.1')
        unsupported.message.contains('Minecraft 26.1 and newer')
        unsupported.message.contains('separate Fabric, Forge, and NeoForge jars can still be')
        unsupported.message.contains('built and published as usual')
        unsupported.message.contains('There is no generic unsafe')
        unsupported.message.contains('override for unknown versions')
    }

    def "horizontal artifact naming distinguishes merged jars and identifies the legacy output"() {
        expect:
        HorizontalArtifactNaming.INSTANCE.relativePath('26.2', 'example', '1.0.0+26.2') ==
            'libs/horizontal/26.2/example-multiloader-1.0.0+26.2.jar'
        HorizontalArtifactNaming.INSTANCE.obsoleteRelativePaths('26.2', 'example', '1.0.0+26.2') == [
            'libs/horizontal/26.2/example-1.0.0+26.2.jar',
            'libs/horizontal/26.2/example-1.0.0+26.2-multiloader.jar',
        ]
    }

    private boolean validate(File merged, Map<String, File> sources, HorizontalMergeTier tier) {
        HorizontalJarValidator.INSTANCE.validate(merged, sources, MOD_ID, tier)
        true
    }

    private Map stableFixture() {
        def common = [
            'common.mixins.json': mixinConfig('com.example.mixin', 'CommonMixin'),
            'com/example/mixin/CommonMixin.class': bytes('common-mixin'),
            'com/example/Common.class': bytes('common-class'),
            'assets/examplemod/lang/en_us.json': bytes('{"key":"value"}'),
        ]
        def fabric = new LinkedHashMap<String, byte[]>(common)
        fabric.putAll([
            'fabric.mod.json': fabricMetadata(MOD_ID, 'common.mixins.json', 'example.accesswidener'),
            'example.accesswidener': bytes('accessWidener v2 named\n'),
            'com/example/FabricMain.class': bytes('fabric-main'),
        ])
        def forge = new LinkedHashMap<String, byte[]>(common)
        forge.putAll([
            'META-INF/mods.toml': tomlMetadata(MOD_ID, 'common.mixins.json'),
            'META-INF/accesstransformer.cfg': bytes('public net.minecraft.Example field\n'),
        ])
        def neoForge = new LinkedHashMap<String, byte[]>(common)
        neoForge.putAll([
            'META-INF/neoforge.mods.toml': tomlMetadata(MOD_ID, 'common.mixins.json'),
            'META-INF/accesstransformer.cfg': bytes('public net.minecraft.Example field\n'),
        ])
        def merged = new LinkedHashMap<String, byte[]>()
        [fabric, forge, neoForge].each { merged.putAll(it) }
        [
            merged: jar('stable-merged.jar', merged),
            mergedEntries: merged,
            sources: [
                fabric: jar('stable-fabric.jar', fabric),
                forge: jar('stable-forge.jar', forge),
                neoforge: jar('stable-neoforge.jar', neoForge),
            ],
        ]
    }

    private Map unsafeFixture() {
        def stable = stableFixture()
        def commonAsset = bytes('{"key":"value"}')
        def merged = [
            'fabric.mod.json': fabricMetadata("${MOD_ID}_fabric", 'common.mixins_fabric.json', 'example_fabric.accesswidener', 'com.example.FabricMain_fabric'),
            'META-INF/mods.toml': tomlMetadata("${MOD_ID}_forge", 'common.mixins_forge.json'),
            'META-INF/neoforge.mods.toml': tomlMetadata(MOD_ID, 'common.mixins_neoforge.json'),
            'common.mixins_fabric.json': mixinConfig('com.example.mixin', 'CommonMixin_fabric'),
            'common.mixins_forge.json': mixinConfig('com.example.mixin', 'CommonMixin_forge'),
            'common.mixins_neoforge.json': mixinConfig('com.example.mixin', 'CommonMixin_neoforge'),
            'com/example/mixin/CommonMixin_fabric.class': bytes('fabric-common-mixin'),
            'com/example/mixin/CommonMixin_forge.class': bytes('forge-common-mixin'),
            'com/example/mixin/CommonMixin_neoforge.class': bytes('neoforge-common-mixin'),
            'com/example/FabricMain_fabric.class': bytes('fabric-main'),
            'example_fabric.accesswidener': bytes('accessWidener v2 named relocated\n'),
            'META-INF/accesstransformer.cfg': bytes('public net.minecraft.Example field\n'),
            'assets/examplemod/lang/en_us_fabric.json': commonAsset,
            'assets/examplemod/lang/en_us_forge.json': commonAsset,
            'assets/examplemod/lang/en_us_neoforge.json': commonAsset,
        ] as LinkedHashMap<String, byte[]>
        [merged: jar('unsafe-merged.jar', merged), mergedEntries: merged, sources: stable.sources]
    }

    private File jar(String name, Map<String, byte[]> entries) {
        def file = new File(testDir, name)
        file.withOutputStream { output ->
            new ZipOutputStream(output).withCloseable { zip ->
                entries.each { path, content ->
                    zip.putNextEntry(new ZipEntry(path))
                    zip.write(content)
                    zip.closeEntry()
                }
            }
        }
        file
    }

    private static byte[] fabricMetadata(String id, String mixin, String accessWidener, String entrypoint = 'com.example.FabricMain') {
        bytes("""{
  "schemaVersion": 1,
  "id": "${id}",
  "entrypoints": {"main": ["${entrypoint}"]},
  "mixins": ["${mixin}"],
  "accessWidener": "${accessWidener}"
}""")
    }

    private static byte[] tomlMetadata(String id, String mixin) {
        def mixins = mixin == null ? '' : """[[mixins]]
config = "${mixin}"
"""
        bytes("""modLoader = "javafml"
loaderVersion = "[1,)"
[[mods]]
modId = "${id}"
${mixins}""")
    }

    private static Map<String, byte[]> read(File jar) {
        new java.util.zip.ZipFile(jar).withCloseable { zip ->
            zip.entries().toList().collectEntries { [(it.name): zip.getInputStream(it).bytes] }
        }
    }

    private static String text(Map<String, byte[]> entries, String path) {
        new String(entries[path], StandardCharsets.UTF_8)
    }

    private static byte[] mixinConfig(String packageName, String mixin) {
        bytes("""{"package":"${packageName}","mixins":["${mixin}"]}""")
    }

    private static byte[] bytes(String value) {
        value.getBytes(StandardCharsets.UTF_8)
    }
}
