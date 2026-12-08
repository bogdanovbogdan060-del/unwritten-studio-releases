# 2D image quality (Phase B)

Code: `core/.../character/Resample.kt`, `Cutout.kt` (`refined`, `processWithReport`), `CharacterPackage.kt`,
`app/.../render/HighQualityDecode.kt`, `ReferenceImagePresenter.kt`.
Tests: `core/.../TwoDQualityTest.kt`, `CharacterDeviceTest.fullQualityDraftsColourManagedDecodeAndPackage`,
`AppUiTest.identityLockInStudio` (draft quality note and screenshots).

## Drafts at full quality
- **Source.** New drafts are made from the uploaded original, not from the 1600 px working copy. EXIF orientation is
  applied, and the image is reduced only if it is larger than the device limit. The limit depends on memory:
  3072 px with at least 480 MB of heap, 2048 px with at least 250 MB, otherwise 1600 px. Images are never enlarged.
- **Fallback.** If an original cannot be decoded, the working copy is used. The draft records this
  (`ImageSource.fromOriginal`), and the Studio shows the resolution and the source of every draft image.
- **Colour.** Decoding converts to sRGB. A Display P3 or Adobe RGB photo keeps its colours.
- **Reduction.** Exact area averaging: every source pixel counts in proportion to its covered area, in linear light,
  with premultiplied alpha. The results:
  - flat colours stay exact, byte for byte;
  - no detail is dropped by sampling, and there is no moiré;
  - no dark fringe at transparent edges.
- **Originals are never modified.** Existing working copies and approved versions are not regenerated.
  Earlier approved versions, including a locked identity, keep their exact files. A higher-resolution version of an
  existing character needs a new draft, a review and an approval by the user. For a locked identity, the locked
  version is then changed explicitly.

## Background removal, engine 2
Recorded on each draft as `recipe.engine = 2`. Older drafts keep `engine = 1`, and engine 1 is unchanged.
- As before, only the backdrop connected to the image border is removed. Pixels inside the character are never
  changed.
- **Edges.** In a band of up to two pixels along the cut:
  - each pixel's coverage is estimated from where its colour lies between the backdrop and the nearest solid
    character colour;
  - the backdrop's share is removed from its colour, so no halo of the old background is left;
  - pixels at least as far from the backdrop as the character colour beside them stay exact. Dark outlines on a
    light backdrop therefore stay fully opaque.
- **Enclosed backdrop.** Areas the character encloses (for example between an arm and the body) are kept by
  default. The option "Also remove enclosed background areas" removes them; areas smaller than 0.05 % of the image
  stay either way.
- **Warnings**, shown under each draft image before approval:
  - already transparent;
  - no plain backdrop found;
  - dark backdrop;
  - low-contrast edges;
  - enclosed areas kept or removed;
  - character touches the image edge.

## Video presenter
Approved images are drawn from a copy reduced by area averaging to about their size in the frame. Sizes are
rounded up in 96 px steps, so one shot reuses one copy. This replaces bilinear sampling of a much larger image,
which aliased fine detail. Framing and motion are unchanged.

## Character package
"Export character package" (Studio, approved versions) writes one ZIP to a location the user chooses. It contains:
- `character.json`;
- `references/` (original uploads, byte for byte);
- `versions/`;
- `identity/` (the write-once store);
- `model/`;
- `manifest.json` (SHA-256 and size of every file);
- `README.txt`.

Drafts are left out. After writing, the app reads the package back and checks every file against the manifest.
