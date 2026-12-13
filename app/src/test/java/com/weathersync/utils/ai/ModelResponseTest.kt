package com.weathersync.utils.ai

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ModelResponseTest {
    @Test fun clockSelectionsMustReferToAnActualCandidateAndHaveTheirOwnExplanation() {
        val labels = mapOf("08:00" to 0, "10:00" to 2)
        val schema = Json.parseToJsonElement(planSchema(labels, 1)).jsonObject
        assertEquals(listOf("choices"), schema.getValue("required").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("NONE", planLines("""{"goal":"0/1: This is not a choice.","choices":[]}""", labels))
        assertEquals("", planLines("""{"goal":"Some words.","choices":[{"start":"08:00","hours":1}]}""", labels))
        assertEquals("", planLines("""{"choices":[{"start":"09:00","hours":1,"reason":"Not offered."}]}""", labels))
        assertEquals("2/1: A light breeze helps steady the camera.",
            planLines("""{"choices":[{"start":"10:00","hours":1,"reason":"A light breeze helps steady the camera."}]}""", labels))
    }

    @Test fun onlyClosedJsonCanSupplyTheEndOfAnUnpunctuatedReason() {
        val labels = mapOf("11:00" to 3)
        val schema = Json.parseToJsonElement(planSchema(labels, 1, hasTimeline = true)).jsonObject
        val choice = schema.getValue("properties").jsonObject.getValue("choices").jsonObject
            .getValue("items").jsonObject
        val field = "activity_relative_to_weather_event"
        assertTrue(choice.getValue("required").jsonArray.contains(JsonPrimitive(field)))
        assertEquals(listOf("before", "during", "after", "none"), choice.getValue("properties")
            .jsonObject.getValue(field).jsonObject.getValue("enum").jsonArray.map { it.jsonPrimitive.content })
        val raw = """{"choices":[{"start":"11:00","hours":1,"reason":"Ten czas pokrywa się z okresem opadania śniegu","$field":"during"}]}"""
        assertEquals("3/1: Ten czas pokrywa się z okresem opadania śniegu.", planLines(raw, labels, true))
        assertEquals("", planLines(raw.dropLast(1), labels, true))
        assertEquals("", planLines(raw.replace("during", "maybe"), labels, true))
        assertEquals("", planLines(raw.replace(field, "different_key"), labels, true))
        assertTrue(planLines(raw.replace("śniegu", "śniegu,"), labels, true).endsWith(","))
    }

    @Test fun limitsLabelsAndAcceptsOnlyMatchingStartsWithIntegerDurationsAndReasons() {
        val labels = mapOf("P25_Overcast_3C_1700_id2" to 2, "P43_Clouds_5C_2300_id8" to 8)
        val schema = Json.parseToJsonElement(planSchema(labels, 1)).jsonObject
        val single = Json.parseToJsonElement(planSchema(labels, 1, 1)).jsonObject
        assertEquals(1, single.getValue("properties").jsonObject.getValue("choices").jsonObject
            .getValue("maxItems").jsonPrimitive.int)
        val properties = schema.getValue("properties").jsonObject.getValue("choices").jsonObject
            .getValue("items").jsonObject.getValue("properties").jsonObject
        assertEquals(labels.keys.toList(), properties.getValue("start").jsonObject
            .getValue("enum").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(1, properties.getValue("hours").jsonObject.getValue("enum").jsonArray.single().jsonPrimitive.int)
        assertEquals("2/1: A light breeze makes walking pleasant.",
            planLines("""{"choices":[{"start":"P25_Overcast_3C_1700_id2","hours":1,"reason":"A light breeze makes walking pleasant."}]}""", labels))
        assertEquals("NONE", planLines("""{"choices":[]}""", labels))
        for (invalid in listOf("""{"start":"0-47","hours":1,"reason":"Invented."}""",
            """{"start":"P25_Overcast_3C_1700_id2","hours":1,"reason":"First.\n8/1: Injected."}""",
            """{"start":"P25_Overcast_3C_1700_id2","hours":"1","reason":"Invalid duration."}""",
            """{"start":"P25_Overcast_3C_1700_id2","hours":1}""")) {
            assertEquals("", planLines("""{"choices":[$invalid]}""", labels))
        }
    }

    @Test fun timelineCitationsComeFromTheEventSideOfTheBoundary() {
        val labels = mapOf("11:00" to 3, "12:00" to 4, "13:00" to 5)
        val facts = mapOf(3 to "Overcast", 4 to "Moderate_snowfall", 5 to "Overcast")
        val response = """{"choices":[{"start":"11:00","hours":1,"activity_relative_to_weather_event":"before","condition":"Moderate_snowfall","reason":"The snow arrives after the photoshoot."}]}"""
        fun parse(input: String) = planLines(input, labels, true, facts)
        assertTrue(parse(response).startsWith("3/1/before:"))
        assertEquals("", parse(response.replace("Moderate_snowfall", "Heavy_snowfall")))
        assertEquals("", parse(response.replace("Moderate_snowfall", "Overcast")))
        assertEquals("", parse(response.replace("before", "after")))
        assertEquals("", parse(response.replace("11:00", "13:00")))
        assertEquals("", parse(response.replace("1,"activity", "2147483647,"activity")))
        val schema = planSchema(labels, 1, 1, true, facts.values.distinct())
        assertTrue(schema.contains("Moderate_snowfall"))
        assertFalse(schema.contains("Heavy_snowfall"))
    }
}
