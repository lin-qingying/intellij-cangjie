package org.cangnova.cangjie.ide.toolwindow.cfirtrace

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class CfirTraceJsonCodecTest {
    @Test
    fun artifactRoundTripsThroughUtf8File() {
        val artifact = sampleArtifact()
        val directory = Files.createTempDirectory("cfir-trace-codec-test")
        val file = directory.resolve("sample.cjtrace")
        try {
            CfirTraceJsonCodec.write(file, artifact)

            assertEquals(artifact, CfirTraceJsonCodec.read(file))
            assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains("诊断消息"))
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(directory)
        }
    }

    @Test
    fun unknownSchemaVersionIsRejected() {
        val valid = CfirTraceJsonCodec.encode(sampleArtifact())
        val root = Json.parseToJsonElement(valid).jsonObject
        val unsupported = buildJsonObject {
            root.forEach { (key, value) ->
                if (key == "schemaVersion") put(key, JsonPrimitive(CfirTraceSchema.CURRENT_VERSION + 1))
                else put(key, value)
            }
        }

        assertThrows(IllegalArgumentException::class.java) {
            CfirTraceJsonCodec.decode(unsupported.toString())
        }
    }

    @Test
    fun malformedJsonIsRejectedWithoutPartialArtifact() {
        assertThrows(IllegalArgumentException::class.java) {
            CfirTraceJsonCodec.decode("{\"schemaVersion\":1,\"events\":[")
        }
    }

    private fun sampleArtifact(): CfirTraceArtifact {
        val target = CfirTraceTarget(
            stableId = "src/main.cj#CfirFunction@4:42",
            filePath = "src/main.cj",
            declarationKind = "CfirFunction",
            declarationName = "demo",
            startOffset = 4,
            endOffset = 42,
        )
        return CfirTraceArtifact(
            schemaVersion = CfirTraceSchema.CURRENT_VERSION,
            traceId = "codec-round-trip",
            startedAtEpochMillis = 100,
            completedAtEpochMillis = 200,
            events = listOf(
                CfirTraceEvent(
                    id = 1,
                    parentId = null,
                    sequence = 1,
                    kind = CfirTraceEventKind.TOOL_RUN,
                    name = "CFIR_VISUALIZER_RUN",
                    phase = null,
                    target = target,
                    attributes = mapOf("useSiteKind" to "CjNamedFunction"),
                    startedAtEpochMillis = 100,
                    elapsedNanos = 20_000,
                    outcome = CfirTraceOutcome.SUCCEEDED,
                )
            ),
            snapshots = listOf(
                CfirTraceSnapshot(
                    id = "codec-round-trip:snapshot:1",
                    eventId = 1,
                    phase = "TYPES",
                    target = target,
                    nodes = listOf(
                        CfirTraceNode(
                            id = target.stableId,
                            parentId = null,
                            kind = "CfirFunction",
                            label = "func demo",
                            target = target,
                            resolveState = "TYPES",
                            attributes = mapOf("resolvePhase" to "TYPES"),
                        )
                    ),
                    renderedText = "func demo(): Int64",
                )
            ),
            dependencies = listOf(
                CfirTraceDependency(
                    sourceTargetId = target.stableId,
                    targetTargetId = "src/library.cj#CfirClass@1:12",
                    triggeredByEventId = 1,
                    reason = "supertype lookup",
                )
            ),
            diagnostics = listOf(
                CfirTraceDiagnostic(
                    id = "codec-round-trip:diagnostic:1",
                    eventId = 1,
                    factoryName = "UNRESOLVED_REFERENCE",
                    severity = "ERROR",
                    message = "诊断消息",
                    target = target,
                )
            ),
        )
    }
}
