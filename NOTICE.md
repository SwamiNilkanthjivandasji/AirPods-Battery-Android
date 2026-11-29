# Notice

SwamiPods is a modified version of **CAPod** (https://github.com/d4rken-org/capod),
Copyright (C) d4rken-org and contributors, licensed under the GNU GPL v3 (see LICENSE).
This modified version is licensed under the same GPL v3.

## What was changed from CAPod

- App name set to SwamiPods, installed app id set to `app.swamipods.pods` (Kotlin package unchanged).
- New colour palette (teal and ink) in `common/theming/CapodColorsBlue.kt`.
- New UI components in `main/ui/components/SwamiPodsUi.kt` (hero card, battery ring).
- Restyled battery cards (`DualPodsCard.kt`, `SinglePodsCard.kt`) and case-open popup (`PopUpContent.kt`).
- New launcher icon, splash screen and logo.
- Removed CAPod release tooling, website files, Play Store metadata and launcher/splash artwork.
- Added a GitHub Actions workflow that builds a debug APK.
- Settings trimmed: theme, upgrade/Pro status, support and link rows (wiki, changelog, translate, privacy policy) are hidden.
- FOSS flavour is always unlocked (`UpgradeRepoFoss.Info.isPro` defaults to true). CAPod's own FOSS build offers the same unlock through its "no money" option.

Protocol, monitoring and settings code is unchanged.

## Material CAPod does not license under the GPL

CAPod's README excludes these from its GPL grant: icons, logos, mascots, marketing material,
animations and videos, documentation, Play Store screenshots and texts, and translations.

- Launcher, splash and logo artwork from CAPod was removed and replaced.
- The device images (AirPods drawings, `res/drawable*/`) and the translated strings
  (`res/values-*/strings.xml`) are still CAPod's. They are fine for private use. Before giving the
  app to other people, replace or remove them, or get permission from the CAPod author.

## Trademarks

AirPods and Apple are trademarks of Apple Inc. SwamiPods is not affiliated with or endorsed by Apple.
