package com.glassmail

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.*

enum class Folder { Inbox, Drafts, Archive, Trash }
enum class Category { Primary, Transactions, Updates }

data class Mail(
    val id: Int, val from: String, val subject: String, val body: String, val time: String,
    val avatar: Long = 0xFF7C83B8, val to: String = "me", val unread: Boolean = false,
    val starred: Boolean = false, val folder: Folder = Folder.Inbox, val category: Category = Category.Primary,
)

interface MailRepository {
    val mail: StateFlow<List<Mail>>
    fun update(id: Int, change: (Mail) -> Mail)
    fun updateAll(ids: Set<Int>, change: (Mail) -> Mail)
    fun saveDraft(id: Int?, to: String, subject: String, body: String)
}

/** DEMO DATA ONLY: held in memory, never sent or synced. */
class DemoRepository : MailRepository {
    private val state = MutableStateFlow(listOf(
        Mail(1, "Bayonne Bay Management", "Subject: Checking in on you — and our late-night demon lore talks", "Hey Aarav,\n" +
                "I hope your week is going well and that classes have not worn you out yet. I meant to drop you a quick note on Monday, but things piled up faster than expected, and before I knew it I had a full draft sitting in my head. Since you always tease me for sending two-line texts, I figured I owed you a proper, long email for once.\n" +
                "The real reason you popped into my mind today is that I walked past the old secondhand bookshop near the station and spotted a battered paperback about folk demons and night spirits in the window. It instantly reminded me of the evening we stayed up way too late arguing over why almost every culture invents some version of a demon. Back then, I thought demons were just loud monsters meant to scare kids into staying indoors after dark. After listening to you ramble for two hours over cold tea, I realized how much more interesting the idea actually is.\n" +
                "In so many stories, a demon is not just fire, horns, and cheap jumpscares. It is usually a mirror held up to whatever people fear most in themselves—greed, anger, jealousy, or the quiet habit of putting off things that matter. Even the word itself started out in ancient Greek as daimon, which meant a guiding or lesser spirit rather than something purely evil. Somewhere along the way, storytellers turned that strange middle ground into the villains we know from books, comics, and late-night movies. Honestly, that shift makes total sense to me now. A neat hero is easy to forget, while a flawed, tempting demon sticks in your head for days.\n" +
                "That also made me laugh because we joke about our own everyday demons all the time. Mine this month has been waking up past my alarm and swearing I will fix my sleep schedule the very next night. Yours, if I remember right, was trying to finish a whole fantasy trilogy the night before a morning exam and still pretending you had everything under control. I hope you are winning at least a few of those battles this week, or at least getting enough rest between them.\n" +
                "If you have a free evening next week, let us catch up properly instead of trading rushed voice notes. I can pick up that worn paperback if it is still sitting in the window, and we can grab rolls or hot tea somewhere quiet and trade new book recommendations. Tell me what you have been reading, watching, or sketching lately, and whether you still think the best stories are the ones where the demon turns out to be smarter than the hero. Bring your notebook too so I can finally see those new character sketches you mentioned last month.\n" +
                "Take care of yourself, eat a real dinner tonight, and write back whenever you get a spare ten minutes.\n" +
                "Best,\n" +
                "Rohan", "9:25 AM", 0xFF8B5CF6, unread = true),
        Mail(2, "Lightbridge Academy", "Announcement Reminder for Lightbridge", "Summer Camp field trip to Liberty Science Center; trip scheduled 06/28.", "9:00 AM", 0xFF8E9AAF, unread = true),
        Mail(3, "noreply-copilotmoney", "Sign in to Copilot Money requested", "Sign-in request for Copilot Money. Click the link to sign in.", "8:30 AM", 0xFFC9A27E),
        Mail(4, "Ella Non", "Re: cPartnerBoost & EDIFIER Collab", "Explore collaboration for creator gifting package; EDIFIER MR4.5 launches July 5th.", "3:41 AM"),
        Mail(5, "Google", "Security alert", "You allowed iOS access to some of your account data.", "Yesterday", 0xFFEC4899),
        Mail(6, "Yuki", "Security alert", "A new sign-in was detected on your account.", "Yesterday"),
        Mail(8, "Maya Chen", "Weekend hiking plan", "The trail opens at 7. Bring water and a light jacket.", "Mon", 0xFF34C759),
        Mail(9, "Design Weekly", "This week in interfaces", "Depth, translucency and motion: what is changing.", "Mon", 0xFFFF9500),
        Mail(10, "Arjun Das", "Notes from the call", "Sharing the action items we agreed on yesterday.", "Sun", 0xFF0A7AFF),
        Mail(11, "City Library", "Your hold is ready", "The book you reserved can be collected this week.", "Sat", 0xFFFF2D55),
        Mail(12, "Priya Sen", "Lunch on Friday?", "Are you free around one? I found a new place.", "Fri", 0xFF5856D6),
        Mail(13, "Rail Updates", "Your journey reminder", "Please arrive fifteen minutes before departure.", "Fri", 0xFF30B0C7),
        Mail(14, "Sam Carter", "Draft slides attached", "Have a look at the second section when you can.", "Thu", 0xFFFF9500),
        Mail(15, "Book Club", "Next month’s pick", "Voting closes on Sunday evening.", "Thu", 0xFFAF52DE),
        Mail(16, "Nina Roy", "Photos from the weekend", "I put the best ones in a shared album.", "Wed", 0xFFFF2D55),
        Mail(17, "Fitness Studio", "New class timings", "Morning sessions now begin at 6:30.", "Wed", 0xFF34C759),
        Mail(18, "Tom Baker", "Quick question", "Do you still have the adapter I lent you?", "Tue", 0xFF0A7AFF),
        Mail(19, "Garden Society", "Seed swap this month", "Bring any spare packets and a friend.", "Tue", 0xFF8E9AAF),
        Mail(20, "Leena Paul", "Thank you!", "That was really helpful, I appreciate it.", "Mon", 0xFFC9A27E),
        Mail(7, "Teri Thomas", "Summer 2026 Schedule + Season Info", "Hi Families,\n\nWelcome to the summer season! I’m so excited to get back on the field with the girls.", "6/8/26", 0xFFC9A27E, category = Category.Updates),
    ))
    override val mail = state.asStateFlow()
    override fun update(id: Int, change: (Mail) -> Mail) =
        state.update { list -> list.map { if (it.id == id) change(it) else it } }
    override fun updateAll(ids: Set<Int>, change: (Mail) -> Mail) =
        state.update { list -> list.map { if (it.id in ids) change(it) else it } }
    override fun saveDraft(id: Int?, to: String, subject: String, body: String) = state.update { list ->
        val draft = Mail(id ?: (list.maxOf { it.id } + 1), "Draft", subject, body, "Now", to = to, folder = Folder.Drafts)
        if (id == null) listOf(draft) + list else list.map { if (it.id == id) draft else it }
    }
}

class MailViewModel(private val repo: MailRepository = DemoRepository()) : ViewModel() {
    val mail = repo.mail
    fun read(id: Int) = repo.update(id) { it.copy(unread = false) }
    fun readAll(ids: Set<Int>) = repo.updateAll(ids) { it.copy(unread = false) }
    fun moveAll(ids: Set<Int>, to: Folder) = repo.updateAll(ids) { it.copy(folder = to) }
    fun star(id: Int) = repo.update(id) { it.copy(starred = !it.starred) }
    fun move(id: Int, to: Folder) = repo.update(id) { it.copy(folder = to) }
    fun saveDraft(id: Int?, to: String, subject: String, body: String) = repo.saveDraft(id, to, subject, body)
}