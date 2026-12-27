# Page-turn animation

Choose Standard or Curl in Appearance while reading a paged EPUB or PDF. The reader saves the choice per profile in `ClassicReaderAppearance` and defaults to Standard for older settings. Scrolled mode and Reduce Motion bypass Curl without changing the saved preference.

In a left-to-right EPUB, drag left anywhere on the page to advance or right to go back. Reverse those directions for a right-to-left book. Start on the text or in a margin. The fold follows the upper or lower corner nearest the starting point. Drag about a fifth of the screen width or flick to complete the turn. Drag back toward the starting point to cancel.

`ReaderCurlLiveTurnController` keeps a one-finger pan in the paged EPUB reader while it determines the direction. A diagonal start can become a curl without switching to Readium’s horizontal scroll. Text selection and zoomed content keep their own gestures. The renderer moves under the paper as the drag begins and restores its original location on cancellation.

With Standard selected, Foliate handles its own swipe gestures. With Curl selected, it uses the same interactive turn as Readium.

PDFs use a rendered destination page for interactive turns. Zoomed PDFs retain panning. Two-page right-to-left PDFs use the existing navigation controls.

`ReaderPageTurnAnimator` handles taps, page controls, keyboard, game controller and volume-button turns. Taps and drags share the same fold geometry. The renderer stays mounted and owns text selection, locators, statistics and progress. The [view snapshots](https://developer.apple.com/documentation/uikit/uiview/snapshotview(afterscreenupdates:)) last only for the turn. Comics and HTML keep their existing presentation.
