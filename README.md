# Tally

A dark, minimal Android app for Texas scratch-off tickets.

- Lists every Texas Lottery scratch-off game with how many top prizes are still unclaimed.
- Separates games whose top prizes are all gone (still sold in stores, but only small prizes left).
- Estimates each game's top prize chance and value per $1 today from the published prize counts.
- Daily alerts when a game loses its last top prize, new games come out, or a game you watch has a top prize claimed.
- Scans a ticket with the camera (or a photo) to find its game.

No app can tell whether an unscratched ticket is a winner. Tally only shows what's left in each game.

Data: the Texas Lottery's public scratch-off prize list (`scratchoff.csv`), plus odds and ticket counts from each game's page,
gathered daily by `scraper/tx.py` into the `data` branch. Tally isn't made by or connected to the Texas Lottery.

## Install

Download [Tally.apk](../../releases/latest/download/Tally.apk) on an Android phone and open it.
