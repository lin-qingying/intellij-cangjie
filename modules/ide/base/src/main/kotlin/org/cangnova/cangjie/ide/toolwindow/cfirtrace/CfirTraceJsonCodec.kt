package org.cangnova.cangjie.ide.toolwindow.cfirtrace

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.encodeToString
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * `.cjtrace` UTF-8 JSON codec 与工件模型均驻留于 IDE 工具层。
 */
internal object CfirTraceJsonCodec {
    private val json = Json {
        prettyPrint = true
    }

    /** 将当前 schema 版本的完整轨迹编码为 JSON。 */
    fun encode(artifact: CfirTraceArtifact): String {
        require(artifact.schemaVersion == CfirTraceSchema.CURRENT_VERSION) {
            "不支持的 CFIR 轨迹格式版本：${artifact.schemaVersion}"
        }
        validate(artifact)
        return json.encodeToString(artifact.toJsonElement())
    }

    /** 严格读取轨迹；未知版本、缺失字段和无效引用均作为错误返回。 */
    fun decode(content: String): CfirTraceArtifact {
        val root = try {
            json.parseToJsonElement(content).jsonObject
        } catch (failure: Throwable) {
            throw IllegalArgumentException("CFIR 轨迹 JSON 格式无效", failure)
        }
        val schemaVersion = root.requiredInt("schemaVersion")
        require(schemaVersion == CfirTraceSchema.CURRENT_VERSION) {
            "不支持的 CFIR 轨迹格式版本：$schemaVersion"
        }
        val artifact = CfirTraceArtifact(
            schemaVersion = schemaVersion,
            traceId = root.requiredString("traceId"),
            startedAtEpochMillis = root.requiredLong("startedAtEpochMillis"),
            completedAtEpochMillis = root.requiredLong("completedAtEpochMillis"),
            events = root.requiredArray("events").map { it.asObject("events[]").toEvent() },
            snapshots = root.requiredArray("snapshots").map { it.asObject("snapshots[]").toSnapshot() },
            dependencies = root.requiredArray("dependencies").map { it.asObject("dependencies[]").toDependency() },
            diagnostics = root.requiredArray("diagnostics").map { it.asObject("diagnostics[]").toDiagnostic() },
            truncationReason = root.nullableString("truncationReason"),
        )
        validate(artifact)
        return artifact
    }

    /** 从用户选定的本地轨迹文件读取内容。 */
    fun read(path: Path): CfirTraceArtifact =
        if (Files.size(path) > MAX_TRACE_BYTES) {
            throw IllegalArgumentException("CFIR trace exceeds the ${MAX_TRACE_BYTES / (1024 * 1024)} MiB read limit")
        } else {
            decode(Files.readString(path, StandardCharsets.UTF_8))
        }

    /** 将轨迹写入本地 `.cjtrace` 文件并返回规范化的绝对路径。 */
    fun write(path: Path, artifact: CfirTraceArtifact): Path {
        val absolutePath = path.toAbsolutePath().normalize()
        absolutePath.parent?.let { Files.createDirectories(it) }
        val content = encode(artifact)
        require(content.toByteArray(StandardCharsets.UTF_8).size <= MAX_TRACE_BYTES) {
            "CFIR trace exceeds the ${MAX_TRACE_BYTES / (1024 * 1024)} MiB write limit"
        }
        Files.writeString(absolutePath, content, StandardCharsets.UTF_8)
        return absolutePath
    }

    private fun CfirTraceArtifact.toJsonElement(): JsonElement = buildJsonObject {
        put("schemaVersion", JsonPrimitive(schemaVersion))
        put("traceId", JsonPrimitive(traceId))
        put("startedAtEpochMillis", JsonPrimitive(startedAtEpochMillis))
        put("completedAtEpochMillis", JsonPrimitive(completedAtEpochMillis))
        put("events", JsonArray(events.map { it.toJsonElement() }))
        put("snapshots", JsonArray(snapshots.map { it.toJsonElement() }))
        put("dependencies", JsonArray(dependencies.map { it.toJsonElement() }))
        put("diagnostics", JsonArray(diagnostics.map { it.toJsonElement() }))
        put("truncationReason", truncationReason.toJsonElement())
    }

    private fun CfirTraceEvent.toJsonElement(): JsonElement = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("parentId", parentId.toJsonElement())
        put("sequence", JsonPrimitive(sequence))
        put("kind", JsonPrimitive(kind.name))
        put("name", JsonPrimitive(name))
        put("phase", phase.toJsonElement())
        put("target", target.toJsonElement())
        put("attributes", attributes.toJsonObject())
        put("startedAtEpochMillis", JsonPrimitive(startedAtEpochMillis))
        put("elapsedNanos", JsonPrimitive(elapsedNanos))
        put("outcome", JsonPrimitive(outcome.name))
        put("failureType", failureType.toJsonElement())
        put("failureMessage", failureMessage.toJsonElement())
    }

    private fun CfirTraceSnapshot.toJsonElement(): JsonElement = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("eventId", JsonPrimitive(eventId))
        put("phase", JsonPrimitive(phase))
        put("target", target.toJsonElement())
        put("nodes", JsonArray(nodes.map { it.toJsonElement() }))
        put("renderedText", JsonPrimitive(renderedText))
    }

    private fun CfirTraceNode.toJsonElement(): JsonElement = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("parentId", parentId.toJsonElement())
        put("kind", JsonPrimitive(kind))
        put("label", JsonPrimitive(label))
        put("target", target.toJsonElement())
        put("resolveState", resolveState.toJsonElement())
        put("attributes", attributes.toJsonObject())
    }

    private fun CfirTraceDependency.toJsonElement(): JsonElement = buildJsonObject {
        put("sourceTargetId", JsonPrimitive(sourceTargetId))
        put("targetTargetId", JsonPrimitive(targetTargetId))
        put("triggeredByEventId", triggeredByEventId.toJsonElement())
        put("reason", reason.toJsonElement())
    }

    private fun CfirTraceDiagnostic.toJsonElement(): JsonElement = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("eventId", eventId.toJsonElement())
        put("factoryName", JsonPrimitive(factoryName))
        put("severity", JsonPrimitive(severity))
        put("message", JsonPrimitive(message))
        put("target", target.toJsonElement())
    }

    private fun CfirTraceTarget?.toJsonElement(): JsonElement {
        if (this == null) return JsonNull
        val target = this
        return buildJsonObject {
            put("stableId", JsonPrimitive(target.stableId))
            put("filePath", target.filePath.toJsonElement())
            put("declarationKind", target.declarationKind.toJsonElement())
            put("declarationName", target.declarationName.toJsonElement())
            put("startOffset", target.startOffset.toJsonElement())
            put("endOffset", target.endOffset.toJsonElement())
        }
    }

    private fun Map<String, String>.toJsonObject(): JsonObject =
        JsonObject(mapValues { (_, value) -> JsonPrimitive(value) })

    private fun String?.toJsonElement(): JsonElement = if (this == null) JsonNull else JsonPrimitive(this)
    private fun Long?.toJsonElement(): JsonElement = if (this == null) JsonNull else JsonPrimitive(this)
    private fun Int?.toJsonElement(): JsonElement = if (this == null) JsonNull else JsonPrimitive(this)

    private fun JsonElement.asObject(context: String): JsonObject =
        this as? JsonObject ?: throw IllegalArgumentException("Expected object at $context")

    private fun JsonObject.requiredElement(name: String): JsonElement =
        this[name] ?: throw IllegalArgumentException("Missing required field '$name'")

    private fun JsonObject.requiredString(name: String): String {
        val value = requiredElement(name).jsonPrimitive
        require(value.isString) { "Field '$name' must be a string" }
        return value.content
    }

    private fun JsonObject.nullableString(name: String): String? =
        requiredElement(name).let { value ->
            if (value == JsonNull) {
                null
            } else {
                val primitive = value.jsonPrimitive
                require(primitive.isString) { "Field '$name' must be a string or null" }
                primitive.content
            }
        }

    private fun JsonObject.requiredLong(name: String): Long {
        val primitive = requiredElement(name).jsonPrimitive
        require(!primitive.isString) { "Field '$name' must be an integer" }
        return primitive.content.toLongOrNull()
            ?: throw IllegalArgumentException("Field '$name' must be an integer")
    }

    private fun JsonObject.requiredInt(name: String): Int {
        val primitive = requiredElement(name).jsonPrimitive
        require(!primitive.isString) { "Field '$name' must be an integer" }
        return primitive.content.toIntOrNull()
            ?: throw IllegalArgumentException("Field '$name' must be an integer")
    }

    private fun JsonObject.nullableLong(name: String): Long? =
        requiredElement(name).let { value ->
            if (value == JsonNull) null else value.jsonPrimitive.let { primitive ->
                require(!primitive.isString) { "Field '$name' must be an integer or null" }
                primitive.content.toLongOrNull()
                    ?: throw IllegalArgumentException("Field '$name' must be an integer or null")
            }
        }

    private fun JsonObject.nullableInt(name: String): Int? =
        requiredElement(name).let { value ->
            if (value == JsonNull) null else value.jsonPrimitive.let { primitive ->
                require(!primitive.isString) { "Field '$name' must be an integer or null" }
                primitive.content.toIntOrNull()
                    ?: throw IllegalArgumentException("Field '$name' must be an integer or null")
            }
        }

    private fun JsonObject.requiredArray(name: String): JsonArray =
        requiredElement(name) as? JsonArray ?: throw IllegalArgumentException("Field '$name' must be an array")

    private fun JsonObject.requiredObject(name: String): JsonObject =
        requiredElement(name) as? JsonObject ?: throw IllegalArgumentException("Field '$name' must be an object")

    private fun JsonObject.requiredAttributes(name: String): Map<String, String> =
        requiredObject(name).mapValues { (key, value) ->
            val primitive = value.jsonPrimitive
            require(primitive.isString) { "Attribute '$key' must be a string" }
            primitive.content
        }

    private fun JsonObject.toEvent(): CfirTraceEvent = CfirTraceEvent(
        id = requiredLong("id"),
        parentId = nullableLong("parentId"),
        sequence = requiredLong("sequence"),
        kind = enumValueOf<CfirTraceEventKind>(requiredString("kind")),
        name = requiredString("name"),
        phase = nullableString("phase"),
        target = nullableObject("target")?.toTarget(),
        attributes = requiredAttributes("attributes"),
        startedAtEpochMillis = requiredLong("startedAtEpochMillis"),
        elapsedNanos = requiredLong("elapsedNanos"),
        outcome = enumValueOf<CfirTraceOutcome>(requiredString("outcome")),
        failureType = nullableString("failureType"),
        failureMessage = nullableString("failureMessage"),
    )

    private fun JsonObject.toSnapshot(): CfirTraceSnapshot = CfirTraceSnapshot(
        id = requiredString("id"),
        eventId = requiredLong("eventId"),
        phase = requiredString("phase"),
        target = requiredObject("target").toTarget(),
        nodes = requiredArray("nodes").map { it.asObject("snapshot.nodes[]").toNode() },
        renderedText = requiredString("renderedText"),
    )

    private fun JsonObject.toNode(): CfirTraceNode = CfirTraceNode(
        id = requiredString("id"),
        parentId = nullableString("parentId"),
        kind = requiredString("kind"),
        label = requiredString("label"),
        target = nullableObject("target")?.toTarget(),
        resolveState = nullableString("resolveState"),
        attributes = requiredAttributes("attributes"),
    )

    private fun JsonObject.toDependency(): CfirTraceDependency = CfirTraceDependency(
        sourceTargetId = requiredString("sourceTargetId"),
        targetTargetId = requiredString("targetTargetId"),
        triggeredByEventId = nullableLong("triggeredByEventId"),
        reason = nullableString("reason"),
    )

    private fun JsonObject.toDiagnostic(): CfirTraceDiagnostic = CfirTraceDiagnostic(
        id = requiredString("id"),
        eventId = nullableLong("eventId"),
        factoryName = requiredString("factoryName"),
        severity = requiredString("severity"),
        message = requiredString("message"),
        target = nullableObject("target")?.toTarget(),
    )

    private fun JsonObject.toTarget(): CfirTraceTarget = CfirTraceTarget(
        stableId = requiredString("stableId"),
        filePath = nullableString("filePath"),
        declarationKind = nullableString("declarationKind"),
        declarationName = nullableString("declarationName"),
        startOffset = nullableInt("startOffset"),
        endOffset = nullableInt("endOffset"),
    )

    private fun JsonObject.nullableObject(name: String): JsonObject? =
        requiredElement(name).let { value ->
            if (value == JsonNull) null else value as? JsonObject
                ?: throw IllegalArgumentException("Field '$name' must be an object or null")
        }

    private fun validate(artifact: CfirTraceArtifact) {
        require(artifact.traceId.isNotBlank()) { "CFIR trace ID is empty" }
        val eventIds = artifact.events.map(CfirTraceEvent::id).toSet()
        require(eventIds.size == artifact.events.size) { "CFIR trace has duplicate event IDs" }
        val eventsById = artifact.events.associateBy(CfirTraceEvent::id)
        artifact.events.forEach { event ->
            require(event.id > 0L) { "CFIR trace event IDs must be positive" }
            require(event.parentId == null || event.parentId in eventIds) {
                "CFIR trace event ${event.id} refers to missing parent ${event.parentId}"
            }
            require(event.elapsedNanos >= 0L) { "CFIR trace event ${event.id} has a negative duration" }
        }
        validateAcyclicParents(eventsById.mapValues { it.value.parentId }, "CFIR trace event")
        artifact.snapshots.forEach { snapshot ->
            require(snapshot.eventId in eventIds) { "Snapshot '${snapshot.id}' refers to a missing event" }
            val nodeIds = snapshot.nodes.map(CfirTraceNode::id).toSet()
            require(nodeIds.size == snapshot.nodes.size) { "Snapshot '${snapshot.id}' has duplicate node IDs" }
            val nodesById = snapshot.nodes.associateBy(CfirTraceNode::id)
            snapshot.nodes.forEach { node ->
                require(node.parentId == null || node.parentId in nodeIds) {
                    "Snapshot '${snapshot.id}' node '${node.id}' refers to a missing parent"
                }
            }
            validateAcyclicParents(nodesById.mapValues { it.value.parentId }, "Snapshot '${snapshot.id}' node")
        }
        artifact.dependencies.forEach { dependency ->
            require(dependency.triggeredByEventId == null || dependency.triggeredByEventId in eventIds) {
                "CFIR trace dependency refers to a missing event"
            }
        }
        artifact.diagnostics.forEach { diagnostic ->
            require(diagnostic.eventId == null || diagnostic.eventId in eventIds) {
                "CFIR trace diagnostic '${diagnostic.id}' refers to a missing event"
            }
        }
        require(artifact.diagnostics.map(CfirTraceDiagnostic::id).toSet().size == artifact.diagnostics.size) {
            "CFIR trace has duplicate diagnostic IDs"
        }
    }

    private fun <T> validateAcyclicParents(parents: Map<T, T?>, kind: String) {
        val completed = HashSet<T>()
        parents.keys.forEach { start ->
            if (start in completed) return@forEach
            val path = ArrayList<T>()
            val currentPath = HashSet<T>()
            var current: T? = start
            while (current != null && current !in completed) {
                require(currentPath.add(current)) { "$kind parent graph contains a cycle at '$current'" }
                path += current
                current = parents.getValue(current)
            }
            completed.addAll(path)
        }
    }

    private const val MAX_TRACE_BYTES: Long = 100L * 1024L * 1024L
}
