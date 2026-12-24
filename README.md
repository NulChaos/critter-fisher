# Critter Fisher

Clash of Critters helper with a floating overlay: Fishing Contest, Zobo Shooter farm,
Shaman finder and Treasure Hunt odds.
Runs on the phone: screen capture (MediaProjection) to see the game, an accessibility
service to tap. No root, no adb, nothing inside the game is modified.

Every push to `main` runs the tests, builds a signed APK and publishes it under **Releases**.
Pushes to `claude/**` branches do the same but only attach the APK to the workflow run.

## Setup
1. Install the APK from the latest release.
2. Open Critter Fisher → *Allow display over other apps*.
3. *Turn on "Critter Fisher taps"* in Accessibility. If Android says it's a restricted
   setting: App info → ⋮ → *Allow restricted settings*, then try again.
4. *Start floating panel*, choose **entire screen**.
5. Open the Fishing Contest and press ▶ on the panel.

## Panel
- ▶ / ❚❚ start/pause · ⚙ live settings · ✕ quit
- Mini bar: yellow = zone, white = aim window, cyan = marker, pink = where the last tap landed
- Settings: tap latency, aim inset, reel-in tap speed, bait on/off, bait recheck time,
  on-screen markers

## Zobo Shooter
- **Farm (🧟)** runs only in Trozobo (1x). It follows one Zobo at a time and leads it by the
  shot's flight time. In any other room it holds fire. Keep the panel off the arena title.
- **Shaman finder (🎯)** runs only in Vienzobo (200x): select it in the menu and press ▶. It hops
  rooms and stops + alerts when a Shaman is there. Finding costs no coins; *Auto-fight* (off by
  default) uses Lock On + Enrage, which spends 200 coins per shot.

## If something goes wrong
⚙ → *Save log* (Download/CritterFisher), and 📷 for a picture of what the bot sees.
A screen recording is even better.
