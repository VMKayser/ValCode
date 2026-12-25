package dev.valcode.ide

import dev.valcode.ide.marketplace.OpenVsxClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenVsxClientTest {

    @Test
    fun parses_open_vsx_search_payload_and_skips_incomplete_entries() {
        val sampleJson = """
            {
              "offset": 0,
              "totalSize": 2,
              "extensions": [
                {
                  "namespace": "dracula-theme",
                  "name": "theme-dracula",
                  "displayName": "Dracula Official",
                  "description": "Official Dracula Theme for VS Code",
                  "version": "2.25.1",
                  "downloadCount": 8450123,
                  "averageRating": 4.9,
                  "verified": true,
                  "files": {
                    "download": "https://open-vsx.org/api/dracula-theme/theme-dracula/2.25.1/file/dracula-theme.theme-dracula-2.25.1.vsix"
                  }
                },
                {
                  "namespace": "publisher",
                  "name": "cat-syntax",
                  "version": "1.0.0",
                  "downloadCount": 1200,
                  "files": {
                    "download": "https://open-vsx.org/api/publisher/cat-syntax/1.0.0/file/cat.vsix"
                  }
                },
                {
                  "namespace": "broken",
                  "name": "no-https",
                  "files": {
                    "download": "http://insecure.example/bad.vsix"
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = OpenVsxClient.parseSearchJson(sampleJson)
        assertEquals(2, parsed.size)

        val dracula = parsed[0]
        assertEquals("dracula-theme.theme-dracula", dracula.id)
        assertEquals("Dracula Official", dracula.displayName)
        assertEquals("2.25.1", dracula.version)
        assertTrue(dracula.verified)
        assertEquals(4.9, dracula.averageRating!!, 0.001)

        val second = parsed[1]
        assertEquals("cat-syntax", second.displayName)
        assertNull(second.averageRating)

        assertEquals(listOf(second, dracula), OpenVsxClient.exactFirst(parsed, second))
        assertEquals(parsed, OpenVsxClient.exactFirst(parsed, null))
    }
}
