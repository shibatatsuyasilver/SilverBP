package com.silverbp.android.nutrition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class MealCopyEngineTest {
    private val clock = Clock.fixed(Instant.parse("2026-03-08T23:15:43Z"), ZoneId.of("Asia/Taipei"))
    private val item = FoodItem("rice", "rice", 100.0, 180.0, 120.0, 8.0, 40.0, 4.0)
    private val source = FoodLog(
        timestamp = Instant.parse("2026-03-07T23:30:00Z"),
        mealType = MealType.Breakfast,
        description = "breakfast",
        note = "less sauce",
        inputMethod = NutritionInputMethod.Photo,
        analysisBackend = "ai_local",
        photoFilename = "source.jpg",
        items = listOf(item, FoodItem("tea")),
        calories = 400.0,
        proteinG = 20.0,
        carbsG = 56.0,
        fatG = 12.0,
        sugarG = 8.0,
        fiberG = 4.0,
        sodiumMg = 800.0,
        sodiumMgLow = 600.0,
        sodiumMgHigh = 1200.0,
        sodiumSource = SodiumSource.Estimate,
        sodiumLevel = SodiumLevel.Mid,
        hcRecordId = "previous",
        createdAt = Instant.EPOCH,
        updatedAt = Instant.EPOCH,
    )

    @Test fun `each copy gets independent identity and times while the original stays intact`() {
        val snapshot = source.copy(items = source.items.toList())
        val draft = MealCopyDraft.from(source, clock)
        val copy = draft.toFoodLog(clock)
        assertNotEquals(source.id, copy.id)
        assertNotEquals(copy.id, draft.toFoodLog(clock).id)
        assertNull(copy.hcRecordId)
        assertNull(copy.photoFilename)
        assertEquals(NutritionInputMethod.Manual, copy.inputMethod)
        assertEquals("manual", copy.analysisBackend)
        assertEquals(clock.instant(), copy.createdAt)
        assertEquals(clock.instant(), copy.updatedAt)
        assertEquals(LocalDate.of(2026, 3, 9), draft.date)
        assertEquals(LocalTime.of(7, 15), draft.time)
        assertEquals(Instant.parse("2026-03-08T23:15:00Z"), copy.timestamp)
        assertEquals(source.mealType, copy.mealType)
        assertEquals(source.description, copy.description)
        assertEquals(source.note, copy.note)
        assertEquals(snapshot, source)
        assertEquals(snapshot, draft.original)
    }

    @Test fun `overrides change the target local date time meal type and text only`() {
        val draft = MealCopyDraft.from(source, clock).copy(
            date = LocalDate.of(2026, 3, 1),
            time = LocalTime.of(20, 30),
            mealType = MealType.Dinner,
            description = "dinner",
            note = "",
        )
        val copy = draft.toFoodLog(clock)
        assertEquals(Instant.parse("2026-03-01T12:30:00Z"), copy.timestamp)
        assertEquals(MealType.Dinner, copy.mealType)
        assertEquals("dinner", copy.description)
        assertEquals("", copy.note)
        assertEquals(source, draft.original)
    }

    @Test fun `all presets scale each known nutrient and item directly from the snapshot`() {
        var draft = MealCopyDraft.from(source, clock)
        for (factor in listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0)) {
            draft = draft.withMultiplier(factor.toString())
            val copy = draft.toFoodLog(clock)
            assertEquals(400.0 * factor, copy.calories)
            assertEquals(20.0 * factor, copy.proteinG)
            assertEquals(56.0 * factor, copy.carbsG)
            assertEquals(12.0 * factor, copy.fatG)
            assertEquals(8.0 * factor, copy.sugarG)
            assertEquals(4.0 * factor, copy.fiberG)
            assertEquals(800.0 * factor, copy.sodiumMg)
            assertEquals(600.0 * factor, copy.sodiumMgLow)
            assertEquals(1200.0 * factor, copy.sodiumMgHigh)
            assertEquals(SodiumLevel.forMealMg(800.0 * factor), copy.sodiumLevel)
            assertEquals(SodiumSource.Estimate, copy.sodiumSource)
            assertEquals(
                item.copy(
                    grams = 100.0 * factor,
                    caloriesKcal = 180.0 * factor,
                    sodiumMg = 120.0 * factor,
                    proteinG = 8.0 * factor,
                    carbsG = 40.0 * factor,
                    fatG = 4.0 * factor,
                ),
                copy.items.first(),
            )
            assertEquals(FoodItem("tea"), copy.items.last())
        }
        assertEquals(100.0, source.items.first().grams)
    }

    @Test fun `decimal rounding never becomes the base for later portions`() {
        val initial = MealCopyDraft.from(source.copy(calories = 100.15), clock)
        val custom = initial.withMultiplier("0,3")
        assertEquals(30.0, custom.toFoodLog(clock).calories)
        assertEquals(200.3, custom.withMultiplier("2").toFoodLog(clock).calories)
        assertEquals(100.15, custom.withMultiplier("1").toFoodLog(clock).calories)
    }

    @Test fun `unknowns retain null and an independent sodium level at every portion`() {
        val unknown = FoodLog(items = listOf(FoodItem("tea")), sodiumLevel = SodiumLevel.High)
        for (factor in listOf("1", "0.5", "1.5", "2")) {
            val draft = MealCopyDraft.from(unknown, clock).withMultiplier(factor)
            assertEquals("", draft.calories)
            assertEquals("", draft.sodiumMg)
            val copy = draft.toFoodLog(clock)
            assertNull(copy.calories)
            assertNull(copy.proteinG)
            assertNull(copy.carbsG)
            assertNull(copy.fatG)
            assertNull(copy.sugarG)
            assertNull(copy.fiberG)
            assertNull(copy.sodiumMg)
            assertNull(copy.sodiumMgLow)
            assertNull(copy.sodiumMgHigh)
            assertEquals(SodiumLevel.High, copy.sodiumLevel)
            assertEquals(unknown.items, copy.items)
        }
    }

    @Test fun `blank edits clear known numbers and explicit zero survives portion changes`() {
        val draft = MealCopyDraft.from(source, clock).copy(
            caloriesInput = "",
            proteinGInput = " ",
            carbsGInput = "0",
            fatGInput = "0.0",
            sodiumMgInput = "",
        )
        val copy = draft.withMultiplier("1.25").toFoodLog(clock)
        assertNull(copy.calories)
        assertNull(copy.proteinG)
        assertEquals(0.0, copy.carbsG)
        assertEquals(0.0, copy.fatG)
        assertNull(copy.sodiumMg)
        assertNull(copy.sodiumMgLow)
        assertNull(copy.sodiumMgHigh)
        assertEquals(SodiumSource.Manual, copy.sodiumSource)
        assertEquals(0.0, draft.copy(sodiumMgInput = "0").toFoodLog(clock).sodiumMg)
    }

    @Test fun `manual sodium replaces the estimated range and overrides later scaling`() {
        val copy = MealCopyDraft.from(source, clock).copy(sodiumMgInput = "1200,5")
            .withMultiplier("0.5").toFoodLog(clock)
        assertEquals(1200.5, copy.sodiumMg)
        assertEquals(SodiumLevel.High, copy.sodiumLevel)
        assertEquals(SodiumSource.Manual, copy.sodiumSource)
        assertNull(copy.sodiumMgLow)
        assertNull(copy.sodiumMgHigh)
        assertEquals(200.0, copy.calories)
    }

    @Test fun `invalid inputs cannot be saved as unknown numbers or valid multipliers`() {
        val draft = MealCopyDraft.from(source, clock)
        val invalid = listOf("-1", "NaN", "Infinity", "-Infinity", "1e999", "typo", "1,200")
        for (input in invalid) {
            assertFalse(isValidNutritionInput(input))
            assertFalse(draft.copy(caloriesInput = input).isValid)
            assertFalse(draft.copy(sodiumMgInput = input).isValid)
            assertFalse(draft.copy(proteinGInput = input).isValid)
            assertFalse(draft.copy(carbsGInput = input).isValid)
            assertThrows(IllegalArgumentException::class.java) { draft.copy(fatGInput = input).toFoodLog(clock) }
        }
        for (input in invalid + listOf("0", "", "1e308")) {
            val bad = draft.withMultiplier(input)
            assertFalse(bad.validMultiplier)
            assertThrows(IllegalArgumentException::class.java) { bad.toFoodLog(clock) }
            assertTrue(bad.withMultiplier("1").isValid)
        }
    }

    @Test fun `yesterday includes exactly the short daylight saving day`() {
        val ny = Clock.fixed(Instant.parse("2026-03-09T10:00:00Z"), ZoneId.of("America/New_York"))
        val start = Instant.parse("2026-03-08T05:00:00Z")
        val end = Instant.parse("2026-03-09T04:00:00Z")
        val logs = listOf(start.minusMillis(1), start, end.minusMillis(1), end).map { FoodLog(timestamp = it) }
        assertEquals(logs.subList(1, 3), yesterdayMeals(logs, ny))
    }

    @Test fun `recent spans today and 29 previous local days with exclusive end`() {
        val start = Instant.parse("2026-02-07T16:00:00Z")
        val end = Instant.parse("2026-03-09T16:00:00Z")
        val logs = listOf(start.minusMillis(1), start, end.minusMillis(1), end).map { FoodLog(timestamp = it) }
        assertEquals(logs.subList(1, 3), recentMeals(logs, clock))
    }
}
