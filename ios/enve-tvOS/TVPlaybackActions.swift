extension AppPresentationState {
    func playOnTV(_ book: Book, using player: PlayerViewModel) {
        if player.currentBook?.stableId == book.stableId {
            isPlayerPresented = true
            if !player.isPlaying { player.toggleTVPlayback() }
        } else {
            EnveEngine.shared.playback.play(book)
        }
    }
}

extension PlayerViewModel {
    func toggleTVPlayback() {
        if isPlaying {
            pause()
        } else if let currentBook, !isLoading {
            if isPlaybackLoaded {
                togglePlay()
            } else {
                EnveEngine.shared.playback.play(currentBook)
            }
        }
    }
}
