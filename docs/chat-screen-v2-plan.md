# Chat screen, reimagined (before 2.0)

Owner (2026-11-27): the chat screen is "way too clumsy". Mockups: `chat-screen-v2-mockups.html`.
Chosen: **A (tidy list) as the default, B (retro bubbles) and C (inbox) as choices** in Settings >
Appearance > Chat style; the shared parts apply to all three.

## What was clumsy
Up to seven bars around the messages; time and name on every line ("You:" on mine), no day
separators; a message menu of up to ~20 entries, reacting through a second list; three menus (OK, F2,
"Send media…" inside F2); a text box always on screen.

## Steps
1. **Shared parts**
   - One header line: the chat's name, with the connection as a small colored dot and the mode on the
     right ("● Direct"); the separate connection bar is gone from the chat. The status line only shows
     while something is wrong or loading.
   - Day separators ("Today", "Yesterday", "Mon 24 Nov"); rows show only the time.
   - The message menu: a row of reactions on top (the chat's own, mine marked; Left/Right picks, OK
     sets or takes back, ＋ opens the full list), then the few most used actions (the media's own
     action, Reply, Edit on my text, Forward, Copy text), and "More…" for the rest.
   - One F2 menu, no submenu: photo, video, file, voice, sticker, quick phrase, pinned messages.
   - The text box hides: the list's last row is "✎ Write a message…" (or "✎ Draft: …"); OK on it opens
     the box. It stays open after sending (a conversation goes on), and closes when the focus goes back
     to the list while it is empty (Up), on Back (a draft stays), and after an edit. Down from the newest
     message reaches the Write row. Replying, editing and quick phrases open it.
2. **A: tidy list rows** (default): the sender's name once per run of messages (a new run after 10
   minutes or another sender), time on the right, my messages indented with an edge in the theme's
   accent instead of "You:".
3. **Chat style setting and B: retro bubbles**: others left, mine right in boxes, the time inside.
4. **C: inbox**: one cut line per message; OK opens the message on its own screen (whole text, media,
   Left/Right to the next one, Reply, Options); writing on its own screen.

**Done (2026-11-27)**, all four steps, each checked on the Kyocera. Differences from the mockups: the
left soft key still says "Mark as read (N)"; Bubbles writes in the box at the bottom (no dashed box
in the list); the reader is a panel inside the chat screen, not a screen of its own; a media message
without a caption or reply quote is one row in Tidy list too (its media line in the message row).

Each step was checked on the Kyocera before the next. Themes keep working: colors come from the palette.
