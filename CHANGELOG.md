# Changelog

## 0.3.1-plus.1 (Thor Reader Plus, on Thor Reader 0.3.1)

Everything from Thor Reader 0.3.1 (below), plus:

### Reading lists (Settings -> Reading lists)
- **AniList** and **MyAnimeList** for manga: closing a volume or chapter moves your list to it
  ("Reading"; "Completed" after the last volume / chapter of a finished series).
- **Hardcover** for books: pages read, then "Read" at the end.
- Also sent when a book is marked completed, and when the lid closes with a book open.
- Lists only ever move forward; a series you completed before is left alone.
- A series is linked when the site has it under the same name, give or take spelling, accents,
  punctuation and words like "Arc" / "-hen", "Deluxe", "Kanzenban" (and a typo, when no other
  manga is close); numbers must match, so a sequel is never taken for the first series. Otherwise
  it waits under "to link", with the closest results already listed (or "Don't track"). Every
  link can be changed.
- Nothing is sent until you connect an account; tokens are kept in the Android Keystore.

### Settings
- The long Online tab is split into **Catalogs** (catalogs and automatic downloads),
  **Reading lists** and **Sync**, in the same row as the other tabs.
- **LB / RB** go to the previous / next tab.

### Library
- **LB / RB** switch between Library, Completed and Online.
- Comic files whose genres say Manga, Manhwa or Manhua count as manga, so Mihon's downloads
  group into one series again (a type chosen in Edit info still wins).

## 0.3.1 (Thor Reader 0.3.1)

Polish and fixes from a full review of the app.

### Reading
- A quick double tap or double press of B no longer opens or closes a book twice.
- A book that's slow to open can be cancelled: B / Back while "Opening…" shows goes back to the library.
- A book whose first page can't be drawn no longer leaves the cover stuck on screen.
- A swipe started while a big book is still being laid out lands on the right page.
- No false "start of book" bump while earlier chapters are still being laid out.
- Closing the book while dragging the page slider keeps your real place, not the preview.
- The last page of a book counts as 100 %.
- Very tall pages (big tables, long pictures) are shown whole instead of cut off.
- Plain messages when a book can't be opened ("This PDF is password-protected", ...).
- A book's own text size no longer carries over to the next new book.

### Screens
- Dimmed (not yet black) screens: a touch or button now does what it normally does.
- A shorter "Dim, then black screens" time takes effect at once.
- The bottom screen comes back by itself if it was switched off and on while reading.
- Mode 4: tapping the app icon on the top screen no longer starts a second copy; one refused
  bottom-screen launch no longer sticks for the rest of the session.
- Changing the system language or font size no longer interrupts reading.
- Passwords and API keys stay hidden while typing; the menu clock follows 12 / 24 hours.

### Library
- An empty library still has Settings and "Get books from a catalog".
- List covers load once and stay (no flashing while scrolling); lists keep their scroll position.
- Series collections open on the first book you own; Back closes the panel on top first.
- Cover-flow spines follow a new front cover; text no longer cut off mid-letter.
- Clear messages for an empty group, or when every entry is hidden.

### Importing
- The same file added twice by different routes (single file, then its folder) is added once.
- UTF-16 text files, translated EPUBs (translators no longer listed as authors), Word text boxes,
  older non-UTF-8 EPUBs and odd RTF files all import correctly.
- One broken book or cover no longer stops a whole folder import.
- Stronger protection against malicious Kindle, 7z and XML files.

### Online
- Sync never overwrites a newer place read on another device with pages turned before the
  server was asked; turning sync off or signing out stops a waiting send.
- Catalogs: no crash on feeds with repeated or id-less entries; "Load more" can't add another
  folder's books; downloads use one request; http:// addresses get a clear "https only" message.
- Book info: no 30-day caching of errors, back-off on rate limits, no auto-applying a series when
  two match equally; "Search online" respects "Look up book info online".

## 0.3 (Thor Reader 0.3.0)

### Library
- **Three ways to see your library**: List, Grid and the new **Cover flow** - a row of books
  standing turned so you see each spine and its cover at an angle. The view button in the top
  pill steps between them.
- **Series collections for manga**: volumes and chapters are recognised from file names; a
  series with 2+ books becomes one stacked tile that opens its collection - cover flow or list,
  with the volumes/chapters you have, the gaps you're missing, and "Ongoing" or "N Completed".
- **Series collections for books**: series lists come from Wikidata (Dune 1-6, Harry Potter
  1-7...), books without series info are matched by title, and the collection shows the books
  you have and the missing ones by title.
- Grid covers show a small icon of the mode each book opens in (Settings -> Library to hide).
- Inside a Series group, a series' books are shown one by one.
- Closing a book lands its cover in its new place in the library.

### Inspect (3D book)
- Tap a cover to lift it into a 3D book you can spin and zoom; tap it to read.
- Spine and back cover in the cover's own colour, with title and author centred on the spine.
- For a book or manga in a series, the series list is on the top screen and the 3D book on the
  bottom one.
- Read from Inspect: the cover lifts straight from the 3D book - at its angle, and from the
  bottom screen when the series list is on top - and swings open, with no flash in between.
- Edit info: choose your own front cover, spine and back cover pictures.

### Reading
- **Page-turn animations**: a realistic paper curl, Flip, Slide, Fade or None, at three speeds.
  In the book modes one sheet turns across the hinge from screen to screen; swipes follow your
  finger.
- **Open / close animation**: the cover lifts out of the library and swings open across the
  screens (styles Hinge and Classic, three speeds). Smoother start in 0.3.
- Paper / Sepia / Night swatches next to the bookmark in the reader menu.
- Night keeps a book's front cover in its own colours.
- The mode badge now appears in the top-left corner, and can be turned off (Settings ->
  General -> "Mode badge when reading starts").
- Books with conversion damage (a "?" inside hyphenated words, e.g. "fief-?complete") are
  read from a repaired copy; your file is never changed.
- Simpler animations below 15 % battery.

### Online (Settings -> Online)
- **Reading progress sync** with CrossPoint (Xteink X4) and KOReader (Kobo, Kindle, PocketBook,
  Boox, Android), or your own sync server. Checked against CrossPoint's current firmware: same
  book fingerprint, positions and percentage; a book is also found when the other device matches
  books by file name instead of file contents (and the other way round). Each book's title,
  author and file name go with its position, so CrossPoint's sync site shows the book instead
  of "Untitled book" ("Send book title and author" to turn this off).
- **OPDS catalogs**: browse, search and download books into your library (Project Gutenberg,
  Internet Archive, Calibre-Web, Kavita, Komga...).
- Online lookups only happen with "Look up book info online" on, and only the series name or
  book title is sent.

### Screens, safety and efficiency
- **Burn-in protection** for the OLED screens: after no input they dim, then go black
  (Settings -> General -> Screen); content shifts by a pixel or two now and then, only as a
  page turns.
- Uses no CPU and draws nothing while idle, in every screen; nothing runs in the background.
- Gaming on the other screen (Modes 3 and 4) is unaffected.
- HTTPS only; secrets kept in the Android Keystore; downloaded and imported files checked
  against oversized and malicious content.
- Settings reorganised into tabs: General, Animations, Library, Online.

## Earlier releases
- 0.2 and 0.1: see their notes on the GitHub Releases page.
