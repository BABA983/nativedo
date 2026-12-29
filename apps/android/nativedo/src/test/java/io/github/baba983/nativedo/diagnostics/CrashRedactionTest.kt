package io.github.baba983.nativedo.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

internal class CrashRedactionTest {
    @Test
    fun messagesKeepTheirShapeWithoutReaderOrSessionData() {
        assertEquals(
            "GET https://linux.do/<redacted> failed for <email> from <ip>, cookie _t=<redacted>, " +
                "mention @<user>, token <redacted>; cf_clearance=<redacted> for <ip>",
            CrashReports.redact(
                "GET https://reader:pass@linux.do/u/secret_reader.json?api_key=k9 failed for reader@example.com " +
                    "from 203.0.113.7, cookie _t=abcSECRET42, mention @secret_reader, " +
                    "token a1b2c3d4e5f6a7b8c9d0e1f2a3b4; cf_clearance=Zx9Q81aa7 for 2001:db8:0:0:0:0:0:1",
            ),
        )
    }
}
