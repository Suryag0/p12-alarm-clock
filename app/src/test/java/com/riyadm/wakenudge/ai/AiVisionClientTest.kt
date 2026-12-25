package com.riyadm.wakenudge.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiVisionClientTest {
    @Test fun `plain JSON verdict passes`() {
        val v = AiVisionClient.parseVerdict("""{"pass": true, "reason": "Bed is made"}""").getOrThrow()
        assertTrue(v.pass)
        assertEquals("Bed is made", v.reason)
    }

    @Test fun `plain JSON verdict fails`() {
        val v = AiVisionClient.parseVerdict("""{"pass": false, "reason": "Blanket is bunched up"}""").getOrThrow()
        assertFalse(v.pass)
        assertEquals("Blanket is bunched up", v.reason)
    }

    @Test fun `fenced JSON is accepted`() {
        val reply = "```json\n{\"pass\": true, \"reason\": \"Toothbrush visible\"}\n```"
        val v = AiVisionClient.parseVerdict(reply).getOrThrow()
        assertTrue(v.pass)
        assertEquals("Toothbrush visible", v.reason)
    }

    @Test fun `fenced JSON without language tag is accepted`() {
        val v = AiVisionClient.parseVerdict("```\n{\"pass\": false, \"reason\": \"No person\"}\n```").getOrThrow()
        assertFalse(v.pass)
        assertEquals("No person", v.reason)
    }

    @Test fun `extra text around the JSON is tolerated`() {
        val reply = "Sure! Here is my check: {\"pass\": true, \"reason\": \"Looks tidy\"} Hope that helps."
        val v = AiVisionClient.parseVerdict(reply).getOrThrow()
        assertTrue(v.pass)
        assertEquals("Looks tidy", v.reason)
    }

    @Test fun `earlier object without pass is skipped`() {
        val reply = """{"note": "checking"} then {"pass": false, "reason": "Clothes on bed"} done"""
        val v = AiVisionClient.parseVerdict(reply).getOrThrow()
        assertFalse(v.pass)
        assertEquals("Clothes on bed", v.reason)
    }

    @Test fun `braces inside strings do not break extraction`() {
        val v = AiVisionClient.parseVerdict("""{"pass": true, "reason": "Bed {made} nicely"}""").getOrThrow()
        assertTrue(v.pass)
        assertEquals("Bed {made} nicely", v.reason)
    }

    @Test fun `string true and false are accepted`() {
        assertTrue(AiVisionClient.parseVerdict("""{"pass": "true", "reason": "ok"}""").getOrThrow().pass)
        assertFalse(AiVisionClient.parseVerdict("""{"pass": "False", "reason": "no"}""").getOrThrow().pass)
    }

    @Test fun `missing reason falls back to empty string`() {
        assertEquals("", AiVisionClient.parseVerdict("""{"pass": true}""").getOrThrow().reason)
        assertEquals("", AiVisionClient.parseVerdict("""{"pass": false, "reason": null}""").getOrThrow().reason)
    }

    @Test fun `garbage is a failure and never a pass`() {
        assertTrue(AiVisionClient.parseVerdict("I think the bed looks great!").isFailure)
        assertTrue(AiVisionClient.parseVerdict("").isFailure)
        assertTrue(AiVisionClient.parseVerdict("{not json at all}").isFailure)
        assertTrue(AiVisionClient.parseVerdict("""{"reason": "no verdict key"}""").isFailure)
    }

    @Test fun `non-boolean pass values are failures`() {
        assertTrue(AiVisionClient.parseVerdict("""{"pass": "maybe"}""").isFailure)
        assertTrue(AiVisionClient.parseVerdict("""{"pass": 1}""").isFailure)
        assertTrue(AiVisionClient.parseVerdict("""{"pass": null}""").isFailure)
    }

    @Test fun `chat content is read from choices`() {
        val body = """{"choices":[{"message":{"role":"assistant","content":"{\"pass\": true, \"reason\": \"ok\"}"}}]}"""
        assertEquals("""{"pass": true, "reason": "ok"}""", AiVisionClient.parseChatContent(body))
        assertTrue(extractVerdict(body).getOrThrow().pass)
    }

    @Test fun `chat content as array of parts is joined`() {
        val body = """{"choices":[{"message":{"content":[{"type":"text","text":"{\"pass\": false,"},{"type":"text","text":"\"reason\":\"too dark\"}"}]}}]}"""
        val v = extractVerdict(body).getOrThrow()
        assertFalse(v.pass)
        assertEquals("too dark", v.reason)
    }

    @Test fun `api error body gives a readable failure`() {
        val body = """{"error":{"message":"model not found","type":"invalid_request_error"}}"""
        assertNull(AiVisionClient.parseChatContent(body))
        val failure = extractVerdict(body).exceptionOrNull()
        assertEquals("model not found", failure?.message)
        assertNull(AiVisionClient.parseChatContent("not json"))
        assertNull(AiVisionClient.parseApiError("not json"))
    }

    @Test fun `url trims trailing slashes and adds a scheme when missing`() {
        assertEquals("https://api.openai.com/v1/chat/completions", AiVisionClient.chatCompletionsUrl("https://api.openai.com/v1/"))
        assertEquals("https://api.openai.com/v1/chat/completions", AiVisionClient.chatCompletionsUrl("  https://api.openai.com/v1//  "))
        assertEquals("http://192.168.1.5:8080/v1/chat/completions", AiVisionClient.chatCompletionsUrl("http://192.168.1.5:8080/v1"))
        assertEquals("https://api.openai.com/v1/chat/completions", AiVisionClient.chatCompletionsUrl("api.openai.com/v1"))
        assertTrue(runCatching { AiVisionClient.chatCompletionsUrl("   ") }.isFailure)
    }

    @Test fun `vision request body has model, prompt and data-URI image`() {
        val json = Json.parseToJsonElement(AiVisionClient.buildVisionRequestBody("gpt-4o-mini", "Is it made?", "QUJD"))
        assertEquals("gpt-4o-mini", json.jsonObject["model"]!!.jsonPrimitive.content)
        val message = json.jsonObject["messages"]!!.jsonArray[0].jsonObject
        assertEquals("user", message["role"]!!.jsonPrimitive.content)
        val content = message["content"]!!.jsonArray
        assertEquals("text", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Is it made?", content[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("image_url", content[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("data:image/jpeg;base64,QUJD", content[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content)
    }

    @Test fun `text request body is a plain user message`() {
        val json = Json.parseToJsonElement(AiVisionClient.buildTextRequestBody("m", "ping"))
        assertEquals("m", json.jsonObject["model"]!!.jsonPrimitive.content)
        val message = json.jsonObject["messages"]!!.jsonArray[0].jsonObject
        assertEquals("user", message["role"]!!.jsonPrimitive.content)
        assertEquals("ping", message["content"]!!.jsonPrimitive.content)
    }
}
