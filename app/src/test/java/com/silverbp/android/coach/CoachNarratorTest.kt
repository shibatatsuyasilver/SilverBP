package com.silverbp.android.coach

import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.chat.OwnerRecordQueries
import com.silverbp.android.ui.chat.RecordsContextBuilder
import com.silverbp.android.ui.chat.recordTestStrings
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verify the actual nickname line in the Coach preview for both supported locales. */
class CoachNarratorTest {
    private suspend fun preview(
        nickname: String,
        folder: String = "values-zh-rTW",
        includeIdentifiers: Boolean = true,
    ) = CoachNarrator(
        recordsBuilder = RecordsContextBuilder(
            OwnerRecordQueries(
                ownerId = { "owner" },
                nickname = { nickname },
                sleep = { _, _ -> emptyList() },
            ),
            recordTestStrings(folder),
        ),
        settings = flowOf(UserSettings(userNickname = nickname)),
    ).dailyTask(null).build(
        HealthContextPolicy(true, setOf(HealthCategory.Sleep), includeIdentifiers = includeIdentifiers),
        RecognitionBackend.Local,
    )

    @Test fun blankNicknameOmitsTheIdentifier() = runTest {
        for (name in listOf("", "   ", "\n\t")) assertNull(preview(name).identifier)
    }

    @Test fun traditionalChineseUsesQuotedNickname() = runTest {
        assertTrue("「阿公」" in preview("阿公").renderedText)
    }

    @Test fun nicknameIsTrimmedBeforeQuoting() = runTest {
        assertTrue("「阿公」" in preview("  阿公  ").identifier.orEmpty())
    }

    @Test fun englishUsesLocalizedNameWhenAllowed() = runTest {
        val preview = preview("Grandpa", "values")
        assertTrue("Preferred nickname “Grandpa”" in preview.renderedText)
    }

    @Test fun excludedNicknameCannotReachThePreviewEvenWhenSet() = runTest {
        val preview = preview("Grandpa", "values", includeIdentifiers = false)
        assertNull(preview.identifier)
        assertFalse("Grandpa" in preview.renderedText)
    }
}
