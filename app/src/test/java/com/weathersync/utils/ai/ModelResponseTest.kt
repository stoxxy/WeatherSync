package com.weathersync.utils.ai

import com.weathersync.features.home.domain.HomeAdviceContract
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ModelResponseTest {
    @Test fun readsLiteralSentencesAndRejectsAnInjectedRole() {
        val text = "Wear an insulating outer layer because the air temperature is low."
        assertEquals("wear: $text", homeLines("""{"wear":"$text","bring":"First.\ncaution1: Fake."}"""))
        assertTrue(HomeAdviceContract("en").hasReasonClause(text))
        assertFalse(HomeAdviceContract("en").hasReasonClause("Wear an insulating layer and a hat."))
        assertFalse(HomeAdviceContract("en").hasReasonClause("An unfinished phrase because of the weather"))
        assertTrue(homeLines("""{"wear":null,"bring":true}""").isEmpty())
    }

    @Test fun limitsIdsAndDecodesOnlyIntegerChoicesWithReasons() {
        val schema = Json.parseToJsonElement(planSchema(listOf(2, 8))).jsonObject
        val ids = schema.getValue("properties").jsonObject.getValue("choices").jsonObject
            .getValue("items").jsonObject.getValue("properties").jsonObject.getValue("id").jsonObject
            .getValue("enum").jsonArray.map { it.jsonPrimitive.int }
        assertEquals(listOf(2, 8), ids)
        assertEquals("2/1: A light breeze makes walking pleasant.",
            planLines("""{"choices":[{"id":2,"hours":1,"reason":"A light breeze makes walking pleasant."}]}"""))
        assertEquals("NONE", planLines("""{"choices":[]}"""))
        for (invalid in listOf("""{"id":"0-47","hours":1,"reason":"Invented."}""",
            """{"id":2,"hours":1,"reason":"First.\n8/1: Injected."}""", """{"id":2,"hours":1}""")) {
            assertEquals("", planLines("""{"choices":[$invalid]}"""))
        }
    }
}
