package com.enve.app.data.paging

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.enve.core.data.model.Book

class LibraryApiBooksPagingSource(
    private val loadPage: suspend (page: Int, size: Int) -> Result<List<Book>>,
) : PagingSource<Int, Book>() {
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Book> {
        val page = params.key ?: 0
        val size = 50
        return loadPage(page, size).fold(
            onSuccess = { books ->
                LoadResult.Page(
                    data = books,
                    prevKey = if (page == 0) null else page - 1,
                    nextKey = if (books.size == size) page + 1 else null,
                )
            },
            onFailure = { LoadResult.Error(it) },
        )
    }

    override fun getRefreshKey(state: PagingState<Int, Book>): Int? =
        state.anchorPosition?.let { anchor ->
            val closest = state.closestPageToPosition(anchor) ?: return null
            closest.prevKey?.plus(1) ?: closest.nextKey?.minus(1)
        }
}
