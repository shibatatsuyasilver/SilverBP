package com.silverbp.android.nutrition

import com.silverbp.android.core.time.HealthDateRange
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

// Do not misread a grouped amount like 1,200 mg as 1.2 mg. Decimal keyboards
// using a comma still work for unambiguous entries such as 0,75 or 1200,5.
private val ambiguousGrouping = Regex("[+]?[1-9][0-9]{0,2},[0-9]{3}")

internal fun String.nutritionAmount(): Double? {
    val text = trim()
    if (ambiguousGrouping.matches(text)) return null
    val decimal = text.replace(',', '.').toBigDecimalOrNull() ?: return null
    if (decimal.signum() < 0) return null
    return decimal.toDouble().takeIf { it.isFinite() && (it > 0 || decimal.signum() == 0) }
}

fun isValidNutritionInput(value: String): Boolean = value.isBlank() || value.nutritionAmount() != null

private fun Double?.inputText(): String = when {
    this == null -> ""
    !isFinite() -> toString()
    else -> BigDecimal.valueOf(this).stripTrailingZeros().toPlainString()
}

/**
 * Immutable reference and editable copy. For each estimate, null input means
 * follow the portion, while an explicit edit (even "") overrides that total.
 * Only the original snapshot is ever multiplied.
 */
data class MealCopyDraft(
    val original: FoodLog,
    val date: LocalDate,
    val time: LocalTime,
    val templateId: String? = null,
    val mealType: MealType = original.mealType,
    val description: String = original.description,
    val note: String = original.note,
    val saveAsFavorite: Boolean = false,
    val multiplier: String = "1",
    val caloriesInput: String? = null,
    val sodiumMgInput: String? = null,
    val proteinGInput: String? = null,
    val carbsGInput: String? = null,
    val fatGInput: String? = null,
) {
    private val factor = multiplier.nutritionAmount()?.takeIf { it > 0 }
    private val scaled = factor?.let { original.scaledBy(it) }
    val validMultiplier: Boolean = scaled != null
    val multiplierValue: Double? = factor.takeIf { validMultiplier }

    private val preview get() = scaled ?: original
    val calories = caloriesInput ?: preview.calories.inputText()
    val sodiumMg = sodiumMgInput ?: preview.sodiumMg.inputText()
    val sodiumMgLow = if (sodiumMgInput == null) preview.sodiumMgLow else null
    val sodiumMgHigh = if (sodiumMgInput == null) preview.sodiumMgHigh else null
    val proteinG = proteinGInput ?: preview.proteinG.inputText()
    val carbsG = carbsGInput ?: preview.carbsG.inputText()
    val fatG = fatGInput ?: preview.fatG.inputText()
    val isValid: Boolean = validMultiplier &&
        listOf(calories, sodiumMg, proteinG, carbsG, fatG).all(::isValidNutritionInput)

    fun withMultiplier(value: String) = copy(multiplier = value)

    fun toFoodLog(clock: Clock = Clock.systemDefaultZone()): FoodLog {
        require(isValid)
        val now = clock.instant()
        val sodium = sodiumMg.nutritionAmount()
        val manualSodium = sodiumMgInput != null
        // A new manual entry owns no photo file, barcode or Health Connect record.
        return FoodLog(
            timestamp = date.atTime(time).atZone(clock.zone).toInstant(),
            mealType = mealType,
            inputMethod = NutritionInputMethod.Manual,
            description = description,
            items = preview.items,
            calories = calories.nutritionAmount(),
            proteinG = proteinG.nutritionAmount(),
            carbsG = carbsG.nutritionAmount(),
            fatG = fatG.nutritionAmount(),
            sugarG = preview.sugarG,
            fiberG = preview.fiberG,
            sodiumMg = sodium,
            sodiumMgLow = sodiumMgLow,
            sodiumMgHigh = sodiumMgHigh,
            sodiumLevel = if (sodium == null && !manualSodium) original.sodiumLevel else SodiumLevel.forMealMg(sodium),
            sodiumSource = if (manualSodium) SodiumSource.Manual else original.sodiumSource,
            confidence = original.confidence,
            analysisBackend = "manual",
            note = note,
            createdAt = now,
            updatedAt = now,
        )
    }

    companion object {
        fun from(
            original: FoodLog,
            clock: Clock = Clock.systemDefaultZone(),
            templateId: String? = null,
        ): MealCopyDraft {
            val now = LocalDateTime.now(clock)
            return MealCopyDraft(
                original = original.copy(items = original.items.toList()),
                date = now.toLocalDate(),
                time = now.toLocalTime().truncatedTo(ChronoUnit.MINUTES),
                templateId = templateId,
            )
        }
    }
}

/** Reject a multiplier if even one scaled value would overflow. */
private fun FoodLog.scaledBy(factor: Double): FoodLog? {
    if (factor == 1.0) return this
    val portion = BigDecimal.valueOf(factor)
    var overflow = false
    fun Double?.scale(): Double? {
        if (this == null || !isFinite()) return this
        val result = BigDecimal.valueOf(this).multiply(portion).setScale(1, RoundingMode.HALF_UP).toDouble()
        if (!result.isFinite()) overflow = true
        return result
    }
    return copy(
        calories = calories.scale(),
        proteinG = proteinG.scale(),
        carbsG = carbsG.scale(),
        fatG = fatG.scale(),
        sugarG = sugarG.scale(),
        fiberG = fiberG.scale(),
        sodiumMg = sodiumMg.scale(),
        sodiumMgLow = sodiumMgLow.scale(),
        sodiumMgHigh = sodiumMgHigh.scale(),
        items = items.map { item ->
            item.copy(
                grams = item.grams.scale(),
                caloriesKcal = item.caloriesKcal.scale(),
                sodiumMg = item.sodiumMg.scale(),
                proteinG = item.proteinG.scale(),
                carbsG = item.carbsG.scale(),
                fatG = item.fatG.scale(),
            )
        },
    ).takeUnless { overflow }
}

fun yesterdayMeals(logs: List<FoodLog>, clock: Clock = Clock.systemDefaultZone()): List<FoodLog> {
    val window = HealthDateRange.Today.window(LocalDate.now(clock).minusDays(1), clock.zone)
    return logs.filter { it.timestamp in window }
}

fun recentMeals(logs: List<FoodLog>, clock: Clock = Clock.systemDefaultZone()): List<FoodLog> {
    val window = HealthDateRange.Last30.window(LocalDate.now(clock), clock.zone)
    return logs.filter { it.timestamp in window }
}
