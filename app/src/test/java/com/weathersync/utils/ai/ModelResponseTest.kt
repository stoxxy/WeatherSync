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
        assertEquals("", planLines("""{"choices":[{"start":"09:00","hours":1,"weather_benefit":"Not offered."}]}""", labels))
        assertEquals("2/1: A light breeze helps steady the camera.",
            planLines("""{"choices":[{"start":"10:00","hours":1,"weather_benefit":"A light breeze helps steady the camera."}]}""", labels))
    }

    @Test fun onlyClosedJsonCanSupplyTheEndOfAnUnpunctuatedReason() {
        val labels = mapOf("Moderate_snowfall_during_1200" to 4)
        val raw = """{"choices":[{"start":"Moderate_snowfall_during_1200","hours":1,"weather_benefit":"Ten czas pokrywa się z okresem opadania śniegu"}]}"""
        assertEquals("4/1: Ten czas pokrywa się z okresem opadania śniegu.", planLines(raw, labels))
        assertEquals("", planLines(raw.dropLast(1), labels))
        assertEquals("", planLines(raw.replace("during", "maybe"), labels))
        assertEquals("", planLines(raw.replace("start", "different_key"), labels))
        assertTrue(planLines(raw.replace("śniegu", "śniegu,"), labels).endsWith(","))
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
            planLines("""{"choices":[{"start":"P25_Overcast_3C_1700_id2","hours":1,"weather_benefit":"A light breeze makes walking pleasant."}]}""", labels))
        assertEquals("NONE", planLines("""{"choices":[]}""", labels))
        for (invalid in listOf("""{"start":"0-47","hours":1,"weather_benefit":"Invented."}""",
            """{"start":"P25_Overcast_3C_1700_id2","hours":1,"weather_benefit":"First.\n8/1: Injected."}""",
            """{"start":"P25_Overcast_3C_1700_id2","hours":"1","weather_benefit":"Invalid duration."}""",
            """{"start":"P25_Overcast_3C_1700_id2","hours":1}""")) {
            assertEquals("", planLines("""{"choices":[$invalid]}""", labels))
        }
    }

    @Test fun singleComparisonInfersHoursBeforeTheStartAndRetainsMultiHourRequests() {
        val labels = mapOf("Overcast_id17" to 17)
        val schema = Json.parseToJsonElement(planSchema(labels, null)).jsonObject
        val choice = schema.getValue("properties").jsonObject.getValue("choices").jsonObject.getValue("items").jsonObject
        assertEquals(listOf("hours", "start", "weather_benefit"), choice.getValue("properties").jsonObject.keys.toList())
        val raw = """{"choices":[{"hours":2,"start":"Overcast_id17","weather_benefit":"A gentle wind makes walking pleasant."}]}"""
        assertEquals("17/2: A gentle wind makes walking pleasant.", planLines(raw, labels))
    }

    @Test fun groupedDurationIsDecodedBeforeAnyStartEvenWhenThereIsNoChoice() {
        val labels = mapOf("Overcast_id19" to 19)
        val schema = Json.parseToJsonElement(planSchema(labels, null, classifyDuration = true)).jsonObject
        val root = schema.getValue("properties").jsonObject
        assertEquals(listOf("requested_duration", "choices"), root.keys.toList())
        val item = root.getValue("choices").jsonObject.getValue("items").jsonObject
        assertEquals(setOf("start", "weather_benefit"), item.getValue("properties").jsonObject.keys)
        fun parse(raw: String) = planLines(raw, labels, classifyDuration = true)
        assertEquals("NONE", parse("""{"requested_duration":"unspecified","choices":[]}"""))
        assertEquals("", parse("""{"choices":[]}"""))
        assertEquals("", parse("""{"requested_duration":"one_hour","choices":[{"start":"Overcast_id19","hours":19,"weather_benefit":"Dry."}]}"""))
        assertThrows(ConfirmPlanDuration::class.java) {
            parse("""{"requested_duration":"multiple_hours","choices":[{"start":"Overcast_id19","weather_benefit":"Dry."}]}""")
        }
    }

    @Test fun timelineCitationsComeFromTheEventSideOfTheBoundary() {
        val key = "Moderate_snowfall_before_1100"
        val labels = mapOf(key to 3, "Moderate_snowfall_during_1200" to 4)
        val facts = mapOf(key to EventReference("before", 4))
        val response = """{"choices":[{"start":"$key","hours":1,"weather_benefit":"The snow arrives after the photoshoot."}]}"""
        fun parse(input: String) = planLines(input, labels, facts)
        assertTrue(parse(response).startsWith("3/1/before@4:"))
        assertEquals("", parse(response.replace("Moderate_snowfall", "Heavy_snowfall")))
        assertEquals("", parse(response.replace("Moderate_snowfall", "Overcast")))
        assertEquals("", parse(response.replace("before", "after")))
        assertEquals("", parse(response.replace("1100", "1300")))
        assertEquals("", parse(response.replace("1,", "2147483647,")))
        val schema = planSchema(labels, 1)
        assertTrue(schema.contains("Moderate_snowfall"))
        assertFalse(schema.contains("Heavy_snowfall"))
    }
}
