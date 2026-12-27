package com.enve.app.data.librarian

internal data class StoryName(val text: String, val start: Int, val end: Int, val titled: Boolean)

internal object StoryNames {
    private val token = Regex("""(?<![\p{L}’'-])(?:(?:Mr|Mrs|Dr|Ms|Prof|Rev|Miss|Sir|Lady|Captain|Colonel|Inspector|Doctor)\.? +)?\p{Lu}[\p{Ll}\p{M}-]+(?:\p{Lu}\p{Ll}+)*(?: +\p{Lu}[\p{Ll}\p{M}-]+(?:\p{Lu}\p{Ll}+)*){0,2}""")
    private val prefix = Regex("""^(Mr|Mrs|Dr|Ms|Prof|Rev|Miss|Sir|Lady|Captain|Colonel|Inspector|Doctor)\.? +""")
    private val ignored = ("Mr Mrs Miss Ms Dr Prof Rev Sir Lady Doctor Captain Colonel Inspector Madam Madame Lord Dear My Your His Her Our Their I You He She We They It Its " +
        "Who Whose What Which Where Why When How That There Here These Those This The Then Now And But Yet Or If So As After Before While During At In Inside Outside Near On To From For With Of One " +
        "No Yes Oh Ah Well Why An All Very Come Good Poor Young Old Little Every Each Both Once Only Just Such By As Another Not Even Never Upon Under Over Out Into Up Down " +
        "Monday Tuesday Wednesday Thursday Friday Saturday Sunday Nor Nay Neither Having Dearest Console Ladyship Though Whenever Presently Meanwhile Finally Since Until Brother Elder Lieutenant Professor Aunt Uncle Besides Nonsense Today Everybody Nobody Beyond Next None Really However " +
        "Chapter Book Part Let Indeed Perhaps Nothing Something Everything Surely Do Did Does Have Has Had Can Could Would Should Was Is Am Are Be Must Might Shall " +
        "God Heaven Thank Goodness Please Pray Look See Tell Think Now First Last Most Great Misses Without About Still Rather Soon Some Any Such Being Quite Too").split(' ').toSet()

    private val months = "January February March April May June July August September October November December".split(' ').toSet()

    fun scan(line: String): List<StoryName> = token.findAll(line).mapNotNull { match ->
        val raw = match.value
        val title = prefix.find(raw)
        val words = raw.drop(title?.value?.length ?: 0).split(' ').dropWhile { it in ignored }.let {
            if (it.size > 1 && it.first() in months) it.drop(1) else it
        }
        if (words.isEmpty()) return@mapNotNull null
        val bare = words.joinToString(" ")
        val text = if (title == null) bare else title.value + bare
        val end = match.range.first + raw.length
        StoryName(text, end - text.length, end, title != null)
    }.toList()

    fun resolve(names: Sequence<StoryName>): Map<String, String> {
        val counts = names.groupingBy { it.text }.eachCount()
        val forms = counts.keys
        val bareNames = forms.map { it.replaceFirst(prefix, "") }.toSet()
        val titled = forms.filter { prefix.containsMatchIn(it) }.groupBy { it.replaceFirst(prefix, "") }
        val full = bareNames.filter { name ->
            val words = name.split(' ')
            words.size == 2 && words.none { it in ignored } && words.all { it.length >= 2 } &&
                ((counts[name] ?: 0) > 1 || words[1] !in forms || words[0] !in titled)
        }
        val first = full.groupBy { it.substringBefore(' ') }
        val last = full.groupBy { it.substringAfterLast(' ') }
        val distinct = setOf("Miss", "Mrs", "Ms", "Lady", "Sir")
        fun titles(name: String) = titled[name].orEmpty().map { prefix.find(it)!!.groupValues[1] }
        return forms.associateWith { form ->
            val title = prefix.find(form)?.groupValues?.get(1)
            val bare = form.replaceFirst(prefix, "")
            val family = last[bare].orEmpty()
            val matchingTitle = title ?: titles(bare).filterNot { it in distinct }.distinct().singleOrNull()
            val matched = family.singleOrNull { matchingTitle != null && matchingTitle in titles(it) }
            when {
                ' ' in bare -> bare
                matched != null -> matched
                title in distinct && bare !in first -> form
                bare in first -> first[bare]?.singleOrNull() ?: bare
                family.size == 1 && titles(bare).none { it in distinct } -> family.first()
                else -> bare
            }
        }
    }
}
