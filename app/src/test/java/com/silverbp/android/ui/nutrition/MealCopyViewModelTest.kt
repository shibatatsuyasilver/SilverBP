package com.silverbp.android.ui.nutrition

import com.silverbp.android.R
import com.silverbp.android.nutrition.FakeFoodLogDao
import com.silverbp.android.nutrition.FoodItem
import com.silverbp.android.nutrition.FoodLog
import com.silverbp.android.nutrition.MealTemplateRepository
import com.silverbp.android.nutrition.MealType
import com.silverbp.android.nutrition.NutritionInputMethod
import com.silverbp.android.nutrition.NutritionRepository
import com.silverbp.android.nutrition.SodiumLevel
import com.silverbp.android.nutrition.SodiumSource
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class MealCopyViewModelTest {
    @get:Rule val folder = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val clock = Clock.fixed(Instant.parse("2026-04-01T00:10:13Z"), ZoneId.of("Asia/Taipei"))
    private val source = FoodLog(
        timestamp = Instant.parse("2026-03-31T15:59:59Z"),
        mealType = MealType.Dinner,
        description = "rice",
        inputMethod = NutritionInputMethod.Photo,
        hcRecordId = "original",
        calories = 100.15,
        sodiumMg = 600.0,
        sodiumMgLow = 480.0,
        sodiumMgHigh = 720.0,
        sodiumSource = SodiumSource.Estimate,
        items = listOf(FoodItem("rice", grams = 80.0)),
    )
    private val repo = NutritionRepository(FakeFoodLogDao())
    private lateinit var templates: MealTemplateRepository
    private lateinit var vm: MealCopyViewModel

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        templates = MealTemplateRepository(folder.root.resolve("meals.json"), clock, dispatcher)
        vm = MealCopyViewModel(repo, templates, clock)
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun historyUsesLocalDaysAndFavoritesCanBeManagedIndependently() = runTest {
        val today = FoodLog(timestamp = source.timestamp.plusSeconds(1))
        val old = FoodLog(timestamp = Instant.parse("2025-08-01T00:00:00Z"))
        listOf(old, source, today).forEach { repo.upsert(it) }
        val history = vm.history.first()
        assertEquals(listOf(source.id), history.yesterday.map { it.id })
        assertEquals(listOf(today.id, source.id), history.recent.map { it.id })
        assertEquals(3, history.all.size)
        vm.addFavorite(source)
        runCurrent()
        val favorite = vm.favorites.first().single()
        assertEquals(source.id.toString(), favorite.sourceMealId)
        vm.renameFavorite(favorite.id, "Rice bowl")
        runCurrent()
        assertEquals("Rice bowl", vm.favorites.first().single().name)
        vm.removeFavorite(favorite.id)
        runCurrent()
        assertTrue(vm.favorites.first().isEmpty())
        assertEquals(3, repo.count())
    }

    @Test fun portionSwitchesUseTheReferenceAndInvalidEditsCannotBeSaved() = runTest {
        vm.copyMeal(source)
        vm.setMultiplier("0.5")
        assertEquals("50.1", vm.state.value.draft?.calories)
        vm.setMultiplier("2")
        assertEquals("200.3", vm.state.value.draft?.calories)
        vm.setMultiplier("0")
        vm.save()
        assertFalse(vm.state.value.draft!!.validMultiplier)
        vm.setMultiplier("1")
        for (value in listOf("-1", "Infinity", "NaN", "abc")) {
            vm.edit { it.copy(proteinGInput = value) }
            assertFalse(vm.state.value.draft!!.isValid)
            vm.save()
        }
        runCurrent()
        assertEquals(0, repo.count())
        assertEquals(source, vm.state.value.draft?.original)
        vm.dismiss()
        assertNull(vm.state.value.draft)
    }

    @Test fun doubleTapCreatesOneAdjustedMealAndOptionallyFavoritesOnlyTheCopy() = runTest {
        repo.upsert(source)
        val before = requireNotNull(repo.findById(source.id))
        vm.copyMeal(before)
        assertEquals(LocalDate.of(2026, 4, 1), vm.state.value.draft?.date)
        assertEquals(MealType.Dinner, vm.state.value.draft?.mealType)
        vm.setMultiplier("1.25")
        vm.edit {
            it.copy(
                date = LocalDate.of(2026, 3, 29),
                time = LocalTime.of(12, 45),
                mealType = MealType.Lunch,
                description = "lunch",
                note = "extra rice",
                caloriesInput = "",
                sodiumMgInput = "0",
                proteinGInput = "5.5",
                saveAsFavorite = true,
            )
        }
        vm.save()
        vm.save()
        assertTrue(vm.state.value.busy)
        runCurrent()
        assertFalse(vm.state.value.open)
        assertEquals(2, repo.count())
        assertEquals(before, repo.findById(before.id))
        val saved = repo.observeAll().first().single { it.id != source.id }
        assertEquals(Instant.parse("2026-03-29T04:45:00Z"), saved.timestamp)
        assertEquals(MealType.Lunch, saved.mealType)
        assertEquals("lunch", saved.description)
        assertEquals("extra rice", saved.note)
        assertEquals(NutritionInputMethod.Manual, saved.inputMethod)
        assertNull(saved.hcRecordId)
        assertNull(saved.calories)
        assertEquals(0.0, saved.sodiumMg)
        assertEquals(SodiumLevel.Low, saved.sodiumLevel)
        assertEquals(SodiumSource.Manual, saved.sodiumSource)
        assertNull(saved.sodiumMgLow)
        assertNull(saved.sodiumMgHigh)
        assertEquals(5.5, saved.proteinG)
        assertEquals(100.0, saved.items.single().grams)
        assertNull(saved.items.single().proteinG)
        val favorite = vm.favorites.first().single()
        assertEquals(saved.id.toString(), favorite.sourceMealId)
        assertNull(favorite.calories)
        assertEquals(0.0, favorite.sodiumMg)
    }

    @Test fun favoriteCanBeLoggedAfterSourceDeletionAndUsageCountsOnlyOnSave() = runTest {
        repo.upsert(source)
        val favorite = templates.save(source)
        repo.delete(source.id)
        vm.useFavorite(favorite)
        vm.browse()
        assertEquals(0, vm.favorites.first().single().useCount)
        vm.useFavorite(favorite)
        assertEquals(source.timestamp, vm.state.value.draft?.original?.timestamp)
        vm.setMultiplier("0.75")
        vm.save()
        runCurrent()
        val saved = repo.observeAll().first().single()
        assertNotEquals(source.id, saved.id)
        assertEquals(450.0, saved.sodiumMg)
        assertEquals(360.0, saved.sodiumMgLow)
        assertEquals(540.0, saved.sodiumMgHigh)
        assertNull(saved.carbsG)
        val updated = vm.favorites.first().single()
        assertEquals(1, updated.useCount)
        assertEquals(clock.instant(), updated.lastUsedAt)
        assertEquals(600.0, updated.sodiumMg)
    }

    @Test fun failedMealWriteKeepsTheDraftAndDoesNotFavoriteOrCountItUntilRetry() = runTest {
        var fail = true
        val meals = NutritionRepository(FakeFoodLogDao(), inTransaction = { block ->
            if (fail) error("write unavailable")
            block()
        })
        val favorite = templates.save(source)
        val model = MealCopyViewModel(meals, templates, clock)
        model.useFavorite(favorite)
        model.edit { it.copy(saveAsFavorite = true, note = "adjusted") }
        model.save()
        runCurrent()
        assertEquals(0, meals.count())
        assertEquals(favorite, model.favorites.first().single())
        assertEquals(R.string.quick_save_error, model.state.value.notice)
        assertEquals("adjusted", model.state.value.draft?.note)
        assertFalse(model.state.value.busy)
        fail = false
        model.save()
        runCurrent()
        assertEquals(1, meals.count())
        val updated = model.favorites.first()
        assertEquals(2, updated.size)
        assertEquals(1, updated.single { it.id == favorite.id }.useCount)
        assertEquals("adjusted", updated.single { it.id != favorite.id }.note)
    }

    @Test fun failedFavoriteWriteDoesNotOfferToInsertTheMealAgain() = runTest {
        val unavailable = MealTemplateRepository(folder.newFolder(), clock, dispatcher)
        val model = MealCopyViewModel(repo, unavailable, clock)
        model.copyMeal(source)
        model.edit { it.copy(saveAsFavorite = true) }
        model.save()
        runCurrent()
        assertEquals(R.string.quick_saved_favorites_error, model.state.value.notice)
        assertFalse(model.state.value.open)
        assertNull(model.state.value.draft)
        model.save()
        runCurrent()
        assertEquals(1, repo.count())
    }

    @Test fun confirmationCanFavoriteANewDescriptionOnlyMealWithoutFillingUnknowns() = runTest {
        val log = FoodLog(description = "snack")
        NutritionDraftHolder.put(log)
        val confirm = NutritionConfirmViewModel(repo, templates)
        confirm.init(null)
        runCurrent()
        confirm.saveAsFavorite.value = true
        var saved = false
        confirm.save { saved = true }
        runCurrent()
        assertTrue(saved)
        assertFalse(confirm.favoriteFailed)
        val favorite = vm.favorites.first().single()
        assertEquals(log.id.toString(), favorite.sourceMealId)
        assertNull(favorite.sodiumMg)
        assertNull(favorite.calories)
        assertNull(repo.findById(log.id)?.sodiumMg)
    }

    @Test fun summaryAndTrendDistinguishMissingFromZeroAndExcludeTomorrow() {
        val today = LocalDate.now(clock)
        val unknown = FoodLog(timestamp = clock.instant())
        val future = source.copy(timestamp = today.plusDays(1).atStartOfDay(clock.zone).toInstant())
        val logs = listOf(future, unknown, source)
        val empty = nutritionSummary(logs, 2000, clock.zone, today)
        assertEquals(listOf(unknown), empty.today)
        assertNull(empty.todayCalories)
        assertNull(empty.todaySodiumMg)
        assertNull(empty.todayProteinG)
        assertNull(empty.last7DaysSodium.last().sodiumMg)
        assertEquals(600.0, empty.last7DaysSodium[5].sodiumMg)
        val zero = FoodLog(timestamp = clock.instant(), sodiumMg = 0.0, calories = 45.0)
        val result = nutritionSummary(logs + zero, 2000, clock.zone, today)
        assertEquals(45.0, result.todayCalories)
        assertEquals(0.0, result.todaySodiumMg)
        assertEquals(0.0, result.last7DaysSodium.last().sodiumMg)
        assertNull(result.todaySodiumLow)
        assertNull(result.todaySodiumHigh)
    }
}
