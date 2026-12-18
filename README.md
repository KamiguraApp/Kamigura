# Kamigura
> An Android manga reader for [Kavita](https://www.kavitareader.com/),
> designed for self-scanned libraries and tablet-first reading.

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)
[![Status: Early Development](https://img.shields.io/badge/Status-Early%20Development-orange.svg)]()
[![Platform: Android](https://img.shields.io/badge/Platform-Android%208.0%2B-brightgreen.svg)]()

[日本語 README](README.ja.md)

---

## What is Kamigura

**Kamigura** (紙倉, *paper warehouse*) is a third-party Android app for reading manga and light novels from a [Kavita](https://www.kavitareader.com/) server.

It is especially focused on people who digitize their own physical books and want a comfortable native reading experience on tablets and phones.

> Status: **v0.22 (early)**. Usable, but still evolving.

<details>
  <summary>Screenshots</summary>

  <details>
  <summary>Pixel series (emulator)</summary>

  <img src="/docs/tabHome.png" width="600"> .... <img src="/docs/phoneHome.png" width="200">

  <img src="/docs/tabSeries.png" width="600"> .... <img src="/docs/phoneSeries.png" width="200">

  <img src="/docs/tabDetail.png" width="600"> .... <img src="/docs/phoneDetail.png" width="200">

  *Black Jack ni Yoroshiku by Shuho Sato*
  </details>

  <details>
  <summary>OnePlus Pad 3 / OnePlus 12</summary>

  <img src="/docs/opdHome.jpg" width="600"> .... <img src="/docs/cphHome.jpg" width="200">

  <img src="/docs/opdSeries.jpg" width="600"> .... <img src="/docs/cphSeries.jpg" width="200">

  <img src="/docs/opdDetail.jpg" width="600"> .... <img src="/docs/cphDetail.jpg" width="200">

  *Black Jack ni Yoroshiku by Shuho Sato*

  > The top-left overlay is the device refresh-rate readout.
  </details>
</details>

## Highlights

Several Kavita clients already exist. Kamigura focuses on **tablet/phone parity** and **reading ergonomics for self-scanned books**.

- **Spread-pair correction**
  When covers, title pages, or wide illustrations shift a spread by one page, edge long press or the reader menu provides **Shift +1 / -1** controls to recover the intended pairing.

- **Smart Invert**
  The reader can switch between **Off / Smart / Always**. Smart Invert flips mostly-white text pages for night reading while leaving illustrations and color pages untouched.
  - The "Smart" detection threshold (percentage of white) is **adjustable in the settings**, and for each series from the reader menu (**Smart threshold**)

- **Novel reader**
  Text EPUBs such as light novels open in a reader of their own: horizontal or vertical writing with ruby, Paper or Dark pages, font size, line spacing and margins. The book's contents and links work, and a pinch or double-tap opens an illustration on its own. Reading position and bookmarks are shared with Kavita's web reader. Novels are read online only for now.
  - Import your own Mincho and Gothic font files (TTF / OTF / TTC). For Japanese novels we suggest GenEi Chikugo Mincho and GenEi Gothic N Regular (SIL OFL, free from [okoneya.jp](https://okoneya.jp/font/download.html)).

- **Manga EPUBs**
  EPUBs whose pages are images open in the image reader, with spreads, right-to-left reading and offline reading. Online, the reader menu also lists the book's contents.

- **Search**
  The Home Search tab searches Series / Persons / Genres / Tags / Collections / Reading Lists / Chapters and lets you jump from authors or metadata to filtered series grids.

## Other features

- Multiple Kavita server profiles
- Reading progress sync and mark-as-read on completion
- Offline reading for CBZ / ZIP, PDF and manga EPUBs, with a download queue
- **Back to p. N**: after jumping with the slider, contents, a bookmark or a link, one tap returns to where you were reading
- Page bookmarks, listed in Browse → Bookmarks
- Collections, Reading Lists and Want to Read
- Reader page prefetch, and Retry for a page that failed to load
- Admin-only Scan Library / metadata refresh actions
- Navigation rail on tablets and bottom navigation on phones
- Automatic single-page / spread switching
- Right-to-left and left-to-right binding
- Pinch zoom, pan, double-tap zoom
- Tap and swipe page turns, page keys and (optionally) volume keys
- Page transitions: Off, Slide or Curl (experimental)
- Page-jump slider
- Keep the screen on while reading

## Install

Download the APK from [Releases](https://github.com/KamiguraApp/Kamigura/releases) and sideload it onto an Android 8.0+ device.

## Usage

1. Register your Kavita server URL and Auth Key (`x-api-key`) from the first-launch flow or Settings.
2. Tap **Connect** to authenticate.
3. Open a title from Home, Libraries, or Search.
4. Tap the center of the reader to open the reader menu.

## Known issues

- **Vertical EPUBs open horizontally (a Kavita server issue).** When Kavita serves a book's style sheet, it drops `writing-mode` and the prefixed `-webkit-` and `-epub-` forms. A book's own vertical writing therefore never reaches the reader. Kamigura opens such books in **Settings → Reader → Novel → Writing style**. If most of your novels are vertical, set it to **Vertical**. You can also switch any series from the novel reader menu.
- **Pages can show up out of order on a weak connection (Kavita v0.9.2, and nightly builds since 2026-09-20).** When an image request is aborted, for example a page fetched ahead times out or is cancelled, Kavita deletes the chapter's page cache while other requests are still reading it. It can then serve another page's image under the requested page number. v0.9.1.4 is not affected. A fix you can build into Kavita yourself is at [KamiguraApp/kavita-patches](https://github.com/KamiguraApp/kavita-patches), along with a patch that lets Kavita read a ComicInfo.xml embedded in an EPUB. Kamigura keeps the wrong image in its own cache, so clear **Settings → Storage & cache → Reader pages** after the server is fixed or the connection improves. A chapter saved for offline reading during that time may be affected too; re-download it if a page looks wrong.

## License

[Apache License 2.0](LICENSE) © 2026 KamiguraApp

## Roadmap

- Page-turn animation polish
- More Kavita server features surfaced natively
- App icon refresh

## For Developers

Kamigura is written in Kotlin 2.x with Jetpack Compose and Material 3 / Material 3 Expressive components. Networking is handled with Retrofit and kotlinx.serialization, while cover and reader-page images are loaded with Coil.

Kavita integration is intentionally centralized around `app/src/main/java/li/mof/kamigura/KavitaApi.kt`. UI layers should consume Kamigura models and repositories rather than constructing Kavita calls directly.

Design notes and implementation scratchpads live under `docs/`. They are internal working notes and may be git-ignored, stale, or written for local development rather than public API documentation. For public discussion, bug reports, and feature requests, please use [GitHub issues](https://github.com/KamiguraApp/Kamigura/issues).

## Third-party

The Curl page-turn effect is built on a vendored fork of
[oleksandrbalan/pagecurl](https://github.com/oleksandrbalan/pagecurl) (Apache-2.0,
© Oleksandr Balan and pagecurl contributors). The vendored sources live under
`app/src/main/java/eu/wewox/pagecurl/`; that directory's `README.md` records the origin,
license, and the Kamigura modifications. Kamigura itself is Apache-2.0, so the repository's
root `LICENSE` covers the fork as well.
