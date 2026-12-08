# Production and animation readiness (Phase E): the 2D cut-out rig

Code:
- `core/.../character/Rig.kt`: data model, import, automatic rigging, poses, expressions, software compositor,
  validation and exports.
- `RigPresenter.kt`: the video presenter.
- `CharacterLibrary`: `importRig`, `editRigPart`, `saveRigPose`, `saveRigExpression`, `setRigInVideos`, `removeRig`,
  `exportRigOra`, `exportRigSequence`, `renderRig`.
- `ProjectFactory`.
- `app/.../ui/screens/RigSection.kt`.

Tests:
- `core/.../RigTest.kt` (8 tests);
- `CharacterDeviceTest.cutOutRigImportRenderAndExport`: Android decoder and canvas;
- `AppUiTest.rigSectionInStudio`.

## What it is
A character can have a cut-out rig: the user's own artwork as separate layers, connected at joints. The layers are
things like head, torso, upper arms, forearms, legs, mouths and eyes. Nothing is redrawn or generated. Every frame
is made of the user's part images, unchanged, turned about their joints. A rig is optional, and characters without
one work exactly as before.

## Import
- **OpenRaster (.ora).** Krita, GIMP and MyPaint can export it. Layer names, positions and visibility come from
  `stack.xml`.
- **ZIP of PNG layers.** All layers are on one canvas. The stacking order comes from a leading number in the file
  name (`01_legs.png`, `02_torso.png`), and a higher number is in front.

Each layer is cropped to its visible pixels. The uploaded file is kept byte for byte (`rig/source.*`) and the parts
are stored as PNGs (`rig/parts/`). Limits:
- 64 layers;
- a 4096 px canvas;
- 200 MB.

## Automatic rigging by layer names
- Recognised names (English, in any case or separator style):
  - body: `Torso`/`Body`/`Chest`, `Hips`/`Pelvis`, `Neck`, `Head`;
  - arms: `Upper arm.L`, `Forearm.L`, `Hand.L`;
  - legs: `Thigh.L` (or `Leg.L`), `Shin.L`, `Foot.L`;
  - the same for `.R`.

  `L` and `R` are the character's own left and right, as in Blender and other rigging tools.
- Parents follow the body: hand → forearm → upper arm → torso, and head → neck → torso. A missing link is skipped.
  For example, without a neck layer the head hangs from the torso.
- Joints: the top centre of a limb (shoulder, elbow, hip, knee), the bottom centre of the head and neck, and the
  centre of the torso.
- Rotation limits: upper arm ±130°, forearm ±140°, head ±25°, and so on.
- Face parts (mouth, eyes, brows, nose, hair) are attached to the head. Unrecognised parts are attached to the torso
  and listed in a warning.
- **Variants:** a layer named `group=variant` belongs to a group, for example `mouth=neutral`, `mouth=open`,
  `eyes=open`, `eyes=closed`, `brows=raised`. One variant per group is shown:
  - by default, the visible layer;
  - otherwise `neutral`/`default`;
  - otherwise the first.

## Validation against the identity
On import, the rest pose is composited and compared with the locked identity's approved image. That is the
identity this character follows, or its own; without a lock, the approved version is used. Two comparisons:
- **Silhouette IoU.** Both silhouettes are cropped to the character and scaled to the same height. Below 0.80 a
  warning is shown.
- **Exact palette.** Each identity palette colour is checked with the same CIEDE2000 check as the identity review.
  A missing colour gives a warning.

Other warnings:
- the identity image is not cut out;
- no `Head` layer;
- unrecognised parts;
- no identity to compare with.

The rig records the identity link it was compared with. The library badge and the lineage line show when the
identity changed afterwards, and "Compare with the identity again" re-runs the check.

## Poses, expressions, talking and blinking
- **Poses.** The five video poses (standing, pointing, arms crossed, presenting, thinking) have built-in joint angles.
  These are applied to the parts that exist. A pose saved with the same name replaces the built-in one, with angles
  kept within the limits. In the Studio, every joint has a slider, and the preview updates as it moves.
- **Expressions.** Each video expression picks the best available variant, for example surprised → `mouth=surprised`,
  `o` or `open`. A saved expression with the same name wins.
- **Live motion.**
  - The mouth switches to an open variant while the narration level is high.
  - Eyes with a `closed` variant blink about every 4.3 s.
  - In videos, poses ease in at the start of a shot.
  - The head moves slightly, within its limits.
- **Joint editing.** For each part: the pivot (in canvas pixels), what it is attached to, and its limits. A parent
  that would make a loop is refused.

## Use in videos
- Turning on "Use the rig in new videos" is an explicit decision with a confirmation, and needs an approved version.
- `ProjectFactory` then copies the part files into the project (`channel_assets/rig/`) beside the approved image,
  and stores the rig in `PresenterSettings.rig`.
- `Presenters.of` uses `RigPresenter` when the rig and all its files are present. Otherwise it falls back to the
  approved image. Projects made earlier, or with the rig off, are unchanged.
- Framing (full body, medium, close) matches the image presenter, so the character stays in the same place.
- The channel preview also uses the rig when it is on.

## Exports
- **OpenRaster.** `mimetype` comes first (uncompressed), then:
  - `stack.xml`: every part at its canvas position, with hidden variants;
  - `data/*.png`;
  - `mergedimage.png`;
  - `Thumbnails/thumbnail.png`;
  - `unwritten-rig.json`.

  It opens in Krita and GIMP. Importing it again restores joints, limits, poses and expressions for parts that still
  have the same ids.
- **PNG image sequence.** A ZIP of `frame_0001.png …`: 2 s at 24 fps of the selected pose and expression, with an
  ease in and out, talking and blinking, at up to 1080 px high. It is made by the software compositor (bilinear
  sampling, premultiplied alpha).
- The **character package** (Phase B) includes `rig/`.

## Verified rendering
- The JVM canvas (desktop harness) and Android's canvas both draw the presenter from the parts.
- Checked on rendered frames and on a real H.264 clip:
  - the pose rotates about the correct joints, and child parts follow;
  - the fade-in and the ease into the pose;
  - the mouth opens with the voice, and the blink.
- The device test also checks the pixels:
  - nothing is left of the body when standing;
  - the raised arm appears when pointing.

## Not included
- Mesh deformation (bending a single image) and bones inside a part: parts are rigid, as in classic cut-out
  animation.
- Automatic splitting of a flat drawing into parts. The parts must be drawn as layers by the artist; the app never
  invents artwork.
- Lip sync by phonemes: the mouth follows the narration level.
