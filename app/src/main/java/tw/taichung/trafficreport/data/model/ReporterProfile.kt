package tw.taichung.trafficreport.data.model

data class ReporterProfile(
    val fullName: String = "",
    val nationalId: String = "",
    val phone: String = "",
    val email: String = "",
    val address: String = "",
    val defaultTrimPaddingSeconds: Int = 10,
    val targetMaxVideoSizeMb: Int = 45
) {
    fun isComplete(): Boolean {
        return fullName.isNotBlank() &&
            isValidTaiwanIdOrArc(nationalId) &&
            phone.filter { it.isDigit() }.length >= 7 &&
            email.contains("@")
    }

    companion object {
        private val LETTER_MAP = mapOf(
            'A' to 10, 'B' to 11, 'C' to 12, 'D' to 13, 'E' to 14, 'F' to 15,
            'G' to 16, 'H' to 17, 'I' to 34, 'J' to 18, 'K' to 19, 'L' to 20,
            'M' to 21, 'N' to 22, 'O' to 35, 'P' to 23, 'Q' to 24, 'R' to 25,
            'S' to 26, 'T' to 27, 'U' to 28, 'V' to 29, 'W' to 32, 'X' to 30,
            'Y' to 31, 'Z' to 33
        )

        /**
         * Validates Taiwan National ID (e.g. A123456789) and new/old Resident Certificate (ARC)
         * using the official Ministry of the Interior checksum algorithm.
         */
        fun isValidTaiwanIdOrArc(raw: String): Boolean {
            val id = raw.trim().uppercase()
            if (id.length != 10) return false
            val firstCode = LETTER_MAP[id[0]] ?: return false

            val secondChar = id[1]
            val secondDigit: Int = when {
                secondChar in setOf('1', '2', '8', '9') -> secondChar - '0'
                secondChar in setOf('A', 'B', 'C', 'D') -> (LETTER_MAP[secondChar] ?: return false) % 10
                else -> return false
            }

            if (!id.substring(2).all { it.isDigit() }) return false

            val weights = intArrayOf(1, 9, 8, 7, 6, 5, 4, 3, 2, 1, 1)
            val digits = intArrayOf(
                firstCode / 10,
                firstCode % 10,
                secondDigit,
                id[2] - '0',
                id[3] - '0',
                id[4] - '0',
                id[5] - '0',
                id[6] - '0',
                id[7] - '0',
                id[8] - '0',
                id[9] - '0'
            )
            var sum = 0
            for (i in weights.indices) {
                sum += digits[i] * weights[i]
            }
            return sum % 10 == 0
        }
    }
}
