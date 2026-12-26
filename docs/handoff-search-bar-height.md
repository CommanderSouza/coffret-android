# Handoff: a lower search bar

Branch `duet/search-bar-height`, from `main` at 0.3.0. Written by a Duet session for Claude Code on Ricardo's machine.

## Finished

- The search bar on the list is 48 dp high instead of 56, and its search icon has 12 dp on both sides: the same
  height and spacing as the note filter of Carnet's Cards View. The gap around the bar and its chip did not change.
- One place: `SearchBar` in `ListScreen.kt`. The `list_*` and `list_folder_*` pictures are redrawn.

## Half done

Nothing.

## Not done on purpose

- The desktop Coffret is a terminal app with a one-line filter, so there is no height to change there.
- The version is not raised, and there is no release.

## Checked

- `gradle :app:testDebugUnitTest :app:recordRoborazziDebug` passes. The pictures were looked at in light and dark, with
  roundness 0 and 24.

## Never tested

- On a real phone, and as a minified release build.

## To test

1. Open the list: the bar should look as high as the filter in Carnet's Cards View.
2. Raise the system font size to the largest: the text in the bar and in its chip must not be cut.
3. Tap the chip, the lock and ⋮ in the bar: each must still be easy to hit.

## Next step

Merge into `main`, raise the version and release as usual.
