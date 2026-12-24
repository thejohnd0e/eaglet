package com.thejohnd0e.eaglet.eagle

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

@Serializable
internal data class EnvelopeDto(val status: String? = null, val data: JsonElement? = null)

@Serializable
internal data class PageRequestDto(val offset: Int, val limit: Int, val fields: List<String>)

@Serializable
internal data class DeletedRequestDto(val id: String, val isDeleted: Boolean)

@Serializable
internal data class FoldersRequestDto(val id: String, val folders: List<String>)

@Serializable
internal data class SwitchRequestDto(val libraryPath: String)

@Serializable
internal data class BuildDto(val version: String? = null, val buildVersion: String? = null)

@Serializable
internal data class PageDto(val data: List<ItemDto>, val total: Int, val offset: Int? = null, val limit: Int? = null)

@Serializable
internal data class LibraryDto(val path: String, val name: String? = null, val folders: List<FolderDto>? = null)

@Serializable
internal class FolderDto(
    val id: String,
    val name: String? = null,
    val children: List<FolderDto>? = null,
    // Only whether these fields are set is taken from them; the values go no further.
    private val password: JsonElement? = null,
    private val passwordTips: JsonElement? = null,
) {
    fun toModel(): Folder {
        val marks = listOfNotNull(password, passwordTips)
        return Folder(
            id = id,
            name = name.orEmpty(),
            children = children.orEmpty().map(FolderDto::toModel),
            isProtected = when {
                marks.any(::isSet) -> true
                password != null -> false
                else -> null
            },
        )
    }

    private fun isSet(mark: JsonElement) = when (mark) {
        is JsonNull -> false
        is JsonPrimitive -> mark.content.isNotEmpty() && mark.content != "false"
        else -> true
    }
}

@Serializable
internal data class ItemDto(
    val id: String,
    val name: String? = null,
    val ext: String? = null,
    @Serializable(LenientLong::class) val size: Long? = null,
    @Serializable(LenientLong::class) val btime: Long? = null,
    @Serializable(LenientLong::class) val mtime: Long? = null,
    @Serializable(LenientLong::class) val lastModified: Long? = null,
    @Serializable(LenientLong::class) val modificationTime: Long? = null,
    @Serializable(LenientLong::class) val width: Long? = null,
    @Serializable(LenientLong::class) val height: Long? = null,
    val folders: List<String>? = null,
    val tags: List<String>? = null,
    val isDeleted: Boolean? = null,
    @Serializable(LenientLong::class) val star: Long? = null,
    @Serializable(LenientDouble::class) val duration: Double? = null,
    val annotation: String? = null,
) {
    fun toModel() = Item(
        id = id,
        name = name.orEmpty(),
        ext = ext.orEmpty(),
        size = size?.takeIf { it >= 0 },
        btime = btime,
        mtime = mtime,
        lastModified = lastModified,
        modificationTime = modificationTime,
        width = width?.pixels(),
        height = height?.pixels(),
        folders = folders.orEmpty(),
        tags = tags.orEmpty(),
        isDeleted = isDeleted,
        star = star?.takeIf { it in 1..5 }?.toInt(),
        duration = duration?.takeIf { it > 0 },
        annotation = annotation.orEmpty(),
    )

    private fun Long.pixels(): Int? = takeIf { it in 1..Int.MAX_VALUE }?.toInt()
}

internal object LenientDouble : KSerializer<Double?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("LenientDouble", PrimitiveKind.DOUBLE)

    override fun deserialize(decoder: Decoder): Double? =
        ((decoder as JsonDecoder).decodeJsonElement() as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }

    override fun serialize(encoder: Encoder, value: Double?) = error("read only")
}

/** Numbers in libraries may be fractions or strings; an unreadable value counts as unknown. */
internal object LenientLong : KSerializer<Long?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("LenientLong", PrimitiveKind.LONG)

    override fun deserialize(decoder: Decoder): Long? {
        val text = ((decoder as JsonDecoder).decodeJsonElement() as? JsonPrimitive)?.content ?: return null
        return text.toLongOrNull() ?: text.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
    }

    override fun serialize(encoder: Encoder, value: Long?) = error("read only")
}
