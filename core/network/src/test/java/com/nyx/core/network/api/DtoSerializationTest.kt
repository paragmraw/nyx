package com.nyx.core.network.api

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DtoSerializationTest {
  private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

  @Test
  fun `auth response follows backend wire names`() {
    val response = json.decodeFromString<AuthResponse>(
      """{"accessToken":"a","refreshToken":"r","tokenType":"bearer","expiresIn":3600,"user":{"id":"u1","username":"nyx-user","displayName":"Nyx User"}}"""
    )
    assertEquals("u1", response.user.id)
    assertEquals("nyx-user", response.user.username)
    assertEquals(3_600L, response.expiresIn)
    val encoded = json.encodeToString(response)
    assertFalse(encoded.contains("email"))
    assertFalse(encoded.contains("avatarUrl"))
    assertFalse(encoded.contains("recoveryCode"))
  }

  @Test
  fun `passkey DTOs round-trip wire JSON cleanly`() {
    val beginReq = PasskeyBeginRequest(username = "alice", deviceLabel = "Pixel 9")
    assertEquals(
      beginReq,
      json.decodeFromString<PasskeyBeginRequest>(json.encodeToString(beginReq))
    )
    val beginNullReq = PasskeyBeginRequest(username = null, deviceLabel = "Pixel 9")
    assertFalse(json.encodeToString(beginNullReq).contains("username"))
    val beginResp = json.decodeFromString<PasskeyBeginResponse>(
      """{"flow":"register","challengeId":"c1","optionsJson":"{}","expiresIn":300}"""
    )
    assertEquals("register", beginResp.flow)
    assertEquals("c1", beginResp.challengeId)

    val registerOptsReq = PasskeyRegisterOptionsRequest(
      username = "alice",
      displayName = "Alice",
      deviceLabel = "Pixel 9"
    )
    assertEquals(
      registerOptsReq,
      json.decodeFromString<PasskeyRegisterOptionsRequest>(json.encodeToString(registerOptsReq))
    )

    val authOptsReq = PasskeyAuthenticateOptionsRequest(username = null)
    val encodedAuthOpts = json.encodeToString(authOptsReq)
    assertFalse(encodedAuthOpts.contains("username"))
    assertNull(json.decodeFromString<PasskeyAuthenticateOptionsRequest>("{}").username)

    val optionsResp = json.decodeFromString<PasskeyOptionsResponse>(
      """{"challengeId":"chal-1","optionsJson":"{\"rp\":{\"id\":\"nyx.parag.tech\"}}","expiresIn":300}"""
    )
    assertEquals("chal-1", optionsResp.challengeId)
    assertEquals(300L, optionsResp.expiresIn)

    val verifyReq = PasskeyVerifyRequest("chal-1", """{"id":"cred-1"}""", "Pixel 9")
    assertEquals(
      verifyReq,
      json.decodeFromString<PasskeyVerifyRequest>(json.encodeToString(verifyReq))
    )

    val regResp = json.decodeFromString<PasskeyRegistrationResponse>(
      """
      {
        "accessToken":"acc-1",
        "refreshToken":"ref-1",
        "tokenType":"bearer",
        "expiresIn":3600,
        "user":{"id":"u1","username":"alice","displayName":"Alice"},
        "passkey":{
          "id":"pk-1",
          "credentialId":"cred-id-b64",
          "deviceLabel":"Pixel 9",
          "transports":["internal","hybrid"],
          "createdAt":"2026-12-26T07:00:00Z",
          "lastUsedAt":"2026-12-26T07:05:00Z"
        }
      }
      """.trimIndent()
    )
    assertEquals("pk-1", regResp.passkey?.id)
    assertEquals(listOf("internal", "hybrid"), regResp.passkey?.transports)
    val authConverted = regResp.toAuthResponse()
    assertEquals("acc-1", authConverted.accessToken)
    assertEquals("alice", authConverted.user.username)

    val device = json.decodeFromString<LinkedDeviceSummary>(
      """{"id":"fam-1","deviceLabel":"Pixel Tablet","createdAt":"2026-12-26T07:00:00Z","lastUsedAt":null}"""
    )
    assertEquals("fam-1", device.id)
    assertEquals("Pixel Tablet", device.deviceLabel)
    assertNull(device.lastUsedAt)
  }

  @Test
  fun `pairing DTOs round-trip wire JSON cleanly`() {
    val createReq = PairingCreateRequest("Pixel Tablet")
    assertEquals(
      createReq,
      json.decodeFromString<PairingCreateRequest>(json.encodeToString(createReq))
    )

    val createResp = json.decodeFromString<PairingCreateResponse>(
      """
      {
        "pairingId":"pair-1",
        "shortCode":"ABCD-EFGH",
        "qrPayload":"nyx://pair?v=1&id=pair-1&token=qt&code=ABCDEFGH",
        "pollToken":"pt-1",
        "expiresAt":"2026-12-26T07:02:30Z",
        "expiresIn":150
      }
      """.trimIndent()
    )
    assertEquals("pair-1", createResp.pairingId)
    assertEquals("ABCD-EFGH", createResp.shortCode)
    assertEquals(150L, createResp.expiresIn)

    val lookupReqCode = PairingLookupRequest(shortCode = "ABCDEFGH")
    val encodedCode = json.encodeToString(lookupReqCode)
    assertFalse(encodedCode.contains("pairingId"))
    assertFalse(encodedCode.contains("qrToken"))
    assertEquals(lookupReqCode, json.decodeFromString<PairingLookupRequest>(encodedCode))

    val lookupResp = json.decodeFromString<PairingLookupResponse>(
      """{"pairingId":"pair-1","deviceLabel":"Pixel Tablet","shortCode":"ABCD-EFGH","expiresAt":"2026-12-26T07:02:30Z","expiresIn":135}"""
    )
    assertEquals("Pixel Tablet", lookupResp.deviceLabel)
    assertEquals(135L, lookupResp.expiresIn)

    val approveResp = json.decodeFromString<PairingApproveResponse>(
      """{"pairingId":"pair-1","status":"approved","deviceLabel":"Pixel Tablet","familyId":"fam-2"}"""
    )
    assertEquals("approved", approveResp.status)
    assertEquals("fam-2", approveResp.familyId)

    val pendingStatus = json.decodeFromString<PairingStatusResponse>(
      """{"status":"pending","expiresIn":120}"""
    )
    assertEquals("pending", pendingStatus.status)
    assertNull(pendingStatus.tokens)

    val approvedStatus = json.decodeFromString<PairingStatusResponse>(
      """
      {
        "status":"approved",
        "expiresIn":0,
        "tokens":{"accessToken":"acc-2","refreshToken":"ref-2","tokenType":"bearer","expiresIn":3600,"user":{"id":"u1","username":"alice"}}
      }
      """.trimIndent()
    )
    assertEquals("approved", approvedStatus.status)
    assertEquals("acc-2", approvedStatus.tokens?.accessToken)
  }

  @Test
  fun `sync envelopes preserve typed payload and lowercase statuses`() {
    val payload = JsonObject(
      mapOf("id" to JsonPrimitive("task-1"), "sortOrder" to JsonPrimitive(2), "isPinned" to JsonPrimitive(0))
    )
    val change = PushChange("tasks", "task-1", 4, 1234, false, payload)
    val request = PushRequest("device-1", listOf(change))
    val encoded = json.encodeToString(request)
    assertFalse(encoded.contains("\"sortOrder\":\"2\""))
    assertEquals(change, json.decodeFromString<PushRequest>(encoded).changes.single())

    val conflict = json.decodeFromString<PushResult>(
      """{"entityType":"tasks","entityId":"task-1","status":"conflict","version":5,"change":{"entityType":"tasks","entityId":"task-1","version":5,"updatedAtMillis":1300,"deleted":false,"payload":{"id":"task-1"}}}"""
    )
    assertEquals(PushStatus.CONFLICT, conflict.status)
    assertEquals(5L, conflict.change?.version)
  }

  @Test
  fun `realtime event contains invalidation metadata only`() {
    val event = json.decodeFromString<RealtimeSyncEvent>(
      """{"type":"sync","cursor":42,"originClientId":"device-2"}"""
    )
    assertEquals(42L, event.cursor)
    assertEquals("device-2", event.originClientId)
  }
}
