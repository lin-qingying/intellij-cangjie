package org.cangnova.build.intellij

import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 用真实 ZIP 验证宿主消费边界：混包即使具有同一 Maven 版本也必须失败。 */
class FrontendReleaseSetTest {
    @get:Rule val temporary = TemporaryFolder()
    private val identity = mapOf(
        "schemaVersion" to "1", "platform" to "263", "sdk" to "263.9005.84",
        "version" to "1.1.1-ij263", "sourceRevision" to "a".repeat(40), "buildId" to "run.100",
    )

    private fun fixture(changedId: String? = null, changedIdentity: Map<String, String> = identity): Pair<Map<String, String>, Map<String, File>> {
        val jars = FrontendReleaseSet.artifacts.associateWith { id ->
            temporary.newFile("$id.jar").also { file ->
                ZipOutputStream(file.outputStream()).use { zip ->
                    zip.putNextEntry(ZipEntry("META-INF/cangjie/intellij-platform/$id.properties"))
                    val metadata = (if (id == changedId) changedIdentity else identity) + ("artifactId" to id)
                    zip.write(metadata.entries.joinToString("\n") { "${it.key}=${it.value}" }.toByteArray())
                    zip.closeEntry()
                }
            }
        }
        val contract = identity + ("artifacts" to FrontendReleaseSet.artifacts.sorted().joinToString(",")) +
            jars.mapKeys { "artifact.${it.key}.sha256" }.mapValues { FrontendReleaseSet.sha256(it.value.readBytes()) }
        return contract to jars
    }

    @Test fun acceptsCompleteMatchingRelease() {
        val (contract, jars) = fixture()
        FrontendReleaseSet.validate(contract, jars, identity)
    }

    @Test fun rejectsMixedPlatformWithMatchingCoordinateAndHash() {
        val id = FrontendReleaseSet.artifacts.first()
        val (contract, jars) = fixture(id, identity + ("platform" to "261"))
        assertThrows(IllegalArgumentException::class.java) { FrontendReleaseSet.validate(contract, jars, identity) }
    }

    @Test fun rejectsMixedBuild() {
        val (contract, jars) = fixture(FrontendReleaseSet.artifacts.first(), identity + ("buildId" to "run.99"))
        assertThrows(IllegalArgumentException::class.java) { FrontendReleaseSet.validate(contract, jars, identity) }
    }

    @Test fun rejectsMissingArtifact() {
        val (contract, jars) = fixture()
        assertThrows(IllegalArgumentException::class.java) { FrontendReleaseSet.validate(contract, jars - jars.keys.first(), identity) }
    }

    @Test fun rejectsChangedJar() {
        val (contract, jars) = fixture()
        jars.values.first().appendBytes(byteArrayOf(1))
        assertThrows(IllegalArgumentException::class.java) { FrontendReleaseSet.validate(contract, jars, identity) }
    }

    @Test fun rejectsWrongSdk() {
        val (contract, jars) = fixture()
        assertThrows(IllegalArgumentException::class.java) {
            FrontendReleaseSet.validate(contract, jars, identity + ("sdk" to "263.9005.100"))
        }
    }
}
