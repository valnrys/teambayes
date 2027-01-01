/**
 * Turns the app's version name (`major.minor.patch`) into the `versionCode` Google Play needs.
 *
 * The code is `major * 10000 + minor * 100 + patch`. The rules keep two promises: two
 * different names never give the same code, and a later version never gets a lower code.
 * That is why the name must be exactly three plain numbers (no leading zeros, no signs),
 * minor and patch must be 0 to 99, and the result must fit what Play accepts (1 to
 * 2,100,000,000). Plain Kotlin, no Gradle types, so a unit test can reach it.
 */
object AppVersion {
    const val MAX_CODE = 2_100_000_000
    const val MAX_MAJOR = 209_999

    private val shape = Regex("""(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)""")

    /** @throws IllegalArgumentException with a message that says what to change. */
    fun code(name: String): Int {
        val parts = shape.matchEntire(name)?.destructured?.toList()
            ?: throw IllegalArgumentException(
                "Version name \"$name\" must be exactly three whole numbers like 0.1.0 " +
                    "(major.minor.patch), with no leading zeros, signs or extra parts. " +
                    "Minor and patch must each be 0 to 99."
            )
        // Too long for a Long means far too big; say so the same way as any other bad part.
        val (major, minor, patch) = parts.map { it.toLongOrNull() ?: Long.MAX_VALUE }
        require(minor <= 99 && patch <= 99) {
            "Version name \"$name\": minor and patch must each be 0 to 99, because the code is " +
                "major * 10000 + minor * 100 + patch."
        }
        require(major <= MAX_MAJOR) {
            "Version name \"$name\": major must be at most $MAX_MAJOR, so the code stays within Google Play's limit of $MAX_CODE."
        }
        val code = major * 10_000 + minor * 100 + patch
        require(code >= 1) { "Version name \"$name\" gives versionCode 0, which Google Play rejects. Use 0.0.1 or higher." }
        return code.toInt()
    }
}
