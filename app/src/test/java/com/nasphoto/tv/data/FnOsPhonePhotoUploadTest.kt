/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.fn.FnOsException
import com.nasphoto.tv.data.fn.FnOsPhotoImportUncertain
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Test

class FnOsPhonePhotoUploadTest {
    private fun validate(reply: String) = validatePhotoImportReceipt(JSONObject(reply), "photo.jpg")

    @Test
    fun acceptsSinglePhotoInBothReplyFormats() {
        validate("""{"code":0,"data":{"list":[{"original_name":"photo.jpg","error":false}]}}""")
        validate("""{"errno":"0","data":[{"error":0}]}""")
        validate("""{"code":0,"data":[{"error":null}]}""")
        validate("""{"code":0,"data":[{"original_name":"photo.jpg"}]}""")
    }

    @Test
    fun explicitRejectionCanBeRetried() {
        assertThrows(FnOsException::class.java) { validate("""{"code":403}""") }
        for (reply in listOf(
            """{"code":0,"data":{"list":[{"error":"denied"}]}}""",
            """{"errno":0,"data":[{"error":true}]}""",
        )) {
            assertThrows(reply, FnOsPhotoRejected::class.java) { validate(reply) }
        }
    }

    @Test
    fun ambiguousResponseMustBeVerifiedBeforeAnyResubmission() {
        for (reply in listOf(
            """{"data":[{"error":false}]}""",
            """{"code":null,"data":[{"error":false}]}""",
            """{"code":false,"data":[{"error":false}]}""",
            """{"code":"unknown","data":[{"error":false}]}""",
            """{"code":0.5,"data":[{"error":false}]}""",
            """{"code":0,"data":{"list":[]}}""",
            """{"code":0,"data":[{}]}""",
            """{"code":0,"data":[{"error":false},{"error":true}]}""",
            """{"code":0,"data":[{"error":{}}]}""",
            """{"code":0,"data":[{"status":"failed"}]}""",
            """{"code":0,"data":[{"error":"0"}]}""",
            """{"code":0,"data":[{"error":"false"}]}""",
            """{"code":0,"data":[{"original_name":"other.jpg","error":false}]}""",
        )) {
            assertThrows(reply, FnOsPhotoImportUncertain::class.java) { validate(reply) }
        }
    }
}
