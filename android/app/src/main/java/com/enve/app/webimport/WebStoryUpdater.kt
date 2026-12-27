package com.enve.app.webimport

import com.enve.app.data.fileimport.ReaderMark
import com.enve.app.data.fileimport.WebStoryFeedPost
import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.data.fileimport.WebStoryFollowStore
import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.time.Instant
import java.util.UUID

internal class WebStoryUpdater(
    client: OkHttpClient = WebPageFetcher.defaultClient(),
    private val limits: WebStoryLimits = WebStoryLimits(),
    private val requestSpacingMs: Long = 1_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val fetcher = WebPageFetcher(client, limits)
    private val importer = WebStoryImporter(client, limits, requestSpacingMs)
    private val forum = ForumReaderCollector(fetcher, limits, requestSpacingMs)

    sealed interface Outcome {
        val follow: WebStoryFollow

        data class Current(override val follow: WebStoryFollow) : Outcome
        data class Updated(
            override val follow: WebStoryFollow,
            val file: File,
            val added: Int,
            val newHrefs: List<String> = emptyList(),
            val revision: WebStoryRevision.Plan? = null,
            val details: WebStoryRevisionPreview.Details? = null,
        ) : Outcome
    }

    private class NewChapter(val sourceId: String, val title: String, val page: WebStoryPage, val local: Boolean = false)

    suspend fun check(follow: WebStoryFollow, book: File, workDir: File, thorough: Boolean): Outcome = withContext(Dispatchers.IO) {
        WebStoryPackage.open(book, limits.maxChapters).use { pkg ->
            val manifest = pkg.manifest
            if (manifest.kind != follow.kind || manifest.sourceUrl != follow.sourceUrl) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
            val tracked = follow.tracked(manifest.chapters)
            when (follow.kind) {
                WebStoryFollowKind.AO3 -> {
                    val budget = WebFetchBudget(limits)
                    val fresh = ao3Text(manifest, tracked, budget, deep = false)
                    val pace = WebStoryCheckSchedule.pace(fresh.publishedAt)
                    val checked = tracked.copy(
                        etag = null, chapterCount = manifest.chapters.size + fresh.chapters.size,
                        ao3StandaloneId = fresh.ao3StandaloneId,
                    )
                    if (fresh.chapters.isEmpty()) Outcome.Current(WebStoryCheckSchedule.succeeded(checked, clock(), pace))
                    else appended(pkg, workDir, checked, fresh.chapters.map { NewChapter(it.sourceId, it.title, it.page) }, null, budget, pace)
                }
                WebStoryFollowKind.ROYAL_ROAD -> royalRoad(tracked, pkg, workDir, thorough)
                WebStoryFollowKind.FORUM -> forumThread(tracked, pkg, workDir, thorough)
                WebStoryFollowKind.FEED -> Outcome.Current(feed(tracked, manifest))
            }
        }
    }

    fun unreadFor(follow: WebStoryFollow, book: File): List<String> =
        WebStoryPackage.open(book, limits.maxChapters).use { follow.tracked(it.manifest.chapters).unreadHrefs }

    suspend fun deepCheck(follow: WebStoryFollow, book: File, workDir: File, marks: List<ReaderMark>): Outcome = withContext(Dispatchers.IO) {
        WebStoryPackage.open(book, limits.maxChapters).use { pkg ->
            val manifest = pkg.manifest
            if (manifest.kind != follow.kind || manifest.sourceUrl != follow.sourceUrl) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
            val tracked = follow.tracked(manifest.chapters)
            val now = clock()
            val budget = WebFetchBudget(limits)
            val fetched = when (follow.kind) {
                WebStoryFollowKind.AO3 -> ao3Text(manifest, tracked, budget, deep = true)
                WebStoryFollowKind.ROYAL_ROAD -> royalRoadText(manifest, budget, workDir)
                WebStoryFollowKind.FORUM -> forumText(manifest, budget)
                WebStoryFollowKind.FEED -> throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
            }
            val remote = fetched.chapters.map { chapter ->
                val document = WebStoryEpubWriter.chapterDocument(chapter.title, chapter.page.bodyXhtml, manifest.language, chapter.page.url)
                WebStoryRevision.Remote(chapter.sourceId, chapter.title, chapter.page, WebStoryRevision.text(document))
            }
            val saved = manifest.chapters.map { WebStoryRevision.Saved(it, WebStoryRevision.text(pkg.chapterText(it))) }
            val plan = WebStoryRevision.plan(saved, remote, marks)
            if (plan.steps.size > limits.maxChapters) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
            val pace = WebStoryCheckSchedule.pace(fetched.publishedAt)
            val checked = tracked.copy(
                etag = null, chapterCount = plan.steps.size, locked = fetched.locked ?: tracked.locked,
                ao3StandaloneId = fetched.ao3StandaloneId,
            )
            if (!plan.changed) {
                val current = checked.copy(revisionSummary = plan.summary(), revisedAt = now)
                return@use Outcome.Current(WebStoryCheckSchedule.succeeded(current, now, pace))
            }
            val file = revise(pkg, workDir, plan, fetched.coverUrl, budget)
            val updated = checked.withUnread(plan.added, plan.steps.map { it.href }).copy(
                updatedAt = now,
                revisionSummary = plan.summary(),
                revisedAt = now,
            )
            val details = WebStoryRevisionPreview.details(pkg, saved, plan, now)
            Outcome.Updated(WebStoryCheckSchedule.succeeded(updated, now, pace), file, plan.added.size, plan.added, plan, details)
        }
    }

    suspend fun appendText(follow: WebStoryFollow, book: File, chapters: List<Pair<String, String>>, workDir: File): Outcome.Updated =
        withContext(Dispatchers.IO) {
            check(chapters.size in 1..MAX_TEXT_CHAPTERS) { "Add between 1 and $MAX_TEXT_CHAPTERS chapters at a time." }
            WebStoryPackage.open(book, limits.maxChapters).use { pkg ->
                val manifest = pkg.manifest
                if (manifest.kind != follow.kind || manifest.sourceUrl != follow.sourceUrl) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
                val source = manifest.source
                val added = chapters.map { (name, body) ->
                    val title = WebStoryRevision.normalize(name).take(MAX_TEXT_TITLE)
                    check(title.isNotEmpty()) { "Give each chapter a title." }
                    check(body.isNotBlank()) { "$title has no text." }
                    check(body.length <= MAX_TEXT_CHARS) { "$title is too long to add." }
                    val id = WebStoryPackage.LOCAL_PREFIX + UUID.randomUUID().toString().replace("-", "").take(24)
                    NewChapter(id, title, WebStoryPage(source, body), local = true)
                }
                val (file, _) = rebuild(pkg, workDir, added, coverUrl = null, WebFetchBudget(limits))
                val tracked = follow.tracked(manifest.chapters)
                Outcome.Updated(
                    tracked.copy(chapterCount = manifest.chapters.size + added.size, updatedAt = clock()),
                    file,
                    added = added.size,
                )
            }
        }

    suspend fun review(post: WebStoryFeedPost): WebStoryPreview.Page {
        val link = post.link.toHttpUrlOrNull() ?: throw WebStoryImportException(Reason.INVALID_URL)
        return importer.previewPage(link)
    }

    suspend fun append(
        follow: WebStoryFollow,
        book: File,
        post: WebStoryFeedPost,
        page: WebStoryPage,
        workDir: File,
    ): Outcome.Updated = withContext(Dispatchers.IO) {
        WebStoryPackage.open(book, limits.maxChapters).use { pkg ->
            val manifest = pkg.manifest
            if (manifest.kind != WebStoryFollowKind.FEED || manifest.sourceUrl != follow.sourceUrl) {
                throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
            }
            if (manifest.chapters.any { it.id == post.key }) throw WebStoryImportException(Reason.SOURCE_CHANGED)
            val (file, hrefs) = rebuild(pkg, workDir, listOf(NewChapter(post.key, post.title, page)), coverUrl = null, WebFetchBudget(limits))
            val now = clock()
            Outcome.Updated(
                follow.tracked(manifest.chapters).withUnread(hrefs, manifest.chapters.map { it.href } + hrefs).copy(
                    chapterCount = manifest.chapters.size + 1,
                    updatedAt = now,
                    pendingPosts = follow.pendingPosts.filterNot { it.key == post.key },
                ),
                file,
                added = 1,
                newHrefs = hrefs,
            )
        }
    }

    private suspend fun royalRoad(follow: WebStoryFollow, pkg: WebStoryPackage, workDir: File, thorough: Boolean): Outcome {
        val now = clock()
        val manifest = pkg.manifest
        val source = manifest.source
        val fictionId = WebStoryUrls.royalRoadFictionId(source) ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        val saved = manifest.chapters.filterNot { it.local }.map { it.id }
        val budget = WebFetchBudget(limits)
        if (!thorough) {
            when (val feed = feedOrNull { fetcher.fetchFeed(RoyalRoadSource.feedUrl(source, fictionId), budget, source, follow.etag) }) {
                WebFeedFetch.NotModified -> return Outcome.Current(WebStoryCheckSchedule.succeeded(follow, now))
                is WebFeedFetch.Body -> {
                    val items = feedOrNull { RoyalRoadSource.parseFeed(feed.xml, feed.url, fictionId) }
                    if (items != null && items.all { it.id in saved }) {
                        val pace = WebStoryCheckSchedule.pace(items.mapNotNull { it.publishedAt })
                        return Outcome.Current(WebStoryCheckSchedule.succeeded(follow.copy(etag = feed.etag), now, pace))
                    }
                }
                null -> Unit
            }
        }
        val index = importer.preview(source.toString(), workDir) as? WebStoryPreview.Serial
            ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        val remote = index.chapters
        requirePrefix(saved, remote.map { it.sourceId })
        val pace = WebStoryCheckSchedule.pace(remote.mapNotNull { it.publishedAt })
        val added = remote.drop(saved.size)
        val checked = follow.copy(etag = null, chapterCount = manifest.chapters.size + added.size)
        if (added.isEmpty()) return Outcome.Current(WebStoryCheckSchedule.succeeded(checked, now, pace))
        val chapters = added.mapIndexed { position, ref ->
            if (position > 0) delay(requestSpacingMs)
            NewChapter(ref.sourceId, ref.title, importer.fetchChapter(ref, budget, index.metadata.sourceUrl, fictionId))
        }
        return appended(pkg, workDir, checked, chapters, index.metadata.coverUrl, budget, pace)
    }

    private suspend fun appended(
        pkg: WebStoryPackage,
        workDir: File,
        checked: WebStoryFollow,
        chapters: List<NewChapter>,
        coverUrl: HttpUrl?,
        budget: WebFetchBudget,
        pace: WebStoryCheckSchedule.Pace,
    ): Outcome.Updated {
        val now = clock()
        val (file, hrefs) = rebuild(pkg, workDir, chapters, coverUrl, budget)
        val updated = checked.withUnread(hrefs, pkg.manifest.chapters.map { it.href } + hrefs).copy(updatedAt = now)
        return Outcome.Updated(WebStoryCheckSchedule.succeeded(updated, now, pace), file, chapters.size, hrefs)
    }

    private suspend fun forumThread(follow: WebStoryFollow, pkg: WebStoryPackage, workDir: File, thorough: Boolean): Outcome {
        val now = clock()
        val manifest = pkg.manifest
        val route = ForumReaderSource.route(manifest.source) ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        val saved = manifest.chapters.filterNot { it.local }.map { it.id }
        val budget = WebFetchBudget(limits)
        if (!thorough) {
            when (val feed = feedOrNull { fetcher.fetchFeed(route.feedUrl, budget, route.origin, follow.etag) }) {
                WebFeedFetch.NotModified -> return Outcome.Current(WebStoryCheckSchedule.succeeded(follow, now))
                is WebFeedFetch.Body -> {
                    val items = feedOrNull { WebFeeds.threadmarks(feed.xml, feed.url) }
                    if (!items.isNullOrEmpty() && items.all { it.postId in saved }) {
                        val pace = WebStoryCheckSchedule.pace(items.mapNotNull { it.publishedAt })
                        return Outcome.Current(WebStoryCheckSchedule.succeeded(follow.copy(etag = feed.etag), now, pace))
                    }
                }
                null -> Unit
            }
        }
        val perPage = manifest.perPage
        val tailStart = if (perPage > 0) (saved.size - 1) / perPage + 1 else 1
        val tail = if (tailStart > 1) {
            try {
                forum.collect(route, tailStart, budget).takeIf { aligned(it, saved, perPage) }
            } catch (e: WebStoryImportException) {
                if (e.reason != Reason.PAGINATION && e.reason != Reason.NOT_FOUND) throw e
                null
            }
        } else {
            null
        }
        val walk = tail ?: forum.collect(route, startPage = 1, budget)
        val first = if (walk.firstPage == 1) 0 else (walk.firstPage - 1) * perPage
        if (!aligned(walk, saved, perPage)) throw WebStoryImportException(Reason.SOURCE_CHANGED)
        if (first + walk.chapters.size != walk.expectedChapters) throw WebStoryImportException(Reason.STORY_INCOMPLETE)
        val added = walk.chapters.drop(saved.size - first)
        val pace = WebStoryCheckSchedule.pace(walk.chapters.mapNotNull { it.publishedAt })
        val checked = follow.copy(etag = null, chapterCount = manifest.chapters.size + added.size, locked = walk.locked)
        if (added.isEmpty()) return Outcome.Current(WebStoryCheckSchedule.succeeded(checked, now, pace))
        return appended(pkg, workDir, checked, added.map { NewChapter(it.sourceId, it.title, it.page) }, coverUrl = null, budget, pace)
    }

    private class Fetched(
        val chapters: List<WebStoryCollectedChapter>,
        val publishedAt: List<Long>,
        val coverUrl: HttpUrl?,
        val locked: Boolean?,
        val ao3StandaloneId: String? = null,
    )

    private suspend fun ao3Text(
        manifest: WebStorySourceManifest,
        follow: WebStoryFollow,
        budget: WebFetchBudget,
        deep: Boolean,
    ): Fetched {
        val source = AO3Source.route(manifest.source)?.takeIf { it.workUrl == manifest.source }
            ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        val saved = manifest.chapters.filterNot { it.local }
        val index = source.index(fetcher.fetchDocument(source.indexUrl, budget, source.workUrl), limits.maxChapters)
        val standaloneId = follow.ao3StandaloneId ?: index.first().sourceId.takeIf { saved.firstOrNull()?.id == "0" }
        val refs = index.map { ref -> if (ref.sourceId == standaloneId) ref.copy(sourceId = "0") else ref }
        if (!deep) {
            requirePrefix(saved.map { it.id }, refs.map { it.sourceId })
            if (saved.indices.any { saved[it].title != refs[it].title }) throw WebStoryImportException(Reason.SOURCE_CHANGED)
        }
        val needed = if (deep) refs else refs.drop(saved.size)
        val dates = refs.mapNotNull { it.publishedAt }
        if (needed.isEmpty()) return Fetched(emptyList(), dates, null, null, standaloneId)
        val single = saved.size.takeIf { !deep && needed.size == 1 && refs.size > 1 }
        delay(requestSpacingMs)
        val page = fetcher.fetchDocument(single?.let { refs[it].url } ?: source.workUrl, budget, source.workUrl)
        val content = source.content(page, limits.maxChapters, refs, single)
        val chapters = needed.map { ref ->
            val chapter = content.collectedPages[ref.sourceId] ?: throw WebStoryImportException(Reason.STORY_INCOMPLETE)
            WebStoryCollectedChapter(ref.sourceId, ref.title, chapter, ref.publishedAt)
        }
        return Fetched(chapters, dates, null, null, standaloneId)
    }

    private suspend fun royalRoadText(manifest: WebStorySourceManifest, budget: WebFetchBudget, workDir: File): Fetched {
        val source = manifest.source
        val fictionId = WebStoryUrls.royalRoadFictionId(source) ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        val index = importer.preview(source.toString(), workDir) as? WebStoryPreview.Serial
            ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        if (index.chapters.size > limits.maxChapters) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
        val chapters = index.chapters.mapIndexed { position, ref ->
            if (position > 0) delay(requestSpacingMs)
            val page = importer.fetchChapter(ref, budget, index.metadata.sourceUrl, fictionId)
            WebStoryCollectedChapter(ref.sourceId, ref.title, page, ref.publishedAt)
        }
        return Fetched(chapters, index.chapters.mapNotNull { it.publishedAt }, index.metadata.coverUrl, locked = null)
    }

    private suspend fun forumText(manifest: WebStorySourceManifest, budget: WebFetchBudget): Fetched {
        val route = ForumReaderSource.route(manifest.source) ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        val walk = forum.collect(route, startPage = 1, budget)
        if (walk.firstPage != 1 || walk.chapters.size != walk.expectedChapters) throw WebStoryImportException(Reason.STORY_INCOMPLETE)
        return Fetched(walk.chapters, walk.chapters.mapNotNull { it.publishedAt }, coverUrl = null, locked = walk.locked)
    }

    private suspend fun revise(pkg: WebStoryPackage, workDir: File, plan: WebStoryRevision.Plan, coverUrl: HttpUrl?, budget: WebFetchBudget): File {
        val manifest = pkg.manifest
        check(workDir.isDirectory || workDir.mkdirs())
        val file = File(workDir, "${UUID.randomUUID()}.epub")
        try {
            WebStoryEpubWriter(file, limits.maxEpubBytes, manifest.packageId, pkg.file).use { writer ->
                for (step in plan.steps) {
                    when (step) {
                        is WebStoryRevision.Step.Keep -> {
                            val source = step.saved.url.toHttpUrlOrNull() ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
                            val (input, size) = pkg.chapter(step.saved)
                            writer.copyChapter(step.saved, source, input, size, pkg)
                        }
                        is WebStoryRevision.Step.Replace -> writer.addChapter(
                            step.remote.title, step.remote.page.bodyXhtml, manifest.language, step.remote.page.url, step.saved.id, step.href,
                        )
                        is WebStoryRevision.Step.Add -> writer.addChapter(
                            step.remote.title, step.remote.page.bodyXhtml, manifest.language, step.remote.page.url, step.remote.sourceId, step.href,
                        )
                    }
                }
                addCover(pkg, writer, coverUrl, budget)
                writer.finish(manifest.metadata(), Instant.ofEpochMilli(clock()), manifest.kind, manifest.perPage)
            }
            verifyRevision(pkg, file, plan)
            return file
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    private fun verifyRevision(previous: WebStoryPackage, file: File, plan: WebStoryRevision.Plan) {
        WebStoryPackage.open(file, limits.maxChapters).use { staged ->
            val before = previous.manifest
            val after = staged.manifest
            val byHref = after.chapters.associateBy { it.href }
            val intact = after.packageId == before.packageId &&
                after.sourceUrl == before.sourceUrl &&
                after.chapters.map { it.href } == plan.steps.map { it.href } &&
                before.chapters.all { chapter -> byHref[chapter.href]?.let { it.id == chapter.id && it.local == chapter.local } == true } &&
                plan.steps.filterIsInstance<WebStoryRevision.Step.Keep>().all { step ->
                    byHref[step.href] == step.saved && staged.fingerprint(step.saved) == previous.fingerprint(step.saved)
                }
            if (!intact) throw WebStoryImportException(Reason.SOURCE_CHANGED)
        }
    }

    private suspend fun addCover(pkg: WebStoryPackage, writer: WebStoryEpubWriter, coverUrl: HttpUrl?, budget: WebFetchBudget) {
        val savedCover = pkg.cover()
        if (savedCover != null) {
            writer.addCover(pkg.coverFormat() ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE), savedCover.first, savedCover.second)
        } else {
            importer.cover(coverUrl, budget)?.let { writer.addCover(it.format, it.bytes.inputStream(), it.bytes.size.toLong()) }
        }
    }

    private fun WebStoryFollow.tracked(chapters: List<WebStorySourceChapter>): WebStoryFollow =
        if (unreadHrefs.isEmpty() && newChapters > 0) {
            copy(unreadHrefs = chapters.filterNot { it.local }.takeLast(newChapters).map { it.href })
        } else {
            this
        }

    private fun WebStoryFollow.withUnread(added: List<String>, order: List<String>): WebStoryFollow {
        val wanted = (unreadHrefs + added).toSet()
        val unread = order.filter { it in wanted }
        return copy(unreadHrefs = unread, newChapters = unread.size)
    }

    private suspend fun feed(follow: WebStoryFollow, manifest: WebStorySourceManifest): WebStoryFollow {
        val now = clock()
        val feedUrl = follow.feedUrl?.toHttpUrlOrNull() ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        val baselined = follow.seenPosts.isNotEmpty()
        val fetched = fetcher.fetchFeed(feedUrl, WebFetchBudget(limits), origin = null, etag = follow.etag.takeIf { baselined })
        if (fetched !is WebFeedFetch.Body) return WebStoryCheckSchedule.succeeded(follow, now)
        val posts = WebFeeds.parse(fetched.xml, fetched.url).map { item ->
            WebStoryFeedPost(WebFeeds.key(item.id), item.title, item.link.toString(), item.publishedAt)
        }
        val appended = manifest.chapters.mapTo(HashSet()) { it.id }
        val found = if (baselined) {
            posts.filter { it.key !in follow.seenPosts }
        } else {
            val saved = manifest.chapters.first().url
            val at = posts.indexOfFirst { samePage(it.link, saved) }
            when {
                at < 0 -> emptyList()
                posts.all { it.publishedAt != null } -> posts.filter { it.publishedAt!! > posts[at].publishedAt!! }
                else -> posts.take(at)
            }
        }.filter { matchesFilter(it, follow.filter) && it.key !in appended }
        val waiting = follow.pendingPosts.mapTo(HashSet()) { it.key }
        val matching = posts.filter { matchesFilter(it, follow.filter) }
        return WebStoryCheckSchedule.succeeded(
            follow.copy(
                etag = fetched.etag,
                seenPosts = (posts.map { it.key } + follow.seenPosts).distinct().take(WebStoryFollowStore.MAX_SEEN_POSTS),
                pendingPosts = (found.filterNot { it.key in waiting } + follow.pendingPosts).take(WebStoryFollowStore.MAX_PENDING_POSTS),
            ),
            now,
            WebStoryCheckSchedule.pace(matching.mapNotNull { it.publishedAt }),
        )
    }

    private suspend fun rebuild(
        pkg: WebStoryPackage,
        workDir: File,
        chapters: List<NewChapter>,
        coverUrl: HttpUrl?,
        budget: WebFetchBudget,
    ): Pair<File, List<String>> {
        val manifest = pkg.manifest
        val existing = manifest.chapters.mapTo(HashSet()) { it.id }
        if (chapters.any { !existing.add(it.sourceId) }) throw WebStoryImportException(Reason.SOURCE_CHANGED)
        if (manifest.chapters.size + chapters.size > limits.maxChapters) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
        check(workDir.isDirectory || workDir.mkdirs())
        val file = File(workDir, "${UUID.randomUUID()}.epub")
        try {
            WebStoryEpubWriter(file, limits.maxEpubBytes, manifest.packageId, pkg.file).use { writer ->
                for (chapter in manifest.chapters) {
                    val source = chapter.url.toHttpUrlOrNull() ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
                    val (input, size) = pkg.chapter(chapter)
                    writer.copyChapter(chapter, source, input, size, pkg)
                }
                addCover(pkg, writer, coverUrl, budget)
                for (chapter in chapters) {
                    writer.addChapter(
                        chapter.title, chapter.page.bodyXhtml, manifest.language, chapter.page.url, chapter.sourceId, local = chapter.local,
                    )
                }
                writer.finish(manifest.metadata(), Instant.ofEpochMilli(clock()), manifest.kind, manifest.perPage)
            }
            return file to verify(pkg, file, chapters.size)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    private fun verify(previous: WebStoryPackage, file: File, added: Int): List<String> =
        WebStoryPackage.open(file, limits.maxChapters).use { staged ->
            val before = previous.manifest
            val after = staged.manifest
            val intact = after.packageId == before.packageId &&
                after.sourceUrl == before.sourceUrl &&
                after.chapters.size == before.chapters.size + added &&
                before.chapters.indices.all { index ->
                    val chapter = before.chapters[index]
                    after.chapters[index] == chapter && staged.fingerprint(chapter) == previous.fingerprint(chapter)
                }
            if (!intact) throw WebStoryImportException(Reason.SOURCE_CHANGED)
            after.chapters.drop(before.chapters.size).map { it.href }
        }

    private fun aligned(walk: ForumReaderSource.Walk, saved: List<String>, perPage: Int): Boolean {
        val first = if (walk.firstPage == 1) 0 else (walk.firstPage - 1) * perPage
        if (first > saved.size || first + walk.chapters.size < saved.size) return false
        return (first until saved.size).all { walk.chapters[it - first].sourceId == saved[it] }
    }

    private fun requirePrefix(saved: List<String>, remote: List<String>) {
        if (remote.size < saved.size || saved.indices.any { saved[it] != remote[it] }) {
            throw WebStoryImportException(Reason.SOURCE_CHANGED)
        }
    }

    private inline fun <T> feedOrNull(read: () -> T): T? = try {
        read()
    } catch (_: WebStoryImportException) {
        null
    }

    private fun matchesFilter(post: WebStoryFeedPost, filter: String): Boolean =
        filter.isBlank() || post.title.contains(filter.trim(), ignoreCase = true)

    private fun samePage(a: String, b: String): Boolean {
        fun key(value: String) = value.toHttpUrlOrNull()?.let { url ->
            url.host.removePrefix("www.") + url.encodedPath.trimEnd('/') + (url.encodedQuery?.let { "?$it" } ?: "")
        }
        val left = key(a)
        return left != null && left == key(b)
    }

    private companion object {
        const val MAX_TEXT_CHAPTERS = 50
        const val MAX_TEXT_TITLE = 300
        const val MAX_TEXT_CHARS = 2_000_000
    }
}
