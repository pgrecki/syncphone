package pl.syncphone.core

/** Rozpoznaje jednorazowe kody i hasła, które nie powinny opuszczać telefonu. */
object Notes {
    private val number = Regex("(?<![\\p{L}\\d.,:/+-])(?:\\d{4,8}|\\d{3}[ -]\\d{3}|\\d{2}[ -]\\d{2}[ -]\\d{2}|[A-Z]{1,2}-\\d{4,8})(?![\\d:/]|[.,-]\\d|\\p{L})")
    private val word = Regex("(?<!\\p{L})(kod(?!eks|owan)|hasł|haseł|jednoraz|weryfik|autoryz|uwierzyteln|potwierdz|logowa|tokenu?(?!\\p{L})|pin(?!\\p{L})|otp(?!\\p{L})|2fa|one[- ]time|passcode|password|verif|code(?!\\p{L})|security code|sign[- ]?in|log[- ]?in)", RegexOption.IGNORE_CASE)
    private val nearWords = Regex("kod pocztow\\p{L}*|kod rabatow\\p{L}*|kod(?:u|em)? (?:do )?(?:domofonu|bramy|furtki)|kod(?:u|em)? (?:paczki|odbioru)", RegexOption.IGNORE_CASE)

    fun hasCode(title: String, text: String): Boolean {
        val all = "$title\n$text"
        return number.containsMatchIn(all) && word.containsMatchIn(nearWords.replace(all, " "))
    }
    val HIDDEN get() = tr("Kod jednorazowy został w telefonie.", "The one-time code stayed on the phone.")
}
