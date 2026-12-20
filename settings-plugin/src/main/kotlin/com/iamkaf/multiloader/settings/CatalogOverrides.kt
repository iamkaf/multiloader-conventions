package com.iamkaf.multiloader.settings

import org.gradle.api.GradleException

/**
 * Catalog versions that replace the imported ones for one Minecraft line, to build against newer
 * dependencies than the catalog pins. Written as `26.4:forge=26.4-67.0.8,neoforge=26.4.0.34-beta`.
 */
data class CatalogOverrides(val minecraft: String, val versions: Map<String, String>) {
    companion object {
        const val PROPERTY = "catalogOverrides"

        /** Fails unless [raw] names one of [catalogMinecraftVersions], so a typo cannot pass with the pinned versions. */
        @JvmStatic
        fun parse(raw: String, catalogMinecraftVersions: Collection<String>): CatalogOverrides {
            fun fail(reason: String): Nothing = throw GradleException(
                "Invalid $PROPERTY '$raw': $reason. Expected <minecraft>:<key>=<version>[,<key>=<version>...]",
            )

            val minecraft = raw.substringBefore(':', "").trim()
            if (minecraft.isEmpty()) fail("missing the Minecraft version")
            if (minecraft !in catalogMinecraftVersions) {
                fail("this build has no catalog for Minecraft $minecraft")
            }
            val versions = linkedMapOf<String, String>()
            raw.substringAfter(':').split(',').forEach { entry ->
                val key = entry.substringBefore('=', "").trim()
                val version = entry.substringAfter('=', "").trim()
                if (key.isEmpty() || version.isEmpty() || '=' in version) fail("'$entry' is not <key>=<version>")
                if (versions.put(key, version) != null) fail("$key is set twice")
            }
            return CatalogOverrides(minecraft, versions)
        }
    }
}
