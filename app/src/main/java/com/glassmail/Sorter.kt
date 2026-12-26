package com.glassmail

/** Category rules. Gmail accounts use Google's own sorting; these cover everything else. */
object Sorter {
    private fun words(list: String) = Regex("\\b($list)\\b", RegexOption.IGNORE_CASE)

    private val social = listOf("facebook.com", "facebookmail.com", "instagram.com", "linkedin.com", "twitter.com", "x.com", "snapchat.com",
        "pinterest.com", "reddit.com", "redditmail.com", "tiktok.com", "discord.com", "quora.com", "youtube.com", "whatsapp.com", "meetup.com")
    private val forums = listOf("googlegroups.com", "groups.io", "stackoverflow.email", "stackexchange.com", "discoursemail.com")
    private val forumHint = words("forum|community|discussion|mailing list|digest of new posts")
    private val money = words("receipt|invoice|order (?:#|no|number|confirmed|confirmation|placed)|your order|payment|paid|debited|credited|" +
        "transaction|txn|statement|refund|booking confirmed|e-?ticket|shipped|delivered|out for delivery|purchase|bill due|upi")
    private val sale = Regex("\\d+\\s?% (off|discount)|\\b(sale|offer|offers|deal|deals|discount|coupon|cashback|promo code|last call|limited time|shop now|free trial)\\b", RegexOption.IGNORE_CASE)
    private val marketing = words("newsletter|marketing|promo|promotions|offers|deals|campaign|mailer")
    private val automated = words("no-?reply|donotreply|notification|notifications|alert|alerts|update|updates|security|verify|verification|otp|password|sign-?in|account")

    fun isTransaction(subject: String) = money.containsMatchIn(subject) && !sale.containsMatchIn(subject)

    fun classify(m: Mail): Category {
        val address = m.address.lowercase()
        val domain = address.substringAfter('@')
        val text = "${m.subject} ${m.body}"
        fun from(list: List<String>) = list.any { domain == it || domain.endsWith(".$it") }
        return when {
            from(social) -> Category.Social
            from(forums) || forumHint.containsMatchIn("$address ${m.from} ${m.subject}") -> Category.Forums
            isTransaction(m.subject) -> Category.Transactions
            sale.containsMatchIn(text) || marketing.containsMatchIn(address) -> Category.Promotions
            automated.containsMatchIn("$address ${m.subject}") -> Category.Updates
            else -> Category.Primary
        }
    }
}
