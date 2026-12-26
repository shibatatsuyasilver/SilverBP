package com.silverbp.android.nutrition

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class MealTemplateRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file get() = tmp.root.resolve("favorites.json")
    private val now = Instant.parse("2026-04-03T03:04:05.123456Z")

    private fun repository(at: Instant = now) =
        MealTemplateRepository(file, Clock.fixed(at, ZoneOffset.UTC))

    @Test
    fun `round trip keeps the full estimate and unknowns without retaining capture metadata`() = runTest {
        val repo = repository()
        assertTrue(repo.observeAll().first().isEmpty())
        val source = FoodLog(
            timestamp = now.minusSeconds(3600),
            description = "豆漿",
            mealType = MealType.Breakfast,
            inputMethod = NutritionInputMethod.Photo,
            photoFilename = "original.jpg",
            hcRecordId = "device-id",
            items = listOf(FoodItem("豆漿", grams = 300.0, proteinG = 10.0)),
            calories = 120.0,
            proteinG = 10.0,
            carbsG = 8.0,
            fatG = 5.0,
            sugarG = 0.0,
            fiberG = null,
            sodiumMg = 180.0,
            sodiumMgLow = 100.0,
            sodiumMgHigh = 300.0,
            sodiumLevel = SodiumLevel.Low,
            sodiumSource = SodiumSource.Estimate,
            confidence = 0.6,
            note = "無糖",
        )
        val saved = repo.save(source, "  早餐  ")
        assertEquals("早餐", saved.name)
        assertEquals(source.id.toString(), saved.sourceMealId)
        assertEquals(now, saved.createdAt)
        assertEquals(0, saved.useCount)
        assertNull(saved.lastUsedAt)
        assertFalse(file.readText().contains("original.jpg"))
        assertFalse(file.readText().contains("device-id"))
        val restored = repository().observeAll().first().single()
        assertEquals(saved, restored)
        val reference = restored.toFoodLog()
        assertNotEquals(source.id, reference.id)
        assertEquals(
            source.copy(
                id = reference.id,
                inputMethod = NutritionInputMethod.Manual,
                photoFilename = null,
                hcRecordId = null,
                analysisBackend = "manual",
                createdAt = reference.createdAt,
                updatedAt = reference.updatedAt,
            ),
            reference,
        )
    }

    @Test
    fun `saving an existing source refreshes its snapshot but preserves rename and usage`() = runTest {
        val original = FoodLog(description = "Toast", sodiumMg = 200.0)
        val repo = repository()
        val favorite = repo.save(original)
        repo.rename(favorite.id, "  Weekdays  ")
        repo.markUsed(favorite.id)
        val later = now.plusSeconds(30)
        val refreshed = repository(later).save(original.copy(description = "Rye", sodiumMg = null))
        assertEquals(favorite.id, refreshed.id)
        assertEquals("Weekdays", refreshed.name)
        assertEquals("Rye", refreshed.description)
        assertNull(refreshed.toFoodLog().sodiumMg)
        assertEquals(now, refreshed.createdAt)
        assertEquals(later, refreshed.updatedAt)
        assertEquals(1, refreshed.useCount)
        assertEquals(now, refreshed.lastUsedAt)
        val reopened = repository()
        assertEquals(listOf(refreshed), reopened.observeAll().first())
        reopened.delete(favorite.id)
        reopened.markUsed(favorite.id)
        assertTrue(repository().observeAll().first().isEmpty())
    }

    @Test
    fun `recent use wins and higher frequency breaks ties even with identical titles`() = runTest {
        val repo = repository()
        val first = repo.save(FoodLog(description = "Lunch"))
        val second = repo.save(FoodLog(description = "Lunch"))
        val third = repo.save(FoodLog(description = "Lunch"))
        repo.markUsed(second.id)
        List(3) { launch { repo.markUsed(first.id) } }.joinAll()
        assertEquals(3, repo.observeAll().first().first().useCount)
        repository(now.plusSeconds(1)).markUsed(third.id)
        assertEquals(
            listOf(third.id, first.id, second.id),
            repository().observeAll().first().map { it.id },
        )
    }

    @Test
    fun `failed serialization does not publish or overwrite existing favorites`() = runTest {
        val repo = repository()
        val saved = repo.save(FoodLog(description = "Breakfast"))
        val failure = runCatching { repo.save(FoodLog(description = "Lunch", calories = Double.NaN)) }
        assertTrue(failure.isFailure)
        assertEquals(listOf(saved), repo.observeAll().first())
        assertEquals(listOf(saved), repository().observeAll().first())
    }

    @Test
    fun `corrupt JSON is left intact if the user tries to add another meal`() = runTest {
        file.writeText("{bad")
        val failure = runCatching { repository().save(FoodLog(description = "Lunch")) }
        assertTrue(failure.exceptionOrNull() is SerializationException)
        assertEquals("{bad", file.readText())
    }
}
