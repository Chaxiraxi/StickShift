<p align="center"><img src="assets/banner.jpg" alt="StickShift - Telegram stickers to WhatsApp packs"></p>

# StickShift

StickShift is a lightweight Android app that turns your Telegram
stickers into WhatsApp sticker packs — without any server, hosting,
or complicated setup. Just create a Telegram bot, paste its token in
the app once, and start sending stickers to your bot in Telegram DM.
Open StickShift and every sticker you sent is collected into your
library automatically. From there, pick the stickers you want,
arrange them in your own order, give your pack a name, and add it to
WhatsApp in one tap.

## Screenshots

<table align="center">
  <tr>
    <td align="center"><img src="assets/screenshots/1.jpg" width="250" alt="Send stickers to your bot"></td>
    <td align="center"><img src="assets/screenshots/2.jpg" width="250" alt="Pick and arrange your pack"></td>
  </tr>
  <tr>
    <td align="center"><img src="assets/screenshots/3.jpg" width="250" alt="Add to WhatsApp in one tap"></td>
    <td align="center"><img src="assets/screenshots/4.jpg" width="250" alt="Your stickers, now on WhatsApp"></td>
  </tr>
</table>

## Features

- **Bot collection** - stickers sent to your bot in Telegram DM collect in the app library automatically
- **No duplicates** - sending the same sticker twice does not add it twice
- **Pick and arrange** - select the stickers you want and set their order in the pack
- **Drag to rearrange** - hold and drag stickers in the library, Telegram style
- **Easy removal** - tap X to remove one sticker, or use Delete to remove many together
- **Themes** - System, Light, Dark and AMOLED Black, with true black dark backgrounds
- **WhatsApp conversion** - stickers are converted on the phone to 512x512 WebP
- **Automatic splitting** - more than 30 stickers are split into balanced packs
- **Saved packs** - created packs stay in the app and can be added to WhatsApp again any time
- **Update packs** - add or remove stickers in an existing pack instead of making a new one
- **Video stickers** - converted to animated WhatsApp stickers, packed separately from static ones
- **Animated stickers** - TGS stickers are collected with a badge, but cannot be selected yet
- **Pack check and repair** - packs are checked against WhatsApp rules before adding, fixable problems are repaired automatically, and rejections show the exact reason
- **Error log** - the Last error screen can copy the log or save it to Downloads
- **Update checker** - the app checks GitHub releases and shows a notification when a new version is available; tapping it opens the release download in your browser

## What's new in v1.1

- Fixed WhatsApp rejecting packs with a generic error: packs are now
  checked against WhatsApp rules before adding, fixable problems are
  repaired automatically, and rejections show the exact reason
- The Last error screen can now copy the log or save it to Downloads
- New update checker: get a notification when a new release is
  published on GitHub, and tap it to download the update

## How to use

1. Create a bot with [@BotFather](https://t.me/BotFather) on Telegram
   and copy its token. Use a bot that nothing else is reading, because
   StickShift reads the bot's messages itself.
2. Open StickShift and paste the token in the Bot token field. The
   token is stored only on your phone.
3. On Telegram, open your bot and send it the stickers you want, one
   by one or as many as you like.
4. Open StickShift. It fetches new stickers on its own, or tap
   Fetch new stickers.
5. Tap stickers to select them. The number on a sticker is its place
   in the pack. Hold and drag stickers to change the order.
6. Check the pack name and tap Create WhatsApp pack.
7. In My packs, tap Add to WhatsApp and confirm in WhatsApp.
8. To add more stickers to a pack you already made, open My packs,
   tap Update pack, select the new stickers and tap Update pack,
   then Update in WhatsApp. The same pack is updated, no new pack
   is created. A pack holds at most 30 stickers.

## Notes

- A WhatsApp pack needs at least 3 stickers.
- Stickers belong to their original creators. Only convert stickers
  you have the right to use.

## Credits

Made by Sumit Rawat.

- GitHub: [SumitRaWhat](https://github.com/SumitRaWhat)
- Telegram: [HizruModules](https://t.me/HizruModules)

Copyright (C) 2026 Sumit Rawat

## License

StickShift is free software, licensed under the GNU General Public
License version 3 (GPL-3.0). You may use, study, share and modify it
under the terms of that license; any copies or modified versions must
keep the copyright notice, credit the original author, and stay open
source under the same license. See [LICENSE](LICENSE) for the full
text.
