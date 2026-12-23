package com.ahcrazy.video2.core.dubbing

/**
 * Digits to Arabic words, for voices that cannot read numbers (the offline Supertonic voices). Cardinals up to 999 billion,
 * decimals, percent, a few currency symbols and clock times; very long digit strings (phone numbers, ids) and numbers with
 * leading zeros are read digit by digit. Standalone masculine forms: the counted noun is not known here.
 * [egyptian] picks colloquial forms ("تلاتة", "ميتين") instead of the standard ones ("ثلاثة", "مئتين").
 * Pure and unit-tested.
 */
object ArabicNumbers {
    private val msaUnits = listOf("صفر", "واحد", "اثنين", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة")
    private val msaTeens = listOf("عشرة", "أحد عشر", "اثنا عشر", "ثلاثة عشر", "أربعة عشر", "خمسة عشر", "ستة عشر", "سبعة عشر", "ثمانية عشر", "تسعة عشر")
    private val msaTens = listOf("", "", "عشرين", "ثلاثين", "أربعين", "خمسين", "ستين", "سبعين", "ثمانين", "تسعين")
    private val msaHundreds = listOf("", "مئة", "مئتين", "ثلاثمئة", "أربعمئة", "خمسمئة", "ستمئة", "سبعمئة", "ثمانمئة", "تسعمئة")
    /** Forms before "آلاف / ملايين" (3..10). */
    private val msaCounting = listOf("", "", "", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة", "عشرة")

    private val egyUnits = listOf("صفر", "واحد", "اتنين", "تلاتة", "اربعة", "خمسة", "ستة", "سبعة", "تمانية", "تسعة")
    private val egyTeens = listOf("عشرة", "احداشر", "اتناشر", "تلتاشر", "اربعتاشر", "خمستاشر", "ستاشر", "سبعتاشر", "تمنتاشر", "تسعتاشر")
    private val egyTens = listOf("", "", "عشرين", "تلاتين", "اربعين", "خمسين", "ستين", "سبعين", "تمانين", "تسعين")
    private val egyHundreds = listOf("", "مية", "ميتين", "تلتمية", "ربعمية", "خمسمية", "ستمية", "سبعمية", "تمنمية", "تسعمية")
    private val egyCounting = listOf("", "", "", "تلات", "اربع", "خمس", "ست", "سبع", "تمن", "تسع", "عشر")

    private const val MAX = 999_999_999_999L

    /** The number in words, or null when it is out of range (read it digit by digit instead). */
    fun cardinal(n: Long, egyptian: Boolean = false): String? {
        if (n < 0 || n > MAX) return null
        if (n == 0L) return if (egyptian) egyUnits[0] else msaUnits[0]
        val parts = ArrayList<String>()
        val billions = (n / 1_000_000_000).toInt()
        val millions = ((n / 1_000_000) % 1000).toInt()
        val thousands = ((n / 1000) % 1000).toInt()
        val rest = (n % 1000).toInt()
        if (billions > 0) parts += scaled(billions, "مليار", "مليارين", "مليارات", egyptian)
        if (millions > 0) parts += scaled(millions, "مليون", "مليونين", "ملايين", egyptian)
        if (thousands > 0) parts += scaled(thousands, "ألف", "ألفين", if (egyptian) "تلاف" else "آلاف", egyptian)
        if (rest > 0) parts += below1000(rest, egyptian)
        return parts.joinToString(" و")
    }

    private fun scaled(count: Int, one: String, two: String, plural: String, egyptian: Boolean): String = when {
        count == 1 -> one
        count == 2 -> two
        count in 3..10 -> (if (egyptian) egyCounting else msaCounting)[count] + " " + plural
        else -> below1000(count, egyptian) + " " + one
    }

    private fun below1000(n: Int, egyptian: Boolean): String {
        val units = if (egyptian) egyUnits else msaUnits
        val teens = if (egyptian) egyTeens else msaTeens
        val tens = if (egyptian) egyTens else msaTens
        val hundreds = if (egyptian) egyHundreds else msaHundreds
        val out = ArrayList<String>()
        val h = n / 100
        val r = n % 100
        if (h > 0) out += hundreds[h]
        if (r in 1..9) out += units[r]
        else if (r in 10..19) out += teens[r - 10]
        else if (r >= 20) {
            if (r % 10 > 0) out += units[r % 10]
            out += tens[r / 10]
        }
        return out.joinToString(" و")
    }

    private fun digitByDigit(digits: String, egyptian: Boolean): String =
        digits.map { (if (egyptian) egyUnits else msaUnits)[it - '0'] }.joinToString(" ")

    private fun words(digits: String, egyptian: Boolean): String {
        val clean = digits.filter { it.isDigit() }
        if (clean.length > 12 || (clean.length > 1 && clean.startsWith("0"))) return digitByDigit(clean, egyptian)
        return cardinal(clean.toLong(), egyptian) ?: digitByDigit(clean, egyptian)
    }

    private fun fraction(digits: String, egyptian: Boolean): String =
        if (digits.length <= 2 && !digits.startsWith("0")) words(digits, egyptian) else digitByDigit(digits, egyptian)

    private val time = Regex("(?<![\\d:.])([01]?\\d|2[0-3]):([0-5]\\d)(?![\\d:])")
    private val number = Regex("(?<![A-Za-z0-9])(?<![A-Za-z]-)(?:([\$€£])\\s?)?(\\d{1,3}(?:[,٬]\\d{3})+|\\d+)(?:[.٫](\\d+))?(\\s?[%٪\$€£])?(?![A-Za-z])")
    private val digitsAny = Regex("[0-9٠-٩۰-۹]")

    /** Every number in [text] written out; text without digits comes back unchanged. */
    fun spell(text: String, egyptian: Boolean = false): String {
        if (!digitsAny.containsMatchIn(text)) return text
        val ascii = StringBuilder(text.length)
        for (ch in text) ascii.append(if (ch.isDigit() && ch !in '0'..'9') Character.digit(ch, 10).takeIf { it >= 0 }?.toString() ?: ch.toString() else ch.toString())
        var t = ascii.toString()
        t = time.replace(t) { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            words(h.toString(), egyptian) + if (min == 0) "" else " و" + words(min.toString(), egyptian)
        }
        t = number.replace(t) { m ->
            val before = m.groupValues[1]
            val after = m.groupValues[4].trim()
            var spoken = words(m.groupValues[2].replace(",", "").replace("٬", ""), egyptian)
            if (m.groupValues[3].isNotEmpty()) spoken += " فاصلة " + fraction(m.groupValues[3], egyptian)
            val unit = when (before.ifEmpty { after }) {
                "%", "٪" -> if (egyptian) " في المية" else " بالمئة"
                "$" -> " دولار"
                "€" -> " يورو"
                "£" -> if (egyptian) " جنيه استرليني" else " جنيه إسترليني"
                else -> ""
            }
            spoken + unit
        }
        return t
    }
}

/** The plan with every digit of an Arabic dub written out (other languages are left alone). */
internal fun DubPlan.withSpelledNumbers(language: String?, egyptian: Boolean = false): DubPlan {
    if (language != "ar" && language?.startsWith("ar-") != true) return this
    return copy(lines = lines.map { l -> ArabicNumbers.spell(l.text, egyptian).let { if (it == l.text) l else l.copy(text = it) } })
}
