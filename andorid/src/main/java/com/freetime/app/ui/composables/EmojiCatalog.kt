package com.freetime.app.ui.composables

import android.content.Context

/**
 * Shared emoji catalog for the chat pickers.
 *
 * Every glyph is written as a Unicode escape: literal emoji characters have
 * been stripped from this repository in the past, so escapes are mandatory.
 */
data class EmojiItem(val value: String, val name: String)

data class EmojiCategory(val name: String, val emojis: List<EmojiItem>)

const val RECENT_EMOJI_CATEGORY_NAME = "Recent"

private fun e(value: String, name: String) = EmojiItem(value, name)

private val smileys = listOf(
    e("\uD83D\uDE00", "grinning face smile happy"),
    e("\uD83D\uDE03", "smiling face smile happy"),
    e("\uD83D\uDE04", "smiling eyes happy laugh"),
    e("\uD83D\uDE01", "beaming face grin"),
    e("\uD83D\uDE06", "laughing squint"),
    e("\uD83D\uDE05", "sweat smile relief"),
    e("\uD83D\uDE02", "face with tears of joy laughing"),
    e("\uD83E\uDD23", "rolling on the floor laughing"),
    e("\uD83D\uDE0A", "smiling face with smiling eyes blush"),
    e("\uD83D\uDE07", "smiling face with halo angel"),
    e("\uD83D\uDE42", "slightly smiling face"),
    e("\uD83D\uDE43", "upside down face silly"),
    e("\uD83D\uDE09", "winking face"),
    e("\uD83D\uDE0E", "smiling face with sunglasses cool"),
    e("\uD83D\uDE0D", "smiling face with heart eyes love"),
    e("\uD83D\uDE1D", "face with tongue playful"),
    e("\uD83D\uDE20", "angry face mad"),
    e("\uD83D\uDE21", "enraged face furious"),
    e("\uD83D\uDE22", "crying face sad tear"),
    e("\uD83D\uDE23", "persevering face worried"),
    e("\uD83D\uDE2D", "loudly crying face sob"),
    e("\uD83D\uDE31", "face screaming in fear shocked"),
    e("\uD83D\uDE33", "flushed face embarrassed"),
    e("\uD83D\uDE34", "sleeping face tired"),
    e("\uD83D\uDE35", "dizzy face"),
    e("\uD83D\uDE36", "face without mouth silent"),
    e("\uD83D\uDE0F", "smirking face smug"),
    e("\uD83D\uDE12", "unamused face annoyed"),
    e("\uD83D\uDE1E", "disappointed face sad"),
    e("\uD83D\uDE10", "neutral face"),
    e("\uD83D\uDE44", "face with rolling eyes"),
    e("\uD83D\uDE2E", "face with open mouth surprised"),
    e("\uD83D\uDE2F", "hushed face"),
    e("\uD83D\uDE30", "anxious face with sweat"),
    e("\uD83D\uDE0C", "relieved face calm"),
    e("\uD83E\uDD70", "smiling face with hearts love"),
    e("\uD83E\uDD29", "star struck face wow"),
    e("\uD83E\uDD17", "smiling face with open hands hug"),
    e("\uD83E\uDD73", "partying face celebrate")
)

private val gestures = listOf(
    e("\uD83D\uDC4D", "thumbs up like yes"),
    e("\uD83D\uDC4E", "thumbs down dislike no"),
    e("\uD83D\uDC4F", "clapping hands applause"),
    e("\uD83D\uDE4C", "raised hands celebration"),
    e("\uD83D\uDC4B", "waving hand hello goodbye"),
    e("\uD83E\uDD1D", "handshake deal"),
    e("\uD83D\uDE4F", "folded hands thanks please prayer"),
    e("\u270C\uFE0F", "victory hand peace"),
    e("\uD83E\uDD1E", "crossed fingers luck"),
    e("\uD83E\uDD1F", "love you gesture"),
    e("\uD83E\uDD18", "sign of the horns rock"),
    e("\uD83D\uDC4C", "ok hand okay"),
    e("\uD83E\uDD0C", "pinching hand"),
    e("\u270D\uFE0F", "writing hand"),
    e("\uD83D\uDCAA", "flexed biceps strong"),
    e("\uD83E\uDEF6", "heart hands love"),
    e("\uD83D\uDC4A", "oncoming fist punch"),
    e("\u270B\uFE0F", "raised hand stop"),
    e("\uD83D\uDC50", "open hands"),
    e("\uD83E\uDD32", "palms up together")
)

private val hearts = listOf(
    e("\u2764\uFE0F", "red heart love"),
    e("\uD83E\uDDE1", "orange heart"),
    e("\uD83D\uDC9B", "yellow heart"),
    e("\uD83D\uDC9A", "green heart"),
    e("\uD83D\uDC99", "blue heart"),
    e("\uD83D\uDC9C", "purple heart"),
    e("\uD83E\uDD0E", "brown heart"),
    e("\uD83D\uDDA4", "black heart"),
    e("\uD83E\uDD0D", "white heart"),
    e("\uD83D\uDC95", "two hearts"),
    e("\uD83D\uDC9E", "revolving hearts"),
    e("\uD83D\uDC93", "pulsing heart"),
    e("\uD83D\uDC97", "growing heart"),
    e("\uD83D\uDC96", "sparkling heart"),
    e("\uD83D\uDC98", "heart with arrow cupid"),
    e("\uD83D\uDC9D", "heart with ribbon"),
    e("\uD83D\uDC94", "broken heart sad"),
    e("\uD83D\uDCAF", "hundred points perfect")
)

private val animals = listOf(
    e("\uD83D\uDC36", "dog puppy"),
    e("\uD83D\uDC31", "cat kitten"),
    e("\uD83D\uDC2D", "mouse"),
    e("\uD83D\uDC39", "hamster"),
    e("\uD83D\uDC30", "rabbit bunny"),
    e("\uD83E\uDD8A", "fox"),
    e("\uD83D\uDC3B", "bear"),
    e("\uD83D\uDC3C", "panda"),
    e("\uD83D\uDC28", "koala"),
    e("\uD83D\uDC2F", "tiger"),
    e("\uD83E\uDD81", "lion"),
    e("\uD83D\uDC2E", "cow"),
    e("\uD83D\uDC37", "pig"),
    e("\uD83D\uDC38", "frog"),
    e("\uD83D\uDC35", "monkey"),
    e("\uD83E\uDD84", "unicorn"),
    e("\uD83D\uDC1D", "bee"),
    e("\uD83E\uDD8B", "butterfly"),
    e("\uD83D\uDC19", "octopus")
)

private val food = listOf(
    e("\uD83C\uDF4E", "red apple fruit"),
    e("\uD83C\uDF4A", "orange fruit tangerine"),
    e("\uD83C\uDF4B", "lemon fruit"),
    e("\uD83C\uDF49", "watermelon fruit"),
    e("\uD83C\uDF47", "grapes fruit"),
    e("\uD83C\uDF53", "strawberry fruit"),
    e("\uD83C\uDF52", "cherries fruit"),
    e("\uD83C\uDF51", "peach fruit"),
    e("\uD83E\uDD51", "avocado"),
    e("\uD83C\uDF55", "pizza"),
    e("\uD83C\uDF54", "hamburger burger"),
    e("\uD83C\uDF2E", "taco"),
    e("\uD83C\uDF63", "sushi"),
    e("\uD83C\uDF5C", "ramen noodles"),
    e("\uD83C\uDF69", "doughnut donut"),
    e("\uD83C\uDF70", "cake slice"),
    e("\uD83C\uDF6A", "cookie"),
    e("\u2615\uFE0F", "coffee hot beverage"),
    e("\uD83C\uDF7A", "beer drink")
)

private val activities = listOf(
    e("\u26BD\uFE0F", "soccer football"),
    e("\uD83C\uDFC0", "basketball"),
    e("\uD83C\uDFC8", "american football"),
    e("\u26BE\uFE0F", "baseball"),
    e("\uD83C\uDFBE", "tennis"),
    e("\uD83C\uDFD0", "volleyball"),
    e("\uD83C\uDFB1", "billiards pool"),
    e("\uD83C\uDFD3", "table tennis ping pong"),
    e("\uD83C\uDFF8", "badminton"),
    e("\uD83E\uDD4A", "boxing gloves"),
    e("\uD83C\uDFAF", "bullseye target goal"),
    e("\uD83C\uDFAE", "video game controller gaming"),
    e("\uD83C\uDFB2", "game die dice"),
    e("\uD83C\uDFA8", "artist palette art"),
    e("\uD83C\uDFB8", "guitar music"),
    e("\uD83C\uDFA4", "microphone music singing"),
    e("\uD83C\uDF89", "party popper celebrate"),
    e("\uD83C\uDF8A", "confetti ball party"),
    e("\u2728", "sparkles shiny"),
    e("\uD83D\uDD25", "fire hot lit")
)

private val objects = listOf(
    e("\uD83D\uDCA1", "light bulb idea"),
    e("\uD83D\uDCF1", "mobile phone"),
    e("\uD83D\uDCBB", "laptop computer"),
    e("\u2328\uFE0F", "keyboard"),
    e("\uD83D\uDDA5", "desktop computer"),
    e("\uD83D\uDCF7", "camera photo"),
    e("\uD83C\uDFA7", "headphones music"),
    e("\uD83D\uDD0B", "battery"),
    e("\uD83D\uDD0C", "electric plug"),
    e("\uD83D\uDCBE", "floppy disk save"),
    e("\uD83D\uDCDA", "books reading"),
    e("\u270F\uFE0F", "pencil write"),
    e("\uD83D\uDCCC", "pushpin pin"),
    e("\uD83D\uDCCE", "paperclip"),
    e("\uD83D\uDD12", "locked lock"),
    e("\uD83D\uDD11", "key unlock"),
    e("\uD83D\uDD14", "bell notification"),
    e("\uD83D\uDCB0", "money bag"),
    e("\uD83D\uDC8E", "gem diamond"),
    e("\uD83C\uDF81", "gift present"),
    e("\u23F0", "alarm clock time"),
    e("\uD83D\uDCC5", "calendar date"),
    e("\uD83D\uDCC8", "chart increasing growth"),
    e("\uD83D\uDCC9", "chart decreasing")
)

private val symbols = listOf(
    e("\u2705", "check mark done yes"),
    e("\u274C", "cross mark no wrong"),
    e("\u26A0\uFE0F", "warning"),
    e("\u2753", "question mark"),
    e("\u2757", "exclamation mark"),
    e("\uD83D\uDCA4", "zzz sleeping"),
    e("\uD83D\uDCAC", "speech bubble chat message"),
    e("\uD83D\uDCAD", "thought balloon"),
    e("\uD83D\uDD0D", "magnifying glass search"),
    e("\uD83D\uDD17", "link chain"),
    e("\u267B\uFE0F", "recycle"),
    e("\u2B50", "star favorite"),
    e("\uD83C\uDF08", "rainbow"),
    e("\u2600\uFE0F", "sun sunny"),
    e("\uD83C\uDF19", "crescent moon night"),
    e("\u26A1", "lightning bolt"),
    e("\u2744\uFE0F", "snowflake cold"),
    e("\uD83D\uDE80", "rocket launch"),
    e("\uD83C\uDFC6", "trophy winner"),
    e("\uD83C\uDF80", "ribbon bow")
)

/** All available categories, in the order they appear in the picker. */
val EMOJI_CATEGORIES: List<EmojiCategory> = listOf(
    EmojiCategory("Smileys", smileys),
    EmojiCategory("Gestures", gestures),
    EmojiCategory("Hearts", hearts),
    EmojiCategory("Animals", animals),
    EmojiCategory("Food", food),
    EmojiCategory("Activities", activities),
    EmojiCategory("Objects", objects),
    EmojiCategory("Symbols", symbols)
)

/** Flat list, handy for search and for tests/callers that just need glyphs. */
val ALL_EMOJI: List<EmojiItem> = EMOJI_CATEGORIES.flatMap { it.emojis }

/** Small SharedPreferences-backed MRU list for the "Recent" category. */
object RecentEmojiStore {
    private const val PREFS_NAME = "freetime_emoji_picker"
    private const val KEY_RECENT = "recent_emojis"
    private const val MAX_RECENT = 24

    fun load(context: Context): List<EmojiItem> {
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_RECENT, "").orEmpty()
        if (stored.isBlank()) return emptyList()
        return stored.split('|')
            .filter { it.isNotBlank() }
            .mapNotNull { value -> ALL_EMOJI.firstOrNull { it.value == value } }
    }

    fun record(context: Context, emoji: String): List<EmojiItem> {
        val updated = (listOf(emoji) + load(context).map { it.value }.filterNot { it == emoji })
            .take(MAX_RECENT)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RECENT, updated.joinToString("|"))
            .apply()
        return updated.mapNotNull { value -> ALL_EMOJI.firstOrNull { it.value == value } }
    }
}
