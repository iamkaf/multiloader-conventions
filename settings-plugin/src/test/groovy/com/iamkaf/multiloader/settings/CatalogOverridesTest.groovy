package com.iamkaf.multiloader.settings

import org.gradle.api.GradleException
import spock.lang.Specification

class CatalogOverridesTest extends Specification {

    def "parses one Minecraft line and its versions"() {
        expect:
        CatalogOverrides.parse('26.4:forge=26.4-67.0.8, neoforge=26.4.0.34-beta', ['26.2', '26.4']) ==
            new CatalogOverrides('26.4', [forge: '26.4-67.0.8', neoforge: '26.4.0.34-beta'])
    }

    def "rejects #raw"() {
        when:
        CatalogOverrides.parse(raw, ['26.4'])

        then:
        def e = thrown(GradleException)
        e.message.contains(reason)

        where:
        raw                              | reason
        'forge=26.4-67.0.8'              | 'missing the Minecraft version'
        '26.3:forge=26.3-66.0.1'         | 'no catalog for Minecraft 26.3'
        '26.4:'                          | "'' is not <key>=<version>"
        '26.4:forge'                     | "'forge' is not <key>=<version>"
        '26.4:forge=1,,neoforge=2'       | "'' is not <key>=<version>"
        '26.4:forge=a=b'                 | "'forge=a=b' is not <key>=<version>"
        '26.4:forge=1,forge=2'           | 'forge is set twice'
    }
}
