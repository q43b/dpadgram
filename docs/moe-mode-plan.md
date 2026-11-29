# Moe mode plan

Owner's idea (2026-11-29): a weeby mode, inspired by catbox, that puts anime girls in the app's background.
It is not a theme: it can be switched on with any theme (the pink built-in theme "Moe" pairs well with it,
but either works without the other). A pool of pictures, not just one.

## Decisions (owner)
- Pictures come from the phone: the app ships no anime art (it is other people's work). The owner adds
  pictures from Data Folder, and the app copies them into its own pool.
- Each picture is either a **corner mascot** (a cut-out, drawn at its own shape in the bottom-right corner)
  or a **faded background** (fills the screen, faded toward the theme's background so text stays readable).
  The choice is made per picture.
- A new random picture on every screen opened, never the same one twice in a row.
- A picture can be hidden without removing it ("Don't show it" / "Show it again"; `shown` in moe.json).
- The pink "Moe" theme (Sakura pink, Comfortaa in menus) is a built-in theme of its own.

## How it fits the app
- Lists and rows have no background of their own: only bars do. `Themer.apply(activity)` already sets
  every screen's window background, so Moe mode adds its picture there: a `LayerDrawable` of the
  theme's background color plus the picture. No layout changes.
- Not on the picture viewer, video player or the reader: they keep black or their own look.
- The pool: `filesDir/moe/<n>.webp` plus `moe.json` (`[{file, style: corner|background}]`). Pictures are
  shrunk when added (at most 480×854, the screen; WebP, transparency kept), so the weak phone only
  decodes small files. One picture decoded at a time, kept in memory while its screen is open.
- Corner mascot: scaled to at most about 45% of the screen's width and 40% of its height, bottom-right,
  above the bottom bar, at full color. Faded background: centre-cropped to the screen, with the theme's
  background color laid over it at about 75% (a setting later, if wanted).
- Works the same on Server and Direct accounts and offline: nothing goes over the network.

## Settings (🎨 Look)
- "Moe mode: On/Off" (prefs `moe_mode`, default off). Turning it on with an empty pool opens the pool.
- "Moe pictures (N)…" opens the pool screen: "+ Add pictures" (Data Folder, several at once if the
  phone allows), then one row per picture with a small preview and its style. OK on a row: Corner mascot /
  Faded background / View / Remove (asks first).
- Delete all saved data keeps the pool (it is a setting, like quick phrases).

## Steps
Steps 1 and 2 are built (dev build, 2026-11-29): `MoePool.kt`, `MoePicturesActivity.kt`, `MoeMode.kt`
(the drawing, from `Themer.apply`; the last 3 decoded pictures kept; the corner mascot stands on the
highest visible `theme:bar` in the lower half of the screen). Step 3: the owner checked it on the
Kyocera ("looks good"). A white box behind a mascot means the picture itself has no transparency:
a PNG sent in Telegram as a photo becomes a JPEG, so mascots have to be sent and downloaded as files.

1. The pool: `MoePool.kt` (add, shrink, list, set style, remove, pick next) and the pool screen in Settings.
2. Drawing: `MoeBackground.kt` (the two styles), used from `Themer.apply`; the on/off setting.
3. Check on the Kyocera: readability with each built-in theme, light and dark, and the memory cost;
   then the dev build and README mention.
