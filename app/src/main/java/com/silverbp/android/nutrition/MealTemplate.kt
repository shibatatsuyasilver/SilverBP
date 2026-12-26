@file:UseSerializers(MealInstantSerializer::class)

package com.silverbp.android.nutrition

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Instant
import java.util.UUID

/** A self-contained favorite. Its editable name is separate from the original description. */
@Serializable
data class MealTemplate(
    val id: String,
    val name: String,
    val description: String,
    val mealType: MealType,
    val items: List<FoodItem>,
    val calories: Double?,
    val proteinG: Double?,
    val carbsG: Double?,
    val fatG: Double?,
    val sugarG: Double?,
    val fiberG: Double?,
    val sodiumMg: Double?,
    val sodiumMgLow: Double?,
    val sodiumMgHigh: Double?,
    val sodiumLevel: SodiumLevel,
    val sodiumSource: SodiumSource,
    val confidence: Double,
    val note: String,
    val sourceMealId: String?,
    val sourceTimestamp: Instant,
    val useCount: Int = 0,
    val lastUsedAt: Instant? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    /** Snapshot for the copy editor, available even after deletion of the source meal. */
    fun toFoodLog(): FoodLog = FoodLog(
        timestamp = sourceTimestamp,
        mealType = mealType,
        description = description.ifBlank { name },
        items = items.toList(),
        calories = calories,
        proteinG = proteinG,
        carbsG = carbsG,
        fatG = fatG,
        sugarG = sugarG,
        fiberG = fiberG,
        sodiumMg = sodiumMg,
        sodiumMgLow = sodiumMgLow,
        sodiumMgHigh = sodiumMgHigh,
        sodiumLevel = sodiumLevel,
        sodiumSource = sodiumSource,
        confidence = confidence,
        note = note,
        analysisBackend = NutritionInputMethod.Manual.raw,
    )
}

fun FoodLog.toMealTemplate(name: String = description, now: Instant = Instant.now()): MealTemplate =
    MealTemplate(
        id = UUID.randomUUID().toString(),
        name = name.trim().ifBlank { productName.orEmpty().ifBlank { items.joinToString { it.name } } },
        description = description,
        mealType = mealType,
        items = items.toList(),
        calories = calories,
        proteinG = proteinG,
        carbsG = carbsG,
        fatG = fatG,
        sugarG = sugarG,
        fiberG = fiberG,
        sodiumMg = sodiumMg,
        sodiumMgLow = sodiumMgLow,
        sodiumMgHigh = sodiumMgHigh,
        sodiumLevel = sodiumLevel,
        sodiumSource = sodiumSource,
        confidence = confidence,
        note = note,
        sourceMealId = id.toString(),
        sourceTimestamp = timestamp,
        createdAt = now,
        updatedAt = now,
    )

private object MealInstantSerializer : KSerializer<Instant> {
    override val descriptor = PrimitiveSerialDescriptor("MealInstant", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}
