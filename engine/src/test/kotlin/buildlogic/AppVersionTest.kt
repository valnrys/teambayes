package buildlogic

import AppVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Tests the app's version-name rules. The real file is `buildSrc/src/main/kotlin/AppVersion.kt`.
 * The copy this test compiles against is generated into `engine/build/generated/appversion/`
 * by the `copyAppVersionForTest` task: edits there are overwritten, so edit the buildSrc file.
 * Run `./gradlew :engine:test` once so the IDE can see the generated copy.
 */
class AppVersionTest {

    @Test
    fun `known names give known codes`() {
        assertEquals(1, AppVersion.code("0.0.1"))
        assertEquals(100, AppVersion.code("0.1.0"))
        assertEquals(101, AppVersion.code("0.1.1"))
        assertEquals(199, AppVersion.code("0.1.99"))
        assertEquals(200, AppVersion.code("0.2.0"))
        assertEquals(10_000, AppVersion.code("1.0.0"))
        assertEquals(2_099_999_999, AppVersion.code("209999.99.99"))
    }

    @Test
    fun `a later version always gets a higher code`() {
        val names = buildList {
            for (major in listOf(0, 1, 2, 10)) for (minor in listOf(0, 1, 2, 50, 99)) for (patch in listOf(0, 1, 2, 98, 99)) {
                if (major + minor + patch > 0) add(Triple(major, minor, patch))
            }
        }
        val sorted = names.sortedWith(compareBy({ it.first }, { it.second }, { it.third }))
        val codes = sorted.map { (a, b, c) -> AppVersion.code("$a.$b.$c") }
        assertTrue(codes.zipWithNext().all { (x, y) -> x < y }, "codes must strictly rise with the version")
    }

    @Test
    fun `malformed names are refused with the rule in the message`() {
        for (bad in listOf("", "1", "1.2", "1.2.3.4", "0.1.0.1", "01.2.3", "0.01.0", "0.1.00", "-1.0.0", "0.2.-1", "+1.0.0",
            "1.2.x", "1.2.3-rc1", " 1.2.3", "1.2.3 ", "1..3", "1.2.", "v1.2.3", "٣.0.0")) {
            val e = assertFailsWith<IllegalArgumentException>("'$bad'") { AppVersion.code(bad) }
            assertTrue("three whole numbers" in e.message!!, e.message)
        }
    }

    @Test
    fun `limits are enforced`() {
        assertFailsWith<IllegalArgumentException> { AppVersion.code("0.100.0") }.also { assertTrue("0 to 99" in it.message!!) }
        assertFailsWith<IllegalArgumentException> { AppVersion.code("0.0.100") }.also { assertTrue("0 to 99" in it.message!!) }
        assertFailsWith<IllegalArgumentException> { AppVersion.code("210000.0.0") }.also { assertTrue("major" in it.message!!) }
        assertFailsWith<IllegalArgumentException> { AppVersion.code("99999999999999999999.0.0") }
        assertFailsWith<IllegalArgumentException> { AppVersion.code("0.0.0") }.also { assertTrue("rejects" in it.message!!) }
    }
}
